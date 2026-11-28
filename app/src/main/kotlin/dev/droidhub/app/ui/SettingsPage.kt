package dev.droidhub.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.selection.selectable
import dev.droidhub.model.AppSettings
import dev.droidhub.model.EmulatorDisplay
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.droidhub.catalog.SdkToolPackage
import dev.droidhub.model.AppLanguage
import dev.droidhub.model.EngineKind
import dev.droidhub.model.ReleaseChannel
import dev.droidhub.model.Revisions
import dev.droidhub.model.StoragePaths
import dev.droidhub.model.ThemeMode
import dev.droidhub.services.DroidHub
import dev.droidhub.services.SetupItem
import kotlinx.coroutines.launch
import java.nio.file.Path
import kotlin.io.path.Path

@Composable
fun SettingsPage(lab: DroidHub) {
    val settings by lab.settings.collectAsState()
    val engines by lab.devices.engineStatus.collectAsState()
    val catalog by lab.catalog.collectAsState()
    val scope = rememberCoroutineScope()
    val strings = LocalStrings.current
    val installTool = rememberToolInstaller(lab)

    Column(Modifier.fillMaxSize()) {
        PageHeader(t("設定", "Settings"), "${lab.backend.host.label} · DroidHub ${System.getProperty("droidhub.version") ?: "dev"}")
        ScrollPage {
            val ui = LocalAppUi.current
            SectionCard(t("初期設定", "First-start setup")) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        t("言語・見た目・エミュレーターの表示・保存先を、最初に起動したときの画面で順に選び直せます。", "Go through language, look, emulator display and storage again, on the screens from the first start."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TonalAction(t("初期設定をやり直す", "Run the setup again"), Icons.Outlined.Tune) { ui.initialSetup = true }
                }
            }

            SectionCard(t("外観", "Appearance")) {
                TermLabel(t("テーマ", "Theme"))
                Segmented(ThemeMode.entries, settings.theme, { mode ->
                    when (mode) {
                        ThemeMode.SYSTEM -> strings.t("OS に追従", "Follow OS")
                        ThemeMode.LIGHT -> strings.t("ライト", "Light")
                        ThemeMode.DARK -> strings.t("ダーク", "Dark")
                    }
                }) { mode -> lab.updateSettings { it.copy(theme = mode) } }
                TermLabel(t("テーマカラー", "Theme colour"), t("選んだ色から、Material の方法で明るさの違う配色一式を作ります。", "A whole set of colours is made from the one chosen, the way Material does it."))
                ThemeColorPicker(settings.themeColor) { color -> lab.updateSettings { it.copy(themeColor = color) } }
                TermLabel(t("言語", "Language"))
                Segmented(AppLanguage.entries, settings.language, { lang ->
                    when (lang) {
                        AppLanguage.SYSTEM -> strings.t("OS に追従", "Follow OS")
                        AppLanguage.JA -> "日本語"
                        AppLanguage.EN -> "English"
                    }
                }) { lang -> lab.updateSettings { it.copy(language = lang) } }
            }

            SectionCard(t("Android Emulator の表示", "Where the Android Emulator shows a device")) {
                Segmented(EmulatorDisplay.entries, settings.emulatorDisplay, { mode ->
                    when (mode) {
                        EmulatorDisplay.EMBEDDED -> strings.t("DroidHub の中に表示", "Inside DroidHub")
                        EmulatorDisplay.WINDOW -> strings.t("別のウィンドウ（従来どおり）", "Its own window (as before)")
                    }
                }) { mode -> lab.updateSettings { it.copy(emulatorDisplay = mode) } }
                EmulatorDisplayWarning()
                Text(
                    when (settings.emulatorDisplay) {
                        EmulatorDisplay.EMBEDDED -> t(
                            "エミュレーターのウィンドウを出さずに起動し、右側の画面パネルに表示します。操作もパネルから行います。次に起動した端末から適用されます。",
                            "The emulator starts without its own window, and the device shows in the screen panel on the right, where you also use it. It applies from the next device you start.",
                        )
                        EmulatorDisplay.WINDOW -> t(
                            "エミュレーターが自分のウィンドウで表示します。右側の画面パネルにも同じ画面を映せます。",
                            "The emulator shows the device in its own window. The screen panel on the right can show it too.",
                        )
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SectionCard("QEMU", action = {
                IconAction(Icons.Outlined.Refresh, t("再検出", "Detect again"), onClick = { lab.qemuSetup.refresh() })
            }) {
                QemuSetupPanel(lab)
            }

            ToolsCard(lab, catalog.snapshot.tools, installTool, engines[EngineKind.GOOGLE_EMULATOR]?.version) {
                scope.launch { lab.devices.refreshEngines() }
            }

            SectionCard(t("保存先", "Storage")) {
                lab.pathWarnings().forEach { Banner(BannerKind.WARNING, strings.t(it.ja, it.en)) }
                val s = settings.storage
                fun set(change: (StoragePaths) -> StoragePaths) = lab.updateSettings { it.copy(storage = change(it.storage)) }
                PathRow(lab, "Android SDK", lab.paths.sdk, s.androidSdk, showUsage = true) { v -> set { it.copy(androidSdk = v) } }
                // Tools are moved with their files, rather than only pointed elsewhere, so nothing is left behind.
                val qemuState by lab.qemuSetup.state.collectAsState()
                ToolLocationRow(lab, "Android Emulator", SetupItem.EMULATOR, engines[EngineKind.GOOGLE_EMULATOR]?.available == true)
                ToolLocationRow(lab, "Android SDK Platform-Tools", SetupItem.PLATFORM_TOOLS, lab.paths.toolDir("platform-tools").resolve(lab.backend.executableName("adb")).toFile().exists())
                ToolLocationRow(lab, "QEMU", SetupItem.QEMU, qemuState.installed)
                PathRow(lab, t("Android イメージ", "Android images"), lab.paths.images, s.images, showUsage = true) { v -> set { it.copy(images = v) } }
                PathRow(lab, t("仮想端末データ", "Device data"), lab.paths.devices, s.devices, showUsage = true) { v -> set { it.copy(devices = v) } }
                PathRow(lab, t("ダウンロード", "Downloads"), lab.paths.downloads, s.downloads, showUsage = true) { v -> set { it.copy(downloads = v) } }
                PathRow(lab, t("ログ", "Logs"), lab.paths.logs, s.logs, showUsage = true) { v -> set { it.copy(logs = v) } }
                Text(
                    t("Emulator・Platform-Tools・QEMU は「移動」でファイルごと移します。それ以外は保存先を変えても既存のファイルは移動しません。", "The Emulator, Platform-Tools and QEMU are moved with their files. For the others, changing a location doesn't move existing files."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                CleanupRow(lab)
            }

            SectionCard(t("ダウンロード", "Downloads")) {
                TermLabel(t("同時ダウンロード数", "Concurrent downloads"))
                Segmented((1..4).toList(), settings.maxConcurrentDownloads, { "$it" }) { n -> lab.updateSettings { it.copy(maxConcurrentDownloads = n) } }
            }

            SectionCard(t("カタログ", "Catalog")) {
                SwitchRow(t("プレビュー版を既定で表示", "Show previews by default"), null, settings.includePreviewChannels) { v -> lab.updateSettings { it.copy(includePreviewChannels = v) } }
                SwitchRow(t("このPCで動作しないイメージも既定で表示", "Show images that can't run on this PC by default"), null, settings.showUnsupportedImages) { v -> lab.updateSettings { it.copy(showUnsupportedImages = v) } }
            }

            val notes = lab.backend.notes()
            if (notes.isNotEmpty()) {
                SectionCard(lab.backend.host.os.label + t(" 固有の注意事項", " notes")) {
                    notes.forEach { Text("• " + strings.t(it.ja, it.en), style = MaterialTheme.typography.bodySmall) }
                }
            }

            SectionCard(t("診断", "Diagnostics")) {
                WrapRow {
                    OutlinedAction(t("ログフォルダーを開く", "Open logs folder")) { lab.backend.openInFileManager(lab.paths.logs) }
                    OutlinedAction(t("設定フォルダーを開く", "Open config folder")) { lab.backend.openInFileManager(lab.paths.config) }
                }
            }

            SectionCard(t("クレジット", "Credits")) {
                Text(PLATFORM_LOGO_CREDIT, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(ANDROID_ROBOT_CREDIT, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Android is a trademark of Google LLC. DroidHub is not affiliated with or endorsed by Google.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    "Screen mirroring uses the scrcpy server by Genymobile (Apache License 2.0), downloaded from its official GitHub release when first used, " +
                        "and FFmpeg (LGPL v3, https://ffmpeg.org) through JavaCPP Presets by Bytedeco (Apache License 2.0). " +
                        "Theme colours are made with Material Color Utilities (Apache License 2.0) as ported by MaterialKolor (MIT). " +
                        "Emulator screens come through the Android Emulator's own gRPC service, using grpc-java (Apache License 2.0). " +
                        "Foldable device definitions are taken from AOSP's sdklib device definitions (Apache License 2.0).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** What each way of showing the emulator is like, as a warning, since the newer one isn't as settled yet. */
@Composable
internal fun EmulatorDisplayWarning() {
    Banner(
        BannerKind.WARNING,
        t("「DroidHub の中に表示」は不安定なことがあります", "\"Inside DroidHub\" can be unstable"),
        detail = t(
            "DroidHub の中に表示すると、ウィンドウが増えずにすっきり使えます。ただし新しい方式のため、表示や操作が止まることがあります。安定して使いたいときは「別のウィンドウ（従来どおり）」を選んでください。エミュレーター本来の表示なので安定しています。",
            "Showing devices inside DroidHub keeps things tidy, with no extra windows. It's the newer way, though, and the picture or input can stop now and then. For steady use, choose \"Its own window (as before)\": that's the emulator's own display, and it's stable.",
        ),
    )
}

/**
 * Swatches for DroidHub's own palette, the OS's accent colour where there is one, the presets, and any "#RRGGBB".
 * The chosen one turns from a circle into a cookie with a check, the way the app's other icons show a state.
 */
@Composable
internal fun ThemeColorPicker(current: String?, onChange: (String?) -> Unit) {
    val accent = LocalSystemAccent.current
    val custom = parseHexColor(current)?.takeIf { _ -> ThemeSeeds.none { it.first.equals(current, ignoreCase = true) } }
    var text by remember(current) { mutableStateOf(if (custom != null) current.orEmpty() else "") }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Swatch(0x006C51, t("DroidHub（既定）", "DroidHub (default)"), current == null) { onChange(null) }
        if (accent != null) Swatch(accent, t("OS のアクセントカラー", "The OS's accent colour"), current == AppSettings.SYSTEM_ACCENT, Icons.Outlined.Computer) { onChange(AppSettings.SYSTEM_ACCENT) }
        ThemeSeeds.forEach { (hex, rgb) -> Swatch(rgb, hex, current.equals(hex, ignoreCase = true)) { onChange(hex) } }
        if (custom != null) Swatch(custom, current.orEmpty(), true) {}
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            text, { text = it.take(7) },
            label = { Text(t("カスタム（#RRGGBB）", "Custom (#RRGGBB)")) },
            singleLine = true,
            isError = text.isNotBlank() && parseHexColor(text) == null,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.width(220.dp),
        )
        TonalAction(t("適用", "Apply"), enabled = parseHexColor(text) != null) {
            onChange("#" + "%06X".format(parseHexColor(text)))
        }
    }
}

@Composable
private fun Swatch(rgb: Int, label: String, selected: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    val color = Color(0xFF000000.toInt() or rgb)
    val onColor = if (color.luminance() > 0.4f) Color.Black else Color.White
    HoverTip(label) {
        Box(
            Modifier.clip(MaterialTheme.shapes.medium)
                .selectable(selected, role = Role.RadioButton, onClick = onClick)
                .semantics(mergeDescendants = true) { contentDescription = label }
                .padding(2.dp),
        ) {
            MorphingIcon(
                if (selected) Icons.Outlined.Check else icon,
                if (selected) MaterialShapes.Cookie9Sided else MaterialShapes.Circle,
                color, onColor, size = 40.dp,
            )
        }
    }
}

@Composable
internal fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                label = { Text(label(option), maxLines = 1) },
            )
        }
    }
}

@Composable
private fun ToolsCard(
    lab: DroidHub,
    tools: List<SdkToolPackage>,
    install: (SdkToolPackage) -> Unit,
    emulatorVersion: String?,
    refresh: () -> Unit,
) {
    val adb by lab.adb.state.collectAsState()
    SectionCard(t("Android SDK ツール", "Android SDK tools"), action = {
        IconAction(Icons.Outlined.Refresh, t("再検出", "Detect again"), onClick = refresh)
    }) {
        val transfers = rememberTransfers(lab)
        fun latest(path: String) = tools.filter { it.path == path && it.channel == ReleaseChannel.STABLE }.firstOrNull()
        ToolRow("Android Emulator", emulatorVersion, latest("emulator"), install,
            if (latest("emulator")?.archive == null && tools.isNotEmpty()) t("このOS/CPU向けは配布されていません", "Not published for this OS/CPU") else null)
        transfers.openForTool("emulator")?.let { TransferCard(lab, it) }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        ToolRow("Android SDK Platform-Tools (adb)", adb.version?.substringBefore('-'), latest("platform-tools"), install, null)
        transfers.openForTool("platform-tools")?.let { TransferCard(lab, it) }
    }
}

@Composable
private fun ToolRow(name: String, installed: String?, latest: SdkToolPackage?, install: (SdkToolPackage) -> Unit, note: String?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            val older = if (installed != null && latest != null) Revisions.isOlder(installed, latest.revision) else null
            Text(
                t("インストール済み: ", "Installed: ") + (installed ?: t("なし", "None")) + " · " + t("最新: ", "Latest: ") + (latest?.revision ?: "—") +
                    if (older == false) t("（最新版です）", " (up to date)") else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
        if (latest?.archive != null) {
            val older = installed?.let { Revisions.isOlder(it, latest.revision) }
            TonalAction(
                when {
                    installed == null -> t("インストール", "Install")
                    older == true -> t("更新", "Update")
                    older == false -> t("再インストール", "Reinstall")
                    else -> t("再インストール / 更新", "Reinstall / update")
                },
            ) { install(latest) }
        }
    }
}

@Composable
private fun ToolLocationRow(lab: DroidHub, label: String, item: SetupItem, installed: Boolean) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (!installed) Pill(t("未インストール", "Not installed"))
            else FolderUsageLabel(lab, remember(installed) { lab.toolMover.currentLocation(item) })
        }
        ToolLocation(lab, item, installed)
    }
}

/**
 * One storage location. [showUsage] tells what the folder itself takes up, as Settings does; otherwise it tells the free
 * space on its drive, which is what matters while choosing one.
 */
@Composable
internal fun PathRow(lab: DroidHub, label: String, effective: Path?, override: String?, showUsage: Boolean = false, onChange: (String?) -> Unit) {
    val strings = LocalStrings.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                if (override != null) Pill(t("カスタム", "Custom"))
                if (showUsage) {
                    FolderUsageLabel(lab, effective)
                } else {
                    effective?.let { lab.freeSpaceBytes(it) }?.let {
                        Text(t("空き ", "Free ") + formatBytes(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Text(effective?.toString() ?: t("未検出", "Not detected"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (override != null) TextButton(onClick = { onChange(null) }) { Text(t("既定に戻す", "Reset")) }
        IconAction(Icons.Outlined.FolderOpen, t("保存先を変更", "Change location")) {
            FileDialogs.pickDirectory(strings.t("フォルダーを選択", "Choose a folder"), effective ?: override?.let(::Path))?.let { onChange(it.toString()) }
        }
    }
}

/** Takes away DroidHub's own leftovers on request. The same runs by itself each time the app starts. */
@Composable
private fun CleanupRow(lab: DroidHub) {
    val scope = rememberCoroutineScope()
    val notify = LocalNotifier.current
    val strings = LocalStrings.current
    var running by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(t("不要なファイルの削除", "Clear leftovers"), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                t(
                    "中断したインストールやダウンロードの残り、14 日より前のログ、古いバージョンの部品を削除します。イメージ・端末・設定は削除しません。起動時にも自動で行います。",
                    "Removes what interrupted installs and downloads left, logs older than 14 days, and parts from earlier versions. Images, devices and settings stay. It also runs by itself at start.",
                ),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TonalAction(t("削除する", "Clear"), Icons.Outlined.CleaningServices, enabled = !running) {
            running = true
            scope.launch {
                val result = runCatching { lab.cleanUp() }.getOrNull()
                running = false
                notify(
                    if (result == null || result.items == 0) strings.t("削除できる不要なファイルはありませんでした", "There was nothing to clear")
                    else strings.t("${formatBytes(result.bytes)} を空けました（${result.items} 件）", "Freed ${formatBytes(result.bytes)} (${result.items} items)"),
                )
            }
        }
    }
}

/** What [folder] takes up, worked out in the background: a big SDK takes a moment to add up. */
@Composable
internal fun FolderUsageLabel(lab: DroidHub, folder: Path?) {
    folder ?: return
    val used by produceState<Long?>(null, folder) { value = lab.folderSizeBytes(folder) }
    Text(
        used?.let { t("使用 ", "Used ") + formatBytes(it) } ?: t("使用量を計算中…", "Adding up…"),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun SwitchRow(label: String, detail: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(value, onChange)
    }
}
