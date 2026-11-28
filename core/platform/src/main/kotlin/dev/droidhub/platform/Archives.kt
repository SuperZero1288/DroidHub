package dev.droidhub.platform

import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries

object Archives {
    /**
     * Extracts a ZIP while preserving Unix modes and symlinks (needed for emulator binaries on macOS/Linux).
     * Refuses entries that would escape [targetDir] (zip-slip).
     */
    fun extractZip(zip: Path, targetDir: Path, onProgress: (Long, Long) -> Unit = { _, _ -> }) {
        targetDir.createDirectories()
        val root = targetDir.toAbsolutePath().normalize()
        ZipFile.builder().setPath(zip).get().use { archive ->
            val entries = archive.entries.toList()
            val total = entries.sumOf { maxOf(it.size, 0L) }
            var done = 0L
            for (entry in entries) {
                val dest = root.resolve(entry.name).normalize()
                if (!dest.startsWith(root)) throw IOException("Unsafe path in archive: ${entry.name}")
                if (entry.isDirectory) {
                    dest.createDirectories()
                    continue
                }
                dest.parent?.createDirectories()
                if (entry.isUnixSymlink && supportsPosix(root)) {
                    val link = archive.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    val resolved = dest.parent.resolve(link).normalize()
                    if (!resolved.startsWith(root)) throw IOException("Unsafe symlink in archive: ${entry.name}")
                    Files.deleteIfExists(dest)
                    Files.createSymbolicLink(dest, dest.parent.relativize(resolved))
                    continue
                }
                archive.getInputStream(entry).use { input ->
                    Files.copy(input, dest, StandardCopyOption.REPLACE_EXISTING)
                }
                applyUnixMode(dest, entry.unixMode)
                done += maxOf(entry.size, 0L)
                onProgress(done, total)
            }
        }
    }

    /** SDK archives wrap content in a single directory; return it so it can be moved into place. */
    fun singleChildOrSelf(dir: Path): Path {
        val children = dir.listDirectoryEntries()
        return if (children.size == 1 && children.first().isDirectory()) children.first() else dir
    }

    /**
     * Moves the folder [from] to [to], which must not exist or be empty. On the same drive it's a rename; across drives
     * everything is copied first and the original removed only once the copy is complete, so a failure leaves the
     * original as it was. [onProgress] gets the share of bytes copied.
     */
    fun moveTree(from: Path, to: Path, onProgress: (Float) -> Unit = {}) {
        require(Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS)) { "$from isn't a folder" }
        val target = to.toAbsolutePath().normalize()
        require(!target.startsWith(from.toAbsolutePath().normalize())) { "$to is inside $from" }
        if (Files.exists(target)) {
            require(Files.isDirectory(target) && Files.newDirectoryStream(target).use { !it.iterator().hasNext() }) { "$to isn't empty" }
            Files.delete(target)
        }
        target.parent?.createDirectories()
        try {
            Files.move(from, target, StandardCopyOption.ATOMIC_MOVE)
            onProgress(1f)
            return
        } catch (_: IOException) {
            // Another drive, or a folder Windows won't rename while something reads it: copy instead.
        }
        val files = Files.walk(from).use { s -> s.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }.toList() }
        val total = files.sumOf { Files.size(it) }.coerceAtLeast(1)
        var done = 0L
        try {
            Files.walk(from).use { s -> s.filter { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }.toList() }
                .forEach { target.resolve(from.relativize(it).toString()).createDirectories() }
            files.forEach { file ->
                Files.copy(file, target.resolve(from.relativize(file).toString()), StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)
                done += Files.size(file)
                onProgress(done.toFloat() / total)
            }
        } catch (e: Exception) {
            deleteRecursively(target)
            throw e
        }
        deleteRecursively(from)
    }

    /**
     * Deletes [path] and what's inside it, but never what a link inside it points to. A Windows junction counts as a
     * directory to [Files.walk], which would empty the folder it leads to, such as the Android SDK. So a link, of any
     * kind, is removed on its own, and only real directories are entered.
     */
    fun deleteRecursively(path: Path) {
        val attributes = runCatching { Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS) }.getOrNull() ?: return
        if (attributes.isDirectory && !attributes.isSymbolicLink && !attributes.isOther) {
            Files.newDirectoryStream(path).use { children -> children.toList() }.forEach(::deleteRecursively)
        }
        deleteEntry(path)
    }

    /**
     * Emulators leave read-only files in device folders, which Windows refuses to delete as they are. A file the
     * exiting VM still has open also fails briefly, so access errors clear the attribute and retry for a moment.
     */
    private fun deleteEntry(entry: Path) {
        var attempt = 0
        while (true) {
            try {
                Files.deleteIfExists(entry)
                return
            } catch (e: AccessDeniedException) {
                if (++attempt > DELETE_RETRIES) throw e
                entry.toFile().setWritable(true)
                Thread.sleep(DELETE_RETRY_DELAY_MILLIS)
            }
        }
    }

    private const val DELETE_RETRIES = 10
    private const val DELETE_RETRY_DELAY_MILLIS = 300L

    fun copyRecursively(from: Path, to: Path, exclude: (Path) -> Boolean = { false }) {
        Files.walk(from).use { stream ->
            stream.forEach { p ->
                val rel = from.relativize(p)
                if (exclude(rel)) return@forEach
                val dest = to.resolve(rel.toString())
                if (Files.isDirectory(p)) dest.createDirectories()
                else {
                    dest.parent?.createDirectories()
                    Files.copy(p, dest, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }

    /** Writes [dir]'s tree into a ZIP, using Zip64 automatically for large images. */
    fun zipDirectory(
        dir: Path,
        zip: Path,
        extraEntries: Map<String, ByteArray> = emptyMap(),
        exclude: (Path) -> Boolean = { false },
        onProgress: (String) -> Unit = {},
    ) {
        zip.parent?.createDirectories()
        val tmp = zip.resolveSibling(zip.fileName.toString() + ".tmp")
        java.util.zip.ZipOutputStream(Files.newOutputStream(tmp).buffered()).use { out ->
            for ((name, bytes) in extraEntries) {
                out.putNextEntry(java.util.zip.ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
            Files.walk(dir).use { stream ->
                stream.filter { Files.isRegularFile(it) && !exclude(dir.relativize(it)) }.forEach { file ->
                    val name = dir.relativize(file).toString().replace('\\', '/')
                    onProgress(name)
                    out.putNextEntry(java.util.zip.ZipEntry(name))
                    Files.copy(file, out)
                    out.closeEntry()
                }
            }
        }
        moveAtomically(tmp, zip)
    }

    private fun supportsPosix(path: Path) = Files.getFileStore(path).supportsFileAttributeView("posix")

    private fun applyUnixMode(file: Path, mode: Int) {
        if (mode == 0 || !supportsPosix(file)) return
        val perms = mutableSetOf<PosixFilePermission>()
        val bits = listOf(
            0b100000000 to PosixFilePermission.OWNER_READ,
            0b010000000 to PosixFilePermission.OWNER_WRITE,
            0b001000000 to PosixFilePermission.OWNER_EXECUTE,
            0b000100000 to PosixFilePermission.GROUP_READ,
            0b000010000 to PosixFilePermission.GROUP_WRITE,
            0b000001000 to PosixFilePermission.GROUP_EXECUTE,
            0b000000100 to PosixFilePermission.OTHERS_READ,
            0b000000010 to PosixFilePermission.OTHERS_WRITE,
            0b000000001 to PosixFilePermission.OTHERS_EXECUTE,
        )
        for ((bit, perm) in bits) if (mode and bit != 0) perms += perm
        if (perms.isNotEmpty()) runCatching { Files.setPosixFilePermissions(file, perms) }
    }
}

/** Parses a positive integer or returns [default]; keeps UI inputs from crashing. */
fun String.toPositiveIntOr(default: Int): Int = trim().toIntOrNull()?.takeIf { it > 0 } ?: default
