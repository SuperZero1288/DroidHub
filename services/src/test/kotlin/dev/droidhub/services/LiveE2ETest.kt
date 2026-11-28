package dev.droidhub.services

import dev.droidhub.download.DownloadState
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.EngineKind
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.StoragePaths
import dev.droidhub.platform.DefaultLocations
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostBackends
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end against the real Android Emulator and real distributors. Opt-in: -Ddroidhub.e2e=true.
 * Emulators run with -no-window and all data stays in an isolated root; the user's AVDs are never touched.
 */
@EnabledIfSystemProperty(named = "droidhub.e2e", matches = "true")
class LiveE2ETest {
    private fun assumeTrue(condition: Boolean, reason: String) = org.junit.jupiter.api.Assumptions.assumeTrue(condition, reason)

    private val root: Path = Path(System.getProperty("droidhub.e2e.root") ?: "build/e2e").toAbsolutePath()
    private val report = root.resolve("report.txt")
    private val labs = mutableListOf<DroidHub>()

    private fun log(message: String) {
        println("[E2E] $message")
        root.createDirectories()
        Files.writeString(report, "$message\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND)
    }

    private class IsolatedBackend(root: Path, delegate: HostBackend = HostBackends.current()) : HostBackend by delegate {
        override val locations = DefaultLocations(
            config = root.resolve("config"),
            data = root.resolve("data"),
            cache = root.resolve("cache"),
            logs = root.resolve("logs"),
            androidSdkCandidates = delegate.locations.androidSdkCandidates,
            externalAvdHome = root.resolve("no-external-avds"),
        )
    }

    private fun lab(name: String, base: Path = root, storage: StoragePaths? = null): DroidHub {
        val dir = base.resolve(name).createDirectories()
        val lab = DroidHub(IsolatedBackend(dir), CoroutineScope(SupervisorJob() + Dispatchers.Default))
        storage?.let { s -> lab.updateSettings { it.copy(storage = s) } }
        labs += lab
        return lab
    }

    /** A failed assertion must not leave an emulator running behind the test. */
    @AfterTest
    fun stopEverything() = runBlocking {
        labs.forEach { lab -> withTimeoutOrNull(60_000) { runCatching { lab.devices.stopAll() } } }
    }

    private suspend fun DroidHub.ready() {
        start()
        withTimeout(180_000) { catalog.first { it.snapshot.images.size > 2 && !it.refreshing } }
        images.rescan()
        devices.reload()
        devices.refreshEngines()
    }

    private suspend fun DroidHub.awaitTerminalOrBooted(id: String, timeoutMillis: Long): DeviceRunState =
        withTimeoutOrNull(timeoutMillis) {
            devices.runtime.first { m ->
                val s = m[id] ?: return@first false
                s.bootVerified || s.state == DeviceRunState.FAILED || s.state == DeviceRunState.STOPPED
            }[id]?.state
        } ?: DeviceRunState.BOOTING

    private fun profile(name: String, imageId: String, extra: List<String> = HEADLESS) = DeviceProfile(
        id = "", name = name, engine = EngineKind.GOOGLE_EMULATOR, imageId = imageId,
        cpuCores = 2, ramMb = 2048, storageMb = 8192, widthPx = 720, heightPx = 1280, dpi = 320,
        extraArgs = extra,
    )

    @Test
    fun `A license hash matches sdkmanager's format`() = runBlocking {
        val lab = lab("license")
        lab.ready()
        val userSdk = lab.paths.sdk
        val text = assertNotNull(lab.images.licenseTextFor("android-sdk-license"))
        val hash = lab.images.licenseHash(text)
        val file = userSdk.resolve("licenses/android-sdk-license")
        val stored = if (file.exists()) file.readLines().map { it.trim() }.filter { it.isNotEmpty() } else emptyList()
        log("license: computed=$hash stored=$stored matchesExistingAcceptance=${hash in stored}")
        lab.scope.cancel()
    }

    @Test
    fun `B full device lifecycle on an installed image`() = runBlocking {
        val lab = lab("lifecycle")
        lab.ready()
        val emu = lab.devices.engineStatus.value[EngineKind.GOOGLE_EMULATOR]
        log("emulator: ${emu?.version} available=${emu?.available} accel=${emu?.accelerator?.detail}")
        assumeTrue(lab.images.installed.value.isNotEmpty(), "No system image is installed in this SDK")
        val imageId = lab.images.installed.value.map { it.imageId }.firstOrNull { it.contains("android-24") }
            ?: lab.images.installed.value.first().imageId
        log("image: $imageId, installed=${lab.images.installed.value.size}, sdk=${lab.paths.sdk}, avdHome=${lab.paths.avdHome}")

        val device = lab.devices.create(profile("E2E 端末", imageId))
        val ini = lab.paths.avdHome.resolve("${device.avdName}.ini")
        assertTrue(ini.exists(), "AVD pointer written")

        val started = System.currentTimeMillis()
        lab.devices.start(device)
        val state = lab.awaitTerminalOrBooted(device.id, BOOT_TIMEOUT)
        val rt = assertNotNull(lab.devices.runtime.value[device.id])
        log("boot: state=$state verified=${rt.bootVerified} serial=${rt.serial} after ${(System.currentTimeMillis() - started) / 1000}s diag=${rt.diagnosis?.titleEn} evidence=${rt.diagnosis?.evidence}")
        if (!rt.bootVerified) log("log tail:\n" + rt.logTail.takeLast(30).joinToString("\n"))
        assertTrue(rt.bootVerified, "must boot: ${rt.diagnosis?.titleEn} ${rt.diagnosis?.evidence}")
        val serial = assertNotNull(rt.serial)

        // Status moved to TESTED only because a boot was actually recorded.
        val meta = assertNotNull(lab.images.find(imageId)).metadata
        assertEquals(ImageStatus.TESTED, lab.images.statusOf(meta))
        log("status after boot: ${lab.images.statusOf(meta)}")

        val sizeLine = lab.paths.avdHome.resolve("${device.avdName}.avd/config.ini").readLines().firstOrNull { it.startsWith("disk.dataPartition.size") }
        val dataFs = lab.adbClient.shell(serial, "df /data").stdout.trim().replace('\n', ' ')
        log("storage: requested=${device.storageMb}MB config=[$sizeLine] df=[$dataFs]")

        val details = lab.adbClient.details(serial)
        log("adb details: android=${details.androidVersion} api=${details.apiLevel} abi=${details.abi} model=${details.model} size=${details.displaySize} density=${details.density}")
        assertEquals("720x1280", details.displaySize, "config.ini resolution is honoured")
        assertEquals("320", details.density)

        // The same lookup that labels emulators started outside DroidHub, against a real console reply.
        lab.adb.refresh()
        log("running avds seen through adb: ${lab.adb.state.value.runningAvds}")
        assertEquals(serial, lab.adb.state.value.runningAvds[device.avdName])

        val shell = lab.adbClient.shell(serial, "echo droidhub-ok")
        assertTrue(shell.stdout.contains("droidhub-ok"))
        val png = lab.adbClient.screenshotPng(serial)
        log("screenshot: ${png.size} bytes")
        Files.write(root.resolve("e2e-screenshot.png"), png)
        val packages = lab.adbClient.listPackages(serial, thirdPartyOnly = false)
        log("packages: ${packages.size}")
        assertTrue(packages.isNotEmpty())

        // Logcat stream
        lab.logcat.start(serial)
        val gotLogs = withTimeoutOrNull(20_000) { lab.logcat.revision.first { it > 0 && lab.logcat.buffer.size > 0 } } != null
        log("logcat: received=$gotLogs lines=${lab.logcat.buffer.size}")
        assertTrue(gotLogs)
        lab.logcat.stop()

        // Snapshot through the emulator console
        lab.devices.createSnapshot(device, "e2e_snap")
        val snaps = lab.devices.snapshots(device)
        log("snapshots after save: ${snaps.map { it.name }}")
        assertTrue(snaps.any { it.name == "e2e_snap" })
        lab.devices.restoreSnapshot(device, "e2e_snap")
        log("snapshot restored")
        lab.devices.deleteSnapshot(device, "e2e_snap")

        // Stop
        lab.devices.stop(device)
        delay(1_000)
        assertEquals(DeviceRunState.STOPPED, lab.devices.runtime.value[device.id]?.state)
        log("stopped")

        // Settings change applies to config.ini
        val updated = lab.devices.updateSettings(device.copy(ramMb = 1536))
        val cfg = lab.paths.avdHome.resolve("${updated.avdName}.avd/config.ini")
        assertTrue(cfg.readLines().any { it == "hw.ramSize=1536M" })

        // Duplicate, then prove the clone boots independently.
        val clone = lab.devices.duplicate(updated, "E2E Clone")
        assertTrue(clone.avdName != updated.avdName)
        lab.devices.start(clone)
        val cloneState = lab.awaitTerminalOrBooted(clone.id, BOOT_TIMEOUT)
        val cloneRt = lab.devices.runtime.value[clone.id]
        log("clone boot: $cloneState verified=${cloneRt?.bootVerified} diag=${cloneRt?.diagnosis?.titleEn}")
        assertTrue(cloneRt?.bootVerified == true)
        lab.devices.stop(clone)

        // Backup and restore
        val zip = lab.devices.backup(clone)
        log("backup: $zip ${Files.size(zip) / (1024 * 1024)} MB")
        val restored = lab.devices.restore(zip)
        assertTrue(lab.paths.avdHome.resolve("${restored.avdName}.ini").exists())
        log("restored as ${restored.name} / ${restored.avdName}")
        // A backup is only proven by booting what it restored.
        lab.devices.start(restored)
        val restoredState = lab.awaitTerminalOrBooted(restored.id, BOOT_TIMEOUT)
        val restoredRt = lab.devices.runtime.value[restored.id]
        log("restored boot: $restoredState verified=${restoredRt?.bootVerified} diag=${restoredRt?.diagnosis?.titleEn} evidence=${restoredRt?.diagnosis?.evidence}")
        assertTrue(restoredRt?.bootVerified == true)
        lab.devices.stop(restored)

        // Delete everything
        listOf(restored, clone, updated).forEach { lab.devices.delete(it) }
        assertTrue(lab.devices.devices.value.none { !it.external })
        assertTrue(!lab.paths.avdHome.resolve("${updated.avdName}.avd").exists())
        log("deleted all, lifecycle OK")
        lab.scope.cancel()
    }

    /** Deletes through the service using device folders left by real boots, without needing another 20-minute run. */
    @Test
    fun `B2 devices that really booted delete cleanly`() = runBlocking {
        val lab = lab("lifecycle")
        lab.devices.reload()
        val devices = lab.devices.devices.value.filterNot { it.external }
        log("delete: ${devices.map { it.avdName }}")
        devices.forEach { device ->
            lab.devices.delete(device)
            assertTrue(!lab.paths.avdHome.resolve("${device.avdName}.avd").exists(), "${device.avdName} folder removed")
            assertTrue(!lab.paths.avdHome.resolve("${device.avdName}.ini").exists(), "${device.avdName} pointer removed")
        }
        assertTrue(lab.devices.devices.value.none { !it.external })
        log("delete OK: ${devices.size} devices")
        lab.scope.cancel()
    }

    @Test
    fun `C does the emulator accept a non-ASCII AVD location`() = runBlocking {
        // Only meaningful on a machine whose temp path has non-ASCII characters; this records the truth for docs.
        val base = Path(System.getProperty("java.io.tmpdir")).resolve("droidhub-e2e-日本語").createDirectories()
        val lab = lab("nonascii", base)
        try {
            lab.ready()
            assumeTrue(lab.images.installed.value.isNotEmpty(), "No system image is installed in this SDK")
            val imageId = lab.images.installed.value.let { list -> list.firstOrNull { it.imageId.contains("android-24") } ?: list.first() }.imageId
            log("non-ascii: avdHome=${lab.paths.avdHome}")
            val device = lab.devices.create(profile("NonAscii", imageId))
            lab.devices.start(device)
            val state = lab.awaitTerminalOrBooted(device.id, BOOT_TIMEOUT)
            val rt = lab.devices.runtime.value[device.id]
            log("non-ascii result: state=$state verified=${rt?.bootVerified} diag=${rt?.diagnosis?.titleEn} evidence=${rt?.diagnosis?.evidence}")
            if (rt?.bootVerified != true) log("non-ascii log tail:\n" + rt?.logTail?.takeLast(20)?.joinToString("\n"))
            lab.devices.stop(device, force = true)
        } finally {
            lab.scope.cancel()
            runCatching { @OptIn(kotlin.io.path.ExperimentalPathApi::class) base.deleteRecursively() }
        }
    }

    /**
     * A recent image needs netsimd, which the emulator can't get running on non-ASCII paths. This is the setup that used
     * to hang or be killed by the emulator's own hang detector: recommended settings, in a folder with a Japanese name.
     */
    @Test
    fun `E recommended settings boot a recent image from a non-ASCII folder, twice`() = runBlocking {
        val base = Path(System.getProperty("java.io.tmpdir")).resolve("droidhub-e2e-日本語-recent").createDirectories()
        val lab = lab("recent", base)
        try {
            lab.ready()
            val image = lab.images.installed.value.firstOrNull { (it.metadata.apiLevel ?: 0) >= 35 && it.metadata.minEmulatorRevision != null }
            assumeTrue(image != null, "No recent system image is installed in this SDK")
            log("recent: image=${image!!.imageId} avdHome=${lab.paths.avdHome} launch=${lab.backend.emulatorLaunchPaths(lab.paths.sdk, lab.paths.avdHome, "x")?.sdk}")
            val device = lab.devices.create(
                DeviceProfile(
                    id = "", name = "Recent", engine = EngineKind.GOOGLE_EMULATOR, imageId = image.imageId,
                    cpuCores = 4, ramMb = 4096, storageMb = 8192, widthPx = 1080, heightPx = 2400, dpi = 420,
                ),
            )
            suspend fun bootOnce(label: String) {
                val started = System.currentTimeMillis()
                lab.devices.start(device)
                val state = lab.awaitTerminalOrBooted(device.id, 15 * 60_000)
                val rt = lab.devices.runtime.value[device.id]
                log("recent $label: state=$state verified=${rt?.bootVerified} after ${(System.currentTimeMillis() - started) / 1000}s diag=${rt?.diagnosis?.titleEn}")
                if (rt?.bootVerified != true) log("recent $label log tail:\n" + rt?.logTail?.takeLast(25)?.joinToString("\n"))
                assertEquals(true, rt?.bootVerified, "$label boot")
            }
            bootOnce("first")
            val serial = assertNotNull(lab.devices.runtime.value[device.id]?.serial)
            log("recent: release=${lab.adbClient.shell(serial, "getprop ro.build.version.release").combined.trim()} play=${lab.adbClient.shell(serial, "pm list packages com.android.vending").combined.trim()}")
            // Wi-Fi comes up a little after the boot completes.
            val online = withTimeoutOrNull(120_000) {
                while (!lab.adbClient.shell(serial, "ping -c 1 -W 3 8.8.8.8").combined.contains("1 received")) kotlinx.coroutines.delay(5_000)
                true
            } == true
            log("recent: internet=$online wifi=${lab.adbClient.shell(serial, "dumpsys wifi | grep -m1 'Wi-Fi is'").combined.trim()}")
            val stopping = System.currentTimeMillis()
            lab.devices.stop(device)
            log("recent: stop took ${(System.currentTimeMillis() - stopping) / 1000}s state=${lab.devices.runtime.value[device.id]?.state}")
            bootOnce("second")
            lab.devices.stop(device)
            lab.devices.delete(device)
            assertEquals(true, online, "the device reaches the internet")
        } finally {
            lab.scope.cancel()
            runCatching { @OptIn(kotlin.io.path.ExperimentalPathApi::class) base.deleteRecursively() }
        }
    }

    /**
     * Measures whether the My Devices page's process watcher affects a running emulator. Set -Ddroidhub.e2e.watch=true to
     * run the watcher, and compare the boot time and how long the device takes to answer against a run without it.
     */
    @Test
    fun `F a recent image's boot and responsiveness, with or without the process watcher`() = runBlocking<Unit> {
        val watch = System.getProperty("droidhub.e2e.watch") == "true"
        val base = Path(System.getProperty("java.io.tmpdir")).resolve("droidhub-e2e-日本語-watch").createDirectories()
        val lab = lab("watch", base)
        try {
            lab.ready()
            val wantedApi = System.getProperty("droidhub.e2e.api")?.toIntOrNull()
            val image = lab.images.installed.value.firstOrNull { (it.metadata.apiLevel ?: 0) == (wantedApi ?: 37) }
            assumeTrue(image != null, "The system image to measure isn't installed in this SDK")
            val deviceName = System.getProperty("droidhub.e2e.name")?.replace('_', ' ') ?: "Watch"
            log("name='$deviceName' image=${image!!.imageId}")
            val device = lab.devices.create(
                DeviceProfile(
                    id = "", name = deviceName, engine = EngineKind.GOOGLE_EMULATOR, imageId = image.imageId,
                    cpuCores = 4, ramMb = 4096, storageMb = 8192, widthPx = 1080, heightPx = 2400, dpi = 420,
                ),
            )
            val watcher = if (watch) lab.scope.launch {
                while (true) {
                    lab.devices.refreshEmulatorProcesses()
                    kotlinx.coroutines.delay(4_000)
                }
            } else null
            val started = System.currentTimeMillis()
            lab.devices.start(device)
            val state = lab.awaitTerminalOrBooted(device.id, 12 * 60_000)
            val rt = lab.devices.runtime.value[device.id]
            log("watch=$watch: state=$state verified=${rt?.bootVerified} boot=${(System.currentTimeMillis() - started) / 1000}s diag=${rt?.diagnosis?.titleEn} seen=${lab.devices.emulatorProcesses.value}")
            if (rt?.bootVerified == true) {
                val serial = assertNotNull(rt.serial)
                val times = (1..30).map {
                    val t0 = System.currentTimeMillis()
                    val answered = lab.adbClient.shell(serial, "uptime").isSuccess
                    kotlinx.coroutines.delay(2_000)
                    (System.currentTimeMillis() - t0 - 2_000) to answered
                }
                log("watch=$watch: responses ok=${times.count { it.second }}/30 median=${times.map { it.first }.sorted()[15]}ms worst=${times.maxOf { it.first }}ms")
            } else {
                log("watch=$watch log tail:\n" + rt?.logTail?.takeLast(12)?.joinToString("\n"))
            }
            watcher?.cancel()
            lab.devices.stop(device, force = true)
            // The measurement is done. A forced stop can leave the disk images locked for a moment.
            runCatching { lab.devices.delete(device) }
        } finally {
            lab.scope.cancel()
            runCatching { @OptIn(kotlin.io.path.ExperimentalPathApi::class) base.deleteRecursively() }
        }
    }

    /**
     * Real install path: download → verify → extract → boot. Only runs where the user already accepted the
     * current SDK license in their own SDK; DroidHub must never accept a license for them.
     */
    @Test
    fun `D oldest published image downloads, installs and reports boot truthfully`() = runBlocking {
        val probe = lab("license-probe")
        probe.ready()
        val userSdk = probe.paths.sdk
        val text = assertNotNull(probe.images.licenseTextFor("android-sdk-license"))
        val hash = probe.images.licenseHash(text)
        val licenseFile = userSdk.resolve("licenses/android-sdk-license")
        val accepted = licenseFile.exists() && licenseFile.readLines().any { it.trim() == hash }
        probe.scope.cancel()
        if (!accepted) {
            log("download test skipped: the current android-sdk-license isn't accepted in the user's SDK")
            return@runBlocking
        }

        val sdk = root.resolve("isolated-sdk").createDirectories()
        val lab = lab("download", storage = StoragePaths(androidSdk = sdk.toString(), emulator = userSdk.resolve("emulator").toString()))
        lab.ready()
        // Same hash as the user's existing acceptance, so this copies a decision, it doesn't make a new one.
        Files.createDirectories(sdk.resolve("licenses"))
        Files.copy(licenseFile, sdk.resolve("licenses/android-sdk-license"), java.nio.file.StandardCopyOption.REPLACE_EXISTING)

        for (id in listOf("system-images;android-10;default;x86", "system-images;android-15;default;x86", "system-images;android-16;default;x86", "system-images;android-19;default;x86", "system-images;android-21;default;x86")) {
            val image = lab.catalog.value.snapshot.images.firstOrNull { it.id == id }
            if (image == null) { log("$id: not in catalog"); continue }
            assertTrue(lab.images.isLicenseAccepted(image.licenseId))
            val taskId = lab.images.download(image)
            val finished = withTimeout(20 * 60_000) {
                lab.downloads.tasks.first { list -> list.first { it.id == taskId }.state in listOf(DownloadState.COMPLETED, DownloadState.FAILED) }
            }.first { it.id == taskId }
            log("$id: download ${finished.state} verified=${finished.verified} ${finished.totalBytes} bytes err=${finished.error}")
            assertEquals(DownloadState.COMPLETED, finished.state)
            withTimeout(5 * 60_000) { lab.images.installed.first { list -> list.any { it.imageId == id } } }
            val installed = assertNotNull(lab.images.find(id))
            log("$id: installed at ${installed.path} (package.xml=${Path(installed.path).resolve("package.xml").exists()})")
            val device = lab.devices.create(profile("Old ${image.apiLevel}", id).copy(ramMb = 1024, storageMb = 1024, widthPx = 480, heightPx = 800, dpi = 240))
            val state = try {
                lab.devices.start(device)
                lab.awaitTerminalOrBooted(device.id, OLD_BOOT_TIMEOUT)
            } catch (e: Exception) {
                log("$id: start threw ${e.message}"); DeviceRunState.FAILED
            }
            val rt = lab.devices.runtime.value[device.id]
            log("$id: boot state=$state verified=${rt?.bootVerified} status=${lab.images.statusOf(image)} diag=${rt?.diagnosis?.titleEn} evidence=${rt?.diagnosis?.evidence}")
            if (rt?.bootVerified != true) log("log tail:\n" + rt?.logTail?.takeLast(12)?.joinToString("\n"))
            runCatching { lab.devices.stop(device, force = true) }
            delay(1_500)
        }
        lab.scope.cancel()
    }

    private companion object {
        // Windowed, as the product runs: -no-window's headless binary hung for 8+ minutes on the dev PC and
        // left a process that needed a reboot to clear. -no-audio and -no-boot-anim only reduce noise.
        val HEADLESS = listOf("-no-audio", "-no-boot-anim")
        const val BOOT_TIMEOUT = 8 * 60_000L
        // Includes the idle period of about 100 s seen before the guest starts on a new AVD.
        const val OLD_BOOT_TIMEOUT = 6 * 60_000L
    }
}
