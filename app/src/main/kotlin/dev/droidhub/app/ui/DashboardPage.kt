package dev.droidhub.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.droidhub.catalog.SdkToolPackage
import dev.droidhub.catalog.emulatorMeeting
import dev.droidhub.download.isActive
import dev.droidhub.engine.EngineStatus
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.EngineKind
import dev.droidhub.model.Revisions
import dev.droidhub.platform.QemuSetupAction
import dev.droidhub.services.DroidHub
import dev.droidhub.services.QemuSetupPhase
import dev.droidhub.services.QemuSetupState
import dev.droidhub.services.Transfer
import dev.droidhub.services.toolTag
import kotlinx.coroutines.launch

@Composable
fun DashboardPage(lab: DroidHub, navigate: (Page) -> Unit) {
    val devices by lab.devices.devices.collectAsState()
    val runtime by lab.devices.runtime.collectAsState()
    val installed by lab.images.installed.collectAsState()
    val tasks by lab.downloads.tasks.collectAsState()
    val engines by lab.devices.engineStatus.collectAsState()
    val adb by lab.adb.state.collectAsState()
    val settings by lab.settings.collectAsState()
    val strings = LocalStrings.current
    val ui = LocalAppUi.current

    Column(Modifier.fillMaxSize()) {
        PageHeader(t("ダッシュボード", "Dashboard"), "${lab.backend.host.label} — " + t("仮想端末とツールの現在の状態", "Current state of your devices and tools"))
        ScrollPage {
            if (!settings.onboardingDismissed) {
                GettingStartedCard(
                    engineReady = engines[EngineKind.GOOGLE_EMULATOR]?.available == true,
                    hasImage = installed.isNotEmpty(),
                    hasDevice = devices.any { !it.external },
                    onCreate = { ui.createRequest = CreateDeviceRequest() },
                    onCatalog = { navigate(Page.CATALOG) },
                    onDismiss = { lab.updateSettings { it.copy(onboardingDismissed = true) } },
                )
            }
            engines.values.filter { it.accelerator?.usable == false }.forEach { status ->
                val a = status.accelerator!!
                Banner(
                    BannerKind.WARNING,
                    t("ハードウェア仮想化支援を利用できません", "Hardware virtualization is unavailable") + " (${status.kind.label()})",
                    detail = strings.t(a.remedyJa ?: a.detail, a.remedyEn ?: a.detail),
                )
            }

            BoxWithConstraints {
                val running = runtime.values.count { it.state == DeviceRunState.RUNNING || it.state == DeviceRunState.BOOTING || it.state == DeviceRunState.STARTING }
                val tiles: List<@Composable (Modifier) -> Unit> = listOf(
                    { m -> StatTile(t("仮想端末", "Devices"), "${devices.size}", Icons.Outlined.PhoneAndroid, m) },
                    { m -> StatTile(t("実行中", "Running"), "$running", Icons.Outlined.PlayArrow, m) },
                    { m -> StatTile(t("インストール済みイメージ", "Installed images"), "${installed.size}", Icons.Outlined.Inventory2, m) },
                    { m -> StatTile(t("進行中のダウンロード", "Active downloads"), "${tasks.count { it.state.isActive }}", Icons.Outlined.Download, m) },
                )
                // The tiles arrive one after another, left to right, as the page opens.
                if (maxWidth > 720.dp) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { tiles.forEachIndexed { i, tile -> tile(Modifier.weight(1f).staggeredEntrance(i)) } }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        tiles.chunked(2).forEachIndexed { r, row -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { row.forEachIndexed { c, tile -> tile(Modifier.weight(1f).staggeredEntrance(r * 2 + c)) } } }
                    }
                }
            }

            BoxWithConstraints {
                val twoColumns = maxWidth > 860.dp
                val left: @Composable (Modifier) -> Unit = { m ->
                    Column(m, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        QuickStartCard(lab, devices, runtime.mapValues { it.value.state }, navigate)
                        VersionDistributionCard(devices)
                    }
                }
                val right: @Composable (Modifier) -> Unit = { m ->
                    Column(m, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        EnginesCard(lab, engines, navigate)
                        SectionCard(t("ADB 接続", "ADB connection"), action = {
                            TextButton(onClick = { navigate(Page.ADB) }) { Text(t("開く", "Open")) }
                        }) {
                            StatusLine(
                                adb.path != null && adb.serverRunning,
                                when {
                                    adb.path == null -> t("adb が見つかりません", "adb not found")
                                    adb.serverRunning -> t("サーバー稼働中", "Server running") + (adb.version?.let { " · $it" } ?: "")
                                    else -> t("サーバー停止中", "Server stopped") + (adb.version?.let { " · $it" } ?: "")
                                },
                            )
                            Text(
                                t("接続中の端末: ", "Connected devices: ") + adb.devices.count { it.isOnline },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        DownloadsSummaryCard(lab, navigate)
                    }
                }
                if (twoColumns) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        left(Modifier.weight(1.3f).staggeredEntrance(4))
                        right(Modifier.weight(1f).staggeredEntrance(5))
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        left(Modifier.fillMaxWidth().staggeredEntrance(4))
                        right(Modifier.fillMaxWidth().staggeredEntrance(5))
                    }
                }
            }
        }
    }
}

private fun EngineKind.label() = when (this) {
    EngineKind.GOOGLE_EMULATOR -> "Google Android Emulator"
    EngineKind.QEMU -> "QEMU"
}

/** The shortest route for someone new: three steps, of which only the middle one needs a decision. */
@Composable
private fun GettingStartedCard(
    engineReady: Boolean,
    hasImage: Boolean,
    hasDevice: Boolean,
    onCreate: () -> Unit,
    onCatalog: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(color = scheme.primaryContainer, contentColor = scheme.onPrimaryContainer, shape = MaterialTheme.shapes.extraLarge) {
        Column(Modifier.fillMaxWidth().padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (hasDevice) t("準備ができました", "You're all set") else t("最初の仮想端末を作りましょう", "Let's create your first virtual device"),
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                    )
                    Text(
                        t("必要なものは DroidHub が用意します。専門知識は要りません。", "DroidHub sets up what's needed. No special knowledge required."),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                TextButton(onClick = onDismiss) { Text(t("閉じる", "Dismiss")) }
            }
            BoxWithConstraints {
                val steps: List<@Composable (Modifier) -> Unit> = listOf(
                    { m -> StepTile("1", t("端末の種類を選ぶ", "Choose a device type"), t("迷ったら Phone", "If unsure, Phone"), hasDevice, m) },
                    { m -> StepTile("2", t("おすすめのイメージを使う", "Use the recommended image"), t("Google サービスの有無で選ぶだけ", "Just pick with or without Google services"), hasImage, m) },
                    { m -> StepTile("3", t("起動する", "Start it"), if (engineReady) t("Android Emulator は準備済み", "Android Emulator is ready") else t("必要なツールも一緒に導入", "Required tools are installed along with it"), false, m) },
                )
                if (maxWidth >= 640.dp) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { steps.forEach { it(Modifier.weight(1f)) } }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { steps.forEach { it(Modifier.fillMaxWidth()) } }
                }
            }
            WrapRow {
                PrimaryAction(t("端末を作成", "Create device"), Icons.Outlined.Add, onClick = onCreate)
                OutlinedAction(t("カタログを見る", "Browse catalog"), onClick = onCatalog)
            }
        }
    }
}

@Composable
private fun StepTile(number: String, title: String, detail: String, done: Boolean, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier, color = scheme.surfaceContainerLowest.copy(alpha = 0.72f), contentColor = scheme.onSurface, shape = MaterialTheme.shapes.medium) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(36.dp).clip(MaterialShapes.Cookie6Sided.toShape()).background(if (done) LocalExtended.current.success else scheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                if (done) Icon(Icons.Outlined.Check, t("完了", "Done"), Modifier.size(20.dp), tint = scheme.surface)
                else Text(number, color = scheme.onPrimary, style = MaterialTheme.typography.titleSmallEmphasized)
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun QuickStartCard(lab: DroidHub, devices: List<DeviceProfile>, states: Map<String, DeviceRunState>, navigate: (Page) -> Unit) {
    val scope = rememberCoroutineScope()
    val notify = LocalNotifier.current
    val strings = LocalStrings.current
    // 0L, not 0: these selectors may return any Comparable, and a Long compared with an Integer throws.
    val recent = devices.sortedWith(compareByDescending<DeviceProfile> { it.lastUsedAtMillis ?: 0L }.thenByDescending { it.createdAtMillis }).take(5)
    SectionCard(t("クイック起動 / 最近使用した端末", "Quick start / recent devices"), action = {
        TextButton(onClick = { navigate(Page.DEVICES) }) { Text(t("すべて表示", "View all")) }
    }) {
        if (recent.isEmpty()) {
            Text(t("端末はまだありません。", "No devices yet."), style = MaterialTheme.typography.bodyMedium)
        }
        recent.forEachIndexed { index, device ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val state = states[device.id] ?: DeviceRunState.STOPPED
            val active = state != DeviceRunState.STOPPED && state != DeviceRunState.FAILED
            Row(verticalAlignment = Alignment.CenterVertically) {
                device.image?.let {
                    ShapedIcon(it.categoryIcon(), size = 36.dp, shape = MaterialShapes.Square.toShape(), container = MaterialTheme.colorScheme.secondaryContainer, content = MaterialTheme.colorScheme.onSecondaryContainer)
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(device.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        imageSummary(device) + " · " + runStateLabel(state),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val startStop = if (active) t("停止", "Stop") else t("起動", "Start")
                HoverTip(startStop) {
                    FilledTonalIconButton(
                        onClick = {
                            scope.launch {
                                runCatching { if (active) lab.devices.stop(device) else lab.devices.start(device) }
                                    .onFailure { notify(it.userMessage(strings)) }
                            }
                        },
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        AnimatedContent(active, transitionSpec = { AppMotion.pageChange() }, label = "quickStart") { running ->
                            Icon(if (running) Icons.Outlined.Stop else Icons.Outlined.PlayArrow, startStop)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VersionDistributionCard(devices: List<DeviceProfile>) {
    SectionCard(t("Android バージョン別の端末数", "Devices by Android version")) {
        val unknown = t("不明", "Unknown")
        val counts = devices.groupingBy { it.image?.androidVersion ?: unknown }.eachCount().toList()
            .sortedByDescending { it.second }
        if (counts.isEmpty()) {
            Text("—", style = MaterialTheme.typography.bodyMedium)
        } else {
            val max = counts.maxOf { it.second }.toFloat()
            counts.forEach { (version, count) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(version, Modifier.width(72.dp), style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    Box(
                        Modifier.weight(1f).height(14.dp).clip(MaterialTheme.shapes.extraSmall)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    ) {
                        Box(
                            Modifier.fillMaxHeight().fillMaxWidth(count / max)
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                    Text("$count", Modifier.padding(start = 10.dp).width(24.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun EnginesCard(lab: DroidHub, engines: Map<EngineKind, EngineStatus>, navigate: (Page) -> Unit) {
    val strings = LocalStrings.current
    val qemu by lab.qemuSetup.state.collectAsState()
    val catalog by lab.catalog.collectAsState()
    val transfers = rememberTransfers(lab)
    val installTool = rememberToolInstaller(lab)
    val ui = LocalAppUi.current
    SectionCard(t("仮想化エンジン", "Virtualization engines"), action = {
        TextButton(onClick = { ui.toolSetup = true }) { Text(t("ツールのセットアップ", "Set up tools")) }
        TextButton(onClick = { navigate(Page.SETTINGS) }) { Text(t("設定", "Settings")) }
    }) {
        EngineKind.entries.forEach { kind ->
            val status = engines[kind]
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                StatusLine(status?.available == true, kind.label() + (status?.version?.let { " $it" } ?: ""))
                val detail = when {
                    status == null -> t("確認中…", "Checking…")
                    !status.available -> strings.t(status.messageJa ?: "", status.messageEn ?: "")
                    else -> status.accelerator?.let { a ->
                        (if (a.usable) t("支援: ", "Acceleration: ") else t("支援なし: ", "No acceleration: ")) + a.detail
                    }
                }
                detail?.let {
                    Text(
                        it,
                        Modifier.padding(start = 18.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val inset = Modifier.padding(start = 18.dp, top = 4.dp)
                when (kind) {
                    EngineKind.GOOGLE_EMULATOR -> EmulatorVersionState(
                        lab, status, catalog.snapshot.tools.emulatorMeeting(null), catalog.refreshing,
                        transfers.openForTool("emulator"), installTool, inset,
                    )
                    EngineKind.QEMU -> QemuVersionState(lab, status, qemu, navigate, inset)
                }
            }
        }
    }
}

/** The Android Emulator's place against what's published: install, update, or nothing to do. */
@Composable
private fun EmulatorVersionState(
    lab: DroidHub,
    status: EngineStatus?,
    latest: SdkToolPackage?,
    checking: Boolean,
    transfer: Transfer?,
    install: (SdkToolPackage) -> Unit,
    modifier: Modifier,
) {
    val version = status?.version
    when {
        transfer != null -> TransferCard(lab, transfer, modifier)
        status == null -> Unit
        latest == null -> VersionNote(if (checking) t("最新版を確認しています…", "Checking for the latest version…") else t("最新版を確認できません", "Couldn't check for the latest version"), modifier)
        !status.available -> TonalAction(t("Android Emulator をインストール", "Install Android Emulator"), Icons.Outlined.FileDownload, modifier) { install(latest) }
        version == null -> VersionNote(t("最新版か確認できません", "Couldn't tell whether this is the latest version"), modifier)
        Revisions.isOlder(version, latest.revision) == true -> TonalAction(t("${latest.revision} に更新", "Update to ${latest.revision}"), Icons.Outlined.SystemUpdateAlt, modifier) { install(latest) }
        else -> LatestInstalled(modifier)
    }
}

@Composable
private fun QemuVersionState(lab: DroidHub, status: EngineStatus?, qemu: QemuSetupState, navigate: (Page) -> Unit, modifier: Modifier) {
    val canRun = qemu.plan?.available == true
    when {
        qemu.busy || qemu.phase == QemuSetupPhase.FAILED -> QemuProgressCard(lab, qemu, modifier)
        status == null -> Unit
        !status.available && canRun -> TonalAction(t("QEMU をインストール", "Install QEMU"), Icons.Outlined.FileDownload, modifier) { lab.qemuSetup.start(QemuSetupAction.INSTALL) }
        !status.available -> TonalAction(t("設定で確認", "Open settings"), modifier = modifier) { navigate(Page.SETTINGS) }
        qemu.updateAvailable && canRun -> TonalAction(t("QEMU を更新", "Update QEMU"), Icons.Outlined.SystemUpdateAlt, modifier) { lab.qemuSetup.start(QemuSetupAction.UPDATE) }
        qemu.updateAvailable -> TonalAction(t("更新方法を設定で確認", "See how to update in Settings"), modifier = modifier) { navigate(Page.SETTINGS) }
        qemu.upToDate -> LatestInstalled(modifier)
        else -> VersionNote(t("最新版か確認できません", "Couldn't tell whether this is the latest version"), modifier)
    }
}

@Composable
private fun LatestInstalled(modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.CheckCircle, null, Modifier.size(16.dp), tint = LocalExtended.current.success)
        Text(t("最新版をインストール済み", "The latest version is installed"), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun VersionNote(text: String, modifier: Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DownloadsSummaryCard(lab: DroidHub, navigate: (Page) -> Unit) {
    val qemu by lab.qemuSetup.state.collectAsState()
    // The Emulator's own transfer is already on the engines card on this page.
    val open = rememberTransfers(lab).openForList(qemu).filterNot { it.task.tag == toolTag("emulator") }
    SectionCard(t("ダウンロード状況", "Downloads"), action = {
        TextButton(onClick = { navigate(Page.DOWNLOADS) }) { Text(t("開く", "Open")) }
    }) {
        if (open.isEmpty()) {
            Text(t("進行中のダウンロードはありません", "No active downloads"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        open.take(4).forEach { transfer -> key(transfer.task.id) { TransferCard(lab, transfer) } }
    }
}

/** Coloured dot plus text; colour is never the only signal because the text states the same fact. */
@Composable
fun StatusLine(ok: Boolean, text: String) {
    val dot by animateColorAsState(if (ok) LocalExtended.current.success else MaterialTheme.colorScheme.outline, AppMotion.gentleFade(), label = "statusDot")
    val scale by animateFloatAsState(if (ok) 1.2f else 1f, AppMotion.pop(), label = "statusDotScale")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(10.dp).scale(scale).clip(MaterialTheme.shapes.extraLarge).background(dot),
        )
        Text(text, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun imageSummary(device: DeviceProfile): String {
    val image = device.image
    val version = image?.androidVersion?.let { "Android $it" } ?: t("Android (不明)", "Android (unknown)")
    val api = image?.apiLabel?.let { " · API $it" }.orEmpty()
    val flavor = image?.let { " · " + (it.sdkTagDisplay?.ifBlank { null }?.takeIf { _ -> it.flavor == dev.droidhub.model.ImageFlavor.PLATFORM } ?: it.flavor.label) }.orEmpty()
    return version + api + flavor
}

@Composable
fun runStateLabel(state: DeviceRunState): String = when (state) {
    DeviceRunState.STOPPED -> t("停止中", "Stopped")
    DeviceRunState.STARTING -> t("起動処理中", "Starting")
    DeviceRunState.BOOTING -> t("Android 起動中", "Booting Android")
    DeviceRunState.RUNNING -> t("実行中", "Running")
    DeviceRunState.STOPPING -> t("停止処理中", "Stopping")
    DeviceRunState.FAILED -> t("起動失敗", "Failed")
}
