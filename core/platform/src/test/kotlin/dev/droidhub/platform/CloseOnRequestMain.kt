package dev.droidhub.platform

import java.awt.EventQueue
import javax.swing.JFrame
import javax.swing.WindowConstants

/**
 * Run as its own process by WindowsAppInstallerTest: a window that ends the process when it's closed, as DroidHub's
 * own window does, and ends by itself after a minute so a failed test leaves nothing behind.
 */
object CloseOnRequestMain {
    @JvmStatic
    fun main(args: Array<String>) {
        EventQueue.invokeLater {
            JFrame("DroidHub close check").apply {
                defaultCloseOperation = WindowConstants.EXIT_ON_CLOSE
                setSize(240, 120)
                isVisible = true
            }
        }
        Thread { Thread.sleep(60_000); System.exit(2) }.apply { isDaemon = true }.start()
    }
}
