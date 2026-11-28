package dev.droidhub.app

import dev.droidhub.app.mirror.MirrorController
import dev.droidhub.app.mirror.MirrorState
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostBackends
import dev.droidhub.platform.DefaultLocations
import dev.droidhub.services.DroidHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.graphics.asSkiaBitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Live. -Ddroidhub.e2e.screen=emulator-5560 uses an emulator that's already running with its gRPC service, and touches
 * only that one; -Ddroidhub.e2e.screen=boot:21 makes a throwaway device on that API level and starts it the way DroidHub
 * does, then deletes it. Either way this goes through the panel's own controller, as the app does.
 */
class LiveEmulatorScreenTest {
    private class Isolated(root: Path, delegate: HostBackend = HostBackends.current()) : HostBackend by delegate {
        override val locations = DefaultLocations(
            config = root.resolve("config"), data = root.resolve("data"), cache = root.resolve("cache"), logs = root.resolve("logs"),
            androidSdkCandidates = delegate.locations.androidSdkCandidates, externalAvdHome = root.resolve("no-external"),
        )
    }

    /** Mean difference per channel between two pictures of the same size, 0 to 255; -1 if they differ in size. */
    private fun difference(a: androidx.compose.ui.graphics.ImageBitmap?, b: androidx.compose.ui.graphics.ImageBitmap?): Int {
        if (a == null || b == null || a.width != b.width || a.height != b.height) return -1
        val pa = IntArray(a.width * a.height).also { a.readPixels(it) }
        val pb = IntArray(b.width * b.height).also { b.readPixels(it) }
        var sum = 0L
        var n = 0
        for (i in pa.indices step 31) {
            for (shift in intArrayOf(0, 8, 16)) sum += kotlin.math.abs(((pa[i] ushr shift) and 0xFF) - ((pb[i] ushr shift) and 0xFF))
            n += 3
        }
        return (sum / n.coerceAtLeast(1)).toInt()
    }

    private fun save(out: Path?, name: String, image: androidx.compose.ui.graphics.ImageBitmap?) {
        if (out == null || image == null) return
        val skia = Image.makeFromBitmap(image.asSkiaBitmap())
        out.resolve("$name.png").writeBytes(requireNotNull(skia.encodeToData(EncodedImageFormat.PNG)).bytes)
    }

    @Test
    fun `an emulator's screen comes through its own service, sharp, and follows touch and rotation`() = runBlocking<Unit> {
        val target = System.getProperty("droidhub.e2e.screen")?.takeIf { it.isNotBlank() }
        assumeTrue(target != null, "Live check")
        val out = System.getProperty("droidhub.e2e.out")?.takeIf { it.isNotBlank() }?.let { Path(it).createDirectories() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val lab = DroidHub(Isolated(Files.createTempDirectory("droidhub-e2e-screen")), scope)
        fun report(text: String) = println("[SCREEN] $text")
        var device: dev.droidhub.model.DeviceProfile? = null
        try {
            lab.start()
            // -Ddroidhub.e2e.window=true starts the device in its own window instead of inside DroidHub.
            if (System.getProperty("droidhub.e2e.window") == "true") lab.updateSettings { it.copy(emulatorDisplay = dev.droidhub.model.EmulatorDisplay.WINDOW) }
            val serial = if (target!!.startsWith("boot:")) {
                val api = target.removePrefix("boot:").toInt()
                withTimeoutOrNull(120_000) { lab.catalog.first { it.snapshot.images.size > 2 && !it.refreshing } }
                lab.images.rescan(); lab.devices.reload(); lab.devices.refreshEngines()
                val image = requireNotNull(lab.images.installed.value.firstOrNull { it.metadata.apiLevel == api && dev.droidhub.model.DeviceCategory.of(it.metadata) == dev.droidhub.model.DeviceCategory.PHONE }) { "No phone image for API $api" }
                val created = lab.devices.create(dev.droidhub.model.DeviceProfile(id = "", name = "Screen check", engine = dev.droidhub.model.EngineKind.GOOGLE_EMULATOR, imageId = image.imageId, cpuCores = 4, ramMb = if (api < 26) 2048 else 4096, storageMb = 8192, widthPx = 1080, heightPx = 2400, dpi = 420))
                device = created
                lab.devices.start(created)
                val booted = withTimeoutOrNull(System.getProperty("droidhub.e2e.bootTimeout")?.toLongOrNull() ?: (9 * 60_000L)) { lab.devices.runtime.first { m -> m[created.id].let { it != null && (it.bootVerified || it.state == dev.droidhub.model.DeviceRunState.FAILED || it.state == dev.droidhub.model.DeviceRunState.STOPPED) } } }?.get(created.id)
                report("booted=${booted?.bootVerified} serial=${booted?.serial}")
                assumeTrue(booted?.bootVerified == true, "The device didn't boot")
                delay(System.getProperty("droidhub.e2e.settle")?.toLongOrNull() ?: 5_000L)
                requireNotNull(booted?.serial)
            } else target
            val controller = MirrorController(lab, serial, scope)
            controller.viewport(540, 1200)
            controller.start()
            withTimeoutOrNull(20_000) { while (controller.frame == null && controller.state !is MirrorState.Failed) delay(100) }
            report("state=${controller.state} frame=${controller.frameSize}")
            assertTrue(controller.state is MirrorState.Running, "running: ${controller.state}")
            assertTrue(controller.frameSize.height >= 1000, "the picture is near the panel's size, not 480 high: ${controller.frameSize}")
            val home = controller.frame
            save(out, "1-upright", home)
            // How many new pictures arrive while the screen changes: a clock tick, or the shade opening.
            var pictures = 0
            val counter = scope.launch { var last = controller.frame; while (true) { delay(20); val f = controller.frame; if (f !== last) { pictures++; last = f } } }

            controller.notifications(); delay(2_500)
            val shade = controller.frame
            save(out, "2-shade", shade)
            val shadeChange = difference(home, shade)
            controller.key(3); delay(2_500)
            counter.cancel()
            report("upright: shade swipe change=$shadeChange, home again change=${difference(shade, controller.frame)}, new pictures in 5 s: $pictures")
            lab.paths.logs.toFile().walk().filter { it.isFile }.forEach { f -> f.readLines().filter { "Mirror" in it }.forEach { report("log: $it") } }
            assertTrue(shadeChange >= 8, "the shade opened: $shadeChange")

            controller.rotate(); delay(4_000)
            val turned = controller.frame
            report("after rotate: frame=${controller.frameSize}")
            save(out, "3-turned", turned)
            assertTrue(controller.frameSize.width > controller.frameSize.height, "the picture turned: ${controller.frameSize}")
            // Android 5.0's home screen stays upright, so turned, its status bar runs down the picture's left edge: a finger
            // dragged from there to the right is a pull down from the top, if points on the turned picture land right.
            controller.touch(dev.droidhub.adb.ScrcpyProtocol.ACTION_DOWN, 0.005f, 0.5f)
            for (i in 1..10) { delay(16); controller.touch(dev.droidhub.adb.ScrcpyProtocol.ACTION_MOVE, 0.07f * i, 0.5f) }
            controller.touch(dev.droidhub.adb.ScrcpyProtocol.ACTION_UP, 0.7f, 0.5f)
            delay(2_500)
            val turnedShade = controller.frame
            save(out, "4-turned-shade", turnedShade)
            val turnedChange = difference(turned, turnedShade)
            report("turned: drag from the status bar's edge change=$turnedChange")
            controller.key(3); delay(1_500)
            // Back upright: three more quarter turns.
            repeat(3) { controller.rotate(); delay(2_500) }
            report("after turning back: frame=${controller.frameSize}")
            assertTrue(turnedChange >= 8, "a swipe down the turned picture opened the shade: $turnedChange")
            assertTrue(controller.frameSize.height > controller.frameSize.width, "upright again: ${controller.frameSize}")
            controller.stop()
        } finally {
            device?.let { d ->
                runCatching { lab.devices.stop(d, force = true) }
                delay(3_000)
                runCatching { lab.devices.delete(d) }
            }
            scope.cancel()
        }
    }
}
