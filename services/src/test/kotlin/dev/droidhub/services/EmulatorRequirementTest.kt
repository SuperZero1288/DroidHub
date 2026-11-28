package dev.droidhub.services

import com.sun.net.httpserver.HttpServer
import dev.droidhub.adb.AdbClient
import dev.droidhub.catalog.CatalogSnapshot
import dev.droidhub.catalog.SdkArchive
import dev.droidhub.catalog.SdkToolPackage
import dev.droidhub.catalog.emulatorMeeting
import dev.droidhub.download.DownloadManager
import dev.droidhub.download.DownloadState
import dev.droidhub.download.DownloadTask
import dev.droidhub.engine.EngineException
import dev.droidhub.engine.EngineStatus
import dev.droidhub.engine.RunningDevice
import dev.droidhub.engine.RunningState
import dev.droidhub.engine.VirtualizationEngine
import dev.droidhub.model.Abi
import dev.droidhub.model.AppSettings
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.EngineKind
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.InstalledImage
import dev.droidhub.model.ReleaseChannel
import dev.droidhub.model.Revisions
import dev.droidhub.model.SnapshotInfo
import dev.droidhub.model.StoragePaths
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import dev.droidhub.model.needsNewerEmulatorThan
import dev.droidhub.platform.AppLog
import dev.droidhub.platform.DefaultLocations
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostBackends
import dev.droidhub.platform.ProcessInUse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val IMAGE_ID = "system-images;android-37.0;google_apis_playstore;x86_64"

/**
 * An image can declare a minimum Android Emulator. Launching it on an older one crashed the VM with nothing useful in
 * the log, so DroidHub refuses that pair and offers the update instead.
 */
class EmulatorRequirementTest {
    private lateinit var root: Path
    private lateinit var scope: CoroutineScope
    private lateinit var downloads: DownloadManager
    private lateinit var server: HttpServer
    private lateinit var sdk: Path
    private lateinit var images: ImageService
    private lateinit var devices: DeviceService
    private val engine = FakeEmulator()
    private var snapshot = CatalogSnapshot()
    @Volatile private var holding = emptyList<ProcessInUse>()
    @Volatile private var requests = 0

    private val image = SystemImage(
        id = IMAGE_ID, source = ImageSource.GOOGLE_EMULATOR, displayName = "Google Play", androidVersion = "17", apiLevel = 37, apiLabel = "37.0",
        abi = Abi.X86_64, flavor = ImageFlavor.GOOGLE_PLAY, hasGms = TriState.YES, hasPlayStore = TriState.YES,
        engine = EngineKind.GOOGLE_EMULATOR, format = ImageFormat.SDK_SYSTEM_IMAGE, sdkPath = IMAGE_ID,
        minEmulatorRevision = "37.2.11", baseStatus = ImageStatus.AVAILABLE,
    )
    private val device = DeviceProfile(id = "d1", name = "API37", engine = EngineKind.GOOGLE_EMULATOR, imageId = IMAGE_ID, image = image, avdName = "API37")

    private class Backend(root: Path, delegate: HostBackend = HostBackends.current()) : HostBackend by delegate {
        override val locations = DefaultLocations(
            config = root.resolve("config"), data = root.resolve("data"), cache = root.resolve("cache"), logs = root.resolve("logs"),
            androidSdkCandidates = emptyList(), externalAvdHome = root.resolve("no-external"),
        )
    }

    @BeforeTest
    fun setUp() = runBlocking<Unit> {
        root = Files.createTempDirectory("droidhub-emulator-requirement")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        downloads = DownloadManager(scope, root.resolve("downloads.json"), retryBaseDelayMillis = 1, maxRetries = 0)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also { it.start() }
        sdk = root.resolve("sdk").createDirectories()
        sdk.resolve("system-images/android-37.0/google_apis_playstore/x86_64").createDirectories().resolve("package.xml").writeText("<x/>")
        snapshot = CatalogSnapshot(images = listOf(image))
        val settings = AppSettings(storage = StoragePaths(androidSdk = sdk.toString()))
        val backend = Backend(root)
        val paths = AppPaths(backend) { settings }
        val log = AppLog(root.resolve("logs"))
        images = ImageService(paths, downloads, log, { snapshot }, { "test" }, { holding })
        images.rescan()
        devices = DeviceService(paths, backend, images, AdbClient { null }, mapOf(EngineKind.GOOGLE_EMULATOR to engine), scope, log)
        scope.launch { downloads.completed.collect { images.onDownloadCompleted(it) } }
    }

    @AfterTest
    fun tearDown() {
        server.stop(0)
        downloads.shutdown()
        scope.cancel()
    }

    @Test
    fun `revisions compare number by number`() {
        assertEquals(true, Revisions.isOlder("37.1.11.0", "37.2.11"))
        assertEquals(false, Revisions.isOlder("37.2.11.0", "37.2.11"), "a trailing zero is the same revision")
        assertEquals(false, Revisions.isOlder("37.2.13", "37.2.11"))
        assertEquals(true, Revisions.isOlder("9.9.9", "37"), "numbers, not text")
        assertEquals(false, Revisions.isOlder("37.10.0", "37.9.0"), "numbers, not text")
        assertEquals(false, Revisions.isOlder("37.2.13 (build_id 16740729)", "37.2.13"), "text after the number is ignored")
        assertNull(Revisions.isOlder("unknown", "37.2.11"))
    }

    @Test
    fun `an unknown installed version is not called too old`() {
        assertFalse(image.needsNewerEmulatorThan(null))
        assertFalse(image.needsNewerEmulatorThan("unknown"))
        assertTrue(image.needsNewerEmulatorThan("37.1.11.0"))
        assertFalse(image.copy(minEmulatorRevision = null).needsNewerEmulatorThan("1.0"))
    }

    private fun tool(revision: String, channel: ReleaseChannel, url: String? = "https://example.org/e.zip") =
        SdkToolPackage("emulator", "Android Emulator", revision, channel, url?.let { SdkArchive(it, 1, null) }, "android-sdk-license")

    @Test
    fun `the most stable package that is new enough is chosen`() {
        val stable = tool("37.2.13", ReleaseChannel.STABLE)
        val preview = tool("37.3.8", ReleaseChannel.entries.last())
        assertEquals(stable, listOf(preview, stable).emulatorMeeting("37.2.11"))
        assertEquals(preview, listOf(preview, stable).emulatorMeeting("37.3.0"), "a preview only when nothing else qualifies")
        assertNull(listOf(preview, stable).emulatorMeeting("38.0.0"))
        assertNull(listOf(tool("37.2.13", ReleaseChannel.STABLE, url = null)).emulatorMeeting("37.2.11"), "not published for this host")
    }

    @Test
    fun `a device is not launched on an Emulator older than its image needs`() = runBlocking<Unit> {
        engine.version = "37.1.11.0"
        val failure = assertFailsWith<EngineException> { devices.start(device) }
        assertEquals(0, engine.starts, "the incompatible pair must never run")
        val diagnosis = assertNotNull(failure.diagnosis)
        assertTrue("37.2.11" in diagnosis.titleJa && "37.1.11" in diagnosis.titleJa, diagnosis.titleJa)
        assertEquals("37.2.11", devices.requiredEmulatorUpdate(device))
    }

    @Test
    fun `an update done elsewhere is noticed when starting`() = runBlocking<Unit> {
        engine.version = "37.1.11.0"
        devices.refreshEngines()
        assertEquals("37.2.11", devices.requiredEmulatorUpdate(device))
        engine.version = "37.2.13.0" // Android Studio updated it while DroidHub was open.
        devices.start(device)
        assertEquals(1, engine.starts)
        assertNull(devices.requiredEmulatorUpdate(device))
    }

    @Test
    fun `an unreadable version doesn't block a start`() = runBlocking<Unit> {
        engine.version = null
        devices.start(device)
        assertEquals(1, engine.starts)
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { z ->
            entries.forEach { (name, text) ->
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
    }.toByteArray()

    private fun published(bytes: ByteArray): SdkToolPackage {
        server.createContext("/emulator.zip") { exchange ->
            requests++
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        val sha1 = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
        return SdkToolPackage(
            "emulator", "Android Emulator", "37.2.13", ReleaseChannel.STABLE,
            SdkArchive("http://127.0.0.1:${server.address.port}/emulator.zip", bytes.size.toLong(), sha1), "android-sdk-license",
        ).also { snapshot = snapshot.copy(tools = listOf(it)) }
    }

    @Test
    fun `updating replaces the Emulator, keeps it recognisable to sdkmanager and then starts the device`() = runBlocking<Unit> {
        engine.version = "37.1.11.0"
        devices.refreshEngines()
        sdk.resolve("emulator").createDirectories().resolve("old-file").writeText("old")
        val tool = published(
            zip(
                "emulator/source.properties" to "Pkg.Revision=37.2.13\nPkg.Path=emulator\nPkg.Desc=Android Emulator\n",
                "emulator/new-file" to "new",
            ),
        )
        engine.versionAfterInstall = "37.2.13.0"

        devices.updateEmulatorThenStart(device, tool)
        assertTrue(device.id in devices.awaitingEmulator.value)
        withTimeout(30_000) { devices.awaitingEmulator.first { device.id !in it } }

        assertEquals(1, engine.starts, "it starts by itself once updated")
        assertTrue(sdk.resolve("emulator/new-file").exists())
        assertFalse(sdk.resolve("emulator/old-file").exists(), "nothing of the old version stays behind")
        val xml = sdk.resolve("emulator/package.xml").readText()
        assertTrue("""path="emulator"""" in xml && "<major>37</major><minor>2</minor><micro>13</micro>" in xml, xml)
        assertTrue("""<uses-license ref="android-sdk-license"/>""" in xml, xml)
    }

    private fun transfers() = Transfers.of(downloads.tasks.value, images.progress.value) { Path.of(it.targetPath).exists() }

    @Test
    fun `a failed download leaves the old Emulator in place and is shown on its transfer`() = runBlocking<Unit> {
        engine.version = "37.1.11.0"
        devices.refreshEngines()
        sdk.resolve("emulator").createDirectories().resolve("old-file").writeText("old")
        val tool = SdkToolPackage(
            "emulator", "Android Emulator", "37.2.13", ReleaseChannel.STABLE,
            SdkArchive("http://127.0.0.1:${server.address.port}/missing.zip", 10, null), "android-sdk-license",
        )

        devices.updateEmulatorThenStart(device, tool)
        withTimeout(30_000) { downloads.tasks.first { list -> list.any { it.state == DownloadState.FAILED } } }
        withTimeout(10_000) { devices.awaitingEmulator.first { it.isEmpty() } }

        assertEquals(0, engine.starts)
        assertTrue(sdk.resolve("emulator/old-file").exists())
        assertEquals(TransferPhase.DOWNLOAD_FAILED, transfers().single().phase)
    }

    @Test
    fun `a folder in use names the process, keeps the download, and a retry needs no new download`() = runBlocking<Unit> {
        engine.version = "37.1.11.0"
        devices.refreshEngines()
        sdk.resolve("emulator").createDirectories().resolve("old-file").writeText("old")
        val tool = published(zip("emulator/source.properties" to "Pkg.Revision=37.2.13\n", "emulator/new-file" to "new"))
        engine.versionAfterInstall = "37.2.13.0"
        holding = listOf(ProcessInUse(40480, "qemu-system-x86_64.exe", "C:\\sdk\\emulator\\qemu-system-x86_64.exe"))

        devices.updateEmulatorThenStart(device, tool)
        withTimeout(30_000) { images.progress.first { it[toolTag("emulator")]?.error != null } }
        withTimeout(10_000) { devices.awaitingEmulator.first { it.isEmpty() } }

        val failed = transfers().single()
        assertEquals(TransferPhase.INSTALL_FAILED, failed.phase)
        assertEquals(holding, failed.install?.processes)
        assertEquals(sdk.resolve("emulator").toString(), failed.install?.folderInUse)
        assertEquals(0, engine.starts)
        assertTrue(sdk.resolve("emulator/old-file").exists(), "the installed copy is untouched")
        assertNull(devices.runtime.value[device.id], "the transfer card says it, not a second error on the device")
        assertEquals(1, requests)

        // The process is gone, and the retry uses the file already here.
        holding = emptyList()
        images.retryInstall(failed.task)
        withTimeout(30_000) {
            while (!sdk.resolve("emulator/new-file").exists() || images.progress.value.isNotEmpty()) delay(20)
        }
        assertEquals(1, requests, "nothing was downloaded twice")
        assertTrue(sdk.resolve("emulator/new-file").exists())
        assertFalse(sdk.resolve("emulator/old-file").exists())
        assertEquals(TransferPhase.FINISHED, transfers().single().phase)
    }

    @Test
    fun `a download that was never installed can be picked up again`() {
        val task = DownloadTask("1", "Android Emulator", "http://x/e.zip", "e.zip", toolTag("emulator"), DownloadState.COMPLETED)
        assertEquals(TransferPhase.READY_TO_INSTALL, Transfers.phase(task, null, archiveExists = true))
        assertEquals(TransferPhase.FINISHED, Transfers.phase(task, null, archiveExists = false), "a finished install removes its archive")
        assertEquals(TransferPhase.INSTALLING, Transfers.phase(task, InstallProgress("x", running = true), archiveExists = true))
        assertEquals(TransferPhase.INSTALL_FAILED, Transfers.phase(task, InstallProgress("x", running = false, error = "e"), archiveExists = true))
    }

    @Test
    fun `install progress describes only the newest download with that tag`() {
        val old = DownloadTask("1", "E", "u", "old.zip", toolTag("emulator"), DownloadState.COMPLETED)
        val new = DownloadTask("2", "E", "u", "new.zip", toolTag("emulator"), DownloadState.COMPLETED)
        val list = Transfers.of(listOf(old, new), mapOf(toolTag("emulator") to InstallProgress("E", running = true))) { false }
        assertEquals(listOf(TransferPhase.FINISHED, TransferPhase.INSTALLING), list.map { it.phase })
    }

    @Test
    fun `cancelling the update is not reported as a failure`() = runBlocking<Unit> {
        engine.version = "37.1.11.0"
        devices.refreshEngines()
        server.createContext("/slow.zip") { exchange ->
            exchange.sendResponseHeaders(200, 1024)
            runCatching { exchange.responseBody.use { Thread.sleep(20_000) } }
        }
        val tool = SdkToolPackage(
            "emulator", "Android Emulator", "37.2.13", ReleaseChannel.STABLE,
            SdkArchive("http://127.0.0.1:${server.address.port}/slow.zip", 1024, null), "android-sdk-license",
        )
        devices.updateEmulatorThenStart(device, tool)
        val task = withTimeout(10_000) { downloads.tasks.first { list -> list.any { it.state == DownloadState.RUNNING } } }.single()
        downloads.cancel(task.id)
        withTimeout(10_000) { devices.awaitingEmulator.first { it.isEmpty() } }
        assertNull(devices.runtime.value[device.id])
        assertEquals(0, engine.starts)
    }

    private class FakeEmulator : VirtualizationEngine {
        override val kind = EngineKind.GOOGLE_EMULATOR
        var version: String? = "37.1.11.0"
        var versionAfterInstall: String? = null
        var starts = 0

        override suspend fun probe(): EngineStatus = EngineStatus(kind, available = true, version = versionAfterInstall ?: version)

        override suspend fun start(profile: DeviceProfile, image: InstalledImage?): RunningDevice {
            starts++
            return object : RunningDevice {
                override val profileId = profile.id
                override val state: StateFlow<RunningState> = MutableStateFlow(RunningState(DeviceRunState.BOOTING))
                override suspend fun stop(force: Boolean) = Unit
                override fun logFile(): Path? = null
            }
        }

        override suspend fun create(profile: DeviceProfile, image: InstalledImage) = profile
        override suspend fun update(profile: DeviceProfile, image: InstalledImage?) = profile
        override suspend fun delete(profile: DeviceProfile) = Unit
        override suspend fun duplicate(profile: DeviceProfile, newProfile: DeviceProfile) = newProfile
        override fun restoreTarget(profile: DeviceProfile): Path = Path.of("unused")
        override suspend fun adoptCopiedData(profile: DeviceProfile) = profile
        override fun dataDirectories(profile: DeviceProfile) = emptyList<Path>()
        override suspend fun listSnapshots(profile: DeviceProfile, running: RunningDevice?) = emptyList<SnapshotInfo>()
        override suspend fun createSnapshot(profile: DeviceProfile, running: RunningDevice?, name: String) = Unit
        override suspend fun restoreSnapshot(profile: DeviceProfile, running: RunningDevice?, name: String) = Unit
        override suspend fun deleteSnapshot(profile: DeviceProfile, running: RunningDevice?, name: String) = Unit
    }
}
