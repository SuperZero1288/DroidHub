package dev.droidhub.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material.icons.outlined.WarningAmber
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
import androidx.compose.ui.unit.dp
import dev.droidhub.engine.qemu.QemuCheck
import dev.droidhub.engine.qemu.QemuCheckState
import dev.droidhub.engine.qemu.QemuComponent
import dev.droidhub.platform.QemuSetupAction
import dev.droidhub.services.DroidHub
import dev.droidhub.services.QemuSetupPhase
import dev.droidhub.services.QemuSetupState

/**
 * QEMU's whole lifecycle in one place: what a tap will do, its progress, the automatic check afterwards, and
 * updating or reinstalling later. The same panel appears wherever QEMU is needed.
 */
@Composable
fun QemuSetupPanel(lab: DroidHub, modifier: Modifier = Modifier) {
    val state by lab.qemuSetup.state.collectAsState()
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.busy || state.phase == QemuSetupPhase.FAILED) QemuProgressCard(lab, state)
        when {
            state.busy -> Unit
            state.installed -> Installed(lab, state)
            else -> NotInstalled(lab, state)
        }
        if (state.phase == QemuSetupPhase.HANDED_OFF) {
            Banner(
                BannerKind.INFO,
                t("ターミナルで手順を完了してください", "Finish the steps in Terminal"),
                detail = t("完了したら、もう一度インストールを押すと QEMU を導入します。", "When it's done, press Install again to add QEMU."),
            )
        }
        if (state.log.isNotEmpty()) LogView(state.log)
    }
}

@Composable
private fun NotInstalled(lab: DroidHub, state: QemuSetupState) {
    val strings = LocalStrings.current
    val plan = state.plan
    Text(
        t(
            "QEMU は Android-x86 など PC 向けの Android を動かすソフトです。スマートフォン用などの公式イメージだけを使う場合は必要ありません。",
            "QEMU runs Android for PCs, such as Android-x86. You don't need it if you only use official images such as those for phones.",
        ),
        style = MaterialTheme.typography.bodyMedium,
    )
    when {
        plan != null && plan.available -> {
            PlanSummary(lab, state)
            PrimaryAction(t("QEMU をインストール", "Install QEMU"), Icons.Outlined.FileDownload) { lab.qemuSetup.start(QemuSetupAction.INSTALL) }
        }
        plan != null -> {
            Banner(BannerKind.WARNING, t("この環境では自動で導入できません", "This can't be automated here"), detail = strings.t(plan.noteJa.orEmpty(), plan.noteEn.orEmpty()))
            OutlinedAction(t("導入方法を見る", "See how to install")) { openUrl(plan.sourceUrl) }
        }
        state.planError != null -> {
            Banner(BannerKind.WARNING, t("配布元の情報を取得できませんでした", "Couldn't reach the distributor"), detail = state.planError)
            OutlinedAction(t("もう一度確認", "Check again"), Icons.Outlined.Refresh) { lab.qemuSetup.refresh() }
        }
        else -> Text(t("このPCに合うパッケージを確認しています…", "Checking which package fits this PC…"), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PlanSummary(lab: DroidHub, state: QemuSetupState) {
    val strings = LocalStrings.current
    val plan = state.plan ?: return
    InsetPanel(Modifier.fillMaxWidth()) {
        InfoRow(t("このPC", "This PC"), lab.backend.host.label)
        InfoRow(t("パッケージ", "Package"), plan.packageLabel)
        InfoRow(t("配布元", "Source"), plan.sourceLabel)
        plan.download?.sizeBytes?.let { InfoRow(t("ダウンロード", "Download"), formatBytes(it)) }
        plan.download?.checksum?.let { InfoRow(t("検証", "Verification"), it.algo.name) }
    }
    plan.permissionNoteJa?.let { Banner(BannerKind.INFO, strings.t(it, plan.permissionNoteEn.orEmpty())) }
    plan.noteJa?.let { Banner(BannerKind.WARNING, strings.t(it, plan.noteEn.orEmpty())) }
}

@Composable
private fun Installed(lab: DroidHub, state: QemuSetupState) {
    val strings = LocalStrings.current
    val verification = state.verification ?: return
    if (state.phase == QemuSetupPhase.DONE) {
        val warned = verification.checks.any { it.state == QemuCheckState.WARNING }
        Banner(
            BannerKind.SUCCESS,
            if (warned) t("インストールしました。一部の機能に注意点があります。", "Installed. Some features have limits; see below.")
            else t("インストールと動作確認が完了しました", "Installed and verified"),
            action = { TextButton(onClick = { lab.qemuSetup.dismissResult() }) { Text(t("閉じる", "Dismiss")) } },
        )
    }
    InsetPanel(Modifier.fillMaxWidth()) {
        InfoRow(t("バージョン", "Version"), verification.version ?: t("不明", "Unknown"))
        InfoRow(t("インストール先", "Location"), verification.binary?.parent?.toString())
        state.record?.let { record ->
            InfoRow(t("導入元", "Installed by"), "DroidHub" + (record.packageLabel?.let { " · $it" }.orEmpty()))
            InfoRow(t("導入日", "Installed on"), formatDate(record.installedAtMillis))
        } ?: InfoRow(t("導入元", "Installed by"), t("このPCの既存の QEMU を検出", "An existing copy found on this PC"))
        state.latest?.let { latest ->
            InfoRow(t("配布元の最新", "Latest published"), latest.version ?: latest.releaseDate?.toString())
        }
    }
    when {
        state.updateAvailable -> Banner(BannerKind.INFO, t("新しいバージョンがあります", "A newer version is available"))
        state.upToDate -> Banner(BannerKind.SUCCESS, t("最新版をインストール済みです", "The latest version is installed"))
        else -> Unit
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(t("DroidHub で使う部品の確認結果", "Components DroidHub uses"), style = MaterialTheme.typography.labelLarge)
        verification.checks.forEach { CheckRow(it, strings) }
    }
    WrapRow {
        if (state.updateAvailable) {
            PrimaryAction(t("更新", "Update"), Icons.Outlined.SystemUpdateAlt) { lab.qemuSetup.start(QemuSetupAction.UPDATE) }
        } else {
            TonalAction(t("更新", "Update"), Icons.Outlined.SystemUpdateAlt) { lab.qemuSetup.start(QemuSetupAction.UPDATE) }
        }
        OutlinedAction(t("再インストール", "Reinstall"), Icons.Outlined.RestartAlt) { lab.qemuSetup.start(QemuSetupAction.REINSTALL) }
        OutlinedAction(t("再確認", "Check again"), Icons.Outlined.Refresh) { lab.qemuSetup.refresh() }
    }
}

@Composable
private fun CheckRow(check: QemuCheck, strings: Strings) {
    val ext = LocalExtended.current
    val scheme = MaterialTheme.colorScheme
    val (icon, tint) = when (check.state) {
        QemuCheckState.OK -> Icons.Outlined.CheckCircle to ext.success
        QemuCheckState.WARNING -> Icons.Outlined.WarningAmber to ext.warning
        QemuCheckState.FAILED -> Icons.Outlined.ErrorOutline to scheme.error
    }
    val name = when (check.component) {
        QemuComponent.SYSTEM -> t("QEMU 本体", "QEMU")
        QemuComponent.DISK_TOOL -> t("ディスクツール (qemu-img)", "Disk tool (qemu-img)")
        QemuComponent.ACCELERATOR -> t("ハードウェア支援", "Hardware acceleration")
        QemuComponent.FIRMWARE -> t("UEFI ファームウェア", "UEFI firmware")
        QemuComponent.DISPLAY -> t("画面表示", "Display")
    }
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, null, Modifier.size(18.dp), tint = tint)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(check.detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            check.remedyJa?.let { Text(strings.t(it, check.remedyEn.orEmpty()), style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun LogView(lines: List<String>) {
    var open by remember { mutableStateOf(false) }
    ExpandableSection(t("詳細ログ", "Details"), open, { open = !open }) {
        SelectionContainer {
            Column(Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
                lines.forEach { Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}
