package dev.droidhub.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Subject
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.droidhub.adb.AdbDevice
import dev.droidhub.adb.AdbValidation
import dev.droidhub.adb.DeviceDetails
import androidx.compose.material.icons.automirrored.outlined.ScreenShare
import dev.droidhub.adb.InstalledApk
import dev.droidhub.adb.listPackageFiles
import androidx.compose.ui.text.font.FontWeight
import dev.droidhub.adb.LogEntry
import dev.droidhub.adb.LogFilter
import dev.droidhub.adb.LogLevel
import dev.droidhub.services.DroidHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files

enum class AdbTab(val ja: String, val en: String, val icon: ImageVector) {
    INFO("端末情報", "Device info", Icons.Outlined.Info),
    APPS("アプリ / APK", "Apps / APK", Icons.Outlined.Apps),
    SHELL("シェル", "Shell", Icons.Outlined.Terminal),
    LOGCAT("Logcat", "Logcat", Icons.Outlined.Subject),
    SCREEN("スクリーンショット", "Screenshot", Icons.Outlined.CameraAlt),
}

@Composable
fun AdbPage(lab: DroidHub) {
    val state by lab.adb.state.collectAsState()
    val scope = rememberCoroutineScope()
    val ui = LocalAppUi.current
    // Another page can open a device straight on a tab, such as a device card's "show screen".
    var selected by remember { mutableStateOf(ui.adbFocus?.first) }
    var tab by remember { mutableStateOf(ui.adbFocus?.second ?: AdbTab.INFO) }
    LaunchedEffect(Unit) { ui.adbFocus = null }

    // Follow the list: pick the first device and drop a selection that disconnected.
    val online = state.devices.filter { it.isOnline }
    LaunchedEffect(online.map { it.serial }) {
        if (selected == null || online.none { it.serial == selected }) selected = online.firstOrNull()?.serial
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader(t("ADB とデバッグ", "ADB & Debugging"), state.path?.toString() ?: t("adb が見つかりません。設定から Platform-Tools をインストールしてください。", "adb not found. Install Platform-Tools from Settings.")) {
            state.version?.let { Pill(it) }
            AnimatedContent(state.serverRunning, transitionSpec = { AppMotion.pageChange() }, label = "adbServer") { running ->
                if (running) {
                    OutlinedAction(t("サーバー停止", "Stop server"), Icons.Outlined.Stop) { scope.launch { lab.adb.stopServer() } }
                } else {
                    PrimaryAction(t("サーバー起動", "Start server"), Icons.Outlined.PlayArrow, enabled = state.path != null) { scope.launch { lab.adb.startServer() } }
                }
            }
        }
        TwoPane(
            first = { paneModifier -> DevicePane(lab, selected, paneModifier) { selected = it } },
            second = { paneModifier ->
                Surface(paneModifier, color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
                    Column {
                        ToolTabs(tab) { tab = it }
                        AnimatedContent(tab, Modifier.weight(1f), transitionSpec = { AppMotion.pageChange() }, label = "adbTab") { current ->
                            Box(Modifier.fillMaxSize().padding(16.dp)) {
                                val serial = selected
                                if (serial == null && current != AdbTab.LOGCAT) {
                                    EmptyState(Icons.Outlined.PhoneAndroid, t("端末を選択してください", "Select a device"), t("起動中の端末は自動で一覧に表示されます", "Running devices appear automatically"))
                                } else when (current) {
                                    AdbTab.INFO -> InfoTab(lab, serial!!)
                                    AdbTab.APPS -> AppsTab(lab, serial!!)
                                    AdbTab.SHELL -> ShellTab(lab, serial!!)
                                    AdbTab.LOGCAT -> LogcatTab(lab, serial)
                                    AdbTab.SCREEN -> ScreenshotTab(lab, serial!!)
                                }
                            }
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun ToolTabs(tab: AdbTab, onSelect: (AdbTab) -> Unit) {
    val strings = LocalStrings.current
    BoxWithConstraints {
        // With little room, each tab keeps its icon and says the rest on hover.
        val labels = maxWidth >= 520.dp
        PrimaryTabRow(selectedTabIndex = tab.ordinal, containerColor = Color.Transparent, divider = {}) {
            AdbTab.entries.forEach { item ->
                val label = strings.t(item.ja, item.en)
                HoverTip(label) {
                    Tab(
                        tab == item,
                        { onSelect(item) },
                        text = if (labels) ({ Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }) else null,
                        icon = { Icon(item.icon, label) },
                    )
                }
            }
        }
    }
}

/** Device list beside the tools, or above them when the window is too narrow for both side by side. */
@Composable
private fun TwoPane(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gutter = sideGutter(maxWidth)
        val narrow = maxWidth < 760.dp
        Box(Modifier.fillMaxSize().padding(start = gutter, end = gutter, bottom = 20.dp)) {
            if (narrow) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    first(Modifier.fillMaxWidth().weight(0.45f))
                    second(Modifier.fillMaxWidth().weight(0.55f))
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    first(Modifier.width(300.dp).fillMaxHeight())
                    second(Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }
}

@Composable
private fun DevicePane(lab: DroidHub, selected: String?, modifier: Modifier, onSelect: (String) -> Unit) {
    val state by lab.adb.state.collectAsState()
    val scope = rememberCoroutineScope()
    val notify = LocalNotifier.current
    var hostPort by remember { mutableStateOf("") }
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            StatusLine(state.serverRunning, if (state.serverRunning) t("サーバー稼働中", "Server running") else t("サーバー停止中", "Server stopped"))
            Text(t("接続端末", "Devices") + " (${state.devices.size})", style = MaterialTheme.typography.titleMediumEmphasized)
            state.devices.forEachIndexed { index, device ->
                DeviceRow(device, device.serial == selected, index == 0, index == state.devices.lastIndex) { if (device.isOnline) onSelect(device.serial) }
            }
            if (state.devices.isEmpty()) {
                Text(
                    if (state.serverRunning) t("端末は検出されていません", "No devices detected") else t("サーバーを起動すると検出します", "Start the server to detect devices"),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(t("TCP/IP 接続", "TCP/IP connection"), style = MaterialTheme.typography.titleSmallEmphasized)
            SearchField(hostPort, { hostPort = it }, "127.0.0.1:5555", Modifier.fillMaxWidth(), icon = Icons.Outlined.Link)
            val valid = AdbValidation.isHostPort(hostPort.trim())
            WrapRow {
                TonalAction(t("接続", "Connect"), Icons.Outlined.Link, enabled = valid) {
                    scope.launch {
                        notify(lab.adbClient.connect(hostPort.trim()).combined.trim())
                        lab.adb.refresh()
                    }
                }
                OutlinedAction(t("切断", "Disconnect"), Icons.Outlined.LinkOff, enabled = valid) {
                    scope.launch {
                        notify(lab.adbClient.disconnect(hostPort.trim()).combined.trim())
                        lab.adb.refresh()
                    }
                }
            }
        }
    }
}

/** Part of a segmented list: only the group's outer corners are fully rounded, as in the catalog. */
private fun segmentShape(first: Boolean, last: Boolean) = RoundedCornerShape(
    topStart = if (first) 20.dp else 6.dp, topEnd = if (first) 20.dp else 6.dp,
    bottomStart = if (last) 20.dp else 6.dp, bottomEnd = if (last) 20.dp else 6.dp,
)

@Composable
private fun DeviceRow(device: AdbDevice, selected: Boolean, first: Boolean, last: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val color by animateColorAsState(if (selected) scheme.secondaryContainer else scheme.surfaceContainerHigh, AppMotion.gentleFade(), label = "adbDevice")
    Surface(onClick = onClick, color = color, shape = segmentShape(first, last), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            ShapedIcon(
                Icons.Outlined.PhoneAndroid, size = 36.dp, shape = MaterialShapes.Cookie6Sided.toShape(),
                container = if (selected) scheme.primary else scheme.surfaceContainerHighest,
                content = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(device.model ?: device.serial, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(device.serial + " · " + device.state, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Shown while something is on its way, in the app's expressive style. */
@Composable
private fun Loading() {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(48.dp)) }
}

@Composable
private fun InfoTab(lab: DroidHub, serial: String) {
    var details by remember(serial) { mutableStateOf<DeviceDetails?>(null) }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(serial, tick) { details = runCatching { lab.adbClient.details(serial) }.getOrNull() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        InsetPanel(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(serial, Modifier.weight(1f), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconAction(Icons.Outlined.Refresh, t("更新", "Refresh")) { tick++ }
            }
            AnimatedContent(details, transitionSpec = { fadeIn(AppMotion.gentleFade()) togetherWith fadeOut(AppMotion.quickFade()) }, label = "adbDetails") { d ->
                if (d == null) Loading()
                else Column {
                    InfoRow(t("Android バージョン", "Android version"), d.androidVersion)
                    InfoRow("API Level", d.apiLevel)
                    InfoRow("ABI", d.abi)
                    InfoRow(t("メーカー", "Manufacturer"), d.manufacturer)
                    InfoRow(t("モデル", "Model"), d.model)
                    InfoRow(t("ビルド", "Build"), d.buildId)
                    InfoRow(t("フィンガープリント", "Fingerprint"), d.fingerprint, mono = true)
                    InfoRow(t("画面サイズ", "Display"), d.displaySize)
                    InfoRow(t("画面密度", "Density"), d.density)
                    InfoRow(t("起動完了", "Boot complete"), if (d.bootCompleted) t("はい", "Yes") else t("いいえ", "No"))
                }
            }
        }
    }
}

@Composable
private fun AppsTab(lab: DroidHub, serial: String) {
    val scope = rememberCoroutineScope()
    val notify = LocalNotifier.current
    val strings = LocalStrings.current
    var packages by remember(serial) { mutableStateOf<List<InstalledApk>?>(null) }
    var includeSystem by remember { mutableStateOf(false) }
    var tick by remember { mutableStateOf(0) }
    var installing by remember { mutableStateOf(false) }
    var uninstalling by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("") }
    val icons = remember(lab) { AppIconCache(lab) }
    // Names arrive with the icons, so filtering can match what's shown, not only the package.
    val labels = remember(serial) { androidx.compose.runtime.mutableStateMapOf<String, String>() }

    LaunchedEffect(serial, includeSystem, tick) {
        packages = runCatching { lab.adbClient.listPackageFiles(serial, includeSystem) }.getOrElse { emptyList() }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            PrimaryAction(t("APK をインストール", "Install APK"), Icons.Outlined.FileUpload, enabled = !installing) {
                FileDialogs.pickFile(strings.t("APK を選択", "Choose an APK"), listOf("apk"))?.let { apk ->
                    installing = true
                    scope.launch {
                        val r = runCatching { lab.adbClient.install(serial, apk) }
                        val message = r.fold({ it.combined.trim().lines().lastOrNull().orEmpty() }, { it.message.orEmpty() })
                        notify(message)
                        installing = false
                        tick++
                    }
                }
            }
            AnimatedVisibility(installing, enter = scaleIn(AppMotion.pop()) + fadeIn(AppMotion.quickFade()), exit = scaleOut(AppMotion.quickFade()) + fadeOut(AppMotion.quickFade())) {
                LoadingIndicator(Modifier.size(36.dp))
            }
            FilterChip(includeSystem, { includeSystem = !includeSystem }, { Text(t("システムアプリも表示", "Show system apps")) })
            SearchField(filter, { filter = it }, t("アプリ名やパッケージ名で絞り込み", "Filter by name or package"), Modifier.weight(1f).widthIn(min = 200.dp), icon = Icons.Outlined.FilterList)
            IconAction(Icons.Outlined.Refresh, t("更新", "Refresh")) { tick++ }
        }
        val list = packages
        if (list == null) Loading()
        else {
            val state = rememberLazyListState()
            val query = filter.trim()
            val shown = list.filter { it.packageName.contains(query, ignoreCase = true) || labels[it.packageName]?.contains(query, ignoreCase = true) == true }
            Box(Modifier.fillMaxSize()) {
                if (shown.isEmpty()) {
                    EmptyState(Icons.Outlined.Apps, t("表示するアプリがありません", "No apps to show"))
                }
                LazyColumn(state = state, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp), contentPadding = PaddingValues(end = 12.dp)) {
                    itemsIndexed(shown, key = { _, it -> it.packageName }) { index, apk ->
                        val pkg = apk.packageName
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = segmentShape(index == 0, index == shown.lastIndex),
                            modifier = Modifier.fillMaxWidth().animateItem(),
                        ) {
                            Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                AppIcon(icons, serial, apk) { label -> if (label != null) labels[pkg] = label }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    labels[pkg]?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                    Text(pkg, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconAction(Icons.Outlined.PlayArrow, t("起動", "Launch")) {
                                    scope.launch { notify(lab.adbClient.launchApp(serial, pkg).combined.trim().lines().lastOrNull().orEmpty()) }
                                }
                                IconAction(Icons.Outlined.DeleteOutline, t("アンインストール", "Uninstall")) { uninstalling = pkg }
                            }
                        }
                    }
                }
                ListScrollbar(state)
            }
        }
    }
    uninstalling?.let { pkg ->
        ConfirmDialog(
            t("アプリをアンインストールしますか？", "Uninstall this app?"),
            pkg + "\n" + t("アプリのデータも削除されます。", "Its data will also be removed."),
            t("アンインストール", "Uninstall"),
            destructive = true,
            onConfirm = {
                uninstalling = null
                scope.launch {
                    notify(lab.adbClient.uninstall(serial, pkg).combined.trim())
                    tick++
                }
            },
            onDismiss = { uninstalling = null },
        )
    }
}

/** Monospaced output, on the darkest step so that it reads as a separate place. */
@Composable
private fun OutputPanel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerLowest, shape = MaterialTheme.shapes.medium) { content() }
}

@Composable
private fun ShellTab(lab: DroidHub, serial: String) {
    val scope = rememberCoroutineScope()
    val notify = LocalNotifier.current
    val strings = LocalStrings.current
    var command by remember { mutableStateOf("") }
    var output by remember(serial) { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            SearchField(
                command, { command = it },
                "getprop ro.build.version.release",
                Modifier.weight(1f).widthIn(min = 220.dp),
                icon = Icons.Outlined.Terminal,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            )
            PrimaryAction(t("実行", "Run"), Icons.Outlined.PlayArrow, enabled = !running && command.isNotBlank()) {
                running = true
                val sent = command
                scope.launch {
                    val r = lab.adbClient.shell(serial, sent)
                    output += "\$ $sent\n${r.combined}\n" + (if (r.timedOut) "[timed out]\n" else "")
                    running = false
                    scroll.animateScrollTo(scroll.maxValue)
                }
            }
            IconAction(Icons.Outlined.ContentCopy, t("コピー", "Copy")) {
                if (!copyToClipboard(output)) notify(strings.t("クリップボードを別のアプリが使用中のため、コピーできませんでした", "Another app is using the clipboard, so nothing was copied"))
            }
            IconAction(Icons.Outlined.DeleteSweep, t("クリア", "Clear")) { output = "" }
        }
        Text(
            t("端末内のシェルで実行します（このPCでは実行されません）", "Runs in the device's shell, not on this PC"),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutputPanel(Modifier.fillMaxSize()) {
            SelectionContainer {
                Text(output, Modifier.fillMaxSize().verticalScroll(scroll).padding(14.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun LogcatTab(lab: DroidHub, serial: String?) {
    val running by lab.logcat.serial.collectAsState()
    val revision by lab.logcat.revision.collectAsState()
    val scope = rememberCoroutineScope()
    val notify = LocalNotifier.current
    val strings = LocalStrings.current
    var minLevel by remember { mutableStateOf(LogLevel.VERBOSE) }
    var keyword by remember { mutableStateOf("") }
    var process by remember { mutableStateOf("") }
    var pids by remember { mutableStateOf<Set<String>?>(null) }
    var autoScroll by remember { mutableStateOf(true) }
    var visible by remember { mutableStateOf<List<LogEntry>>(emptyList()) }
    val listState = rememberLazyListState()

    val filter = LogFilter(minLevel, keyword.trim(), pids)

    // Process names map to PIDs on the device; re-resolved periodically because PIDs change when apps restart.
    LaunchedEffect(process, running) {
        val name = process.trim()
        pids = when {
            name.isEmpty() -> null
            name.all(Char::isDigit) -> setOf(name)
            running != null -> lab.adbClient.pidsOf(running!!, name)
            else -> null
        }
    }
    LaunchedEffect(revision, filter) {
        visible = withContext(Dispatchers.Default) { lab.logcat.visible(filter).takeLast(5000) }
        if (autoScroll && visible.isNotEmpty()) listState.scrollToItem(visible.lastIndex)
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            AnimatedContent(running != null, transitionSpec = { AppMotion.pageChange() }, label = "logcatRun") { isRunning ->
                if (isRunning) {
                    OutlinedAction(t("停止", "Stop"), Icons.Outlined.Stop) { lab.logcat.stop() }
                } else {
                    PrimaryAction(t("開始", "Start"), Icons.Outlined.PlayArrow, enabled = serial != null) {
                        runCatching { lab.logcat.start(serial!!) }.onFailure { notify(it.message ?: "Error") }
                    }
                }
            }
            SearchField(keyword, { keyword = it }, t("キーワード", "Keyword"), Modifier.weight(1f).widthIn(min = 160.dp), icon = Icons.Outlined.Search)
            SearchField(process, { process = it }, t("プロセス名 / PID", "Process / PID"), Modifier.width(210.dp), icon = Icons.Outlined.FilterList)
            IconAction(Icons.Outlined.ContentCopy, t("コピー", "Copy")) {
                val copied = copyToClipboard(visible.joinToString("\n") { it.raw })
                notify(if (copied) strings.t("コピーしました", "Copied") else strings.t("クリップボードを別のアプリが使用中のため、コピーできませんでした", "Another app is using the clipboard, so nothing was copied"))
            }
            IconAction(Icons.Outlined.Save, t("保存", "Save")) {
                FileDialogs.saveFile(strings.t("ログを保存", "Save log"), "logcat.txt")?.let { file ->
                    scope.launch(Dispatchers.IO) { runCatching { lab.logcat.save(file, filter) }.onFailure { notify(it.message ?: "Error") } }
                }
            }
            IconAction(Icons.Outlined.DeleteSweep, t("クリア", "Clear")) { scope.launch { lab.logcat.clear() } }
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            LogLevel.entries.forEach { level ->
                HoverTip(level.name.lowercase().replaceFirstChar(Char::uppercase) + t(" 以上を表示", " and above")) {
                    FilterChip(minLevel == level, { minLevel = level }, { Text(level.code.toString()) })
                }
            }
            Spacer(Modifier.weight(1f))
            FilterChip(autoScroll, { autoScroll = !autoScroll }, { Text(t("自動スクロール", "Auto-scroll")) })
            Pill("${visible.size}")
        }
        OutputPanel(Modifier.fillMaxSize()) {
            Box {
                SelectionContainer {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 14.dp, end = 18.dp, top = 12.dp, bottom = 12.dp)) {
                        items(visible, key = { it.sequence }) { LogRow(it) }
                    }
                }
                ListScrollbar(listState)
            }
        }
    }
}

@Composable
private fun LogRow(entry: LogEntry) {
    val scheme = MaterialTheme.colorScheme
    val color = when (entry.level) {
        LogLevel.ERROR, LogLevel.FATAL -> scheme.error
        LogLevel.WARN -> LocalExtended.current.warning
        LogLevel.INFO -> scheme.onSurface
        else -> scheme.onSurfaceVariant
    }
    Text(
        "${entry.timestamp} ${entry.pid.padStart(5)} ${entry.level.code} ${entry.tag}: ${entry.message}",
        style = MaterialTheme.typography.labelSmall,
        fontFamily = FontFamily.Monospace,
        color = color,
    )
}

@Composable
private fun ScreenshotTab(lab: DroidHub, serial: String) {
    val scope = rememberCoroutineScope()
    val notify = LocalNotifier.current
    val strings = LocalStrings.current
    var bitmap by remember(serial) { mutableStateOf<ImageBitmap?>(null) }
    var data by remember(serial) { mutableStateOf<ByteArray?>(null) }
    var busy by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PrimaryAction(t("取得", "Capture"), Icons.Outlined.CameraAlt, enabled = !busy) {
                busy = true
                scope.launch {
                    try {
                        val png = lab.adbClient.screenshotPng(serial)
                        data = png
                        bitmap = withContext(Dispatchers.Default) { org.jetbrains.skia.Image.makeFromEncoded(png).toComposeImageBitmap() }
                    } catch (e: Exception) {
                        notify(e.message ?: "Error")
                    } finally {
                        busy = false
                    }
                }
            }
            OutlinedAction(t("保存", "Save"), Icons.Outlined.Save, enabled = data != null) {
                val png = data
                val target = FileDialogs.saveFile(strings.t("スクリーンショットを保存", "Save screenshot"), "screenshot.png")
                if (png != null && target != null) {
                    scope.launch(Dispatchers.IO) { runCatching { Files.write(target, png) }.onFailure { notify(it.message ?: "Error") } }
                }
            }
            AnimatedVisibility(busy, enter = scaleIn(AppMotion.pop()) + fadeIn(AppMotion.quickFade()), exit = scaleOut(AppMotion.quickFade()) + fadeOut(AppMotion.quickFade())) {
                LoadingIndicator(Modifier.size(36.dp))
            }
        }
        OutputPanel(Modifier.fillMaxSize()) {
            AnimatedContent(bitmap, transitionSpec = { AppMotion.pageChange() }, label = "screenshot") { image ->
                if (image != null) {
                    Image(image, t("端末のスクリーンショット", "Device screenshot"), Modifier.fillMaxSize().padding(12.dp), contentScale = ContentScale.Fit)
                } else {
                    EmptyState(Icons.Outlined.CameraAlt, t("まだ取得していません", "Nothing captured yet"), t("「取得」で端末の画面を表示します", "Capture shows the device's screen here"))
                }
            }
        }
    }
}
