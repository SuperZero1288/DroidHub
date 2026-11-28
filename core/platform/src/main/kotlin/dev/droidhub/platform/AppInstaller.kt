package dev.droidhub.platform

import java.io.IOException
import java.nio.file.Path

/** How an installed copy of DroidHub got there, which decides how it's replaced and removed. */
enum class AppManager {
    /** DroidHub's own setup, which registers the app itself. */
    SETUP,

    /** An MSI from before the setup existed. Windows Installer owns it until it's removed. */
    WINDOWS_INSTALLER,
}

/** A copy of DroidHub on this PC. [version] is null when it can't be read. */
data class InstalledApp(val version: String?, val directory: Path, val manager: AppManager)

enum class AppInstallStep { CHECKING, REMOVING_PREVIOUS, COPYING, REGISTERING }

/** DroidHub can't be replaced or removed while it runs from the folder in question. */
class AppStillRunningException(val processes: List<ProcessInUse>) : IOException("DroidHub is still running")

/**
 * Puts DroidHub itself on this PC, keeps it up to date and takes it off again. Only an OS whose packaging lets an app
 * do this has one: elsewhere the system's package format does the job.
 */
interface AppInstaller {
    val installDir: Path

    /** The copy that's installed now, if any. */
    fun installed(): InstalledApp?

    /** DroidHub processes running from [installDir]. Not this one. */
    fun runningCopies(): List<ProcessInUse>

    fun hasDesktopShortcut(): Boolean

    /**
     * Copies the app in [payload] into [installDir], replacing whatever is there, and registers it. A failure leaves the
     * previous copy in place where that's possible.
     */
    suspend fun install(payload: Path, version: String, desktopShortcut: Boolean, onStep: (AppInstallStep, Float?) -> Unit)

    /** Removes the program, its shortcuts and its registration. Data is someone else's decision. */
    suspend fun uninstall()

    /** A copy of the installed program somewhere else, to run the uninstall from: a program can't delete itself. */
    fun stageForUninstall(): Path

    /** Deletes [folder] shortly after this process has ended. */
    fun removeAfterExit(folder: Path)

    fun launchInstalled()

    /**
     * Asks running [copies] to close, as their own close button would: one with devices running asks its user first.
     * Returns without waiting; [runningCopies] tells when they've gone.
     */
    fun askToClose(copies: List<ProcessInUse>) = Unit
}
