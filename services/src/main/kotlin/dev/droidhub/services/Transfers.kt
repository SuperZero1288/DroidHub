package dev.droidhub.services

import dev.droidhub.download.DownloadState
import dev.droidhub.download.DownloadTask

/** Where a download is on its way to being installed, as one thing rather than two separate processes. */
enum class TransferPhase {
    QUEUED, DOWNLOADING, PAUSED, VERIFYING, INSTALLING,

    /** Verified and still on disk, but not installed: an earlier install failed, or the app closed before it ran. */
    READY_TO_INSTALL,
    DOWNLOAD_FAILED, INSTALL_FAILED, FINISHED, CANCELLED;

    /** Finished and cancelled ones belong in the history. Anything else still needs attention. */
    val isOpen: Boolean get() = this != FINISHED && this != CANCELLED
}

data class Transfer(val task: DownloadTask, val phase: TransferPhase, val install: InstallProgress?)

object Transfers {
    fun phase(task: DownloadTask, install: InstallProgress?, archiveExists: Boolean): TransferPhase = when {
        install?.running == true -> TransferPhase.INSTALLING
        install?.error != null -> TransferPhase.INSTALL_FAILED
        else -> when (task.state) {
            DownloadState.QUEUED -> TransferPhase.QUEUED
            DownloadState.RUNNING -> TransferPhase.DOWNLOADING
            DownloadState.PAUSED -> TransferPhase.PAUSED
            DownloadState.VERIFYING -> TransferPhase.VERIFYING
            // QEMU's flow has already reported it, and starts over rather than resuming this download.
            DownloadState.FAILED -> if (task.tag == QEMU_SETUP_TAG || task.tag == MIRROR_SERVER_TAG) TransferPhase.FINISHED else TransferPhase.DOWNLOAD_FAILED
            DownloadState.CANCELLED -> TransferPhase.CANCELLED
            // A successful install removes the archive, so one still here was never installed. QEMU's flow is its own.
            DownloadState.COMPLETED -> if (task.tag != null && task.tag != QEMU_SETUP_TAG && task.tag != MIRROR_SERVER_TAG && archiveExists) TransferPhase.READY_TO_INSTALL else TransferPhase.FINISHED
        }
    }

    /** Install progress is kept per tag, so it describes only the newest download with that tag, not its older history. */
    fun of(tasks: List<DownloadTask>, progress: Map<String, InstallProgress>, archiveExists: (DownloadTask) -> Boolean): List<Transfer> {
        val newest = tasks.filter { it.tag != null }.associateBy { it.tag }
        return tasks.map { task ->
            val current = newest[task.tag]?.id == task.id
            val install = progress[task.tag].takeIf { current }
            Transfer(task, phase(task, install, current && task.state == DownloadState.COMPLETED && archiveExists(task)), install)
        }
    }
}
