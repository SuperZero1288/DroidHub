package dev.droidhub.platform

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.Path
import java.util.concurrent.TimeUnit

data class ExecResult(val exitCode: Int, val stdout: String, val stderr: String, val timedOut: Boolean = false) {
    val isSuccess: Boolean get() = exitCode == 0 && !timedOut
    val combined: String get() = listOf(stdout, stderr).filter { it.isNotBlank() }.joinToString("\n")
}

/**
 * External commands always run from an argument list. Nothing goes through a shell, so user input can't be
 * interpreted as additional commands regardless of its content.
 */
object Exec {
    /** Encoding used by native tools when printing console output on this OS. */
    val nativeCharset: Charset = runCatching {
        Charset.forName(System.getProperty("native.encoding") ?: System.getProperty("sun.jnu.encoding"))
    }.getOrDefault(Charsets.UTF_8)

    suspend fun run(
        command: List<String>,
        env: Map<String, String> = emptyMap(),
        cwd: Path? = null,
        timeoutMillis: Long = 60_000,
        charset: Charset = Charsets.UTF_8,
    ): ExecResult = withContext(Dispatchers.IO) {
        require(command.isNotEmpty()) { "Empty command" }
        val process = try {
            ProcessBuilder(command).apply {
                environment().putAll(env)
                cwd?.let { directory(it.toFile()) }
            }.start()
        } catch (e: IOException) {
            return@withContext ExecResult(-1, "", e.message ?: "Failed to start ${command.first()}")
        }
        process.outputStream.close()
        val out = StringBuilder()
        val err = StringBuilder()
        val outThread = Thread { process.inputStream.bufferedReader(charset).use { r -> r.forEachLine { synchronized(out) { out.appendLine(it) } } } }
        val errThread = Thread { process.errorStream.bufferedReader(charset).use { r -> r.forEachLine { synchronized(err) { err.appendLine(it) } } } }
        outThread.isDaemon = true; errThread.isDaemon = true
        outThread.start(); errThread.start()
        try {
            val finished = process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly()
            }
            outThread.join(2_000); errThread.join(2_000)
            ExecResult(
                if (finished) process.exitValue() else -1,
                synchronized(out) { out.toString() },
                synchronized(err) { err.toString() },
                timedOut = !finished,
            )
        } catch (e: InterruptedException) {
            process.destroyForcibly()
            throw e
        }
    }

    /**
     * Runs a long command, delivering merged stdout and stderr line by line. Cancelling the coroutine ends the
     * process. Returns the exit code, or -1 if it couldn't start.
     */
    suspend fun stream(
        command: List<String>,
        env: Map<String, String> = emptyMap(),
        charset: Charset = nativeCharset,
        onLine: (String) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        require(command.isNotEmpty()) { "Empty command" }
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).apply { environment().putAll(env) }.start()
        } catch (e: IOException) {
            onLine(e.message ?: "Failed to start ${command.first()}")
            return@withContext -1
        }
        process.outputStream.close()
        coroutineScope {
            // The read below blocks, so a sidecar reacts to cancellation. Ending an exited process is harmless.
            val killer = launch {
                try {
                    awaitCancellation()
                } finally {
                    process.destroyForcibly()
                }
            }
            try {
                process.inputStream.bufferedReader(charset).useLines { lines -> lines.forEach(onLine) }
                process.waitFor()
            } finally {
                killer.cancel()
            }
        }
    }

    /** Binary stdout, for commands such as `adb exec-out screencap -p`. */
    suspend fun runBinary(command: List<String>, timeoutMillis: Long = 30_000, env: Map<String, String> = emptyMap()): Pair<Int, ByteArray> =
        withContext(Dispatchers.IO) {
            val process = try {
                ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).apply { environment().putAll(env) }.start()
            } catch (e: IOException) {
                return@withContext -1 to ByteArray(0)
            }
            process.outputStream.close()
            val data = java.io.ByteArrayOutputStream()
            val reader = Thread { process.inputStream.use { it.copyTo(data) } }.apply { isDaemon = true; start() }
            val finished = process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)
            if (!finished) process.destroyForcibly()
            reader.join(2_000)
            (if (finished) process.exitValue() else -1) to data.toByteArray()
        }
}

/**
 * A long-running child (emulator, QEMU, logcat). Lines are published to [lines]; the owner reacts to [exitCode].
 * Output is also mirrored to a file so failures can be diagnosed after the UI buffer rolls over.
 */
class ManagedProcess private constructor(
    val process: Process,
    private val scope: CoroutineScope,
    val lines: MutableSharedFlow<String>,
    private val logFile: File?,
    charset: Charset,
) {
    val pid: Long get() = process.pid()
    val isAlive: Boolean get() = process.isAlive

    private val recent = ArrayDeque<String>()
    private val recentLock = Any()

    init {
        logFile?.parentFile?.mkdirs()
        val writer = logFile?.let { runCatching { it.bufferedWriter(Charsets.UTF_8) }.getOrNull() }
        val pump = { stream: java.io.InputStream ->
            scope.launch(Dispatchers.IO) {
                runCatching {
                    stream.bufferedReader(charset).useLines { seq ->
                        seq.forEach { line ->
                            synchronized(recentLock) {
                                recent.addLast(line)
                                while (recent.size > 400) recent.removeFirst()
                            }
                            writer?.runCatching { synchronized(this) { appendLine(line); flush() } }
                            lines.tryEmit(line)
                        }
                    }
                }
            }
        }
        val a = pump(process.inputStream)
        val b = pump(process.errorStream)
        scope.launch(Dispatchers.IO) {
            a.join(); b.join()
            writer?.runCatching { close() }
        }
    }

    fun recentLines(): List<String> = synchronized(recentLock) { recent.toList() }

    suspend fun awaitExit(): Int = withContext(Dispatchers.IO) { process.waitFor() }

    fun destroy(force: Boolean = false) {
        if (force) {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
        } else process.destroy()
    }

    companion object {
        /** @throws IOException if the binary can't be started. */
        fun start(
            command: List<String>,
            scope: CoroutineScope,
            env: Map<String, String> = emptyMap(),
            cwd: Path? = null,
            logFile: File? = null,
            charset: Charset = Exec.nativeCharset,
        ): ManagedProcess {
            val process = ProcessBuilder(command).apply {
                environment().putAll(env)
                cwd?.let { directory(it.toFile()) }
            }.start()
            return ManagedProcess(process, scope, newLineFlow(), logFile, charset)
        }

        private fun newLineFlow() = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 4096)
    }
}

/**
 * Splits a user-entered argument line into arguments without any shell evaluation.
 * Supports single and double quotes; no variable, glob or redirection semantics exist here.
 */
fun splitArguments(line: String): List<String> {
    val result = mutableListOf<String>()
    val current = StringBuilder()
    var quote: Char? = null
    var inToken = false
    for (ch in line) {
        when {
            quote != null -> if (ch == quote) quote = null else current.append(ch)
            ch == '"' || ch == '\'' -> { quote = ch; inToken = true }
            ch.isWhitespace() -> if (inToken) { result += current.toString(); current.clear(); inToken = false }
            else -> { current.append(ch); inToken = true }
        }
    }
    if (inToken) result += current.toString()
    return result
}
