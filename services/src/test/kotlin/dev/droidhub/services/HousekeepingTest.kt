package dev.droidhub.services

import dev.droidhub.download.DownloadState
import dev.droidhub.download.DownloadTask
import dev.droidhub.model.AppSettings
import dev.droidhub.model.StoragePaths
import dev.droidhub.platform.AppLog
import dev.droidhub.platform.Archives
import dev.droidhub.platform.DefaultLocations
import dev.droidhub.platform.HostBackend
import dev.droidhub.platform.HostBackends
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HousekeepingTest {
    private val root: Path = Files.createTempDirectory("droidhub-housekeeping")
    private val now = System.currentTimeMillis()
    private val day = Housekeeping.DAY_MILLIS

    private class Backend(root: Path, delegate: HostBackend = HostBackends.current()) : HostBackend by delegate {
        override val locations = DefaultLocations(
            config = root.resolve("config"), data = root.resolve("data"), cache = root.resolve("cache"), logs = root.resolve("logs"),
            androidSdkCandidates = emptyList(), externalAvdHome = root.resolve("no-external"),
        )
    }

    private var settings = AppSettings()
    private val backend = Backend(root)
    private val paths = AppPaths(backend) { settings }
    private val tools = root.resolve("data/tools")
    private val temp = root.resolve("temp").createDirectories()
    private var tasks = emptyList<DownloadTask>()

    private fun housekeeping() = Housekeeping(
        paths, backend.locations.data.resolve("downloads"), { tasks }, { tools }, { tools.resolve("scrcpy-server-v3") },
        AppLog(root.resolve("logs")), now = { now }, tempDir = temp,
    )

    /** A file or folder last changed [ageMillis] ago. */
    private fun made(path: Path, ageMillis: Long, folder: Boolean = false): Path {
        if (folder) path.createDirectories() else { path.parent.createDirectories(); path.writeText("x".repeat(100)) }
        Files.setLastModifiedTime(path, FileTime.fromMillis(now - ageMillis))
        return path
    }

    @AfterTest
    fun tearDown() = Archives.deleteRecursively(root)

    @Test
    fun `an interrupted install's leftovers go, unless they're from the last hour`() {
        val sdk = paths.sdk
        made(sdk.resolve(".droidhub-tmp/aaaa/system.img"), 2 * day)
        // Writing into a folder changes its own time, so that's set afterwards.
        val oldUnpack = made(sdk.resolve(".droidhub-tmp/aaaa"), 2 * day, folder = true)
        val freshUnpack = made(sdk.resolve(".droidhub-tmp/bbbb"), 60_000, folder = true)
        val legacyUnpack = made(sdk.resolve(".droidlab-tmp/cccc"), 2 * day, folder = true)
        val asideTool = made(sdk.resolve("emulator.old-1a2b3c4d"), 2 * day, folder = true)
        val asideImage = made(sdk.resolve("system-images/android-34/google_apis/x86_64.old-0f0f0f0f"), 2 * day, folder = true)
        val image = made(sdk.resolve("system-images/android-34/google_apis/x86_64"), 2 * day, folder = true)
        val notOurs = made(sdk.resolve("emulator.old"), 2 * day, folder = true)

        val result = housekeeping().run(emptySet())

        assertFalse(oldUnpack.exists())
        assertFalse(legacyUnpack.exists())
        assertFalse(asideTool.exists())
        assertFalse(asideImage.exists())
        assertTrue(freshUnpack.exists(), "a setup may be unpacking right now")
        assertTrue(image.exists(), "the installed image stays")
        assertTrue(notOurs.exists(), "only names DroidHub gives")
        assertEquals(4, result.items)
        assertTrue(result.bytes >= 100)
    }

    @Test
    fun `downloads nothing refers to go from DroidHub's own folder, but never from a chosen one`() {
        val downloads = backend.locations.data.resolve("downloads")
        val wanted = made(downloads.resolve("wanted.zip.part"), 2 * day)
        val failed = made(downloads.resolve("failed.zip.part"), 2 * day)
        val forgotten = made(downloads.resolve("forgotten.zip"), 2 * day)
        val cancelled = made(downloads.resolve("cancelled.zip.part"), 2 * day)
        tasks = listOf(
            DownloadTask("1", "Wanted", "https://example.invalid/w", downloads.resolve("wanted.zip").toString(), state = DownloadState.PAUSED),
            DownloadTask("2", "Failed", "https://example.invalid/f", downloads.resolve("failed.zip").toString(), state = DownloadState.FAILED),
            DownloadTask("3", "Cancelled", "https://example.invalid/c", downloads.resolve("cancelled.zip").toString(), state = DownloadState.CANCELLED),
        )
        housekeeping().run(emptySet())
        assertTrue(wanted.exists())
        assertTrue(failed.exists(), "a failed download can be resumed")
        assertFalse(forgotten.exists())
        assertFalse(cancelled.exists())

        val chosen = root.resolve("my-downloads")
        val browsers = made(chosen.resolve("video.mp4.part"), 2 * day)
        settings = settings.copy(storage = StoragePaths(downloads = chosen.toString()))
        housekeeping().run(emptySet())
        assertTrue(browsers.exists(), "a chosen folder can hold the user's own files")
    }

    @Test
    fun `old logs, unpacked libraries of other versions, old mirroring servers and setup folders go`() {
        val logs = root.resolve("logs")
        val current = made(logs.resolve("droidhub.log"), 30 * day)
        val oldRotated = made(logs.resolve("droidhub.1.log"), 30 * day)
        val oldEmulator = made(logs.resolve("emulator-Pixel.log"), 30 * day)
        val recentEmulator = made(logs.resolve("emulator-Tablet.log"), 2 * day)
        val usersLog = made(logs.resolve("notes.log"), 30 * day)

        val javacpp = root.resolve("cache/javacpp")
        val inUse = made(javacpp.resolve("ffmpeg-decoder-abc.jar"), 30 * day, folder = true)
        val earlier = made(javacpp.resolve("ffmpeg-decoder-old.jar"), 30 * day, folder = true)

        val server = made(tools.resolve("scrcpy-server-v3"), 30 * day)
        val oldServer = made(tools.resolve("scrcpy-server-v2"), 30 * day)

        val oldSetup = made(temp.resolve("DroidHub-Setup-0123456789ab"), 3 * day, folder = true)
        val runningSetup = made(temp.resolve("DroidHub-Setup-ba9876543210"), 60_000, folder = true)

        housekeeping().run(setOf("ffmpeg-decoder-abc.jar"))

        assertTrue(current.exists())
        assertFalse(oldRotated.exists())
        assertFalse(oldEmulator.exists())
        assertTrue(recentEmulator.exists())
        assertTrue(usersLog.exists())
        assertTrue(inUse.exists())
        assertFalse(earlier.exists())
        assertTrue(server.exists())
        assertFalse(oldServer.exists())
        assertFalse(oldSetup.exists())
        assertTrue(runningSetup.exists())
    }
}
