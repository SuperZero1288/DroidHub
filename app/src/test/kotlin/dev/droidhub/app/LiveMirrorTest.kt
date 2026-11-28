package dev.droidhub.app

import dev.droidhub.adb.AppVisualReader
import dev.droidhub.adb.ScrcpyProtocol
import dev.droidhub.adb.ScrcpySession
import dev.droidhub.adb.listPackageFiles
import dev.droidhub.app.mirror.DecodedFrame
import dev.droidhub.app.mirror.H264Decoder
import dev.droidhub.app.ui.AppIconCache
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.EngineKind
import dev.droidhub.platform.Exec
import dev.droidhub.platform.DefaultLocations
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostBackends
import dev.droidhub.services.DroidHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Opt-in (-Ddroidhub.e2e=true). Boots a throwaway device and checks, against the real thing: app icons read from APKs,
 * and mirroring with the real scrcpy server, FFmpeg decoding and input. -Ddroidhub.e2e.out=<dir> keeps the pictures.
 */
class LiveMirrorTest {
    private class Isolated(root: Path, delegate: HostBackend = HostBackends.current()) : HostBackend by delegate {
        override val locations = DefaultLocations(
            config = root.resolve("config"), data = root.resolve("data"), cache = root.resolve("cache"), logs = root.resolve("logs"),
            androidSdkCandidates = delegate.locations.androidSdkCandidates, externalAvdHome = root.resolve("no-external"),
        )
    }

    /** Titles of the visible top-level windows that belong to [pids]. Windows only; elsewhere none are reported. */
    private fun visibleWindows(pids: Set<Long>): List<String> {
        if (!System.getProperty("os.name").startsWith("Windows") || pids.isEmpty()) return emptyList()
        val user32 = com.sun.jna.platform.win32.User32.INSTANCE
        val found = mutableListOf<String>()
        user32.EnumWindows({ hwnd, _ ->
            val pid = com.sun.jna.ptr.IntByReference()
            user32.GetWindowThreadProcessId(hwnd, pid)
            if (pid.value.toLong() in pids && user32.IsWindowVisible(hwnd)) {
                val title = CharArray(256)
                val n = user32.GetWindowText(hwnd, title, title.size)
                found += String(title, 0, n)
            }
            true
        }, null)
        return found
    }

    /** Mean of the colour channels, 0 to 255: near 0 means a black picture. */
    private fun brightness(frame: DecodedFrame): Int {
        var sum = 0L
        var n = 0
        for (i in frame.pixels.indices step 4 * 97) { sum += (frame.pixels[i].toInt() and 0xFF) + (frame.pixels[i + 1].toInt() and 0xFF) + (frame.pixels[i + 2].toInt() and 0xFF); n += 3 }
        return (sum / n.coerceAtLeast(1)).toInt()
    }

    /** Mean absolute difference per colour channel between two pictures of the same size, 0 to 255; -1 if they can't be compared. */
    private fun difference(a: DecodedFrame?, b: DecodedFrame?): Int {
        if (a == null || b == null || a.width != b.width || a.height != b.height) return -1
        var sum = 0L
        var n = 0
        for (i in a.pixels.indices step 4 * 31) {
            for (c in 0..2) sum += kotlin.math.abs((a.pixels[i + c].toInt() and 0xFF) - (b.pixels[i + c].toInt() and 0xFF))
            n += 3
        }
        return (sum / n.coerceAtLeast(1)).toInt()
    }

    private fun brightness(image: Image): Int {
        val bitmap = org.jetbrains.skia.Bitmap()
        bitmap.allocPixels(ImageInfo(image.width, image.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE))
        image.readPixels(bitmap, 0, 0)
        val bytes = requireNotNull(bitmap.readPixels())
        return brightness(DecodedFrame(image.width, image.height, bytes))
    }

    private fun png(frame: DecodedFrame): ByteArray =
        Image.makeRaster(ImageInfo(frame.width, frame.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), frame.pixels, frame.width * 4)
            .encodeToData(EncodedImageFormat.PNG)!!.bytes

    @Test
    fun `icons and mirroring work on a real device`() = runBlocking<Unit> {
        assumeTrue(System.getProperty("droidhub.e2e") == "true", "Live check")
        val api = System.getProperty("droidhub.e2e.api")?.toIntOrNull() ?: 37
        val out = System.getProperty("droidhub.e2e.out")?.takeIf { it.isNotBlank() }?.let { Path(it).createDirectories() }
        val root = Files.createTempDirectory(Path(System.getProperty("java.io.tmpdir")).resolve("droidhub-e2e-日本語-mirror").createDirectories(), "run")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val lab = DroidHub(Isolated(root), scope)
        fun report(text: String) = println("[E2E] $text")
        try {
            lab.start()
            withTimeoutOrNull(120_000) { lab.catalog.first { it.snapshot.images.size > 2 && !it.refreshing } }
            lab.images.rescan(); lab.devices.reload(); lab.devices.refreshEngines()
            // -Ddroidhub.e2e.embedded=true starts the device the way "show inside DroidHub" does.
            val embedded = System.getProperty("droidhub.e2e.embedded") == "true"
            if (embedded) lab.updateSettings { it.copy(emulatorDisplay = dev.droidhub.model.EmulatorDisplay.EMBEDDED) }
            val image = requireNotNull(
                lab.images.installed.value.firstOrNull { it.metadata.apiLevel == api && dev.droidhub.model.DeviceCategory.of(it.metadata) == dev.droidhub.model.DeviceCategory.PHONE },
            ) { "No phone image for API $api is installed" }
            val device = lab.devices.create(DeviceProfile(id = "", name = "Mirror check", engine = EngineKind.GOOGLE_EMULATOR, imageId = image.imageId, cpuCores = 4, ramMb = if (api < 26) 2048 else 4096, storageMb = 8192, widthPx = 1080, heightPx = 2400, dpi = 420))
            lab.devices.start(device)
            val started = System.currentTimeMillis()
            val booted = withTimeoutOrNull(9 * 60_000L) { lab.devices.runtime.first { m -> m[device.id].let { it != null && (it.bootVerified || it.state == DeviceRunState.FAILED || it.state == DeviceRunState.STOPPED) } } }?.get(device.id)
            report("booted=${booted?.bootVerified} after ${(System.currentTimeMillis() - started) / 1000}s")
            val serial = requireNotNull(lab.devices.runtime.value[device.id]?.serial)
            assumeTrue(booted?.bootVerified == true, "The device didn't boot")
            // Only this run's emulator: its command line names this device's AVD.
            val avd = lab.devices.devices.value.first { it.id == device.id }.avdName
            // Windows doesn't give the JVM other processes' command lines, so this asks the way the app does (WMI).
            val ours = lab.backend.emulatorProcesses().filter { it.avdName == avd }
            val pids = ours.map { it.pid }.toSet()
            val commandLines = if (System.getProperty("os.name").startsWith("Windows")) {
                Exec.run(listOf("powershell.exe", "-NoProfile", "-Command", "Get-CimInstance Win32_Process | Where-Object { \$_.CommandLine -like '*-avd $avd*' } | ForEach-Object { \$_.CommandLine }")).stdout
            } else ""
            val hidden = "-qt-hide-window" in commandLines
            val visible = visibleWindows(pids)
            report("embedded=$embedded emulator=${ours.map { "${it.name}:${it.pid}" }} hide flag=$hidden visible windows=$visible")
            assertTrue(pids.isNotEmpty(), "the emulator's processes were found")
            if (embedded) {
                assertTrue(hidden, "started with -qt-hide-window")
                assertTrue(visible.isEmpty(), "no emulator window is shown: $visible")
            } else {
                assertTrue(visible.isNotEmpty(), "as before, the emulator shows its own window")
            }
            delay(10_000)

            // ---- Icons ----
            val apks = lab.adbClient.listPackageFiles(serial, includeSystem = true)
            // The apps a launcher shows: the ones whose icon a user would expect to see.
            val launcher = lab.adbClient.shell(serial, "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER").stdout
                .lineSequence().map { it.trim() }.filter { '/' in it }.map { it.substringBefore('/') }.toSet()
            val reader = AppVisualReader(lab.adbClient)
            var drawn = 0
            var named = 0
            val sample = apks.filter { it.packageName in launcher }
            report("launcher apps: ${launcher.size}, with APKs found: ${sample.size}")
            for (apk in sample) {
                val t0 = System.currentTimeMillis()
                val visual = runCatching { reader.read(serial, apk) }.onFailure { report("read ${apk.packageName} failed: ${it.message}") }.getOrNull()
                val pngBytes = visual?.let { AppIconCache.render(it) }
                if (pngBytes != null) drawn++
                if (visual?.label != null) named++
                report("${apk.packageName}: label=${visual?.label} icon=${visual?.icon?.javaClass?.simpleName} drawn=${pngBytes != null} ${System.currentTimeMillis() - t0}ms")
                if (out != null && pngBytes != null) out.resolve("icon-${apk.packageName}.png").writeBytes(pngBytes)
            }
            report("icons: ${apks.size} packages, sampled ${sample.size}, drawn $drawn, named $named")

            // ---- Mirroring ----
            // The screen may have gone to sleep while the icons were read: wake it, and keep it on for the check.
            lab.adbClient.shell(serial, "input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; settings put system screen_off_timeout 600000")
            delay(2_000)
            val reference = lab.adbClient.screenshotPng(serial)
            out?.resolve("screencap-reference.png")?.writeBytes(reference)
            report("screencap brightness=${brightness(Image.makeFromEncoded(reference))}")
            assumeTrue(H264Decoder.available(root.resolve("cache/javacpp")), "FFmpeg isn't available")
            val jar = lab.mirror.ensureServer()
            report("server ready: ${lab.mirror.ready}")
            val sdk = lab.adbClient.getProp(serial, "ro.build.version.sdk")?.toIntOrNull()
            val session = ScrcpySession.open(lab.adbClient, serial, jar, scope, sdk, onRetry = { report("the encoder refused the usual settings; retrying within H.264 Level 2") })
            report("sdk=$sdk settings=${session.settings}")
            report("connected to '${session.deviceName}', codec=${"%08x".format(session.codec)}")
            var frames = 0
            var size = 0 to 0
            var first: DecodedFrame? = null
            var latest: DecodedFrame? = null
            val deadline = System.currentTimeMillis() + 20_000
            var beforeSwipe: DecodedFrame? = null
            var shade: DecodedFrame? = null
            var afterHome: DecodedFrame? = null
            H264Decoder().use { decoder ->
                var config: ByteArray? = null
                val reading = Thread {
                    runCatching {
                        while (System.currentTimeMillis() < deadline) {
                            when (val p = session.readPacket()) {
                                is ScrcpyProtocol.Packet.Session -> size = p.width to p.height
                                is ScrcpyProtocol.Packet.Media -> if (p.config) config = p.data else {
                                    val data = config?.let { it + p.data } ?: p.data
                                    config = null
                                    decoder.decode(data) { f ->
                                        frames++
                                        if (first == null) first = f
                                        latest = f
                                    }
                                }
                            }
                        }
                    }.onFailure { report("reading ended: $it\n[E2E] server said:\n" + session.serverOutput().joinToString("\n")) }
                }.apply { isDaemon = true; start() }
                delay(5_000)
                // Pull the notification shade down from the top edge: every Android version answers that, so the
                // picture has to change. Then Home, which closes it again.
                val (w, h) = size
                if (w > 0) {
                    beforeSwipe = latest
                    session.send(ScrcpyProtocol.touch(ScrcpyProtocol.ACTION_DOWN, w / 2, 1, w, h))
                    repeat(10) { i -> delay(20); session.send(ScrcpyProtocol.touch(ScrcpyProtocol.ACTION_MOVE, w / 2, h * (i + 1) * 7 / 100, w, h)) }
                    session.send(ScrcpyProtocol.touch(ScrcpyProtocol.ACTION_UP, w / 2, h * 7 / 10, w, h))
                    delay(2_500)
                    shade = latest
                    session.send(ScrcpyProtocol.keycode(ScrcpyProtocol.ACTION_DOWN, 3))
                    session.send(ScrcpyProtocol.keycode(ScrcpyProtocol.ACTION_UP, 3))
                    delay(2_500)
                    afterHome = latest
                }
                reading.join(30_000)
            }
            session.close()
            report("mirroring: size=${size.first}x${size.second} frames=$frames in ~20s")
            first?.let { report("first frame brightness=${brightness(it)}") }
            val swipeChange = difference(beforeSwipe, shade)
            val homeChange = difference(shade, afterHome)
            report("picture change: swipe down=$swipeChange home=$homeChange (mean difference per channel, 0-255)")
            if (out != null) {
                first?.let { out.resolve("mirror-first.png").writeBytes(png(it)) }
                beforeSwipe?.let { out.resolve("mirror-before-swipe.png").writeBytes(png(it)) }
                shade?.let { out.resolve("mirror-after-swipe.png").writeBytes(png(it)) }
                afterHome?.let { out.resolve("mirror-after-home.png").writeBytes(png(it)) }
            }
            delay(2_000)
            val forwards = Exec.run(listOf(lab.paths.adb.toString(), "forward", "--list")).stdout.trim()
            val serverLeft = lab.adbClient.shell(serial, "ps -A | grep -c app_process || true").stdout.trim()
            report("after closing: forwards='${forwards.ifBlank { "none" }}' app_process count=$serverLeft")
            assertTrue(frames > 10, "frames arrived")
            assertTrue(swipeChange >= 8, "the swipe reached the device and the picture followed: $swipeChange")
            // Four of the launcher icons (Chrome, Clock, Calendar, Personal Safety) aren't drawn; see docs/VERIFICATION.md.
            assertTrue(drawn * 4 >= sample.size * 3, "most launcher icons were drawn: $drawn of ${sample.size}")
        } finally {
            // Always, so a failed check doesn't leave the throwaway device running.
            lab.devices.devices.value.filter { it.name == "Mirror check" }.forEach { d ->
                runCatching { lab.devices.stop(d, force = true) }
                delay(3_000)
                runCatching { lab.devices.delete(d) }
            }
            scope.cancel()
        }
    }
}
