package dev.droidhub.services

import dev.droidhub.adb.ScrcpyProtocol
import dev.droidhub.download.DownloadManager
import dev.droidhub.download.DownloadRequest
import dev.droidhub.download.DownloadState
import dev.droidhub.model.Checksum
import dev.droidhub.model.ChecksumAlgo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists

const val MIRROR_SERVER_TAG = "mirror-server"

/**
 * The server half of screen mirroring: Genymobile's scrcpy server, fetched from its official GitHub release and checked
 * against the SHA-256 published with that release. The client half in DroidHub speaks this exact version's protocol,
 * so the version is pinned here and changes only together with that code.
 */
class MirrorService(private val downloads: DownloadManager, private val toolsDir: () -> Path) {
    val serverFile: Path get() = toolsDir().resolve("scrcpy-server-v${ScrcpyProtocol.VERSION}")

    val ready: Boolean get() = serverFile.exists() && Files.size(serverFile) == SERVER_SIZE

    /** The server file, downloading it first if needed. Its download shows on the Downloads page like any other. */
    suspend fun ensureServer(): Path {
        if (ready) return serverFile
        toolsDir().createDirectories()
        val id = downloads.enqueue(
            DownloadRequest("scrcpy server ${ScrcpyProtocol.VERSION}", SERVER_URL, serverFile, MIRROR_SERVER_TAG, Checksum(ChecksumAlgo.SHA256, SERVER_SHA256), SERVER_SIZE),
        )
        val end = downloads.tasks.map { list -> list.firstOrNull { it.id == id } }
            .first { it == null || it.state == DownloadState.COMPLETED || it.state == DownloadState.FAILED || it.state == DownloadState.CANCELLED }
        if (end?.state != DownloadState.COMPLETED || !ready) throw IOException(end?.error ?: "The mirroring server couldn't be downloaded")
        return serverFile
    }

    companion object {
        const val SERVER_URL = "https://github.com/Genymobile/scrcpy/releases/download/v5.0.1/scrcpy-server-v5.0.1"
        const val SERVER_SHA256 = "764eb6f79811d5211fe9df341120882ba9994c7a61b897d7bf3fb662e53bc536"
        const val SERVER_SIZE = 733_930L
    }
}
