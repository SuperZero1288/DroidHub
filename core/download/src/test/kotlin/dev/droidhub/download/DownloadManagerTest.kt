package dev.droidhub.download

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.droidhub.model.Checksum
import dev.droidhub.model.ChecksumAlgo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadManagerTest {
    private lateinit var server: HttpServer
    private lateinit var dir: Path
    private lateinit var scope: CoroutineScope
    private val payload = ByteArray(2 * 1024 * 1024) { (it * 31 % 251).toByte() }
    private val rangeRequests = AtomicInteger()
    private val fullRequests = AtomicInteger()

    /** When positive, the next responses drop the connection after this many bytes. */
    @Volatile private var dropAfterBytes = -1
    @Volatile private var dropTimes = 0
    @Volatile private var errorStatusTimes = 0
    @Volatile private var chunkDelayMillis = 0L

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("droidhub-dl")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/file") { ex -> serve(ex) }
        server.createContext("/gone") { ex -> ex.sendResponseHeaders(404, -1); ex.close() }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.stop(0)
        scope.cancel()
        dir.toFile().deleteRecursively()
    }

    @Test
    fun `a verified file kept from an earlier attempt isn't downloaded again`() = runBlocking<Unit> {
        val target = dir.resolve("kept.zip")
        Files.write(target, payload)
        val manager = DownloadManager(scope, dir.resolve("state.json"), retryBaseDelayMillis = 1, maxRetries = 0)
        val url = "http://127.0.0.1:${server.address.port}/file"
        val id = manager.enqueue(DownloadRequest("kept", url, target, "tag", Checksum(ChecksumAlgo.SHA256, sha256(payload))))
        val done = withTimeout(10_000) { manager.tasks.first { list -> list.first { it.id == id }.state == DownloadState.COMPLETED } }.first { it.id == id }
        assertEquals(0, fullRequests.get() + rangeRequests.get(), "nothing was requested")
        assertTrue(done.verified)
        assertEquals(payload.size.toLong(), done.totalBytes)
    }

    @Test
    fun `a kept file that no longer matches is fetched again`() = runBlocking<Unit> {
        val target = dir.resolve("changed.zip")
        Files.write(target, byteArrayOf(1, 2, 3))
        val manager = DownloadManager(scope, dir.resolve("state.json"), retryBaseDelayMillis = 1, maxRetries = 0)
        val url = "http://127.0.0.1:${server.address.port}/file"
        val id = manager.enqueue(DownloadRequest("changed", url, target, "tag", Checksum(ChecksumAlgo.SHA256, sha256(payload))))
        withTimeout(10_000) { manager.tasks.first { list -> list.first { it.id == id }.state == DownloadState.COMPLETED } }
        assertEquals(1, fullRequests.get())
        assertContentEquals(payload, target.readBytes())
    }

    private fun serve(ex: HttpExchange) {
        if (errorStatusTimes > 0) {
            errorStatusTimes--
            ex.sendResponseHeaders(503, -1); ex.close(); return
        }
        val range = ex.requestHeaders.getFirst("Range")
        val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
        val body = payload.copyOfRange(start, payload.size)
        ex.responseHeaders.add("ETag", "\"v1\"")
        if (range != null) {
            rangeRequests.incrementAndGet()
            ex.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
            ex.sendResponseHeaders(206, body.size.toLong())
        } else {
            fullRequests.incrementAndGet()
            ex.sendResponseHeaders(200, body.size.toLong())
        }
        ex.responseBody.use { out ->
            val limit = if (dropTimes > 0) { dropTimes--; dropAfterBytes } else -1
            var sent = 0
            while (sent < body.size) {
                val n = minOf(64 * 1024, body.size - sent)
                if (limit in 0 until sent + n) {
                    out.write(body, sent, limit - sent)
                    out.flush()
                    ex.close() // abrupt disconnect
                    return
                }
                out.write(body, sent, n)
                out.flush()
                sent += n
                if (chunkDelayMillis > 0) Thread.sleep(chunkDelayMillis)
            }
        }
    }

    private fun url(path: String = "/file") = "http://127.0.0.1:${server.address.port}$path"

    private fun manager() = DownloadManager(scope, dir.resolve("state.json"), retryBaseDelayMillis = 10)

    private fun request(name: String = "out.bin", checksum: Checksum? = Checksum(ChecksumAlgo.SHA256, sha256(payload))) =
        DownloadRequest("Test", url(), dir.resolve(name), "tag", checksum)

    private suspend fun DownloadManager.awaitState(id: String, vararg states: DownloadState): DownloadTask = withTimeout(30_000) {
        tasks.first { list -> list.first { it.id == id }.state in states }.first { it.id == id }
    }

    @Test
    fun `downloads, verifies checksum and fires completion`() = runBlocking {
        val m = manager()
        val id = m.enqueue(request())
        val done = m.awaitState(id, DownloadState.COMPLETED, DownloadState.FAILED)
        assertEquals(DownloadState.COMPLETED, done.state, done.error)
        assertTrue(done.verified)
        assertContentEquals(payload, dir.resolve("out.bin").readBytes())
        assertFalse(DownloadManager.partFile(done).exists())
    }

    @Test
    fun `dropped connection resumes with a range request and stays intact`() = runBlocking {
        dropAfterBytes = 500_000
        dropTimes = 1
        val m = manager()
        val id = m.enqueue(request())
        val done = m.awaitState(id, DownloadState.COMPLETED, DownloadState.FAILED)
        assertEquals(DownloadState.COMPLETED, done.state, done.error)
        assertEquals(1, fullRequests.get())
        assertTrue(rangeRequests.get() >= 1, "must resume instead of restarting")
        assertContentEquals(payload, dir.resolve("out.bin").readBytes())
    }

    @Test
    fun `transient server errors are retried`() = runBlocking {
        errorStatusTimes = 2
        val m = manager()
        val id = m.enqueue(request())
        assertEquals(DownloadState.COMPLETED, m.awaitState(id, DownloadState.COMPLETED, DownloadState.FAILED).state)
    }

    @Test
    fun `checksum mismatch fails and never produces the final file`() = runBlocking {
        val m = manager()
        val id = m.enqueue(request(checksum = Checksum(ChecksumAlgo.SHA256, "00")))
        val done = m.awaitState(id, DownloadState.COMPLETED, DownloadState.FAILED)
        assertEquals(DownloadState.FAILED, done.state)
        assertTrue(done.error!!.contains("Checksum mismatch"))
        assertFalse(dir.resolve("out.bin").exists())
    }

    @Test
    fun `a 404 fails without pointless retries`() = runBlocking {
        val m = manager()
        val id = m.enqueue(DownloadRequest("Missing", url("/gone"), dir.resolve("x.bin")))
        val done = m.awaitState(id, DownloadState.COMPLETED, DownloadState.FAILED)
        assertEquals(DownloadState.FAILED, done.state)
        assertEquals(0, done.attempt)
    }

    @Test
    fun `pause keeps the part file and resume completes the same file`() = runBlocking {
        chunkDelayMillis = 40
        val m = manager()
        val id = m.enqueue(request())
        withTimeout(10_000) { m.tasks.first { l -> l.first { it.id == id }.downloadedBytes > 100_000 } }
        m.pause(id)
        val paused = m.awaitState(id, DownloadState.PAUSED)
        delay(200)
        assertTrue(DownloadManager.partFile(paused).exists(), "partial data must survive a pause")
        chunkDelayMillis = 0
        m.resume(id)
        val done = m.awaitState(id, DownloadState.COMPLETED, DownloadState.FAILED)
        assertEquals(DownloadState.COMPLETED, done.state, done.error)
        assertTrue(rangeRequests.get() >= 1)
        assertContentEquals(payload, dir.resolve("out.bin").readBytes())
    }

    @Test
    fun `cancel removes partial data`() = runBlocking {
        chunkDelayMillis = 40
        val m = manager()
        val id = m.enqueue(request())
        withTimeout(10_000) { m.tasks.first { l -> l.first { it.id == id }.downloadedBytes > 0 } }
        m.cancel(id)
        val cancelled = m.awaitState(id, DownloadState.CANCELLED)
        delay(200)
        assertFalse(DownloadManager.partFile(cancelled).exists())
        assertFalse(dir.resolve("out.bin").exists())
    }

    @Test
    fun `an unfinished download comes back paused after restart with its progress`() = runBlocking {
        chunkDelayMillis = 40
        val first = manager()
        val id = first.enqueue(request())
        withTimeout(10_000) { first.tasks.first { l -> l.first { it.id == id }.downloadedBytes > 100_000 } }
        first.pause(id)
        first.awaitState(id, DownloadState.PAUSED)
        delay(150)
        chunkDelayMillis = 0

        val second = manager()
        val restored = second.tasks.value.first { it.id == id }
        assertEquals(DownloadState.PAUSED, restored.state)
        assertTrue(restored.downloadedBytes > 0)
        second.resume(id)
        assertEquals(DownloadState.COMPLETED, second.awaitState(id, DownloadState.COMPLETED, DownloadState.FAILED).state)
        assertContentEquals(payload, dir.resolve("out.bin").readBytes())
    }

    @Test
    fun `queueing the same URL twice reuses the active task`() = runBlocking {
        chunkDelayMillis = 40
        val m = manager()
        val a = m.enqueue(request())
        val b = m.enqueue(request())
        assertEquals(a, b)
        m.cancel(a)
    }
}
