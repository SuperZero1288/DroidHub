package dev.droidhub.app

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import dev.droidhub.adb.ScrcpyProtocol
import dev.droidhub.app.mirror.MirrorController
import dev.droidhub.app.mirror.MirrorState
import dev.droidhub.model.DeviceCategory
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.EngineKind
import dev.droidhub.model.Foldables
import dev.droidhub.platform.DefaultLocations
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostBackends
import dev.droidhub.services.DroidHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readLines
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Live: -Ddroidhub.e2e.foldable=pixel_9_pro_fold makes a throwaway device of that model on the newest phone image it
 * allows, starts it the way DroidHub does, folds it through the panel's controller, and deletes it.
 */
class LiveFoldableTest {
    private class Isolated(root: Path, delegate: HostBackend = HostBackends.current()) : HostBackend by delegate {
        override val locations = DefaultLocations(
            config = root.resolve("config"), data = root.resolve("data"), cache = root.resolve("cache"), logs = root.resolve("logs"),
            androidSdkCandidates = delegate.locations.androidSdkCandidates, externalAvdHome = root.resolve("no-external"),
        )
    }

    private fun difference(a: ImageBitmap?, b: ImageBitmap?): Int {
        if (a == null || b == null || a.width != b.width || a.height != b.height) return -1
        val pa = IntArray(a.width * a.height).also { a.readPixels(it) }
        val pb = IntArray(b.width * b.height).also { b.readPixels(it) }
        var sum = 0L; var n = 0
        for (i in pa.indices step 31) { for (shift in intArrayOf(0, 8, 16)) sum += kotlin.math.abs(((pa[i] ushr shift) and 0xFF) - ((pb[i] ushr shift) and 0xFF)); n += 3 }
        return (sum / n.coerceAtLeast(1)).toInt()
    }

    private fun save(out: Path?, name: String, image: ImageBitmap?) {
        if (out == null || image == null) return
        out.resolve("$name.png").writeBytes(requireNotNull(Image.makeFromBitmap(image.asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)).bytes)
    }

    @Test
    fun `a foldable folds and unfolds in the panel, and a finger lands right in each posture`() = runBlocking<Unit> {
        val modelId = System.getProperty("droidhub.e2e.foldable")?.takeIf { it.isNotBlank() }
        assumeTrue(modelId != null, "Live check")
        val model = requireNotNull(Foldables.byId(modelId))
        val out = System.getProperty("droidhub.e2e.out")?.takeIf { it.isNotBlank() }?.let { Path(it).createDirectories() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val lab = DroidHub(Isolated(Files.createTempDirectory("droidhub-e2e-fold")), scope)
        fun report(text: String) = println("[FOLD] $text")
        var device: DeviceProfile? = null
        try {
            lab.start()
            withTimeoutOrNull(120_000) { lab.catalog.first { it.snapshot.images.size > 2 && !it.refreshing } }
            lab.images.rescan(); lab.devices.reload(); lab.devices.refreshEngines()
            val image = requireNotNull(
                lab.images.installed.value.map { it.metadata }
                    .filter { DeviceCategory.of(it) == DeviceCategory.PHONE && model.supports(it) }
                    .maxByOrNull { it.apiLevel ?: 0 },
            ) { "No installed phone image is new enough for ${model.name}" }
            val created = lab.devices.create(
                DeviceProfile(id = "", name = "Fold check", engine = EngineKind.GOOGLE_EMULATOR, imageId = image.id, image = image, cpuCores = 4, ramMb = 4096, storageMb = 8192,
                    widthPx = model.widthPx, heightPx = model.heightPx, dpi = model.dpi, foldableId = model.id),
            )
            device = created
            val avd = lab.devices.devices.value.first { it.id == created.id }
            val config = Path(requireNotNull(avd.dataDir)).resolve("config.ini").takeIf { Files.exists(it) }?.readLines().orEmpty()
            report("image=${image.id} hinge=${config.firstOrNull { it.startsWith("hw.sensor.hinge=") }} lcd=${config.filter { it.startsWith("hw.lcd.width") || it.startsWith("hw.lcd.height") }}")
            lab.devices.start(created)
            val booted = withTimeoutOrNull(9 * 60_000L) { lab.devices.runtime.first { m -> m[created.id].let { it != null && (it.bootVerified || it.state == DeviceRunState.FAILED || it.state == DeviceRunState.STOPPED) } } }?.get(created.id)
            report("booted=${booted?.bootVerified} serial=${booted?.serial}")
            assumeTrue(booted?.bootVerified == true, "The device didn't boot")
            delay(20_000)
            val serial = requireNotNull(booted?.serial)
            val controller = MirrorController(lab, serial, scope)
            controller.viewport(800, 800)
            controller.start()
            withTimeoutOrNull(20_000) { while (controller.frame == null && controller.state !is MirrorState.Failed) delay(100) }
            assertTrue(controller.state is MirrorState.Running, "running: ${controller.state}")

            val endpoint = requireNotNull(dev.droidhub.engine.emulator.EmulatorDiscovery.find(lab.backend.emulatorDiscoveryDirs(), requireNotNull(dev.droidhub.engine.emulator.EmulatorDiscovery.consolePort(serial))))
            val probe = dev.droidhub.engine.emulator.EmulatorControl(endpoint)
            suspend fun dragDown(label: String): Int {
                delay(3_000)
                val before = controller.frame
                save(out, "$label-before", before)
                controller.touch(ScrcpyProtocol.ACTION_DOWN, 0.5f, 0.003f)
                for (i in 1..12) { delay(16); controller.touch(ScrcpyProtocol.ACTION_MOVE, 0.5f, 0.06f * i) }
                controller.touch(ScrcpyProtocol.ACTION_UP, 0.5f, 0.72f)
                delay(2_500)
                val after = controller.frame
                save(out, "$label-shade", after)
                controller.key(3); delay(2_000)
                return difference(before, after)
            }

            val openSize = controller.frameSize
            save(out, "1-open", controller.frame)
            val openDrag = dragDown("1-open")
            report("open: frame=$openSize drag change=$openDrag")

            report("open: emulator says display=${probe.displaySize()}")
            controller.posture(1); delay(5_000)
            report("closed: emulator says display=${probe.displaySize()}")
            // Closing locks the device, as a real one does; unlocked, the pull from the top has to open the shade.
            lab.adbClient.shell(serial, "wm dismiss-keyguard"); delay(1_500)
            val closedSize = controller.frameSize
            save(out, "2-closed", controller.frame)
            val closedDrag = dragDown("2-closed")
            report("closed: frame=$closedSize drag change=$closedDrag")

            controller.posture(2); delay(4_000)
            report("half open: frame=${controller.frameSize}")
            save(out, "3-half", controller.frame)

            controller.posture(3); delay(5_000)
            val reopened = controller.frameSize
            save(out, "4-reopened", controller.frame)
            report("open again: frame=$reopened")
            controller.stop()
            probe.close()

            val openRatio = openSize.width.toFloat() / openSize.height
            val closedRatio = closedSize.width.toFloat() / closedSize.height
            assertTrue(openRatio > 0.85f, "open, the picture is nearly square: $openSize")
            assertTrue(closedRatio < 0.6f, "closed, the outer screen is tall and narrow: $closedSize")
            assertTrue(openDrag >= 8, "a pull from the top reached the open screen: $openDrag")
            assertTrue(closedDrag >= 8, "a pull from the top reached the outer screen: $closedDrag")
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
