package dev.droidhub.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import dev.droidhub.download.DownloadState
import dev.droidhub.download.DownloadTask
import dev.droidhub.services.DroidHub
import dev.droidhub.services.QEMU_SETUP_TAG
import dev.droidhub.services.QemuSetupPhase

@Composable
fun DownloadsPage(lab: DroidHub) {
    val transfers = rememberTransfers(lab)
    val settings by lab.settings.collectAsState()
    val qemu by lab.qemuSetup.state.collectAsState()
    val qemuOpen = qemu.busy || qemu.phase == QemuSetupPhase.FAILED
    val open = transfers.openForList(qemu)
    val history = transfers.filterNot { it.phase.isOpen }.map { it.task }.sortedByDescending { it.finishedAtMillis ?: 0 }

    Column(Modifier.fillMaxSize()) {
        PageHeader(
            t("ダウンロード", "Downloads"),
            t("同時実行 ", "Concurrent: ") + settings.maxConcurrentDownloads,
        )
        ScrollPage {
            SectionCard(t("保存先", "Where downloads go")) {
                DefaultImageLocationRow(lab)
                val s = settings.storage
                PathRow(lab, t("ダウンロード中のファイル", "Files while downloading"), lab.paths.downloads, s.downloads) { v ->
                    lab.updateSettings { it.copy(storage = it.storage.copy(downloads = v)) }
                }
                Text(
                    t("ダウンロードしたファイルは、インストールが済むと削除します。", "Downloaded files are removed once they're installed."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SectionCard(t("進行中", "Active")) {
                if (open.isEmpty() && !qemuOpen) {
                    EmptyState(Icons.Outlined.Download, t("進行中のダウンロードはありません", "No active downloads"), t("Android カタログからイメージを入手できます", "You can get images from the Android Catalog"))
                }
                if (qemuOpen) QemuProgressCard(lab, qemu)
                open.forEach { transfer -> key(transfer.task.id) { TransferCard(lab, transfer) } }
            }
            SectionCard(t("履歴", "History")) {
                if (history.isEmpty()) Text("—")
                history.forEachIndexed { i, task ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    HistoryRow(task, lab)
                }
            }
        }
    }
}

@Composable
private fun historyLabel(task: DownloadTask): String = when (task.state) {
    DownloadState.COMPLETED -> if (task.tag != null && task.tag != QEMU_SETUP_TAG) t("インストール完了", "Installed") else t("完了", "Completed")
    DownloadState.FAILED -> t("失敗", "Failed")
    DownloadState.CANCELLED -> t("キャンセル", "Cancelled")
    else -> t("進行中", "In progress")
}

@Composable
private fun HistoryRow(task: DownloadTask, lab: DroidHub) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(task.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val verified = when {
                task.state != DownloadState.COMPLETED -> ""
                task.verified -> " · " + t("チェックサム検証済み", "Checksum verified") + " (${task.checksum?.algo})"
                else -> " · " + t("チェックサムなし", "No checksum published")
            }
            Text(
                historyLabel(task) + " · " + formatDate(task.finishedAtMillis) + " · " + formatBytes(task.totalBytes) + verified,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            task.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
        IconAction(Icons.Outlined.DeleteOutline, t("履歴から削除", "Remove from history"), onClick = { lab.downloads.removeFromHistory(task.id) })
    }
}
