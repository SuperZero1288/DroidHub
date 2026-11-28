package dev.droidhub.app

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowDecoration
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.droidhub.app.ui.DroidHubApp
import dev.droidhub.app.ui.Page
import dev.droidhub.app.ui.WindowChrome
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.EngineKind
import dev.droidhub.platform.DefaultLocations
import dev.droidhub.platform.EmulatorProcesses
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostBackends
import dev.droidhub.platform.HostOs
import dev.droidhub.services.DroidHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.test.Test

/**
 * Opt-in (-Ddroidhub.e2e=true). Starts a throwaway device while the app's real window is open on My Devices, as it is for
 * a user, to see whether the app's own drawing affects the emulator. -Ddroidhub.e2e.transparent=false and
 * -Ddroidhub.e2e.window=false compare against a plain window and none at all.
 */
class LiveWindowTest {
    private class Isolated(root: Path, delegate: HostBackend = HostBackends.current()) : HostBackend by delegate {
        override val locations = DefaultLocations(
            config = root.resolve("config"), data = root.resolve("data"), cache = root.resolve("cache"), logs = root.resolve("logs"),
            // A separate SDK folder lets an image be tried without adding it to the real one.
            androidSdkCandidates = System.getProperty("droidhub.e2e.sdk")?.let { listOf(Path(it)) } ?: delegate.locations.androidSdkCandidates,
            externalAvdHome = root.resolve("no-external"),
        )
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `G a device boots and responds with the real window open`() = runBlocking<Unit> {
        assumeTrue(System.getProperty("droidhub.e2e") == "true", "Live check")
        val transparent = System.getProperty("droidhub.e2e.transparent") != "false"
        val showWindow = System.getProperty("droidhub.e2e.window") != "false"
        val api = System.getProperty("droidhub.e2e.api")?.toIntOrNull() ?: 37
        val base = Path(System.getProperty("java.io.tmpdir")).resolve("droidhub-e2e-日本語-window").createDirectories()
        val root = Files.createTempDirectory(base, "run")
        val lab = DroidHub(Isolated(root), CoroutineScope(SupervisorJob() + Dispatchers.Default))
        lab.updateSettings { it.copy(initialSetupDone = true) }
        fun report(text: String) = println("[E2E] api=$api window=$showWindow transparent=$transparent: $text")
        var open by mutableStateOf(true)
        val ui = if (!showWindow) null else thread(name = "window") {
            application(exitProcessOnExit = false) {
                if (!open) exitApplication()
                val windowState = rememberWindowState(size = DpSize(1360.dp, 880.dp))
                Window(
                    onCloseRequest = {},
                    state = windowState,
                    title = "DroidHub test",
                    decoration = WindowDecoration.Undecorated(resizerThickness = 6.dp),
                    transparent = transparent,
                ) {
                    LaunchedEffect(Unit) { if (lab.backend.host.os == HostOs.WINDOWS) WindowsFrame.install(window) {} }
                    DroidHubApp(
                        lab, initialPage = Page.DEVICES,
                        chrome = WindowChrome(ownButtons = true, leadingInset = 32.dp, isMaximized = false, onMinimize = {}, onToggleMaximize = {}, onClose = {}, cornerRadius = 32.dp),
                    )
                }
            }
        }
        try {
            lab.start()
            withTimeoutOrNull(120_000) { lab.catalog.first { it.snapshot.images.size > 2 && !it.refreshing } }
            lab.images.rescan()
            lab.devices.reload()
            lab.devices.refreshEngines()
            fun property(name: String, default: Int) = System.getProperty("droidhub.e2e.$name")?.toIntOrNull() ?: default
            fun profile(level: Int) = DeviceProfile(
                id = "", name = "Window $level", engine = EngineKind.GOOGLE_EMULATOR,
                imageId = requireNotNull(lab.images.installed.value.firstOrNull { it.metadata.apiLevel == level }) { "API $level isn't installed" }.imageId,
                cpuCores = property("cores", 4), ramMb = property("ram", 4096), storageMb = 8192,
                widthPx = property("width", 1080), heightPx = property("height", 2400), dpi = property("dpi", 420),
            )
            assumeTrue(lab.images.installed.value.any { it.metadata.apiLevel == api }, "API $api isn't installed")
            // The order a user might really go in: another device first, stopped shortly before this one starts.
            System.getProperty("droidhub.e2e.first")?.toIntOrNull()?.let { first ->
                val earlier = lab.devices.create(profile(first))
                lab.devices.start(earlier)
                delay(property("firstSeconds", 90) * 1_000L)
                val t0 = System.currentTimeMillis()
                lab.devices.stop(earlier)
                report("stopped API $first after waiting, stop took ${(System.currentTimeMillis() - t0) / 1000}s, state=${lab.devices.runtime.value[earlier.id]?.state}")
            }
            val device = lab.devices.create(profile(api))
            val started = System.currentTimeMillis()
            lab.devices.start(device)
            val minutes = property("minutes", 9)
            val sampler = lab.scope.launch {
                while (true) {
                    delay(60_000)
                    val serial = lab.devices.runtime.value[device.id]?.serial ?: continue
                    val probe = lab.adbClient.shell(serial, "cat /proc/uptime; getprop init.svc.bootanim; getprop sys.boot_completed; getprop dev.bootcomplete")
                    report("t=${(System.currentTimeMillis() - started) / 1000}s guest: " + probe.combined.trim().replace("\n", " | ").replace("\r", "").take(170))
                }
            }
            val booted = withTimeoutOrNull(minutes * 60_000L) {
                lab.devices.runtime.first { m -> m[device.id].let { it != null && (it.bootVerified || it.state == DeviceRunState.FAILED || it.state == DeviceRunState.STOPPED) } }
            }?.get(device.id)
            sampler.cancel()
            val seconds = (System.currentTimeMillis() - started) / 1000
            report("verified=${booted?.bootVerified} state=${booted?.state} after ${seconds}s diag=${booted?.diagnosis?.titleEn}")
            val serial = lab.devices.runtime.value[device.id]?.serial
            if (booted?.bootVerified == true && serial != null) {
                val times = (1..30).map {
                    val t0 = System.currentTimeMillis()
                    val answered = lab.adbClient.shell(serial, "uptime").isSuccess
                    delay(2_000)
                    (System.currentTimeMillis() - t0 - 2_000) to answered
                }
                report("responses ok=${times.count { it.second }}/30 median=${times.map { it.first }.sorted()[15]}ms worst=${times.maxOf { it.first }}ms")
                // What the page's banner would say about this device, from the real processes through the real command.
                lab.devices.refreshEmulatorProcesses()
                val seen = lab.devices.emulatorProcesses.value
                val unlisted = EmulatorProcesses.unlisted(seen, lab.devices.devices.value.mapNotNull { it.avdName }.toSet(), anyListedActive = true)
                report("device avd=${lab.devices.devices.value.firstOrNull { it.id == device.id }?.avdName} seen=${seen.map { it.name + ":" + it.avdName }} unlisted=${unlisted.named.map { it.avdName }} unidentified=${unlisted.unidentified.size}")
            } else {
                report("log tail:\n" + lab.devices.runtime.value[device.id]?.logTail?.takeLast(10)?.joinToString("\n"))
            }
            runCatching { lab.devices.stop(device, force = true) }
            delay(3_000)
            runCatching { lab.devices.delete(device) }
        } finally {
            open = false
            ui?.join(15_000)
            lab.scope.cancel()
        }
    }
}
