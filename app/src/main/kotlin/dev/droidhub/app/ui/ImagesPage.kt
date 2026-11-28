package dev.droidhub.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.droidhub.engine.qemu.ImageAction
import dev.droidhub.engine.qemu.ImageInspection
import dev.droidhub.model.Abi
import dev.droidhub.model.AndroidReleases
import dev.droidhub.model.DeviceCategory
import dev.droidhub.model.FormFactor
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatusResolver
import dev.droidhub.model.InstalledImage
import dev.droidhub.model.TriState
import dev.droidhub.services.CustomImageInput
import dev.droidhub.services.DroidHub
import kotlinx.coroutines.launch
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.name

@Composable
fun ImagesPage(lab: DroidHub, navigate: (Page) -> Unit) {
    val installed by lab.images.installed.collectAsState()
    val boots by lab.images.boots.collectAsState()
    val catalog by lab.catalog.collectAsState()
    val devices by lab.devices.devices.collectAsState()
    val notify = LocalNotifier.current
    val scope = rememberCoroutineScope()
    val strings = LocalStrings.current

    var detail by remember { mutableStateOf<InstalledImage?>(null) }
    var deleting by remember { mutableStateOf<InstalledImage?>(null) }
    var importing by remember { mutableStateOf<Pair<Path, ImageInspection>?>(null) }

    Column(Modifier.fillMaxSize()) {
        PageHeader(t("イメージ管理", "Image Manager"), t("このPCにあるイメージと配布元の状態", "Images on this PC and distributor status")) {
            PrimaryAction(t("Custom Image を追加", "Add Custom Image"), Icons.Outlined.NoteAdd) {
                FileDialogs.pickFile(strings.t("Android イメージを選択", "Choose an Android image"))?.let { file ->
                    runCatching { lab.images.inspect(file) }
                        .onSuccess { importing = file to it }
                        .onFailure { notify(it.message ?: "Error") }
                }
            }
        }
        ScrollPage {
            SectionCard(t("インストール済み", "Installed") + " (${installed.size})", action = {
                IconAction(Icons.Outlined.FolderOpen, t("保存先を開く", "Open folder"), onClick = { lab.backend.openInFileManager(lab.paths.images) })
            }) {
                if (installed.isEmpty()) {
                    EmptyState(
                        Icons.Outlined.Inventory2,
                        t("イメージはまだありません", "No images yet"),
                        action = { Button(onClick = { navigate(Page.CATALOG) }) { Text(t("カタログを開く", "Open catalog")) } },
                    )
                }
                installed.groupBy { it.source }.toSortedMap(compareBy { it.ordinal }).forEach { (source, list) ->
                    Text(source.displayName, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    list.forEach { image ->
                        val status = ImageStatusResolver.resolve(image.metadata, true, boots)
                        val users = devices.count { it.imageId == image.imageId }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(image.metadata.displayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                    StatusPill(status)
                                    if (image.external) Pill(t("外部", "External"))
                                }
                                Text(
                                    listOfNotNull(
                                        image.metadata.androidVersion?.let { "Android $it" } ?: t("Android 非公表", "Android not published"),
                                        image.metadata.apiLabel?.let { "API $it" },
                                        image.metadata.flavor.label,
                                        image.metadata.abi.id,
                                        image.format.label,
                                        t("使用端末 ", "Used by ") + users,
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(image.path, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconAction(Icons.Outlined.Info, t("詳細", "Details"), onClick = { detail = image })
                            IconAction(
                                Icons.Outlined.DeleteOutline,
                                t("削除", "Remove"),
                                enabled = users == 0 && !(image.external && image.source == ImageSource.GOOGLE_EMULATOR),
                                onClick = { deleting = image },
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            SectionCard(t("配布元の状態", "Distributors")) {
                Text(formatDate(catalog.snapshot.fetchedAtMillis), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                catalog.snapshot.sources.forEach { s ->
                    StatusLine(s.ok, s.source.displayName + " — " + t("${s.imageCount} 件", "${s.imageCount} entries") + if (s.fromCache) t("（キャッシュ）", " (cached)") else "")
                    s.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
                if (catalog.snapshot.sources.isEmpty()) Text(t("取得中…", "Fetching…"))
            }
            SectionCard(t("状態の見方", "Status legend")) {
                InfoRow("Available", t("ダウンロードしてすぐ使えます", "Can be downloaded and used"))
                InfoRow("Installed", t("このPCにありますが、起動は未確認です", "On this PC, but boot isn't confirmed yet"))
                InfoRow("Tested", t("DroidHub がこのPCで起動を確認しました", "DroidHub confirmed a boot on this PC"))
                InfoRow("Experimental", t("プレビュー版・凍結アーカイブ・第三者ビルドなど", "Previews, frozen archives or third-party builds"))
                InfoRow("Source Only", t("ソースのみ公開。自分でビルドが必要です", "Source only: you have to build it yourself"))
                InfoRow("Unavailable", t("配布物が確認できません", "No distribution could be confirmed"))
            }
        }
    }

    detail?.let { image ->
        ImageDetailDialog(lab, image.metadata, catalog.snapshot.emulatorPublishedForHost) { detail = null }
    }
    deleting?.let { image ->
        ConfirmDialog(
            t("イメージを削除しますか？", "Remove this image?"),
            image.metadata.displayName + "\n" + if (image.external)
                t("一覧から外します。元のファイルは削除しません。", "It's removed from the list. The original file isn't deleted.")
            else t("ディスクから完全に削除します。", "It's permanently deleted from disk."),
            t("削除", "Remove"),
            destructive = true,
            onConfirm = {
                deleting = null
                scope.launch { runCatching { lab.images.remove(image) }.onFailure { notify(it.message ?: "Error") } }
            },
            onDismiss = { deleting = null },
        )
    }
    importing?.let { (file, inspection) ->
        ImportDialog(lab, file, inspection) { importing = null }
    }
}

private fun DeviceCategory.toFormFactor(): FormFactor = when (this) {
    DeviceCategory.PHONE -> FormFactor.PHONE
    DeviceCategory.TABLET -> FormFactor.TABLET
    DeviceCategory.TV -> FormFactor.TV
    DeviceCategory.WEAR -> FormFactor.WEAR
    DeviceCategory.CAR -> FormFactor.AUTOMOTIVE
    DeviceCategory.PC -> FormFactor.PC
}

@Composable
private fun ImportDialog(lab: DroidHub, file: Path, inspection: ImageInspection, onClose: () -> Unit) {
    val strings = LocalStrings.current
    val scope = rememberCoroutineScope()
    val notify = LocalNotifier.current
    var name by remember { mutableStateOf(Path(file.toString()).name) }
    var api by remember { mutableStateOf("") }
    var version by remember { mutableStateOf("") }
    var build by remember { mutableStateOf("") }
    var abi by remember { mutableStateOf(Abi.X86_64) }
    var gms by remember { mutableStateOf(TriState.UNKNOWN) }
    var play by remember { mutableStateOf(TriState.UNKNOWN) }
    var copy by remember { mutableStateOf(false) }
    var category by remember { mutableStateOf(DeviceCategory.PC) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val bootable = inspection.action != ImageAction.NOT_BOOTABLE

    val triLabels: @Composable (TriState) -> String = { triLabel(it) }
    val yes = triLabels(TriState.YES); val no = triLabels(TriState.NO); val unknown = triLabels(TriState.UNKNOWN)
    val labelOf: (TriState) -> String = { when (it) { TriState.YES -> yes; TriState.NO -> no; TriState.UNKNOWN -> unknown } }

    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.widthIn(min = 560.dp),
        title = { Text(t("Custom Image を追加", "Add Custom Image")) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(file.toString(), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t("判定された形式", "Detected format"), style = MaterialTheme.typography.bodySmall)
                    Pill(inspection.format.label)
                    Pill(
                        when (inspection.action) {
                            ImageAction.BOOT_DIRECTLY -> t("直接起動", "Boot directly")
                            ImageAction.CONVERT_THEN_BOOT -> t("変換して起動", "Convert, then boot")
                            ImageAction.NOT_BOOTABLE -> t("起動不可", "Not bootable")
                        },
                    )
                }
                Banner(
                    if (bootable) BannerKind.INFO else BannerKind.ERROR,
                    strings.t(inspection.explanationJa, inspection.explanationEn),
                )
                if (bootable) {
                    OutlinedTextField(name, { name = it }, label = { Text(t("表示名", "Display name")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    SelectField(t("カタログの分類", "Catalog category"), category, DeviceCategory.entries, { it.tabLabel }, Modifier.fillMaxWidth()) { category = it }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(version, { version = it }, label = { Text(t("Android バージョン", "Android version")) }, singleLine = true, modifier = Modifier.weight(1f))
                        NumberField("API Level", api, Modifier.weight(1f)) {
                            api = it
                            if (version.isBlank()) AndroidReleases.versionForApi(it.toIntOrNull())?.let { v -> version = v }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SelectField("ABI", abi, listOf(Abi.X86_64, Abi.X86, Abi.ARM64_V8A, Abi.ARMEABI_V7A, Abi.UNKNOWN), { it.id }, Modifier.weight(1f)) { abi = it }
                        OutlinedTextField(build, { build = it }, label = { Text(t("ビルド番号", "Build number")) }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SelectField("GMS", gms, TriState.entries.toList(), labelOf, Modifier.weight(1f)) { gms = it }
                        SelectField(t("Play ストア", "Play Store"), play, TriState.entries.toList(), labelOf, Modifier.weight(1f)) { play = it }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(copy, { copy = it })
                        Text(t("ライブラリにコピーする（オフの場合は元の場所を参照）", "Copy into the library (otherwise reference the original location)"))
                    }
                }
                error?.let { Banner(BannerKind.ERROR, it) }
            }
        },
        confirmButton = {
            if (bootable) {
                Button(enabled = !saving, onClick = {
                    saving = true
                    scope.launch {
                        try {
                            lab.images.importCustom(
                                CustomImageInput(file, name, version, api.toIntOrNull(), abi, gms, play, build, copy, category.toFormFactor()),
                            )
                            notify(strings.t("追加しました: ", "Added: ") + name)
                            onClose()
                        } catch (e: Exception) {
                            error = e.message
                        } finally {
                            saving = false
                        }
                    }
                }) { Text(t("追加", "Add")) }
            } else {
                TextButton(onClick = onClose) { Text(t("閉じる", "Close")) }
            }
        },
        dismissButton = { if (bootable) TextButton(onClick = onClose) { Text(t("キャンセル", "Cancel")) } },
    )
}
