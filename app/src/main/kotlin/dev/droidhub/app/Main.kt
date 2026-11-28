package dev.droidhub.app

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.DefaultWindowExceptionHandlerFactory
import androidx.compose.ui.window.LocalWindowExceptionHandlerFactory
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowDecoration
import androidx.compose.ui.window.WindowExceptionHandler
import androidx.compose.ui.window.WindowExceptionHandlerFactory
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.Alignment
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.droidhub.app.ui.ConfirmDialog
import dev.droidhub.app.ui.DroidHubApp
import dev.droidhub.app.ui.DroidHubTheme
import dev.droidhub.app.ui.LocalSystemAccent
import dev.droidhub.app.ui.LocalWindowShape
import dev.droidhub.app.ui.SetupController
import dev.droidhub.app.ui.SetupScreen
import dev.droidhub.app.ui.UninstallScreen
import dev.droidhub.app.ui.WindowChrome
import dev.droidhub.app.ui.WindowCornerRadius
import dev.droidhub.app.ui.t
import dev.droidhub.platform.HostOs
import dev.droidhub.services.DroidHub
import dev.droidhub.services.removeOwnData
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.awt.Dimension
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.system.exitProcess

/** How this run was asked for. The setup and the uninstaller are this same program, started with different arguments. */
data class LaunchArgs(
    val setup: Boolean = false,
    val uninstall: Boolean = false,
    /** No window: for deployment tools, and for checks that can't click. */
    val quiet: Boolean = false,
    val desktopShortcut: Boolean = false,
    val removeData: Boolean = false,
    /** This copy is the one made to run the uninstall from. */
    val staged: Boolean = false,
) {
    companion object {
        fun parse(args: Array<String>): LaunchArgs = LaunchArgs(
            setup = "--setup" in args,
            uninstall = "--uninstall" in args,
            quiet = "--quiet" in args,
            desktopShortcut = "--desktop-shortcut" in args,
            removeData = "--remove-data" in args,
            staged = "--staged" in args,
        )
    }
}

/** The folder of the packaged app this process runs from. Null when it isn't one, such as when run from Gradle. */
private fun packagedAppDir(): Path? = System.getProperty("jpackage.app-path")?.let { Path(it).parent }

private val appVersion: String get() = System.getProperty("droidhub.version") ?: "dev"

fun main(args: Array<String>) {
    val launch = LaunchArgs.parse(args)
    val lab = DroidHub()
    lab.ensureDirectories()
    // A packaged app has no console, so without this a crash leaves only a dialog with no way to find the cause.
    Thread.setDefaultUncaughtExceptionHandler { thread, error -> lab.log.error("Crash", "Uncaught on ${thread.name}", error) }
    when {
        launch.uninstall -> runUninstall(lab, launch)
        launch.setup -> runSetup(lab, launch)
        else -> runApp(lab)
    }
}

private fun runApp(lab: DroidHub) {
    lab.start()
    // Runs even on abrupt termination, so running emulators aren't orphaned.
    Runtime.getRuntime().addShutdownHook(Thread { runBlocking { runCatching { lab.shutdown() } } })
    application {
        var confirmExit by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val requestClose = { if (lab.devices.runningCount() > 0) confirmExit = true else exitApplication() }
        DroidHubWindow(lab, "DroidHub", DpSize(1360.dp, 880.dp), requestClose) { chrome, cornerRadius ->
            DroidHubApp(lab, chrome = chrome)
            if (confirmExit) {
                val settings by lab.settings.collectAsState()
                DroidHubTheme(settings.theme, settings.language, settings.themeColor) {
                    CompositionLocalProvider(LocalWindowShape provides RoundedCornerShape(cornerRadius)) {
                        ConfirmDialog(
                            t("実行中の端末があります", "Devices are still running"),
                            t("終了するとすべての端末を停止します。", "Exiting stops all running devices."),
                            t("停止して終了", "Stop and exit"),
                            destructive = true,
                            onConfirm = {
                                confirmExit = false
                                scope.launch {
                                    lab.shutdown()
                                    exitApplication()
                                }
                            },
                            onDismiss = { confirmExit = false },
                        )
                    }
                }
            }
        }
    }
}

/** Installs this very copy of the app, together with whatever tools are chosen. */
private fun runSetup(lab: DroidHub, launch: LaunchArgs) {
    val installer = lab.backend.appInstaller()
    val payload = packagedAppDir()
    if (launch.quiet) {
        // Without a window there's nobody to accept the SDK's terms, so only the app itself goes in. The app then
        // offers the tools at its first start, as it would after any install.
        val code = runCatching {
            runBlocking { requireNotNull(installer).install(requireNotNull(payload) { "Not a packaged app" }, appVersion, launch.desktopShortcut) { _, _ -> } }
        }.onFailure { lab.log.error("Setup", "Quiet install failed", it) }.fold({ 0 }, { 1 })
        exitProcess(code)
    }
    lab.startForSetup()
    application {
        val controller = remember { SetupController(lab, installer, payload, appVersion) }
        val close = {
            runBlocking { runCatching { lab.shutdown() } }
            exitApplication()
        }
        DroidHubWindow(lab, "DroidHub Setup", DpSize(740.dp, 620.dp), close, resizable = false) { chrome, _ ->
            SetupScreen(
                controller, chrome,
                onLaunch = {
                    runCatching { installer?.launchInstalled() }.onFailure { lab.log.error("Setup", "Couldn't start the app", it) }
                    close()
                },
                onClose = close,
            )
        }
    }
    exitProcess(0)
}

/**
 * Removes the installed app. A program can't delete the folder it runs from, so when started from there it first
 * copies itself elsewhere and hands over to that copy, which is removed once it ends.
 */
private fun runUninstall(lab: DroidHub, launch: LaunchArgs) {
    val installer = lab.backend.appInstaller() ?: exitProcess(1)
    val self = packagedAppDir()
    if (!launch.staged && self != null && self.toAbsolutePath().normalize() == installer.installDir.toAbsolutePath().normalize()) {
        val copy = installer.stageForUninstall()
        val forward = listOfNotNull(copy.toString(), "--uninstall", "--staged", "--quiet".takeIf { launch.quiet }, "--remove-data".takeIf { launch.removeData })
        ProcessBuilder(forward).directory(copy.parent.toFile()).start()
        exitProcess(0)
    }
    if (launch.quiet) {
        val code = runCatching {
            runBlocking { installer.uninstall() }
            if (launch.removeData) lab.removeOwnData()
        }.onFailure { lab.log.error("Setup", "Quiet uninstall failed", it) }.fold({ 0 }, { 1 })
        if (launch.staged && self != null) installer.removeAfterExit(self)
        exitProcess(code)
    }
    application {
        DroidHubWindow(lab, "Uninstall DroidHub", DpSize(680.dp, 500.dp), ::exitApplication, resizable = false) { chrome, _ ->
            UninstallScreen(lab, installer, chrome, onClose = ::exitApplication)
        }
    }
    if (launch.staged && self != null) installer.removeAfterExit(self)
    exitProcess(0)
}

/**
 * The app's own window frame, shared by the app, the setup and the uninstaller: its own title bar and rounded corners
 * on Windows and Linux, the system's on macOS, and any size a tiling window manager asks for.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ApplicationScope.DroidHubWindow(
    lab: DroidHub,
    title: String,
    size: DpSize,
    onCloseRequest: () -> Unit,
    /** False for the setup and the uninstaller: a fixed size, centred, which GlazeWM leaves floating. */
    resizable: Boolean = true,
    content: @Composable (WindowChrome, androidx.compose.ui.unit.Dp) -> Unit,
) {
    val os = lab.backend.host.os
    val loggingExceptions = remember {
        WindowExceptionHandlerFactory { window ->
            WindowExceptionHandler { error ->
                lab.log.error("Crash", "UI error", error)
                DefaultWindowExceptionHandlerFactory.exceptionHandler(window).onException(error)
            }
        }
    }
    val windowState = rememberWindowState(size = size, position = WindowPosition(Alignment.Center))
    CompositionLocalProvider(LocalWindowExceptionHandlerFactory provides loggingExceptions) {
        Window(
            onCloseRequest = onCloseRequest,
            state = windowState,
            title = title,
            resizable = resizable,
            // macOS keeps its native buttons over the app's own bar. Elsewhere the app draws the whole window.
            decoration = if (os == HostOs.MACOS) WindowDecoration.SystemDefault else WindowDecoration.Undecorated(resizerThickness = 6.dp),
            // Lets the app draw the window's rounded corners with smooth edges. A system-decorated window can't be.
            transparent = os != HostOs.MACOS,
        ) {
            LaunchedEffect(Unit) {
                // A tiling window manager may give the app any size, so nothing here refuses one.
                if (resizable) window.minimumSize = Dimension(1, 1)
                when (os) {
                    HostOs.WINDOWS -> WindowsFrame.install(window, resizable) { lab.log.warn("Window", "Couldn't set up the window frame: ${it.message}") }
                    HostOs.MACOS -> window.rootPane.apply {
                        putClientProperty("apple.awt.fullWindowContent", true)
                        putClientProperty("apple.awt.transparentTitleBar", true)
                        putClientProperty("apple.awt.windowTitleVisible", false)
                    }
                    HostOs.LINUX -> Unit
                }
            }
            val maximized = windowState.placement == WindowPlacement.Maximized || windowState.placement == WindowPlacement.Fullscreen
            val cornerRadius = if (os == HostOs.MACOS || maximized) 0.dp else WindowCornerRadius
            val chrome = WindowChrome(
                cornerRadius = cornerRadius,
                ownButtons = os != HostOs.MACOS,
                // Lines the app's icon up with the navigation's icons below it, clear of the rounded corner.
                leadingInset = if (os == HostOs.MACOS) 76.dp else 32.dp,
                isMaximized = windowState.placement == WindowPlacement.Maximized,
                resizable = resizable,
                onMinimize = { windowState.isMinimized = true },
                onToggleMaximize = {
                    if (resizable) windowState.placement = if (windowState.placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized
                },
                onClose = onCloseRequest,
                dragArea = if (os == HostOs.WINDOWS) ({ it() }) else ({ inner -> WindowDraggableArea(content = inner) }),
                startSystemDrag = if (os == HostOs.WINDOWS) ({ WindowsFrame.startSystemMove(window) }) else null,
            )
            // Read once per window: the OS's accent colour, for a theme set to follow it.
            val accent = remember { lab.backend.accentColor() }
            CompositionLocalProvider(LocalSystemAccent provides accent) { content(chrome, cornerRadius) }
        }
    }
}
