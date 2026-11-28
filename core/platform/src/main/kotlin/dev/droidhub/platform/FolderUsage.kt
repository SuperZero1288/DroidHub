package dev.droidhub.platform

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.Path
import kotlin.io.path.name

/** A process found holding a folder, so that a failed replacement can name what has to be closed. */
data class ProcessInUse(val pid: Long, val name: String, val path: String? = null)

object FolderUsage {
    /** Processes running a program from inside [folder]. This works everywhere, but can't see a process that only has a file open. */
    fun runningFrom(folder: Path): List<ProcessInUse> {
        val root = folder.toAbsolutePath().normalize()
        return ProcessHandle.allProcesses().use { processes ->
            processes.toList().mapNotNull { process ->
                val command = process.info().command().orElse(null) ?: return@mapNotNull null
                val program = runCatching { Path(command).toAbsolutePath().normalize() }.getOrNull() ?: return@mapNotNull null
                if (program.startsWith(root)) ProcessInUse(process.pid(), program.name, command) else null
            }
        }
    }

    /**
     * The bytes the files under [folder] take. Links and junctions aren't followed, so a folder reached through one
     * isn't counted twice, and parts that can't be read are skipped. Zero for a folder that isn't there.
     */
    fun sizeOf(folder: Path): Long {
        if (!Files.isDirectory(folder)) return if (Files.isRegularFile(folder)) runCatching { Files.size(folder) }.getOrDefault(0L) else 0L
        var total = 0L
        runCatching {
            Files.walkFileTree(folder, object : SimpleFileVisitor<Path>() {
                // A junction reads as a directory that is also "other" (a reparse point); its target is counted where it is.
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                    if (dir != folder && (attrs.isOther || attrs.isSymbolicLink)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile) total += attrs.size()
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
            })
        }
        return total
    }

    /** The executable path of [pid], when the OS lets this process read it. */
    fun commandOf(pid: Long): String? = ProcessHandle.of(pid).flatMap { it.info().command() }.orElse(null)
}
