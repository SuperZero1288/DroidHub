package dev.droidhub.app.ui

import dev.droidhub.model.DeviceShape
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.DevicesFold
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.key
import dev.droidhub.adb.AdbDevice
import dev.droidhub.platform.HostOs
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Dangerous
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.droidhub.catalog.SdkToolPackage
import dev.droidhub.catalog.emulatorMeeting
import dev.droidhub.engine.EngineException
import dev.droidhub.engine.RunningState
import androidx.compose.material3.MaterialShapes
import androidx.compose.material.icons.automirrored.outlined.ScreenShare
import dev.droidhub.model.DeviceCategory
import dev.droidhub.model.DevicePresets
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.EngineKind
import dev.droidhub.model.SnapshotInfo
import dev.droidhub.platform.EmulatorProcess
import dev.droidhub.platform.EmulatorProcesses
import dev.droidhub.services.DeviceService
import dev.droidhub.services.DroidHub
import dev.droidhub.services.Transfer
import dev.droidhub.services.TransferPhase
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Failures an engine has diagnosed read in the user's language; anything else is shown as it is. */
fun Throwable.userMessage(strings: Strings): String =
    (this as? EngineException)?.diagnosis?.let { strings.t(it.titleJa, it.titleEn) } ?: message ?: "Error"

@Composable
fun DevicesPage(lab: DroidHub, navigate: (Page) -> Unit) {
    val devices by lab.devices.devices.collectAsState()
    val pending by lab.devices.pending.collectAsState()
    val creationError by lab.devices.creationError.collectAsState()
    val runtime by lab.devices.runtime.collectAsState()
    val notify = LocalNotifier.current
    val scope = rememberCoroutineScope()
    val strings = LocalStrings.current
    val ui = LocalAppUi.current

    var editing by remember { mutableStateOf<DeviceProfile?>(null) }
    var deleting by remember { mutableStateOf<DeviceProfile?>(null) }
    var duplicating by remember { mutableStateOf<DeviceProfile?>(null) }
    var snapshotsOf by remember { mutableStateOf<DeviceProfile?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var killing by remember { mutableStateOf<KillTarget?>(null) }
    val processes by lab.devices.emulatorProcesses.collectAsState()

    fun act(block: suspend () -> Unit) {
        scope.launch {
            runCatching { block() }.onFailure { notify(it.userMessage(strings)) }
        }
    }

    /** Asked for by the user, so the device may be shown: the screen panel beside every page shows it. */
    fun showScreen(serial: String) {
        ui.mirrorSerial = serial
        ui.mirrorPaused = false
        if (serial !in ui.mirrorAllowed) ui.mirrorAllowed += serial
        if (!lab.settings.value.screenPanelOpen) lab.updateSettings { it.copy(screenPanelOpen = true) }
    }

    // Only while this page is open. It's on the app's scope, so that the UI's frame clock doesn't have to keep running.
    DisposableEffect(lab) {
        val watcher = lab.scope.launch {
            while (isActive) {
                lab.devices.refreshEmulatorProcesses()
                delay(4_000)
            }
        }
        onDispose { watcher.cancel() }
    }
    val unlisted = EmulatorProcesses.unlisted(
        processes,
        devices.mapNotNull { it.avdName }.toSet(),
        anyListedActive = devices.any { device -> runtime[device.id]?.state.let { it != null && it != DeviceRunState.STOPPED && it != DeviceRunState.FAILED } },
    )

    Column(Modifier.fillMaxSize()) {
        PageHeader(t("マイデバイス", "My Devices"), t("つないだ実機と、作成した仮想端末の管理", "Your connected phones and the virtual devices you made")) {
            OutlinedAction(t("バックアップから復元", "Restore backup"), Icons.Outlined.Restore) {
                FileDialogs.pickFile(strings.t("バックアップを選択", "Choose a backup"), listOf("zip"))?.let { file ->
                    act {
                        val restored = lab.devices.restore(file)
                        notify(strings.t("復元しました: ", "Restored: ") + restored.name)
                    }
                }
            }
            PrimaryAction(t("端末を作成", "Create device"), Icons.Outlined.Add) { ui.createRequest = CreateDeviceRequest() }
        }
        ScrollPage {
            // Real phones and tablets come first, as adb sees them; the virtual devices follow after a gap.
            val adb by lab.adb.state.collectAsState()
            val physical = adb.devices.filter { it.isPhysical }
            if (physical.isNotEmpty()) {
                GroupHeader(t("実機", "Phones and tablets"), physical.size)
                physical.forEach { device ->
                    key(device.serial) {
                        PhysicalDeviceCard(
                            device,
                            onMirror = { showScreen(device.serial) },
                            onOpenAdb = {
                                ui.adbFocus = device.serial to AdbTab.INFO
                                navigate(Page.ADB)
                            },
                        )
                    }
                }
                Spacer(Modifier.height(20.dp))
                GroupHeader(t("仮想端末", "Virtual devices"), devices.size + pending.size)
            }
            busy?.let { Banner(BannerKind.INFO, it, action = { LoadingIndicator(Modifier.size(28.dp)) }) }
            creationError?.let { message ->
                Banner(
                    BannerKind.ERROR,
                    t("端末を作成できませんでした", "The device couldn't be created"),
                    detail = message,
                    action = { TextButton(onClick = { lab.devices.dismissCreationError() }) { Text(t("閉じる", "Dismiss")) } },
                )
            }
            if (unlisted.named.isNotEmpty()) {
                Banner(
                    BannerKind.WARNING,
                    t("一覧にないエミュレーターが動いています", "An emulator not in this list is running"),
                    detail = unlisted.named.joinToString("\n") { processLabel(it) },
                    action = { DangerAction(t("強制終了", "Force quit"), Icons.Outlined.Dangerous) { killing = KillTarget(null, unlisted.named) } },
                )
            }
            if (unlisted.unidentified.isNotEmpty()) {
                Banner(
                    BannerKind.WARNING,
                    t("どの端末か確認できないエミュレーターが動いています", "An emulator is running that couldn't be identified"),
                    detail = unlisted.unidentified.joinToString("\n") { processLabel(it) } + "\n" +
                        t("この一覧の端末かもしれません。強制終了する前に確認してください。", "It might be a device in this list. Check before force quitting it."),
                    action = { DangerAction(t("強制終了", "Force quit"), Icons.Outlined.Dangerous) { killing = KillTarget(null, unlisted.unidentified) } },
                )
            }
            pending.forEach { device -> PendingCard(lab, device) }
            if (devices.isEmpty() && pending.isEmpty()) {
                EmptyState(
                    Icons.Outlined.PhoneAndroid,
                    t("端末はまだありません", "No devices yet"),
                    t("おすすめの設定で、すぐに最初の端末を作成できます。", "Create your first device right away with the recommended settings."),
                    action = {
                        WrapRow {
                            PrimaryAction(t("端末を作成", "Create device"), Icons.Outlined.Add) { ui.createRequest = CreateDeviceRequest() }
                            OutlinedAction(t("カタログを見る", "Browse catalog")) { navigate(Page.CATALOG) }
                        }
                    },
                )
            }
            devices.forEachIndexed { index, device ->
                androidx.compose.runtime.key(device.id) { DeviceCard(
                    lab,
                    device,
                    runtime[device.id],
                    processes.filter { it.avdName != null && it.avdName == device.avdName },
                    onStart = { act { lab.devices.start(device) } },
                    onStop = { act { lab.devices.stop(device) } },
                    onForceQuit = { list -> killing = KillTarget(device, list) },
                    onMirror = ::showScreen,
                    onLowerMemory = {
                        act {
                            lab.devices.updateSettings(device.copy(ramMb = DevicePresets.OLD_ANDROID_RAM_MB))
                            notify(strings.t("RAM を ${DevicePresets.OLD_ANDROID_RAM_MB} MB に変更しました: ", "RAM changed to ${DevicePresets.OLD_ANDROID_RAM_MB} MB: ") + device.name)
                        }
                    },
                    onRestart = { act { lab.devices.restart(device) } },
                    onEdit = { editing = device },
                    onDuplicate = { duplicating = device },
                    onDelete = { deleting = device },
                    onSnapshots = { snapshotsOf = device },
                    onBackup = {
                        act {
                            busy = strings.t("バックアップ中: ", "Backing up: ") + device.name
                            try {
                                val zip = lab.devices.backup(device)
                                notify(strings.t("バックアップを作成しました: ", "Backup created: ") + zip)
                            } finally {
                                busy = null
                            }
                        }
                    },
                    modifier = Modifier.staggeredEntrance(index),
                ) }
            }
        }
    }

    editing?.let { device -> EditDeviceDialog(lab, device) { editing = null } }
    deleting?.let { device ->
        ConfirmDialog(
            t("端末を削除しますか？", "Delete this device?"),
            device.name + "\n" + t("端末内のデータ、インストールしたアプリ、スナップショットはすべて削除され、元に戻せません。", "All data, installed apps and snapshots on it will be permanently removed."),
            t("削除", "Delete"),
            destructive = true,
            onConfirm = {
                deleting = null
                act { lab.devices.delete(device) }
            },
            onDismiss = { deleting = null },
        )
    }
    duplicating?.let { device ->
        var name by remember(device.id) { mutableStateOf(device.name + " Copy") }
        AppDialog(
            t("端末を複製", "Duplicate device"),
            { duplicating = null },
            maxWidth = 480.dp,
            actions = {
                TextButton(onClick = { duplicating = null }) { Text(t("キャンセル", "Cancel")) }
                PrimaryAction(t("複製", "Duplicate"), enabled = name.isNotBlank()) {
                    duplicating = null
                    act {
                        busy = strings.t("複製中: ", "Duplicating: ") + device.name
                        try { lab.devices.duplicate(device, name) } finally { busy = null }
                    }
                }
            },
        ) {
            OutlinedTextField(name, { name = it }, label = { Text(t("新しい端末名", "New device name")) }, singleLine = true, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth())
        }
    }
    snapshotsOf?.let { device -> SnapshotsDialog(lab, device, runtime[device.id]) { snapshotsOf = null } }
    killing?.let { target ->
        ConfirmDialog(
            t("エミュレーターを強制終了しますか？", "Force quit the emulator?"),
            listOfNotNull(target.device?.name).plus(target.processes.map { processLabel(it) }).joinToString("\n") + "\n\n" + t(
                "応答しない場合のための操作です。終了の処理をせずに止めるので、保存していないデータは失われ、端末のディスクが破損することもあります。",
                "This is for when it stops responding. It stops at once without shutting down, so unsaved data is lost and the device's disk could be damaged.",
            ),
            t("強制終了", "Force quit"),
            destructive = true,
            onConfirm = {
                killing = null
                act {
                    val survivors = target.device?.let { lab.devices.forceKill(it) } ?: lab.devices.forceKill(target.processes)
                    notify(
                        if (survivors.isEmpty()) strings.t("強制終了しました", "Force quit done")
                        else strings.t("終了できませんでした（PID ", "Couldn't end it (PID ") + survivors.joinToString(", ") +
                            strings.t("）。Windows の再起動が必要な場合があります", "). The computer may need restarting"),
                    )
                }
            },
            onDismiss = { killing = null },
        )
    }
}

/** What the force quit prompt is about: a device, or emulators that aren't any device's. */
private class KillTarget(val device: DeviceProfile?, val processes: List<EmulatorProcess>)

private fun processLabel(process: EmulatorProcess): String =
    process.name + "  ·  PID " + process.pid + (process.avdName?.let { "  ·  $it" }.orEmpty())

@Composable
private fun DangerAction(text: String, icon: ImageVector? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.error),
        border = BorderStroke(1.dp, scheme.error),
    ) {
        icon?.let { Icon(it, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
        Text(text, maxLines = 1)
    }
}

/** A device the user already asked for, shown while its image downloads so it doesn't seem to have vanished. */
@Composable
private fun PendingCard(lab: DroidHub, device: DeviceProfile) {
    val transfer = rememberTransfers(lab).lastOrNull { it.task.tag == device.imageId }
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ShapedIcon(deviceIcon(device))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(device.name, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    t("イメージの準備ができると自動で作成します", "It's created automatically when the image is ready"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconAction(Icons.Outlined.Close, t("取りやめる", "Cancel"), onClick = { lab.devices.cancelPending(device) })
        }
        if (transfer != null && transfer.phase.isOpen) TransferCard(lab, transfer) else LinearWavyProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
private fun DeviceCard(
    lab: DroidHub,
    device: DeviceProfile,
    run: RunningState?,
    processes: List<EmulatorProcess>,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onForceQuit: (List<EmulatorProcess>) -> Unit,
    onLowerMemory: () -> Unit,
    onMirror: (String) -> Unit,
    onRestart: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onSnapshots: () -> Unit,
    onBackup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalStrings.current
    val settings by lab.settings.collectAsState()
    val state = run?.state ?: DeviceRunState.STOPPED
    val active = state != DeviceRunState.STOPPED && state != DeviceRunState.FAILED
    var showLog by remember(device.id) { mutableStateOf(false) }
    var showSpecs by remember(device.id) { mutableStateOf(false) }
    val specsArrow by animateFloatAsState(if (showSpecs) 180f else 0f, AppMotion.pop(), label = "specsArrow")
    val scheme = MaterialTheme.colorScheme
    // Still running but not what DroidHub is following, such as after the app itself was closed by force.
    val stray = !active && processes.isNotEmpty()

    SectionCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The outline follows the device: a cookie at rest, a flower while it starts or stops, a sun once it runs,
            // and a burst when it failed.
            val ext = LocalExtended.current
            MorphingIcon(
                deviceIcon(device),
                when (state) {
                    DeviceRunState.STOPPED -> MaterialShapes.Cookie9Sided
                    DeviceRunState.STARTING, DeviceRunState.BOOTING, DeviceRunState.STOPPING -> MaterialShapes.Flower
                    DeviceRunState.RUNNING -> MaterialShapes.Sunny
                    DeviceRunState.FAILED -> MaterialShapes.SoftBurst
                },
                container = when (state) {
                    DeviceRunState.RUNNING -> ext.successContainer
                    DeviceRunState.FAILED -> scheme.errorContainer
                    DeviceRunState.STARTING, DeviceRunState.BOOTING, DeviceRunState.STOPPING -> scheme.primary
                    else -> scheme.primaryContainer
                },
                content = when (state) {
                    DeviceRunState.RUNNING -> ext.onSuccessContainer
                    DeviceRunState.FAILED -> scheme.onErrorContainer
                    DeviceRunState.STARTING, DeviceRunState.BOOTING, DeviceRunState.STOPPING -> scheme.onPrimary
                    else -> scheme.onPrimaryContainer
                },
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(device.name, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    StatePill(state)
                    device.foldable?.let { FoldPill(it.shape) }
                    if (device.external) Pill(t("外部 AVD（読み取り専用）", "External AVD (read-only)"))
                }
                Text(
                    listOfNotNull(
                        device.foldable?.name ?: device.image?.let(DeviceCategory::of)?.tabLabel,
                        imageSummary(device),
                        run?.serial,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        val startedOutside = run?.message == DeviceService.STARTED_OUTSIDE
        if (startedOutside) {
            Banner(BannerKind.INFO, t("DroidHub の外で起動された端末です。起動中の状態のみ表示しています。", "This device was started outside DroidHub. Only its running state is shown."))
        } else {
            run?.message?.takeIf { state != DeviceRunState.FAILED }?.let { Banner(BannerKind.INFO, it) }
        }
        if ((state == DeviceRunState.STARTING || state == DeviceRunState.BOOTING) && run?.message == null) {
            Banner(BannerKind.INFO, t("起動には数分かかることがあります。特に初回は、しばらく進まないように見えることがあります。", "Starting can take a few minutes. The first start in particular may appear idle for a while."))
            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        }

        run?.diagnosis?.takeIf { state == DeviceRunState.FAILED }?.let { d ->
            Banner(BannerKind.ERROR, strings.t(d.titleJa, d.titleEn), detail = strings.t(d.remedyJa, d.remedyEn))
            d.evidence?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = scheme.onSurfaceVariant) }
        }
        if (state == DeviceRunState.FAILED && run?.diagnosis == null) {
            Banner(BannerKind.ERROR, run?.message ?: t("起動に失敗しました", "Start failed"))
        }
        if (stray) {
            Banner(
                BannerKind.WARNING,
                t("この端末のエミュレーターが残っています", "This device's emulator is still running"),
                detail = t("DroidHub では追跡していません。応答しない場合は強制終了してください。", "DroidHub isn't following it. If it doesn't respond, force quit it.") + "\n" + processes.joinToString("\n") { processLabel(it) },
            )
        }
        val frozeAbove = DevicePresets.frozeAboveRamMb(device.image)
        if (!active && frozeAbove != null && device.ramMb > frozeAbove) {
            Banner(
                BannerKind.WARNING,
                t("この RAM では起動の途中で止まることがあります", "This much RAM can freeze it while starting"),
                detail = t(
                    "この Android では RAM 4096 MB で起動が止まりました。今は ${device.ramMb} MB です。${DevicePresets.OLD_ANDROID_RAM_MB} MB をおすすめします。",
                    "This Android version froze with 4096 MB of RAM. It's set to ${device.ramMb} MB now. ${DevicePresets.OLD_ANDROID_RAM_MB} MB is recommended.",
                ),
                // Read-only ones aren't DroidHub's to change.
                action = if (device.external) null else {
                    { TonalAction(t("${DevicePresets.OLD_ANDROID_RAM_MB} MB に変更", "Change to ${DevicePresets.OLD_ANDROID_RAM_MB} MB"), onClick = onLowerMemory) }
                },
            )
        }
        val emulatorUpdate = if (active) null else rememberEmulatorUpdate(lab, device)
        val updateEmulator = rememberToolInstaller(lab) { lab.devices.updateEmulatorThenStart(device, it) }
        emulatorUpdate?.let { update -> EmulatorUpdateNotice(lab, update) { update.tool?.let(updateEmulator) } }

        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (active) {
                    TonalAction(t("停止", "Stop"), Icons.Outlined.Stop, enabled = state != DeviceRunState.STOPPING, onClick = onStop)
                    if (state != DeviceRunState.STOPPING) {
                        IconAction(Icons.Outlined.RestartAlt, t("再起動", "Restart"), enabled = !startedOutside, onClick = onRestart)
                    }
                    run?.serial?.takeIf { state == DeviceRunState.RUNNING }?.let { serial ->
                        TonalAction(t("画面を表示", "Show screen"), Icons.AutoMirrored.Outlined.ScreenShare) { onMirror(serial) }
                    }
                    DangerAction(t("強制終了", "Force quit"), Icons.Outlined.Dangerous) { onForceQuit(processes) }
                } else if (stray) {
                    DangerAction(t("強制終了", "Force quit"), Icons.Outlined.Dangerous) { onForceQuit(processes) }
                } else if (emulatorUpdate != null) {
                    PrimaryAction(
                        if (emulatorUpdate.updating) t("Emulator を更新中…", "Updating Emulator…") else t("Emulator を更新して起動", "Update Emulator and start"),
                        Icons.Outlined.SystemUpdateAlt,
                        enabled = emulatorUpdate.tool != null && !emulatorUpdate.updating,
                    ) { emulatorUpdate.tool?.let(updateEmulator) }
                } else {
                    PrimaryAction(t("起動", "Start"), Icons.Outlined.PlayArrow, onClick = onStart)
                }
                TextButton(onClick = { showSpecs = !showSpecs }) {
                    Text(t("スペック", "Specs"))
                    Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp).rotate(specsArrow))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconAction(Icons.Outlined.CameraAlt, t("スナップショット", "Snapshots"), onClick = onSnapshots)
                IconAction(Icons.Outlined.Archive, t("バックアップ", "Back up"), enabled = !active, onClick = onBackup)
                IconAction(Icons.Outlined.ContentCopy, t("複製", "Duplicate"), enabled = !active, onClick = onDuplicate)
                IconAction(Icons.Outlined.Edit, t("設定変更", "Edit settings"), enabled = !active && !device.external, onClick = onEdit)
                IconAction(Icons.Outlined.DeleteOutline, t("削除", "Delete"), enabled = !active && !device.external, onClick = onDelete)
            }
        }

        AnimatedVisibility(showSpecs) {
            InsetPanel(Modifier.fillMaxWidth()) {
                InfoRow("ABI", device.image?.abi?.id)
                InfoRow(t("仮想化エンジン", "Engine"), if (device.engine == EngineKind.GOOGLE_EMULATOR) "Android Emulator" else "QEMU")
                InfoRow(t("CPU / メモリー", "CPU / memory"), "${device.cpuCores} CPU · ${device.ramMb} MB RAM")
                InfoRow(t("ストレージ", "Storage"), "${device.storageMb} MB")
                InfoRow(t("画面", "Screen"), "${device.widthPx}x${device.heightPx} @ ${device.dpi}dpi")
                InfoRow(t("最終使用", "Last used"), formatDate(device.lastUsedAtMillis))
                val folder = remember(device) { lab.devices.dataFolder(device) }
                InfoRow(t("保存場所", "Stored in"), folder?.toString(), mono = true)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { folder?.let { lab.backend.openInFileManager(it) } }, enabled = folder?.toFile()?.isDirectory == true) {
                        Icon(Icons.Outlined.FolderOpen, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(fileManagerLabel(lab))
                    }
                }
            }
        }

        if (run != null && run.logTail.isNotEmpty()) {
            ExpandableSection(t("エンジンログ", "Engine log"), showLog, { showLog = !showLog }) {
                SelectionContainer {
                    Column(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                        run.logTail.takeLast(120).forEach {
                            Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
    }

}

/** "Open in Explorer", in the words of the OS it runs on. */
@Composable
internal fun fileManagerLabel(lab: DroidHub): String = when (lab.backend.host.os) {
    HostOs.WINDOWS -> t("エクスプローラーで開く", "Open in Explorer")
    HostOs.MACOS -> t("Finder で開く", "Show in Finder")
    HostOs.LINUX -> t("ファイルマネージャーで開く", "Open in file manager")
}

/** A heading over one kind of device, with how many there are. */
@Composable
private fun GroupHeader(text: String, count: Int) {
    Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
        Pill("$count")
    }
}

/**
 * A phone or tablet adb sees. Only what `adb devices` reports is shown, so nothing runs on the phone until the user asks
 * for its screen or opens it under ADB & Debugging.
 */
@Composable
internal fun PhysicalDeviceCard(device: AdbDevice, onMirror: () -> Unit, onOpenAdb: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val ext = LocalExtended.current
    SectionCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MorphingIcon(
                Icons.Outlined.Smartphone,
                if (device.isOnline) MaterialShapes.Sunny else MaterialShapes.Cookie9Sided,
                container = if (device.isOnline) ext.successContainer else scheme.surfaceContainerHigh,
                content = if (device.isOnline) ext.onSuccessContainer else scheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(device.displayName, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    when (device.state) {
                        "device" -> Pill(t("接続中", "Connected"), ext.successContainer, ext.onSuccessContainer)
                        "unauthorized" -> Pill(t("未許可", "Not allowed yet"), scheme.tertiaryContainer, scheme.onTertiaryContainer)
                        "offline" -> Pill(t("オフライン", "Offline"), scheme.errorContainer, scheme.onErrorContainer)
                        else -> Pill(device.state)
                    }
                    Pill(if (device.isWireless) "Wi-Fi" else "USB")
                }
                Text(
                    // The serial is the name until the phone allows debugging, so it isn't said twice.
                    listOfNotNull(t("実機", "Physical device"), device.serial.takeIf { it != device.displayName }).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        when (device.state) {
            "unauthorized" -> Banner(
                BannerKind.INFO,
                t("端末の画面で「USB デバッグを許可しますか？」に「許可」を選んでください", "On the phone, choose Allow when it asks whether to allow USB debugging"),
            )
            "offline" -> Banner(
                BannerKind.WARNING,
                t("端末が応答していません", "The phone isn't responding"),
                detail = t("ケーブルを挿し直すか、端末のロックを解除してください。", "Plug the cable in again, or unlock the phone."),
            )
        }
        if (device.isOnline) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TonalAction(t("画面を表示", "Show screen"), Icons.AutoMirrored.Outlined.ScreenShare, onClick = onMirror)
                TextButton(onClick = onOpenAdb) {
                    Icon(Icons.Outlined.BugReport, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(t("ADB とデバッグで開く", "Open in ADB & Debugging"))
                }
            }
        }
    }
}

/** What a device needs before it can start: a newer Android Emulator than the installed one. */
private class EmulatorUpdate(
    val required: String,
    val installed: String?,
    /** Null when no published package is new enough for this PC. */
    val tool: SdkToolPackage?,
    val transfer: Transfer?,
    val updating: Boolean,
)

@Composable
private fun rememberEmulatorUpdate(lab: DroidHub, device: DeviceProfile): EmulatorUpdate? {
    val engines by lab.devices.engineStatus.collectAsState()
    val installedImages by lab.images.installed.collectAsState()
    val catalog by lab.catalog.collectAsState()
    val transfers = rememberTransfers(lab)
    val awaiting by lab.devices.awaitingEmulator.collectAsState()
    val required = remember(engines, installedImages, device) { lab.devices.requiredEmulatorUpdate(device) } ?: return null
    val transfer = transfers.openForTool("emulator")
    val failedOrWaiting = transfer?.phase in listOf(TransferPhase.DOWNLOAD_FAILED, TransferPhase.INSTALL_FAILED, TransferPhase.READY_TO_INSTALL)
    return EmulatorUpdate(
        required = required,
        installed = engines[EngineKind.GOOGLE_EMULATOR]?.version,
        tool = catalog.snapshot.tools.emulatorMeeting(required),
        transfer = transfer,
        updating = !failedOrWaiting && (device.id in awaiting || transfer != null),
    )
}

@Composable
private fun EmulatorUpdateNotice(lab: DroidHub, update: EmulatorUpdate, onRetry: () -> Unit) {
    Banner(
        BannerKind.WARNING,
        t("Android Emulator の更新が必要です", "Android Emulator needs updating"),
        detail = t(
            "このイメージには ${update.required} 以上が必要です（現在 ${update.installed}）。古いままでは起動中に異常終了することがあるため、更新するまで起動しません。",
            "This image needs ${update.required} or later (currently ${update.installed}). It can crash on an older one, so it won't start until updated.",
        ) + if (update.tool == null) t(
            " このPC向けに配布されている更新を確認できません。カタログを更新してからお試しください。",
            " No update for this PC could be found. Refresh the catalog and try again.",
        ) else t(
            " SDK を共有する Android Studio も同じ Emulator を使います。",
            " Android Studio sharing this SDK uses the same Emulator.",
        ),
    )
    update.transfer?.let { TransferCard(lab, it, onRetry = onRetry) }
}

/** A foldable shows as one, whatever its image's own type; anything else by its image's type. */
private fun deviceIcon(device: DeviceProfile): androidx.compose.ui.graphics.vector.ImageVector =
    if (device.foldable != null) Icons.Outlined.DevicesFold else device.image?.categoryIcon() ?: Icons.Outlined.PhoneAndroid

@Composable
private fun FoldPill(shape: DeviceShape) {
    val scheme = MaterialTheme.colorScheme
    Pill(if (shape == DeviceShape.FLIP) "Flip" else "Fold", scheme.tertiaryContainer, scheme.onTertiaryContainer)
}

@Composable
private fun StatePill(state: DeviceRunState) {
    val scheme = MaterialTheme.colorScheme
    val ext = LocalExtended.current
    val (bg, fg) = when (state) {
        DeviceRunState.RUNNING -> ext.successContainer to ext.onSuccessContainer
        DeviceRunState.FAILED -> scheme.errorContainer to scheme.onErrorContainer
        DeviceRunState.STOPPED -> scheme.surfaceContainerHigh to scheme.onSurfaceVariant
        else -> scheme.tertiaryContainer to scheme.onTertiaryContainer
    }
    Pill(runStateLabel(state), bg, fg)
}

@Composable
private fun SnapshotsDialog(lab: DroidHub, device: DeviceProfile, run: RunningState?, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val notify = LocalNotifier.current
    var snapshots by remember { mutableStateOf<List<SnapshotInfo>?>(null) }
    var name by remember { mutableStateOf("") }
    var refreshTick by remember { mutableStateOf(0) }
    var confirmDelete by remember { mutableStateOf<SnapshotInfo?>(null) }
    var working by remember { mutableStateOf(false) }

    LaunchedEffect(device.id, refreshTick) {
        snapshots = runCatching { lab.devices.snapshots(device) }.getOrElse { emptyList() }
    }

    fun act(block: suspend () -> Unit) {
        working = true
        scope.launch {
            runCatching { block() }.onFailure { notify(it.message ?: "Error") }
            working = false
            refreshTick++
        }
    }

    val running = run?.state == DeviceRunState.RUNNING
    val emulator = device.engine == EngineKind.GOOGLE_EMULATOR
    val canModify = if (emulator) running else !running

    AppDialog(
        t("スナップショット", "Snapshots") + " — " + device.name,
        onClose,
        maxWidth = 560.dp,
        actions = { TonalAction(t("閉じる", "Close"), onClick = onClose) },
    ) {
        Banner(
            BannerKind.INFO,
            if (emulator) t("Android Emulator では起動中に保存・復元できます。", "With the Android Emulator, save and restore while the device runs.")
            else t("QEMU では端末の停止中に作成・復元します（QCOW2 内部スナップショット）。", "With QEMU, create and restore while powered off (QCOW2 internal snapshots)."),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text(t("新しいスナップショット名", "New snapshot name")) }, singleLine = true, shape = MaterialTheme.shapes.small, modifier = Modifier.weight(1f))
            PrimaryAction(t("保存", "Save"), enabled = canModify && name.isNotBlank() && !working) { act { lab.devices.createSnapshot(device, name.trim()); name = "" } }
        }
        if (working) LoadingIndicator(Modifier.size(32.dp))
        val list = snapshots
        when {
            list == null -> LoadingIndicator(Modifier.size(32.dp))
            list.isEmpty() -> Text(t("スナップショットはありません", "No snapshots"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> list.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(s.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        s.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    TextButton(enabled = canModify && !working, onClick = { act { lab.devices.restoreSnapshot(device, s.name) } }) { Text(t("復元", "Restore")) }
                    IconAction(Icons.Outlined.DeleteOutline, t("削除", "Delete"), enabled = !working, onClick = { confirmDelete = s })
                }
            }
        }
    }
    confirmDelete?.let { s ->
        ConfirmDialog(
            t("スナップショットを削除しますか？", "Delete this snapshot?"),
            s.name,
            t("削除", "Delete"),
            destructive = true,
            onConfirm = { confirmDelete = null; act { lab.devices.deleteSnapshot(device, s.name) } },
            onDismiss = { confirmDelete = null },
        )
    }
}
