package dev.droidhub.platform

import kotlin.io.path.Path

/** Run as its own process by WindowsAppInstallerTest: asks for [args]'s first folder to be removed, then ends. */
object RemoveAfterExitMain {
    @JvmStatic
    fun main(args: Array<String>) {
        WindowsAppInstaller(System.getenv()).removeAfterExit(Path(args[0]))
    }
}
