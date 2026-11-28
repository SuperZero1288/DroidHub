package dev.droidhub.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.RowScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.PriorityHigh
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import dev.droidhub.platform.AppInstaller
import dev.droidhub.platform.AppStillRunningException
import dev.droidhub.platform.ProcessInUse
import dev.droidhub.services.DroidHub
import dev.droidhub.services.ItemState
import dev.droidhub.services.RunPhase
import dev.droidhub.services.SetupItem
import dev.droidhub.services.ownDataFolders
import dev.droidhub.services.removeOwnData
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The app's frame without its navigation: the same title bar, sheet, theme, dialogs and notices, for the windows that
 * aren't the app itself.
 */
@Composable
fun AppFrame(
    lab: DroidHub,
    chrome: WindowChrome?,
    title: @Composable () -> String,
    /** Actions under the sheet, on the window's own colour, so the sheet's rounded edge is the boundary between them. */
    footer: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val settings by lab.settings.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val dialogs = remember { DialogHost() }
    DroidHubTheme(settings.theme, settings.language, settings.themeColor) {
        val windowShape = remember(chrome?.cornerRadius) { chrome?.cornerRadius?.takeIf { it.value > 0f }?.let { RoundedCornerShape(it) } ?: RectangleShape }
        CompositionLocalProvider(
            LocalNotifier provides { message -> scope.launch { snackbar.showSnackbar(message, withDismissAction = true) } },
            LocalWindowShape provides windowShape,
            LocalDialogHost provides dialogs,
        ) {
            Scaffold(
                modifier = Modifier.clip(windowShape),
                snackbarHost = { SnackbarHost(snackbar) },
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(Modifier.fillMaxSize()) {
                    chrome?.let { AppTitleBar(it, title()) }
                    Surface(
                        Modifier.weight(1f).fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = if (footer != null) 0.dp else 8.dp, top = if (chrome != null) 0.dp else 8.dp),
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(WindowCornerRadius - 8.dp),
                    ) { content() }
                    footer?.let {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            content = it,
                        )
                    }
                }
                dialogs.Dialogs()
            }
        }
    }
}

private enum class SetupPage { CHOOSE, DONE }

/** The setup window: everything it can install, as cards in a grid, and one button that does the rest. */
@Composable
fun SetupScreen(controller: SetupController, chrome: WindowChrome?, onLaunch: () -> Unit, onClose: () -> Unit) {
    val lab = controller.lab
    val statuses = rememberSetupStatuses(controller)
    val runs by controller.runner.runs.collectAsState()
    val busy = runs.values.any { it.phase == RunPhase.RUNNING || it.phase == RunPhase.WAITING }
    var page by remember { mutableStateOf(SetupPage.CHOOSE) }
    var forward by remember { mutableStateOf(true) }
    var confirmCancel by remember { mutableStateOf(false) }
    var showLicense by remember { mutableStateOf(false) }
    var runningCopies by remember { mutableStateOf<List<ProcessInUse>>(emptyList()) }

    // A finished run that went entirely well moves on to the end. One with a failure stays, with the card showing why.
    LaunchedEffect(busy, runs) {
        if (!busy && runs.isNotEmpty() && runs.values.all { it.phase == RunPhase.DONE }) {
            forward = true
            page = SetupPage.DONE
            lab.updateSettings { it.copy(toolSetupOffered = true) }
        }
    }
    // The app can't be replaced while it runs, so that's said before anything starts, and checked again as it changes.
    LaunchedEffect(controller.installer) {
        while (true) {
            runningCopies = controller.installer?.runningCopies().orEmpty()
            delay(2_000)
        }
    }
    val chosen = controller.chosen(statuses)

    AppFrame(
        lab, chrome, { t("DroidHub セットアップ", "DroidHub Setup") },
        footer = {
            AnimatedContent(page, Modifier.fillMaxWidth(), transitionSpec = { fadeIn(AppMotion.effects()) togetherWith fadeOut(AppMotion.fastEffects()) }, label = "setupFooter") { current ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    when (current) {
                        SetupPage.CHOOSE -> {
                            TextButton(onClick = { if (busy) confirmCancel = true else onClose() }) { Text(if (busy) t("中止", "Cancel") else t("閉じる", "Close")) }
                            Spacer(Modifier.weight(1f))
                            val blocked = runningCopies.isNotEmpty() && SetupItem.APP in chosen
                            // An older DroidHub is updated by this button. It never starts that older copy instead,
                            // which would then be running and stand in the way of the update.
                            val update = chosen == listOf(SetupItem.APP) && controller.updatesApp(statuses)
                            MainButton(
                                busy = busy,
                                label = when {
                                    update -> t("DroidHub を更新", "Update DroidHub")
                                    chosen.isNotEmpty() -> t("インストール", "Install") + "（${chosen.size}）"
                                    controller.app != null -> t("DroidHub を起動", "Start DroidHub")
                                    else -> t("閉じる", "Close")
                                },
                                icon = when {
                                    update -> Icons.Outlined.SystemUpdateAlt
                                    chosen.isNotEmpty() -> Icons.Outlined.Download
                                    else -> Icons.Outlined.RocketLaunch
                                },
                                enabled = !blocked,
                            ) {
                                when {
                                    chosen.isNotEmpty() -> controller.start(chosen, statuses)
                                    controller.app != null -> onLaunch()
                                    else -> onClose()
                                }
                            }
                        }
                        SetupPage.DONE -> {
                            TextButton(onClick = { forward = false; controller.runner.runs.value.keys.forEach(controller.runner::forget); page = SetupPage.CHOOSE }) { Text(t("一覧に戻る", "Back to the list")) }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = onClose) { Text(t("閉じる", "Close")) }
                            if (controller.app != null) PrimaryAction(t("DroidHub を起動", "Start DroidHub"), Icons.Outlined.RocketLaunch, onClick = onLaunch)
                        }
                    }
                }
            }
        },
    ) {
        AnimatedContent(page, transitionSpec = { AppMotion.sharedAxis(forward) }, label = "setupPage") { current ->
            when (current) {
                SetupPage.CHOOSE -> Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Hero(
                        Icons.Outlined.Android, MaterialShapes.Sunny,
                        t("DroidHub をセットアップ", "Set up DroidHub"),
                        t("使うものを選んでください。入っているものは状態を、新しい版があるものは更新を表示します。", "Choose what to install. What's already here shows its state, and anything with a newer version offers the update."),
                        spinning = busy,
                    )
                    if (runningCopies.isNotEmpty() && controller.includesApp) {
                        Banner(
                            BannerKind.WARNING,
                            t("DroidHub が起動しています", "DroidHub is running"),
                            detail = t(
                                "起動中は置き換えられません。終了すると続けられます。端末が動いているときは、終了してよいか DroidHub が確認します。",
                                "It can't be replaced while it runs. Close it to go on. If devices are running, DroidHub asks before closing.",
                            ) + "\n" + runningCopies.joinToString("\n") { "${it.name}  ·  PID ${it.pid}" },
                            action = {
                                TonalAction(t("DroidHub を終了", "Close DroidHub")) {
                                    val copies = runningCopies
                                    lab.scope.launch(Dispatchers.IO) { controller.installer?.askToClose(copies) }
                                }
                            },
                        )
                    }
                    SetupItemList(controller, statuses)
                    if (controller.includesApp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CheckRow(controller.desktopShortcut, t("デスクトップにショートカットを作成", "Create a desktop shortcut"), enabled = !busy) { controller.desktopShortcut = it }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { showLicense = true }) { Text(t("ライセンス（Apache 2.0）", "License (Apache 2.0)")) }
                        }
                    }
                }
                SetupPage.DONE -> Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                ) {
                    Celebration()
                    Text(t("セットアップが完了しました", "Setup is complete"), style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
                    Text(
                        t("あとから追加や更新をするときは、DroidHub のダッシュボードからできます。", "To add or update things later, use DroidHub's Dashboard."),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    )
                    Column(Modifier.widthIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        runs.keys.forEachIndexed { i, item ->
                            Row(Modifier.staggeredEntrance(i + 2), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = LocalExtended.current.success)
                                Spacer(Modifier.width(8.dp))
                                Text(statuses.firstOrNull { it.item == item }?.let { s -> doneLabel(item, s.latestVersion ?: s.installedVersion) } ?: item.name, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }

        if (confirmCancel) {
            ConfirmDialog(
                t("セットアップを中止しますか？", "Cancel the setup?"),
                t("進行中のダウンロードを止めます。インストールが終わったものはそのまま残ります。", "Downloads in progress stop. Whatever has finished installing stays."),
                t("中止して閉じる", "Cancel and close"),
                destructive = true,
                onConfirm = { confirmCancel = false; onClose() },
                onDismiss = { confirmCancel = false },
            )
        }
        if (showLicense) {
            AppDialog(t("ライセンス", "License"), { showLicense = false }, maxWidth = 700.dp, actions = {
                TextButton(onClick = { showLicense = false }) { Text(t("閉じる", "Close")) }
            }) {
                Text(licenseText(), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

private enum class UninstallPage { READY, RUNNING, DONE }

/** Taking DroidHub off again. Data stays unless the user ticks it, and then only after a second, explicit confirmation. */
@Composable
fun UninstallScreen(lab: DroidHub, installer: AppInstaller, chrome: WindowChrome?, onClose: () -> Unit) {
    var page by remember { mutableStateOf(UninstallPage.READY) }
    var removeData by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var blocked by remember { mutableStateOf<List<ProcessInUse>>(emptyList()) }
    val folders = remember { lab.ownDataFolders() }
    val version = remember { installer.installed()?.version }

    fun run() {
        page = UninstallPage.RUNNING
        error = null
        lab.scope.launch {
            try {
                installer.uninstall()
                if (removeData) lab.removeOwnData()
                page = UninstallPage.DONE
            } catch (e: AppStillRunningException) {
                blocked = e.processes
                page = UninstallPage.READY
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
                page = UninstallPage.READY
            }
        }
    }

    AppFrame(
        lab, chrome, { t("DroidHub のアンインストール", "Uninstall DroidHub") },
        footer = {
            Spacer(Modifier.weight(1f))
            when (page) {
                UninstallPage.DONE -> PrimaryAction(t("閉じる", "Close"), onClick = onClose)
                else -> {
                    TextButton(onClick = onClose, enabled = page == UninstallPage.READY) { Text(t("キャンセル", "Cancel")) }
                    MainButton(page == UninstallPage.RUNNING, t("アンインストール", "Uninstall"), Icons.Outlined.DeleteOutline, enabled = true, destructive = true) {
                        if (removeData) confirm = true else run()
                    }
                }
            }
        },
    ) {
        AnimatedContent(page == UninstallPage.DONE, transitionSpec = { AppMotion.sharedAxis(forward = true) }, label = "uninstallPage") { done ->
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (!done) {
                    Hero(
                        Icons.Outlined.DeleteOutline, MaterialShapes.Pentagon,
                        t("DroidHub をアンインストール", "Uninstall DroidHub"),
                        (version?.let { "DroidHub $it · " } ?: "") + t("プログラム、スタートメニューとデスクトップのショートカット、Windows への登録を削除します。", "Removes the program, its Start menu and desktop shortcuts, and its registration with Windows."),
                        spinning = page == UninstallPage.RUNNING,
                    )
                    if (blocked.isNotEmpty()) {
                        Banner(BannerKind.WARNING, t("DroidHub が起動しています", "DroidHub is running"), detail = t("DroidHub を終了してから、もう一度お試しください。", "Close DroidHub, then try again.") + "\n" + blocked.joinToString("\n") { "${it.name}  ·  PID ${it.pid}" })
                    }
                    error?.let { Banner(BannerKind.ERROR, t("アンインストールできませんでした", "Couldn't uninstall"), detail = it) }
                    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
                        Column(Modifier.animateContentSize(AppMotion.settle()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            CheckRow(removeData, t("端末・イメージ・設定などのデータも削除する", "Also delete data such as devices, images and settings"), enabled = page == UninstallPage.READY) { removeData = it }
                            if (removeData) {
                                Text(folders.joinToString("\n"), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                Banner(BannerKind.WARNING, t("削除したデータは元に戻せません", "Deleted data can't be recovered"))
                            }
                            Text(
                                t("Android SDK（Android Emulator と Platform-Tools）と QEMU は、ほかのアプリも使うため削除しません。", "The Android SDK (Android Emulator and Platform-Tools) and QEMU stay, because other apps use them too."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Spacer(Modifier.height(24.dp))
                        Celebration()
                        Text(t("アンインストールしました", "DroidHub has been uninstalled"), style = MaterialTheme.typography.headlineSmallEmphasized)
                        Text(
                            if (removeData) t("データも削除しました。", "Its data was deleted too.") else t("データは残してあります。もう一度インストールすると、そのまま使えます。", "Its data was kept. Installing it again picks it up as it was."),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        if (confirm) {
            ConfirmDialog(
                t("データも削除しますか？", "Delete the data too?"),
                folders.joinToString("\n") + "\n\n" + t("作成した端末、ダウンロードしたイメージ、設定がすべて削除されます。元に戻せません。", "Every device you made, every image you downloaded and all settings are deleted. This can't be undone."),
                t("データも削除する", "Delete data too"),
                destructive = true,
                onConfirm = { confirm = false; run() },
                onDismiss = { confirm = false },
            )
        }
    }
}

/** The big shape at the top of a setup page. While work is under way it keeps turning slowly. */
@Composable
internal fun Hero(icon: ImageVector, polygon: RoundedPolygon, title: String, subtitle: String, spinning: Boolean) {
    val turn = rememberInfiniteTransition(label = "heroTurn")
    val angle by turn.animateFloat(0f, 360f, infiniteRepeatable(tween(9_000, easing = LinearEasing), RepeatMode.Restart), label = "heroAngle")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.graphicsLayer { rotationZ = if (spinning) angle else 0f }) {
            MorphingIcon(icon, polygon, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary, size = 56.dp)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmallEmphasized)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The end of a successful run: the shape grows from a small circle into a many-sided cookie, with a check that pops in. */
@Composable
internal fun Celebration() {
    var polygon by remember { mutableStateOf<RoundedPolygon>(MaterialShapes.Circle) }
    var icon by remember { mutableStateOf(Icons.Outlined.PriorityHigh) }
    val scale = remember { Animatable(0.4f) }
    LaunchedEffect(Unit) {
        launch { scale.animateTo(1f, AppMotion.slowSpatial()) }
        delay(120)
        polygon = MaterialShapes.Cookie12Sided
        icon = Icons.Outlined.Check
    }
    Box(Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value }) {
        MorphingIcon(icon, polygon, LocalExtended.current.successContainer, LocalExtended.current.onSuccessContainer, size = 96.dp)
    }
}

/** A checkbox whose whole line, label included, toggles it. */
@Composable
private fun CheckRow(checked: Boolean, label: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.clip(MaterialTheme.shapes.small).toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange).padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(12.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

/** The page's main button. While its work runs, it turns into a loading indicator with a label, keeping its place. */
@Composable
private fun MainButton(busy: Boolean, label: String, icon: ImageVector, enabled: Boolean, destructive: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        enabled = enabled && !busy,
        shapes = ButtonDefaults.shapes(),
        colors = if (destructive) ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError) else ButtonDefaults.buttonColors(),
        modifier = Modifier.animateContentSize(AppMotion.spatial()),
    ) {
        AnimatedContent(busy, transitionSpec = { AppMotion.sharedAxis(forward = targetState) }, label = "mainButton") { working ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (working) {
                    LoadingIndicator(Modifier.size(22.dp), color = scheme.onSurface)
                    Spacer(Modifier.width(8.dp))
                    Text(t("処理中…", "Working…"))
                } else {
                    Icon(icon, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(label, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun doneLabel(item: SetupItem, version: String?): String {
    val name = when (item) {
        SetupItem.APP -> "DroidHub"
        SetupItem.EMULATOR -> "Android Emulator"
        SetupItem.PLATFORM_TOOLS -> "Android SDK Platform-Tools"
        SetupItem.QEMU -> "QEMU"
    }
    return name + (version?.let { " $it" } ?: "")
}

private fun licenseText(): String =
    Thread.currentThread().contextClassLoader?.getResourceAsStream("droidhub/LICENSE")?.use { it.readBytes().toString(Charsets.UTF_8) }
        ?: "Apache License, Version 2.0 — https://www.apache.org/licenses/LICENSE-2.0"

/** The same rows inside the app, for the SDK's tools and QEMU. Offered once at first start, and from the Dashboard. */
@Composable
fun ToolSetupDialog(controller: SetupController, onClose: () -> Unit) {
    val statuses = rememberSetupStatuses(controller)
    val runs by controller.runner.runs.collectAsState()
    val busy = runs.values.any { it.phase == RunPhase.RUNNING || it.phase == RunPhase.WAITING }
    val chosen = controller.chosen(statuses)
    AppDialog(
        t("ツールのセットアップ", "Set up tools"),
        onClose,
        maxWidth = 760.dp,
        subtitle = t("端末を動かすためのツールです。入っているものは状態を、新しい版があるものは更新を表示します。", "Tools that run devices. What's already here shows its state, and anything with a newer version offers the update."),
        actions = {
            TextButton(onClick = onClose) { Text(if (chosen.isEmpty() || busy) t("閉じる", "Close") else t("あとで", "Later")) }
            if (chosen.isNotEmpty() || busy) {
                MainButton(busy, t("インストール", "Install") + "（${chosen.size}）", Icons.Outlined.Download, enabled = chosen.isNotEmpty()) {
                    controller.start(chosen, statuses)
                }
            }
        },
    ) {
        SetupItemList(controller, statuses)
        if (statuses.any { it.state == ItemState.CHECKING }) {
            Text(t("最新の版を確認しています…", "Checking for the latest versions…"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
