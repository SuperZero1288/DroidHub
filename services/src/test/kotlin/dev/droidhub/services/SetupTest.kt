package dev.droidhub.services

import com.sun.net.httpserver.HttpServer
import dev.droidhub.catalog.CatalogSnapshot
import dev.droidhub.catalog.SdkArchive
import dev.droidhub.catalog.SdkToolPackage
import dev.droidhub.platform.AppJson
import dev.droidhub.model.ReleaseChannel
import dev.droidhub.model.StoragePaths
import dev.droidhub.platform.AppInstallStep
import dev.droidhub.platform.AppInstaller
import dev.droidhub.platform.AppStillRunningException
import dev.droidhub.platform.DefaultLocations
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostBackends
import dev.droidhub.platform.InstalledApp
import dev.droidhub.platform.ProcessInUse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SetupTest {
    private val root: Path = Files.createTempDirectory("droidhub-setup")
    private val sdk: Path = root.resolve("sdk").createDirectories()
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also { it.start() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private class Backend(root: Path, delegate: HostBackend = HostBackends.current()) : HostBackend by delegate {
        override val locations = DefaultLocations(
            config = root.resolve("config"), data = root.resolve("data"), cache = root.resolve("cache"), logs = root.resolve("logs"),
            androidSdkCandidates = emptyList(), externalAvdHome = root.resolve("no-external"),
        )
        override fun launchPathFolders() = emptyList<Path>()
    }

    /** Records what it was asked to do, and can be made to find DroidHub still open. */
    private class FakeInstaller(override val installDir: Path) : AppInstaller {
        var blockedBy: List<ProcessInUse> = emptyList()
        val installs = mutableListOf<Pair<Path, String>>()
        override fun installed(): InstalledApp? = null
        override fun runningCopies() = blockedBy
        override fun hasDesktopShortcut() = false
        override suspend fun install(payload: Path, version: String, desktopShortcut: Boolean, onStep: (AppInstallStep, Float?) -> Unit) {
            if (blockedBy.isNotEmpty()) throw AppStillRunningException(blockedBy)
            onStep(AppInstallStep.COPYING, 0.5f)
            installs += payload to version
        }
        override suspend fun uninstall() = Unit
        override fun stageForUninstall() = installDir
        override fun removeAfterExit(folder: Path) = Unit
        override fun launchInstalled() = Unit
    }

    @AfterTest
    fun tearDown() {
        server.stop(0)
        scope.cancel()
    }

    @Test
    fun `each row's state follows from what's installed and what's offered`() {
        assertEquals(ItemState.NOT_INSTALLED, SetupStates.of(present = false, installed = null, latest = "37.2.13", checking = false))
        assertEquals(ItemState.CHECKING, SetupStates.of(present = false, installed = null, latest = null, checking = true))
        assertEquals(ItemState.UNAVAILABLE, SetupStates.of(present = false, installed = null, latest = null, checking = false))
        assertEquals(ItemState.INSTALLED, SetupStates.of(present = true, installed = "37.2.13", latest = "37.2.13", checking = false))
        assertEquals(ItemState.INSTALLED, SetupStates.of(present = true, installed = "37.2.13.0", latest = "37.2.13", checking = false), "a trailing zero is the same version")
        assertEquals(ItemState.UPDATE_AVAILABLE, SetupStates.of(present = true, installed = "37.1.11", latest = "37.2.13", checking = false))
        assertEquals(ItemState.NEWER_INSTALLED, SetupStates.of(present = true, installed = "0.3.5", latest = "0.3.1", checking = false))
        assertEquals(ItemState.INSTALLED_UNKNOWN, SetupStates.of(present = true, installed = "37.1.11", latest = null, checking = false), "offline")
        assertEquals(ItemState.INSTALLED_UNKNOWN, SetupStates.of(present = true, installed = null, latest = "0.3.1", checking = false), "version unreadable")
    }

    private fun platformTools(revision: String): SdkToolPackage {
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("platform-tools/source.properties"))
                z.write("Pkg.Revision=$revision\nPkg.Path=platform-tools\nPkg.Desc=Android SDK Platform-Tools\n".toByteArray())
                z.closeEntry()
            }
        }.toByteArray()
        server.createContext("/platform-tools.zip") { exchange ->
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        val sha1 = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
        return SdkToolPackage(
            "platform-tools", "Android SDK Platform-Tools", revision, ReleaseChannel.STABLE,
            SdkArchive("http://127.0.0.1:${server.address.port}/platform-tools.zip", bytes.size.toLong(), sha1), "android-sdk-license",
        )
    }

    private fun lab(tools: List<SdkToolPackage>): DroidHub {
        root.resolve("cache").createDirectories().resolve("catalog.json")
            .writeText(AppJson.encodeToString(CatalogSnapshot.serializer(), CatalogSnapshot(fetchedAtMillis = 1, tools = tools)))
        return DroidHub(Backend(root), scope).also { lab ->
            lab.updateSettings { it.copy(storage = StoragePaths(androidSdk = sdk.toString())) }
            lab.startForSetup()
        }
    }

    @Test
    fun `the app and a tool go in one after the other, and a tool's version is then read from the SDK`() = runBlocking<Unit> {
        val tool = platformTools("37.0.0")
        val lab = lab(listOf(tool))
        assertEquals(ItemState.NOT_INSTALLED, SetupStates.tools(lab).single { it.item == SetupItem.PLATFORM_TOOLS }.state)

        val installer = FakeInstaller(root.resolve("program"))
        val runner = SetupRunner(lab, installer, root.resolve("payload"), "0.3.1")
        withTimeout(60_000) { runner.run(listOf(SetupItem.APP, SetupItem.PLATFORM_TOOLS), mapOf(SetupItem.PLATFORM_TOOLS to tool), null, desktopShortcut = false) }

        assertEquals(listOf(root.resolve("payload") to "0.3.1"), installer.installs)
        assertEquals(RunPhase.DONE, runner.runs.value[SetupItem.APP]?.phase)
        assertEquals(RunPhase.DONE, runner.runs.value[SetupItem.PLATFORM_TOOLS]?.phase)
        assertEquals("37.0.0", lab.images.installedToolRevision("platform-tools"))
        assertEquals(ItemState.INSTALLED, SetupStates.tools(lab).single { it.item == SetupItem.PLATFORM_TOOLS }.state)
        assertFalse(runner.busy)
    }

    @Test
    fun `an app still open fails its own row and names it, while the tools still go in`() = runBlocking<Unit> {
        val tool = platformTools("37.0.0")
        val lab = lab(listOf(tool))
        val installer = FakeInstaller(root.resolve("program")).apply { blockedBy = listOf(ProcessInUse(42, "DroidHub.exe")) }
        val runner = SetupRunner(lab, installer, root.resolve("payload"), "0.3.1")
        withTimeout(60_000) { runner.run(listOf(SetupItem.APP, SetupItem.PLATFORM_TOOLS), mapOf(SetupItem.PLATFORM_TOOLS to tool), null, desktopShortcut = false) }

        val app = runner.runs.value.getValue(SetupItem.APP)
        assertEquals(RunPhase.FAILED, app.phase)
        assertEquals(listOf(ProcessInUse(42, "DroidHub.exe")), app.blockedBy)
        assertEquals(RunPhase.DONE, runner.runs.value[SetupItem.PLATFORM_TOOLS]?.phase)
    }

    @Test
    fun `removing DroidHub's data never includes the Android SDK`() {
        val lab = lab(emptyList())
        val folders = lab.ownDataFolders()
        assertTrue(folders.isNotEmpty())
        assertTrue(folders.none { sdk.startsWith(it) || it.startsWith(sdk) }, "$folders")
    }
}
