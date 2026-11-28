package dev.droidhub.catalog

import dev.droidhub.platform.moveAtomically
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

data class Fetched(val body: String, val fromCache: Boolean)

/** Text source for catalog data; a seam so parsing and merging can be tested without network. */
fun interface TextFetcher {
    /** @throws IOException when no network copy nor cached copy is available. */
    suspend fun get(url: String): Fetched
}

/** HTTPS GET with on-disk cache and conditional requests. Falls back to the cached copy while offline. */
class CachingFetcher(
    private val cacheDir: Path,
    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(20))
        .build(),
    private val userAgent: String = "DroidHub/0.1",
) : TextFetcher {

    override suspend fun get(url: String): Fetched = withContext(Dispatchers.IO) {
        cacheDir.createDirectories()
        val key = sha1(url)
        val bodyFile = cacheDir.resolve("$key.body")
        val etagFile = cacheDir.resolve("$key.etag")
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(60))
            .header("User-Agent", userAgent)
            .apply {
                if (bodyFile.exists() && etagFile.exists()) header("If-None-Match", etagFile.readText())
            }
            .GET().build()
        try {
            val response = client.send(request, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8))
            when (response.statusCode()) {
                304 -> Fetched(bodyFile.readText(), fromCache = false)
                in 200..299 -> {
                    val tmp = cacheDir.resolve("$key.tmp")
                    tmp.writeText(response.body())
                    moveAtomically(tmp, bodyFile)
                    response.headers().firstValue("ETag").ifPresentOrElse(
                        { etagFile.writeText(it) },
                        { Files.deleteIfExists(etagFile) },
                    )
                    Fetched(response.body(), fromCache = false)
                }
                else -> cachedOr(bodyFile, IOException("HTTP ${response.statusCode()} for $url"))
            }
        } catch (e: IOException) {
            cachedOr(bodyFile, e)
        }
    }

    private fun cachedOr(file: Path, e: IOException): Fetched =
        if (file.exists()) Fetched(file.readText(), fromCache = true) else throw e

    private fun sha1(value: String) = MessageDigest.getInstance("SHA-1").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }
}
