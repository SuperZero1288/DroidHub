package dev.droidhub.services

import com.sun.net.httpserver.HttpServer
import dev.droidhub.catalog.CatalogSnapshot
import dev.droidhub.catalog.SdkArchive
import dev.droidhub.catalog.SdkToolPackage
import dev.droidhub.engine.emulator.AvdFiles
import dev.droidhub.model.Abi
import dev.droidhub.model.Checksum
import dev.droidhub.model.ChecksumAlgo
import dev.droidhub.model.EngineKind
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageFormat
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.ReleaseChannel
import dev.droidhub.model.StoragePaths
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import dev.droidhub.platform.AppJson
import dev.droidhub.platform.Archives
import dev.droidhub.platform.DefaultLocations
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostBackends
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LocationsTest {
    private val root: Path = Files.createTempDirectory("droidhub-locations")
    private val sdk: Path = root.resolve("sdk").createDirectories()
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also { it.start() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private class Backend(root: Path, delegate: HostBackend = HostBackends.current()) : HostBackend by delegate {
        override val locations = DefaultLocations(
            config = root.resolve("config"), data = root.resolve("data"), cache = root.resolve("cache"), logs = root.resolve("logs"),
            androidSdkCandidates = emptyList(), externalAvdHome = root.resolve("no-external"),
        )
        override suspend fun emulatorProcesses() = emptyList<dev.droidhub.platform.EmulatorProcess>()
    }

    @AfterTest
    fun tearDown() {
        server.stop(0)
        // Background work, such as a catalog download into cache/http, is stopped and waited for first: Windows won't
        // delete a folder while a file in it is still being written.
        runBlocking { withTimeoutOrNull(30_000) { scope.coroutineContext.job.cancelAndJoin() } }
        repeat(5) {
            if (runCatching { Archives.deleteRecursively(root) }.isSuccess) return
            Thread.sleep(500)
        }
        Archives.deleteRecursively(root)
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (name, text) -> z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    private fun serve(name: String, bytes: ByteArray): String {
        server.createContext("/$name") { e -> e.sendResponseHeaders(200, bytes.size.toLong()); e.responseBody.use { it.write(bytes) } }
        return "http://127.0.0.1:${server.address.port}/$name"
    }

    private fun sha1(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun lab(snapshot: CatalogSnapshot): DroidHub {
        root.resolve("cache").createDirectories().resolve("catalog.json").writeText(AppJson.encodeToString(CatalogSnapshot.serializer(), snapshot))
        return DroidHub(Backend(root), scope).also { lab ->
            lab.updateSettings { it.copy(storage = StoragePaths(androidSdk = sdk.toString())) }
            lab.startForSetup()
        }
    }

    @Test
    fun `a folder moves on the same drive and to another one, and a failure can't lose it`() {
        val from = root.resolve("a").createDirectories()
        from.resolve("bin").createDirectories().resolve("tool.exe").writeText("binary")
        val sameDrive = root.resolve("moved")
        Archives.moveTree(from, sameDrive)
        assertFalse(from.exists())
        assertEquals("binary", sameDrive.resolve("bin/tool.exe").readText())

        // The build folder is on the project's drive, which may well be another than the temp folder's.
        val elsewhere = Path("build/locations-test-${System.nanoTime()}").toAbsolutePath()
        try {
            Archives.moveTree(sameDrive, elsewhere)
            assertFalse(sameDrive.exists())
            assertEquals("binary", elsewhere.resolve("bin/tool.exe").readText())
        } finally {
            Archives.deleteRecursively(elsewhere)
        }
    }

    @Test
    fun `moving into a folder that has something in it is refused`() {
        val from = root.resolve("a").createDirectories().also { it.resolve("x").writeText("1") }
        val busy = root.resolve("busy").createDirectories().also { it.resolve("keep").writeText("2") }
        runCatching { Archives.moveTree(from, busy) }
        assertEquals("1", from.resolve("x").readText(), "the source is untouched")
        assertEquals("2", busy.resolve("keep").readText())
    }

    @Test
    fun `moved Platform-Tools are found where they went, and updates go there too`() = runBlocking<Unit> {
        val exe = if (System.getProperty("os.name").startsWith("Windows")) "adb.exe" else "adb"
        val original = sdk.resolve("platform-tools").createDirectories()
        original.resolve("source.properties").writeText("Pkg.Revision=36.0.0\n")
        original.resolve(exe).writeText("not really adb")
        val bytes = zip("platform-tools/source.properties" to "Pkg.Revision=37.0.0\n", "platform-tools/$exe" to "newer")
        val tool = SdkToolPackage("platform-tools", "Platform-Tools", "37.0.0", ReleaseChannel.STABLE, SdkArchive(serve("pt.zip", bytes), bytes.size.toLong(), sha1(bytes)), "android-sdk-license")
        val lab = lab(CatalogSnapshot(fetchedAtMillis = 1, tools = listOf(tool)))

        val target = root.resolve("elsewhere/platform-tools")
        lab.toolMover.move(SetupItem.PLATFORM_TOOLS, target)
        assertEquals(null, lab.toolMover.progress.value, "${lab.toolMover.progress.value}")
        assertFalse(original.exists())
        assertEquals(target.toString(), lab.settings.value.storage.platformTools)
        assertEquals(target.resolve(exe), lab.paths.adb)
        assertEquals("36.0.0", lab.images.installedToolRevision("platform-tools"))

        withTimeout(60_000) { lab.images.installToolAndWait(tool) }
        assertEquals("37.0.0", lab.images.installedToolRevision("platform-tools"))
        assertFalse(sdk.resolve("platform-tools").exists(), "the update didn't bring back a second copy in the SDK")
    }

    @Test
    fun `an image installed to a chosen place keeps the SDK layout there, and its device points to it`() = runBlocking<Unit> {
        val id = "system-images;android-34;google_apis;x86_64"
        val bytes = zip("x86_64/system.img" to "img", "x86_64/source.properties" to "Pkg.Revision=1\n")
        val image = SystemImage(
            id = id, source = ImageSource.GOOGLE_EMULATOR, displayName = "Google APIs", androidVersion = "14", apiLevel = 34, apiLabel = "34",
            abi = Abi.X86_64, flavor = ImageFlavor.GOOGLE_APIS, hasGms = TriState.YES, hasPlayStore = TriState.NO, engine = EngineKind.GOOGLE_EMULATOR,
            format = ImageFormat.SDK_SYSTEM_IMAGE, downloadUrl = serve("img.zip", bytes), checksum = Checksum(ChecksumAlgo.SHA1, sha1(bytes)),
            sizeBytes = bytes.size.toLong(), sdkPath = id, sdkTag = "google_apis", baseStatus = ImageStatus.AVAILABLE,
        )
        val lab = lab(CatalogSnapshot(fetchedAtMillis = 1, images = listOf(image)))
        val place = root.resolve("Images on another drive")
        lab.images.download(image, place)
        val installed = withTimeout(60_000) { lab.images.imageInstalled.first { it == id }; lab.images.find(id) }
        assertNotNull(installed)
        val dir = place.resolve("system-images/android-34/google_apis/x86_64")
        assertEquals(dir.toString(), installed.path)
        assertTrue(dir.resolve("system.img").exists())
        assertFalse(sdk.resolve("system-images").exists(), "nothing went into the SDK")

        val sysDir = AvdFiles.sysDirFor(image, Path(installed.path), sdk)
        assertEquals(dir.toAbsolutePath().toString().replace('\\', '/') + "/", sysDir)
        assertEquals("system-images/android-34/google_apis/x86_64/", AvdFiles.sysDirFor(image, sdk.resolve("system-images/android-34/google_apis/x86_64"), sdk), "inside the SDK it stays relative")
    }
}
