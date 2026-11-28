package dev.droidhub.download

import dev.droidhub.model.Checksum
import dev.droidhub.platform.AppLog
import dev.droidhub.platform.JsonStore
import dev.droidhub.platform.moveAtomically
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.name

@Serializable
enum class DownloadState { QUEUED, RUNNING, PAUSED, VERIFYING, COMPLETED, FAILED, CANCELLED }

val DownloadState.isActive get() = this == DownloadState.QUEUED || this == DownloadState.RUNNING || this == DownloadState.VERIFYING

@Serializable
data class DownloadTask(
    val id: String,
    val title: String,
    val url: String,
    val targetPath: String,
    /** Application tag, e.g. the image id, used to run the installer on completion. */
    val tag: String? = null,
    val state: DownloadState = DownloadState.QUEUED,
    val totalBytes: Long? = null,
    val downloadedBytes: Long = 0,
    val bytesPerSecond: Long = 0,
    val checksum: Checksum? = null,
    val verified: Boolean = false,
    val etag: String? = null,
    val attempt: Int = 0,
    val error: String? = null,
    val startedAtMillis: Long? = null,
    val finishedAtMillis: Long? = null,
    /** Where the downloaded content is to be installed, when the user chose somewhere other than the default. */
    val installTo: String? = null,
) {
    val etaSeconds: Long?
        get() {
            val total = totalBytes ?: return null
            if (bytesPerSecond <= 0) return null
            return (total - downloadedBytes).coerceAtLeast(0) / bytesPerSecond
        }
    val fraction: Float?
        get() = totalBytes?.takeIf { it > 0 }?.let { (downloadedBytes.toFloat() / it).coerceIn(0f, 1f) }
}

data class DownloadRequest(
    val title: String,
    val url: String,
    val target: Path,
    val tag: String? = null,
    val checksum: Checksum? = null,
    val expectedSize: Long? = null,
    val installTo: String? = null,
)

/**
 * Resumable, verifying downloader for large images.
 *
 * Data goes to `<target>.part` and only reaches the final name after its checksum passes, so a crash or a
 * corrupted transfer can never leave a file that looks complete. Progress survives app restarts.
 */
class DownloadManager(
    private val scope: CoroutineScope,
    stateFile: Path,
    private val log: AppLog? = null,
    maxConcurrent: Int = 2,
    private val maxRetries: Int = 5,
    private val retryBaseDelayMillis: Long = 2_000,
    private val stallTimeoutMillis: Long = 60_000,
    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(30))
        .build(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val store = JsonStore(stateFile, ListSerializer(DownloadTask.serializer()), { emptyList() }, log)
    private val _tasks = MutableStateFlow(store.load().map(::afterRestart))
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private val _completed = MutableSharedFlow<DownloadTask>(extraBufferCapacity = 64)
    /** Fires once per successful, verified download. */
    val completed: SharedFlow<DownloadTask> = _completed.asSharedFlow()

    private val jobs = mutableMapOf<String, Job>()
    private val jobsLock = Any()
    @Volatile private var gate = Semaphore(maxConcurrent.coerceAtLeast(1))

    /** A running download at shutdown resumes as PAUSED rather than silently restarting network traffic. */
    private fun afterRestart(t: DownloadTask): DownloadTask = when (t.state) {
        DownloadState.RUNNING, DownloadState.QUEUED, DownloadState.VERIFYING ->
            t.copy(state = DownloadState.PAUSED, bytesPerSecond = 0, downloadedBytes = partSize(t))
        else -> t
    }

    private fun partSize(t: DownloadTask): Long = partFile(t).let { if (it.exists()) it.fileSize() else 0 }

    fun setMaxConcurrent(value: Int) {
        gate = Semaphore(value.coerceIn(1, 8))
    }

    fun enqueue(request: DownloadRequest): String {
        // Same URL already queued or running: reuse it instead of two writers fighting over one .part file.
        _tasks.value.firstOrNull { it.url == request.url && it.state.isActive }?.let { return it.id }
        val task = DownloadTask(
            id = UUID.randomUUID().toString(),
            title = request.title,
            url = request.url,
            targetPath = request.target.toString(),
            tag = request.tag,
            checksum = request.checksum,
            totalBytes = request.expectedSize?.takeIf { it > 0 },
            installTo = request.installTo,
        )
        update(task.id, insert = task) { it }
        launchJob(task.id)
        return task.id
    }

    fun pause(id: String) {
        cancelJob(id)
        mutate(id) { if (it.state.isActive) it.copy(state = DownloadState.PAUSED, bytesPerSecond = 0) else it }
    }

    fun resume(id: String) {
        val task = find(id) ?: return
        if (task.state != DownloadState.PAUSED && task.state != DownloadState.FAILED) return
        mutate(id) { it.copy(state = DownloadState.QUEUED, error = null, attempt = 0) }
        launchJob(id)
    }

    fun cancel(id: String) {
        cancelJob(id)
        val task = find(id) ?: return
        deleteQuietly(partFile(task))
        mutate(id) {
            it.copy(state = DownloadState.CANCELLED, bytesPerSecond = 0, downloadedBytes = 0, finishedAtMillis = clock())
        }
    }

    /** Removes a finished entry from the history; the downloaded file itself stays. */
    fun removeFromHistory(id: String) {
        val task = find(id) ?: return
        if (task.state.isActive) return
        _tasks.update { list -> list.filterNot { it.id == id } }
        persist()
    }

    fun shutdown() {
        synchronized(jobsLock) { jobs.values.forEach { it.cancel() } }
        persist()
    }

    private fun launchJob(id: String) {
        val job = scope.launch(Dispatchers.IO) {
            val currentGate = gate
            currentGate.withPermit { run(id) }
        }
        synchronized(jobsLock) { jobs[id] = job }
        job.invokeOnCompletion { synchronized(jobsLock) { if (jobs[id] === job) jobs.remove(id) } }
    }

    private fun cancelJob(id: String) {
        synchronized(jobsLock) { jobs.remove(id) }?.cancel()
    }

    private suspend fun run(id: String) {
        var attempt = 0
        while (coroutineContext.isActive) {
            val task = find(id) ?: return
            try {
                val finalFile = Path(task.targetPath)
                // Kept from an earlier attempt, such as an install that couldn't replace a folder in use.
                if (finishIfAlreadyHere(id, task, finalFile)) return
                transfer(task)
                verifyAndFinish(id, finalFile)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: NonRetriable) {
                fail(id, e.message ?: "Download failed")
                return
            } catch (e: IOException) {
                attempt++
                log?.warn("Download", "${task.title} attempt $attempt: ${e.message}")
                if (attempt > maxRetries) {
                    fail(id, e.message ?: e.javaClass.simpleName)
                    return
                }
                mutate(id) { it.copy(attempt = attempt, error = e.message, bytesPerSecond = 0) }
                delay(retryBaseDelayMillis * (1L shl (attempt - 1).coerceAtMost(5)))
            }
        }
    }

    private suspend fun transfer(task: DownloadTask) {
        val part = partFile(task)
        part.parent?.createDirectories()
        var offset = if (part.exists()) part.fileSize() else 0L

        val known = task.totalBytes
        if (known != null && offset == known) {
            mutate(task.id) { it.copy(downloadedBytes = offset) }
            return
        }
        if (known != null && offset > known) {
            part.deleteIfExists(); offset = 0
        }

        val builder = HttpRequest.newBuilder(URI.create(task.url))
            .header("User-Agent", "DroidHub/0.1")
            .header("Accept-Encoding", "identity")
            .timeout(Duration.ofSeconds(60))
            .GET()
        if (offset > 0) {
            builder.header("Range", "bytes=$offset-")
            task.etag?.let { builder.header("If-Range", it) }
        }
        mutate(task.id) {
            it.copy(
                state = DownloadState.RUNNING,
                downloadedBytes = offset,
                startedAtMillis = it.startedAtMillis ?: clock(),
                error = null,
            )
        }

        val response = withContext(Dispatchers.IO) { client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream()) }
        val status = response.statusCode()
        val body = response.body()
        try {
            when (status) {
                206 -> {
                    // Server honoured the range: confirm it starts where we asked before appending.
                    val start = response.headers().firstValue("Content-Range").orElse("")
                        .removePrefix("bytes ").substringBefore('-').toLongOrNull()
                    if (start != null && start != offset) {
                        part.deleteIfExists(); throw IOException("Server returned wrong range ($start != $offset), restarting")
                    }
                }
                200 -> {
                    // Server ignored the range (or the file changed): must restart from zero.
                    part.deleteIfExists(); offset = 0
                }
                416 -> {
                    // Range beyond the end: our part file doesn't match the server's file.
                    part.deleteIfExists()
                    throw IOException("Range not satisfiable, restarting download")
                }
                in 500..599, 408, 429 -> throw IOException("HTTP $status")
                else -> throw NonRetriable("HTTP $status: ${task.url}")
            }
            val etag = response.headers().firstValue("ETag").orElse(null)?.takeUnless { it.startsWith("W/") }
            val contentLength = response.headers().firstValueAsLong("Content-Length").let { if (it.isPresent) it.asLong else -1 }
            val total = when {
                contentLength >= 0 -> offset + contentLength
                else -> task.totalBytes
            }
            mutate(task.id) { it.copy(totalBytes = total ?: it.totalBytes, etag = etag, downloadedBytes = offset) }
            copyToPart(task.id, body, part, offset, total)
        } finally {
            runCatching { body.close() }
        }
    }

    private suspend fun copyToPart(id: String, body: InputStream, part: Path, startOffset: Long, total: Long?) {
        val lastActivity = AtomicLong(clock())
        coroutineScopeWithWatchdog(body, lastActivity) {
            FileChannel.open(part, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { ch ->
                ch.position(startOffset)
                val buf = ByteArray(1024 * 256)
                var written = startOffset
                var sampleBytes = written
                var sampleTime = clock()
                var lastPersist = sampleTime
                var speed = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val n = body.read(buf)
                    if (n < 0) break
                    lastActivity.set(clock())
                    ch.write(ByteBuffer.wrap(buf, 0, n))
                    written += n
                    val now = clock()
                    if (now - sampleTime >= 500) {
                        val inst = (written - sampleBytes) * 1000 / (now - sampleTime).coerceAtLeast(1)
                        speed = if (speed == 0L) inst else (speed * 3 + inst) / 4
                        sampleBytes = written; sampleTime = now
                        val persistNow = now - lastPersist > 5_000
                        if (persistNow) { lastPersist = now; ch.force(false) }
                        setProgress(id, written, speed, persist = persistNow)
                    }
                }
                ch.force(true)
                setProgress(id, written, speed, persist = true)
                if (total != null && written != total) throw IOException("Connection closed early ($written of $total bytes)")
            }
        }
    }

    /** A blocked read can't observe coroutine cancellation or a stall, so a sidecar closes the stream to unblock it. */
    private suspend fun coroutineScopeWithWatchdog(body: InputStream, lastActivity: AtomicLong, block: suspend () -> Unit) {
        kotlinx.coroutines.coroutineScope {
            val watchdog = launch {
                try {
                    while (true) {
                        delay(1_000)
                        if (clock() - lastActivity.get() > stallTimeoutMillis) {
                            runCatching { body.close() }
                            return@launch
                        }
                    }
                } catch (e: CancellationException) {
                    runCatching { body.close() }
                    throw e
                }
            }
            try {
                block()
            } finally {
                watchdog.cancel()
            }
        }
    }

    /** Only a published checksum can show that a file already on disk is the one asked for. */
    private suspend fun finishIfAlreadyHere(id: String, task: DownloadTask, finalFile: Path): Boolean {
        val checksum = task.checksum ?: return false
        if (!finalFile.exists()) return false
        mutate(id) { it.copy(state = DownloadState.VERIFYING, bytesPerSecond = 0) }
        val actual = withContext(Dispatchers.IO) { hashFile(finalFile, checksum.algo.jcaName) }
        if (!actual.equals(checksum.value, ignoreCase = true)) {
            deleteQuietly(finalFile)
            return false
        }
        val size = finalFile.fileSize()
        val done = mutateAndGet(id) {
            it.copy(state = DownloadState.COMPLETED, verified = true, finishedAtMillis = clock(), error = null, totalBytes = size, downloadedBytes = size)
        }
        done?.let { _completed.tryEmit(it) }
        return true
    }

    private suspend fun verifyAndFinish(id: String, finalFile: Path) {
        val task = find(id) ?: return
        val part = partFile(task)
        mutate(id) { it.copy(state = DownloadState.VERIFYING, bytesPerSecond = 0) }
        var verified = false
        task.checksum?.let { checksum ->
            val actual = withContext(Dispatchers.IO) { hashFile(part, checksum.algo.jcaName) }
            if (!actual.equals(checksum.value, ignoreCase = true)) {
                // A corrupt file can't be resumed into shape, so restart from zero on the next attempt.
                deleteQuietly(part)
                mutate(id) { it.copy(downloadedBytes = 0) }
                throw NonRetriable("Checksum mismatch (${checksum.algo}): expected ${checksum.value}, got $actual")
            }
            verified = true
        }
        moveAtomically(part, finalFile)
        val done = mutateAndGet(id) {
            it.copy(state = DownloadState.COMPLETED, verified = verified, finishedAtMillis = clock(), error = null, bytesPerSecond = 0, downloadedBytes = it.totalBytes ?: it.downloadedBytes)
        }
        done?.let { _completed.tryEmit(it) }
    }

    private fun fail(id: String, message: String) {
        mutate(id) { it.copy(state = DownloadState.FAILED, error = message, bytesPerSecond = 0, finishedAtMillis = clock()) }
    }

    private fun setProgress(id: String, bytes: Long, speed: Long, persist: Boolean) {
        _tasks.update { list -> list.map { if (it.id == id) it.copy(downloadedBytes = bytes, bytesPerSecond = speed) else it } }
        if (persist) persist()
    }

    private fun find(id: String) = _tasks.value.firstOrNull { it.id == id }

    private fun mutate(id: String, transform: (DownloadTask) -> DownloadTask) { update(id, null, transform); }

    private fun mutateAndGet(id: String, transform: (DownloadTask) -> DownloadTask): DownloadTask? {
        update(id, null, transform)
        return find(id)
    }

    private fun update(id: String, insert: DownloadTask?, transform: (DownloadTask) -> DownloadTask) {
        _tasks.update { list ->
            if (insert != null) list + insert else list.map { if (it.id == id) transform(it) else it }
        }
        persist()
    }

    private fun persist() {
        runCatching { store.save(_tasks.value) }.onFailure { log?.warn("Download", "Couldn't persist tasks: ${it.message}") }
    }

    private class NonRetriable(message: String) : IOException(message)

    companion object {
        fun partFile(t: DownloadTask): Path = Path(t.targetPath).let { it.resolveSibling(it.name + ".part") }

        fun hashFile(file: Path, algorithm: String): String {
            val digest = MessageDigest.getInstance(algorithm)
            Files.newInputStream(file).use { input ->
                val buf = ByteArray(1024 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        private fun deleteQuietly(file: Path) {
            runCatching { file.deleteIfExists() }
        }
    }
}
