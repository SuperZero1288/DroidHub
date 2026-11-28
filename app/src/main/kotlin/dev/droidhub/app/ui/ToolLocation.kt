package dev.droidhub.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.FolderOpen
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.droidhub.services.DroidHub
import dev.droidhub.services.SetupItem
import kotlinx.coroutines.launch
import java.nio.file.Path

/**
 * Where an image will be installed, chosen before it's downloaded. An SDK image keeps the SDK's folder layout there,
 * and devices made from it point to it by its full path.
 */
@Composable
fun ImageLocationRow(lab: DroidHub, image: dev.droidhub.model.SystemImage, chosen: Path?, onChange: (Path?) -> Unit) {
    val strings = LocalStrings.current
    val location = chosen ?: lab.images.defaultLocation(image)
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.FolderOpen, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(t("保存先", "Install to"), style = MaterialTheme.typography.labelMedium)
                Text(location.toString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            }
            lab.freeSpaceBytes(location)?.let {
                Text(t("空き ", "Free ") + formatBytes(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (chosen != null) TextButton(onClick = { onChange(null) }) { Text(t("既定に戻す", "Reset")) }
            TextButton(onClick = { FileDialogs.pickDirectory(strings.t("イメージの保存先を選択", "Choose where the image goes"), location)?.let(onChange) }) {
                Text(t("変更", "Change"))
            }
        }
        if (chosen != null && lab.backend.isRiskyPath(chosen)) {
            Text(
                t("日本語などを含む場所では Android Emulator が起動できないことがあります。", "The Android Emulator may fail to start from a place with non-ASCII characters in its path."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/**
 * Where a new device's data goes, chosen while it's made. In a chosen folder the device gets a folder of its own, so
 * deleting the device later takes only that folder away.
 */
@Composable
fun DeviceLocationRow(lab: DroidHub, chosen: Path?, onChange: (Path?) -> Unit) {
    val strings = LocalStrings.current
    val location = chosen ?: lab.paths.devices
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.FolderOpen, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(t("端末の保存場所", "Where the device is kept"), style = MaterialTheme.typography.labelMedium)
                Text(location.toString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            }
            lab.freeSpaceBytes(location)?.let {
                Text(t("空き ", "Free ") + formatBytes(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (chosen != null) TextButton(onClick = { onChange(null) }) { Text(t("既定に戻す", "Reset")) }
            TextButton(onClick = { FileDialogs.pickDirectory(strings.t("端末の保存場所を選択", "Choose where the device is kept"), location)?.let(onChange) }) {
                Text(t("変更", "Change"))
            }
        }
        if (chosen != null) {
            Text(
                t("この中に端末のフォルダーを作ります。端末を削除すると、そのフォルダーだけが消えます。", "The device gets a folder of its own in here. Deleting the device removes just that folder."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (lab.backend.isRiskyPath(chosen)) {
                Text(
                    t("日本語などを含む場所では Android Emulator が起動できないことがあります。", "The Android Emulator may fail to start from a place with non-ASCII characters in its path."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/**
 * The default place for downloaded images, for every image from then on. Unset, an official image goes into the Android
 * SDK and any other into the Android images folder; set, both go there, and each download can still pick its own.
 */
@Composable
fun DefaultImageLocationRow(lab: DroidHub) {
    val strings = LocalStrings.current
    val settings by lab.settings.collectAsState()
    val chosen = settings.storage.imageDownloads
    fun set(value: String?) = lab.updateSettings { it.copy(storage = it.storage.copy(imageDownloads = value)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.FolderOpen, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(t("イメージの既定の保存先", "Where images go by default"), style = MaterialTheme.typography.labelMedium)
            Text(
                chosen ?: t("既定（公式イメージは Android SDK、その他は「Android イメージ」フォルダー）", "Default (official images in the Android SDK, others in the Android images folder)"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
            )
        }
        chosen?.let { path -> lab.freeSpaceBytes(Path.of(path))?.let { Text(t("空き ", "Free ") + formatBytes(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        if (chosen != null) TextButton(onClick = { set(null) }) { Text(t("既定に戻す", "Reset")) }
        TextButton(onClick = {
            FileDialogs.pickDirectory(strings.t("イメージの既定の保存先を選択", "Choose where images go by default"), chosen?.let(Path::of) ?: lab.paths.sdk)?.let { set(it.toString()) }
        }) {
            Text(t("変更", "Change"))
        }
    }
    if (chosen != null && lab.backend.isRiskyPath(Path.of(chosen))) {
        Text(
            t("日本語などを含む場所では Android Emulator が起動できないことがあります。", "The Android Emulator may fail to start from a place with non-ASCII characters in its path."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
        )
    }
}

/**
 * Where a tool lives, with one button. Before it's installed, the button picks where it will go. Once it's installed,
 * it moves it there, after saying what that involves: QEMU is taken off by its own uninstaller and installed again,
 * while the Emulator and Platform-Tools are moved as folders.
 */
@Composable
fun ToolLocation(lab: DroidHub, item: SetupItem, installed: Boolean, enabled: Boolean = true, compact: Boolean = false) {
    val strings = LocalStrings.current
    val settings by lab.settings.collectAsState()
    val qemu by lab.qemuSetup.state.collectAsState()
    val moving by lab.toolMover.progress.collectAsState()
    val location = remember(settings.storage, qemu.verification, installed) { lab.toolMover.currentLocation(item) }
    var confirm by remember { mutableStateOf<Path?>(null) }
    val canMoveQemu = item != SetupItem.QEMU || lab.backend.host.os == dev.droidhub.platform.HostOs.WINDOWS
    val mine = moving?.takeIf { it.item == item }

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.FolderOpen, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text(
                location?.toString() ?: t("既定の場所", "Default location"),
                Modifier.weight(1f),
                style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            if (canMoveQemu) {
                TextButton(
                    onClick = {
                        FileDialogs.pickDirectory(strings.t("保存先のフォルダーを選択", "Choose the folder"), location)?.let { picked ->
                            if (installed) confirm = picked else lab.toolMover.setInstallLocation(item, picked)
                        }
                    },
                    enabled = enabled && mine?.running != true,
                ) {
                    Icon(if (installed) Icons.Outlined.DriveFileMove else Icons.Outlined.FolderOpen, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (installed) t("移動", "Move") else t("変更", "Change"), maxLines = 1)
                }
            }
        }
        AnimatedVisibility(mine != null, enter = expandVertically(AppMotion.settle()) + fadeIn(AppMotion.effects()), exit = shrinkVertically(AppMotion.settle()) + fadeOut(AppMotion.fastEffects())) {
            mine?.let { m ->
                Column {
                    if (m.running) {
                        val fraction = m.fraction
                        if (fraction != null) LinearWavyProgressIndicator(progress = { fraction }, Modifier.fillMaxWidth()) else LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        Banner(
                            BannerKind.ERROR,
                            if (m.processes.isNotEmpty()) t("使用中のため移動できません", "It's in use, so it can't be moved") else t("移動できませんでした", "It couldn't be moved"),
                            detail = if (m.processes.isNotEmpty()) m.processes.joinToString("\n") { "${it.name}  ·  PID ${it.pid}" } else m.error,
                            action = { TextButton(onClick = { lab.toolMover.dismiss() }) { Text(t("閉じる", "Dismiss")) } },
                        )
                    }
                }
            }
        }
    }

    confirm?.let { target ->
        val risky = lab.backend.isRiskyPath(target)
        ConfirmDialog(
            t("移動しますか？", "Move it?"),
            "$location\n→ $target\n\n" + when (item) {
                SetupItem.QEMU -> t(
                    "QEMU は公式のアンインストーラーで今の場所から削除し、公式インストーラーで新しい場所に入れ直します。インストーラーをもう一度ダウンロードし、Windows の確認（UAC）が 2 回表示されます。",
                    "QEMU is removed from where it is by its own uninstaller and installed again in the new place by the official installer. The installer is downloaded again, and Windows asks for permission (UAC) twice.",
                )
                SetupItem.EMULATOR -> t("起動中の端末があると移動できません。", "It can't be moved while a device is running.")
                else -> t("adb のサーバーをいったん停止します。", "The adb server is stopped for the move.")
            } + if (risky) "\n\n" + t("注意: 日本語などを含む場所では Android Emulator が起動できないことがあります。", "Note: the Android Emulator may fail to start from a place with non-ASCII characters in its path.") else "",
            t("移動", "Move"),
            onConfirm = {
                confirm = null
                when (item) {
                    SetupItem.QEMU -> lab.qemuSetup.relocate(target) { lab.toolMover.setInstallLocation(SetupItem.QEMU, it) }
                    else -> lab.scope.launch { lab.toolMover.move(item, target) }
                }
            },
            onDismiss = { confirm = null },
        )
    }
}
