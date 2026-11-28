package dev.droidhub.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.droidhub.catalog.SdkToolPackage
import dev.droidhub.platform.ProcessInUse
import dev.droidhub.platform.QemuSetupAction
import dev.droidhub.services.DroidHub
import dev.droidhub.services.InstallProgress
import dev.droidhub.services.QEMU_SETUP_TAG
import dev.droidhub.services.QemuSetupPhase
import dev.droidhub.services.QemuSetupState
import dev.droidhub.services.Transfer
import dev.droidhub.services.TransferPhase
import dev.droidhub.services.Transfers
import dev.droidhub.services.toolTag
import kotlin.io.path.Path
import kotlin.io.path.exists

/**
 * The one card for getting something onto this PC. It stays the same from the first byte to the finished install, so
 * progress and failures show up in one place, on every page.
 */
@Composable
fun ProgressCard(
    title: String,
    stages: List<String>,
    /** The stage under way. `stages.size` means all of them are done. */
    current: Int,
    modifier: Modifier = Modifier,
    failed: Boolean = false,
    status: String? = null,
    running: Boolean = false,
    fraction: Float? = null,
    controls: (@Composable () -> Unit)? = null,
    detail: (@Composable ColumnScope.() -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val ext = LocalExtended.current
    InsetPanel(modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                controls?.invoke()
            }
            WrapRow {
                stages.forEachIndexed { i, stage ->
                    when {
                        i < current -> Pill(stage, ext.successContainer, ext.onSuccessContainer)
                        i == current && failed -> Pill(stage, scheme.error, scheme.onError)
                        i == current -> Pill(stage, scheme.primary, scheme.onPrimary)
                        else -> Pill(stage, scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
                    }
                }
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
            if (running) {
                if (fraction != null) LinearWavyProgressIndicator(progress = { fraction }, Modifier.fillMaxWidth()) else LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }
            detail?.invoke(this)
            actions?.let { WrapRow(it) }
        }
    }
}

/** Every download so far, with how far each has come. */
@Composable
fun rememberTransfers(lab: DroidHub): List<Transfer> {
    val tasks by lab.downloads.tasks.collectAsState()
    val progress by lab.images.progress.collectAsState()
    return Transfers.of(tasks, progress) { Path(it.targetPath).exists() }
}

/** The transfer of the SDK tool at [path] that still needs attention, if any. */
fun List<Transfer>.openForTool(path: String): Transfer? = lastOrNull { it.task.tag == toolTag(path) && it.phase.isOpen }

/** The cards that belong on a list of everything under way. A QEMU flow in progress has its own card. */
fun List<Transfer>.openForList(qemu: QemuSetupState): List<Transfer> =
    filter { it.phase.isOpen && !((qemu.busy || qemu.phase == QemuSetupPhase.FAILED) && it.task.tag == QEMU_SETUP_TAG) }

@Composable
fun TransferCard(
    lab: DroidHub,
    transfer: Transfer,
    modifier: Modifier = Modifier,
    /** What "try again" and "install" do here, when that's more than installing, such as also starting a device. */
    onRetry: (() -> Unit)? = null,
) {
    val task = transfer.task
    var confirmCancel by remember(task.id) { mutableStateOf(false) }
    var confirmDiscard by remember(task.id) { mutableStateOf(false) }
    val phase = transfer.phase
    val retry = onRetry ?: { if (phase == TransferPhase.DOWNLOAD_FAILED) lab.downloads.resume(task.id) else lab.images.retryInstall(task) }

    ProgressCard(
        title = task.title,
        stages = listOf(t("ダウンロード", "Download"), t("検証", "Verify"), t("インストール", "Install")),
        current = when (phase) {
            TransferPhase.QUEUED, TransferPhase.DOWNLOADING, TransferPhase.PAUSED, TransferPhase.DOWNLOAD_FAILED, TransferPhase.CANCELLED -> 0
            TransferPhase.VERIFYING -> 1
            TransferPhase.READY_TO_INSTALL, TransferPhase.INSTALLING, TransferPhase.INSTALL_FAILED -> 2
            TransferPhase.FINISHED -> 3
        },
        modifier = modifier,
        failed = phase == TransferPhase.DOWNLOAD_FAILED || phase == TransferPhase.INSTALL_FAILED,
        status = when (phase) {
            TransferPhase.QUEUED -> t("待機中", "Queued")
            TransferPhase.DOWNLOADING -> buildList {
                add(formatBytes(task.downloadedBytes) + " / " + formatBytes(task.totalBytes))
                add(formatBytes(task.bytesPerSecond) + "/s")
                add(t("残り ", "ETA ") + formatDuration(task.etaSeconds))
                if (task.attempt > 0) add(t("再試行 ", "Retry ") + task.attempt)
            }.joinToString(" · ")
            TransferPhase.PAUSED -> t("一時停止 · ", "Paused · ") + formatBytes(task.downloadedBytes) + " / " + formatBytes(task.totalBytes)
            TransferPhase.VERIFYING -> t("ファイルのチェックサムを検証しています", "Checking the file's checksum")
            TransferPhase.INSTALLING -> t("インストールしています。大きなものは数分かかります", "Installing. Large packages can take a few minutes")
            TransferPhase.READY_TO_INSTALL -> t("ダウンロード済みです。まだインストールしていません", "Downloaded, but not installed yet")
            else -> null
        },
        running = phase in listOf(TransferPhase.QUEUED, TransferPhase.DOWNLOADING, TransferPhase.VERIFYING, TransferPhase.INSTALLING),
        fraction = task.fraction.takeIf { phase == TransferPhase.DOWNLOADING },
        controls = {
            when (phase) {
                TransferPhase.PAUSED -> IconAction(Icons.Outlined.PlayArrow, t("再開", "Resume"), onClick = { lab.downloads.resume(task.id) })
                TransferPhase.QUEUED, TransferPhase.DOWNLOADING -> IconAction(Icons.Outlined.Pause, t("一時停止", "Pause"), onClick = { lab.downloads.pause(task.id) })
                else -> Unit
            }
            when (phase) {
                TransferPhase.QUEUED, TransferPhase.DOWNLOADING, TransferPhase.PAUSED, TransferPhase.VERIFYING, TransferPhase.DOWNLOAD_FAILED ->
                    IconAction(Icons.Outlined.Close, t("キャンセル", "Cancel"), onClick = { confirmCancel = true })
                TransferPhase.READY_TO_INSTALL, TransferPhase.INSTALL_FAILED ->
                    IconAction(Icons.Outlined.DeleteOutline, t("ダウンロードしたファイルを削除", "Delete the downloaded file"), onClick = { confirmDiscard = true })
                else -> Unit
            }
        },
        detail = {
            when (phase) {
                TransferPhase.DOWNLOAD_FAILED -> Banner(BannerKind.ERROR, t("ダウンロードに失敗しました", "The download failed"), detail = task.error)
                TransferPhase.INSTALL_FAILED -> transfer.install?.let { InstallFailure(it) }
                else -> Unit
            }
        },
        actions = when (phase) {
            TransferPhase.DOWNLOAD_FAILED, TransferPhase.INSTALL_FAILED -> ({ TonalAction(t("再試行", "Try again"), Icons.Outlined.Replay, onClick = retry) })
            TransferPhase.READY_TO_INSTALL -> ({ PrimaryAction(t("インストール", "Install"), Icons.Outlined.FileDownload, onClick = retry) })
            else -> null
        },
    )

    if (confirmCancel) {
        ConfirmDialog(
            t("ダウンロードをキャンセルしますか？", "Cancel this download?"),
            task.title + "\n" + t("途中まで取得したデータは削除されます。", "Data downloaded so far will be removed."),
            t("キャンセルする", "Cancel download"),
            destructive = true,
            onConfirm = { lab.downloads.cancel(task.id); confirmCancel = false },
            onDismiss = { confirmCancel = false },
        )
    }
    if (confirmDiscard) {
        ConfirmDialog(
            t("ダウンロードしたファイルを削除しますか？", "Delete the downloaded file?"),
            task.title + "\n" + t("インストールするには、もう一度ダウンロードが必要になります。", "Installing it later will need another download."),
            t("削除", "Delete"),
            destructive = true,
            onConfirm = { lab.images.discardDownload(task); confirmDiscard = false },
            onDismiss = { confirmDiscard = false },
        )
    }
}

@Composable
private fun InstallFailure(install: InstallProgress) {
    val folder = install.folderInUse
    if (folder == null) {
        Banner(BannerKind.ERROR, t("インストールに失敗しました", "The install failed"), detail = install.error)
        return
    }
    Banner(
        BannerKind.ERROR,
        t("インストール先が使用中のため、置き換えられません", "The install location is in use, so it can't be replaced"),
        detail = if (install.processes.isNotEmpty()) {
            t(
                "下のプロセスを閉じてから、もう一度お試しください。元のバージョンはそのまま残っており、ダウンロードし直す必要はありません。",
                "Close the processes below and try again. The previous version is still in place, and nothing needs downloading again.",
            )
        } else {
            t(
                "使用しているプロセスを特定できませんでした。エミュレーターと、このフォルダーを開いているエクスプローラーやターミナルを閉じてから、もう一度お試しください。元のバージョンはそのまま残っており、ダウンロードし直す必要はありません。",
                "The process using it couldn't be identified. Close any emulators, and any file manager or terminal open in this folder, then try again. The previous version is still in place, and nothing needs downloading again.",
            )
        },
    )
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            install.processes.forEach { ProcessRow(it) }
            Text(t("フォルダー: ", "Folder: ") + folder, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (install.processes.isEmpty()) {
                install.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun ProcessRow(process: ProcessInUse) {
    Column {
        Text(process.name + "  ·  PID " + process.pid, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        process.path?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** QEMU's own flow on the same card. Its installer belongs to the OS, so it has one more step and may have no download. */
@Composable
fun QemuProgressCard(lab: DroidHub, state: QemuSetupState, modifier: Modifier = Modifier) {
    val strings = LocalStrings.current
    val tasks by lab.downloads.tasks.collectAsState()
    val task = state.downloadId?.let { id -> tasks.firstOrNull { it.id == id } }
    val failed = state.phase == QemuSetupPhase.FAILED
    val phase = if (failed) state.failedPhase else state.phase
    val downloading = phase == QemuSetupPhase.DOWNLOADING && !failed
    ProgressCard(
        title = "QEMU",
        stages = listOf(t("確認", "Check"), t("ダウンロード", "Download"), t("インストール", "Install"), t("動作確認", "Verify")),
        current = listOf(QemuSetupPhase.CHECKING, QemuSetupPhase.DOWNLOADING, QemuSetupPhase.INSTALLING, QemuSetupPhase.VERIFYING).indexOf(phase).coerceAtLeast(0),
        modifier = modifier,
        failed = failed,
        status = when {
            failed -> null
            downloading && task != null -> strings.t(state.stepJa.orEmpty(), state.stepEn.orEmpty()) + "\n" +
                formatBytes(task.downloadedBytes) + " / " + formatBytes(task.totalBytes) + " · " + formatBytes(task.bytesPerSecond) + "/s · " + t("残り ", "ETA ") + formatDuration(task.etaSeconds)
            else -> strings.t(state.stepJa.orEmpty(), state.stepEn.orEmpty())
        },
        running = state.busy,
        fraction = task?.fraction.takeIf { downloading },
        controls = if (state.phase == QemuSetupPhase.CHECKING || state.phase == QemuSetupPhase.DOWNLOADING) {
            { IconAction(Icons.Outlined.Close, t("キャンセル", "Cancel"), onClick = { lab.qemuSetup.cancel() }) }
        } else null,
        detail = state.diagnosis?.takeIf { failed }?.let { d ->
            {
                Banner(BannerKind.ERROR, strings.t(d.titleJa, d.titleEn), detail = strings.t(d.remedyJa, d.remedyEn))
                d.evidence?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
        actions = if (failed) {
            {
                TonalAction(t("再試行", "Try again"), Icons.Outlined.Replay) {
                    lab.qemuSetup.dismissResult()
                    lab.qemuSetup.start(state.action ?: if (state.installed) QemuSetupAction.UPDATE else QemuSetupAction.INSTALL)
                }
                TextButton(onClick = { lab.qemuSetup.dismissResult() }) { Text(t("閉じる", "Dismiss")) }
            }
        } else null,
    )
}

/**
 * Starts getting a tool, first asking for its terms in the user's own dialog when they haven't accepted them. Accepting
 * is always their click, never something done on their behalf.
 */
@Composable
fun rememberToolInstaller(lab: DroidHub, proceed: ((SdkToolPackage) -> Unit)? = null): (SdkToolPackage) -> Unit {
    val notify = LocalNotifier.current
    var licenseFor by remember { mutableStateOf<SdkToolPackage?>(null) }
    val run: (SdkToolPackage) -> Unit = proceed ?: { tool -> runCatching { lab.images.downloadTool(tool) }.onFailure { notify(it.message ?: "Error") } }
    licenseFor?.let { tool ->
        LicenseDialog(
            tool.licenseId.orEmpty(),
            lab.images.licenseTextFor(tool.licenseId).orEmpty(),
            onAccept = {
                lab.images.recordLicenseAcceptance(tool.licenseId.orEmpty())
                licenseFor = null
                run(tool)
            },
            onDecline = { licenseFor = null },
        )
    }
    return { tool -> if (lab.images.isLicenseAccepted(tool.licenseId)) run(tool) else licenseFor = tool }
}
