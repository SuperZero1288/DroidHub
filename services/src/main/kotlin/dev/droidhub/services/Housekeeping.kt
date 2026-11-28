package dev.droidhub.services

import dev.droidhub.download.DownloadState
import dev.droidhub.download.DownloadTask
import dev.droidhub.platform.AppLog
import dev.droidhub.platform.Archives
import dev.droidhub.platform.FolderUsage
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/** What a cleanup took away: how many files and folders, and how much space that freed. */
data class CleanupResult(val items: Int, val bytes: Long) {
    operator fun plus(other: CleanupResult) = CleanupResult(items + other.items, bytes + other.bytes)

    companion object {
        val NONE = CleanupResult(0, 0)
    }
}

/**
 * Takes away what DroidHub left behind and no longer needs, so its folders hold only what's in use. It goes by the
 * names DroidHub itself gives these leftovers and never touches an image, a device or a download that's still wanted:
 *
 * - unpacking folders (`.droidhub-tmp`) and replaced copies (`<name>.old-1a2b3c4d`) an interrupted install left,
 * - downloads no task refers to any more, in DroidHub's own download folder only (a chosen folder may hold the
 *   user's own files, such as another browser's `.part` files),
 * - logs older than [LOG_DAYS] days,
 * - native libraries unpacked for earlier versions of the app, and earlier versions of the mirroring server,
 * - setup folders an interrupted setup left in the temporary folder.
 *
 * Anything changed within the last [GRACE_MILLIS] is left alone, so a setup installing at the same moment isn't hurt.
 */
class Housekeeping(
    private val paths: AppPaths,
    private val defaultDownloads: Path,
    private val tasks: () -> List<DownloadTask>,
    private val toolsDir: () -> Path,
    private val currentMirrorServer: () -> Path,
    private val log: AppLog,
    private val now: () -> Long = System::currentTimeMillis,
    private val tempDir: Path = Path(System.getProperty("java.io.tmpdir")),
) {
    /** [keepLibraries] names the jars whose unpacked native libraries are in use, the app's own classpath by default. */
    fun run(keepLibraries: Set<String> = classpathJarNames()): CleanupResult {
        val result = listOf(
            ::installLeftovers,
            ::orphanedDownloads,
            ::oldLogs,
            { unpackedLibraries(keepLibraries) },
            ::oldMirrorServers,
            ::setupLeftovers,
        ).fold(CleanupResult.NONE) { total, step -> total + runCatching { step() }.getOrDefault(CleanupResult.NONE) }
        if (result.items > 0) log.info("Housekeeping", "Removed ${result.items} leftovers, ${result.bytes} bytes")
        return result
    }

    private fun installLeftovers(): CleanupResult {
        val roots = listOfNotNull(
            paths.sdk, paths.images, paths.imageDownloads,
            paths.toolDir("emulator").parent, paths.toolDir("platform-tools").parent,
        ).distinct()
        var result = CleanupResult.NONE
        for (root in roots) {
            TEMP_FOLDERS.map(root::resolve).filter { it.isDirectory() }.forEach { temp ->
                children(temp).forEach { result += remove(it) }
                if (children(temp).isEmpty()) runCatching { Files.delete(temp) }
            }
            // Tools are replaced beside themselves, SDK images inside system-images/<api>/<tag>/.
            val asideIn = listOf(root) + children(root.resolve("system-images")).flatMap(::children)
            asideIn.flatMap(::children).filter { ASIDE.matches(it.name) && it.isDirectory() }.forEach { result += remove(it) }
        }
        return result
    }

    private fun orphanedDownloads(): CleanupResult {
        val dir = paths.downloads
        if (!dir.isDirectory() || dir.toAbsolutePath().normalize() != defaultDownloads.toAbsolutePath().normalize()) return CleanupResult.NONE
        val wanted = tasks().filter { it.state != DownloadState.CANCELLED }
            .flatMap { listOf(Path(it.targetPath), Path(it.targetPath + ".part")) }
            .map { it.toAbsolutePath().normalize() }.toSet()
        // Folders too: the QEMU installer is fetched into one of its own.
        return walkFiles(dir).filter { it.toAbsolutePath().normalize() !in wanted }.fold(CleanupResult.NONE) { r, f -> r + remove(f) }
    }

    private fun oldLogs(): CleanupResult {
        val cutoff = now() - LOG_DAYS * DAY_MILLIS
        return children(paths.logs)
            .filter { it.isRegularFile() && LOG_NAMES.matches(it.name) && it.name != "droidhub.log" && modified(it) < cutoff }
            .fold(CleanupResult.NONE) { r, f -> r + remove(f) }
    }

    /** JavaCPP unpacks each jar's libraries into a folder named after that jar; a new app version brings new names. */
    private fun unpackedLibraries(keep: Set<String>): CleanupResult {
        if (keep.isEmpty()) return CleanupResult.NONE
        return children(paths.cache.resolve("javacpp"))
            .filter { it.isDirectory() && it.name.endsWith(".jar") && it.name !in keep }
            .fold(CleanupResult.NONE) { r, f -> r + remove(f) }
    }

    private fun oldMirrorServers(): CleanupResult {
        val current = currentMirrorServer().name
        return children(toolsDir()).filter { it.isRegularFile() && it.name.startsWith("scrcpy-server-v") && it.name != current }
            .fold(CleanupResult.NONE) { r, f -> r + remove(f) }
    }

    private fun setupLeftovers(): CleanupResult =
        children(tempDir).filter { it.isDirectory() && SETUP_TEMP.matches(it.name) && modified(it) < now() - DAY_MILLIS }
            .fold(CleanupResult.NONE) { r, f -> r + remove(f) }

    /** Removes [path] unless it changed only just now, and tells what that freed. A part that can't go is skipped. */
    private fun remove(path: Path): CleanupResult {
        if (!path.exists() || modified(path) > now() - GRACE_MILLIS) return CleanupResult.NONE
        val size = FolderUsage.sizeOf(path)
        runCatching { if (path.isDirectory()) Archives.deleteRecursively(path) else Files.delete(path) }
        return if (path.exists()) CleanupResult.NONE else CleanupResult(1, size)
    }

    private fun children(dir: Path): List<Path> = runCatching { if (dir.isDirectory()) dir.listDirectoryEntries() else emptyList() }.getOrDefault(emptyList())

    private fun walkFiles(dir: Path): List<Path> = children(dir).flatMap { if (it.isDirectory()) walkFiles(it) else listOf(it) }

    private fun modified(path: Path): Long = runCatching { path.getLastModifiedTime().toMillis() }.getOrDefault(Long.MAX_VALUE)

    companion object {
        const val LOG_DAYS = 14L
        const val DAY_MILLIS = 24L * 60 * 60 * 1000
        const val GRACE_MILLIS = 60L * 60 * 1000
        private val TEMP_FOLDERS = listOf(".droidhub-tmp", ".droidlab-tmp")
        private val ASIDE = Regex("""^.+\.old-[0-9a-f]{8}$""")
        private val LOG_NAMES = Regex("""^(droidhub|droidlab)(\.\d+)?\.log$|^(emulator|qemu)-.+\.log$""")
        private val SETUP_TEMP = Regex("""^(DroidHub|DroidLab)-Setup-[0-9a-f]{12}$""")

        private fun classpathJarNames(): Set<String> =
            System.getProperty("java.class.path").orEmpty().split(java.io.File.pathSeparatorChar)
                .map { Path(it).name }.filter { it.endsWith(".jar") }.toSet()
    }
}
