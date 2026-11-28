package dev.droidhub.platform

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeBytes

val AppJson: Json = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

/**
 * Crash-safe JSON persistence: write to a temp file, fsync, atomically move, and retain the previous
 * version as `.bak`. On read, a corrupted primary falls back to the backup instead of losing user data.
 */
class JsonStore<T>(
    private val file: Path,
    private val serializer: KSerializer<T>,
    private val default: () -> T,
    private val logger: AppLog? = null,
) {
    private val lock = Any()
    private val backup: Path = file.resolveSibling(file.name + ".bak")

    fun load(): T = synchronized(lock) {
        for (candidate in listOf(file, backup)) {
            if (!candidate.exists()) continue
            try {
                return AppJson.decodeFromString(serializer, candidate.readText())
            } catch (e: Exception) {
                logger?.warn("JsonStore", "Corrupted ${candidate.name}: ${e.message}")
                runCatching {
                    Files.move(candidate, candidate.resolveSibling(candidate.name + ".corrupt"), StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
        default()
    }

    fun save(value: T): Unit = synchronized(lock) {
        file.parent?.createDirectories()
        val tmp = file.resolveSibling(file.name + ".tmp")
        tmp.writeBytes(AppJson.encodeToString(serializer, value).toByteArray(Charsets.UTF_8))
        FileChannel.open(tmp, StandardOpenOption.WRITE).use { it.force(true) }
        if (file.exists()) runCatching { Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING) }
        moveAtomically(tmp, file)
    }
}

fun moveAtomically(from: Path, to: Path) {
    try {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
    }
}

/** Minimal application log: rotates by size and never throws into callers. */
class AppLog(private val dir: Path, private val maxBytes: Long = 5L * 1024 * 1024) {
    private val file: Path get() = dir.resolve("droidhub.log")
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    private val lock = Any()

    val currentFile: Path get() = file

    fun info(tag: String, message: String) = write("INFO", tag, message, null)
    fun warn(tag: String, message: String, t: Throwable? = null) = write("WARN", tag, message, t)
    fun error(tag: String, message: String, t: Throwable? = null) = write("ERROR", tag, message, t)

    private fun write(level: String, tag: String, message: String, t: Throwable?) {
        val line = buildString {
            append(LocalDateTime.now().format(stamp)).append(' ').append(level).append(' ').append(tag).append(": ").append(message)
            t?.let { append('\n').append(it.stackTraceToString()) }
            append('\n')
        }
        runCatching {
            synchronized(lock) {
                dir.createDirectories()
                if (file.exists() && Files.size(file) > maxBytes) {
                    Files.move(file, dir.resolve("droidhub.1.log"), StandardCopyOption.REPLACE_EXISTING)
                }
                Files.writeString(file, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            }
        }
    }
}
