package dev.droidhub.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.droidhub.catalog.CompatLevel
import dev.droidhub.catalog.HostCompatibility
import dev.droidhub.catalog.ImageConditions
import dev.droidhub.catalog.ImageFacetCalculator
import dev.droidhub.catalog.ImageKind
import dev.droidhub.catalog.ImageRecommender
import dev.droidhub.catalog.Recommendation
import dev.droidhub.catalog.VersionEntry
import dev.droidhub.catalog.kind
import dev.droidhub.download.isActive
import dev.droidhub.model.DeviceCategory
import dev.droidhub.model.EngineKind
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.ImageStatusResolver
import dev.droidhub.model.ReleaseChannel
import dev.droidhub.model.SystemImage
import dev.droidhub.services.DroidHub

/** A name for an image in everyday terms: what's in it, rather than the SDK package's long display name. */
fun imageTitle(image: SystemImage, strings: Strings): String {
    val base = when {
        image.source != dev.droidhub.model.ImageSource.GOOGLE_EMULATOR -> image.displayName
        DeviceCategory.of(image).let { it == DeviceCategory.PHONE || it == DeviceCategory.TABLET } -> when (image.flavor) {
            ImageFlavor.AOSP -> "AOSP"
            ImageFlavor.GOOGLE_APIS -> "Google APIs"
            ImageFlavor.GOOGLE_PLAY -> "Google Play"
            ImageFlavor.ATD_AOSP, ImageFlavor.ATD_GOOGLE -> strings.t("自動テスト用 (${image.flavor.label})", "Automated testing (${image.flavor.label})")
            else -> image.sdkTagDisplay ?: image.flavor.label
        }
        else -> image.sdkTagDisplay?.ifBlank { null } ?: image.flavor.label
    }
    return if (image.source == dev.droidhub.model.ImageSource.GOOGLE_EMULATOR) "$base · ${image.abi.id}" else base
}

fun kindLabel(kind: ImageKind, strings: Strings): String = when (kind) {
    ImageKind.AOSP -> "AOSP"
    ImageKind.GOOGLE_APIS -> "Google APIs"
    ImageKind.GOOGLE_PLAY -> "Google Play"
    ImageKind.OTHER -> strings.t("その他の対応イメージ", "Other supported images")
}

/**
 * Step 3 of the catalog flow. Two recommendations come first, so a beginner can finish here without learning what
 * the differences are. Conditions and the full list are one click further for those who want them.
 */
@Composable
fun ImagePickerDialog(
    lab: DroidHub,
    category: DeviceCategory,
    entry: VersionEntry,
    onChoose: (SystemImage) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = LocalStrings.current
    val settings by lab.settings.collectAsState()
    val installed by lab.images.installed.collectAsState()
    val boots by lab.images.boots.collectAsState()
    val catalog by lab.catalog.collectAsState()
    val host = lab.backend.host
    val published = catalog.snapshot.emulatorPublishedForHost
    val installedIds = remember(installed) { installed.map { it.imageId }.toSet() }
    val statusOf: (SystemImage) -> ImageStatus = { ImageStatusResolver.resolve(it, it.id in installedIds, boots) }

    val runnable = remember(entry, published) {
        entry.images.filter { HostCompatibility.evaluate(it, host, published).level != CompatLevel.UNSUPPORTED }
    }
    val recommendations = remember(entry, boots, installedIds, published) { ImageRecommender.recommend(entry.images, host, published, statusOf) }
    var conditions by remember(entry) { mutableStateOf(ImageConditions()) }
    var showAll by remember { mutableStateOf(recommendations.withGoogle == null && recommendations.withoutGoogle == null) }
    var detail by remember { mutableStateOf<SystemImage?>(null) }

    val versionName = entry.release?.let { "Android ${it.version}" } ?: entry.source?.displayName ?: t("バージョン非公表の配布物", "Builds without a published version")
    val facets = remember(entry, conditions, runnable) { ImageFacetCalculator.of(runnable, conditions) }
    val matches = remember(conditions, runnable) {
        runnable.filter(conditions::matches).sortedWith(
            compareByDescending<SystemImage> { statusOf(it) == ImageStatus.TESTED }
                .thenByDescending { statusOf(it) == ImageStatus.INSTALLED }
                .thenBy { it.source.ordinal }
                .thenBy { it.flavor.ordinal }
                .thenByDescending { it.abi.bits }
                .thenBy { it.apiLabel.orEmpty() },
        )
    }
    // ABIs that exist for this version but can't run here are listed disabled, so it's clear why they aren't available.
    val blockedAbis = remember(entry, runnable) { (entry.images.map { it.abi }.toSet() - runnable.map { it.abi }.toSet()).sortedBy { it.ordinal } }

    AppDialog(
        title = t("$versionName のイメージを選ぶ", "Choose an image for $versionName"),
        subtitle = "${category.tabLabel} · ${lab.backend.host.label}",
        onDismiss = onDismiss,
        maxWidth = 860.dp,
        headerAction = { IconAction(Icons.Outlined.Close, t("閉じる", "Close"), onClick = onDismiss) },
    ) {
        BoxWithConstraints {
            val twoColumns = maxWidth >= 560.dp
            val google: @Composable (Modifier) -> Unit = { m ->
                RecommendationCard(
                    t("Google サービスあり", "With Google services"),
                    t("Google Play services や Play ストアが必要なアプリに", "For apps that need Google Play services or the Play Store"),
                    recommendations.withGoogle,
                    t("この条件に合う、このPCで動く公式イメージはありません。", "No official image with these services runs on this PC."),
                    statusOf, m, onChoose,
                )
            }
            val plain: @Composable (Modifier) -> Unit = { m ->
                RecommendationCard(
                    t("Google サービスなし", "Without Google services"),
                    t("Google のサービスを使わないアプリや、軽い環境に", "For apps that don't use Google services, or a lighter setup"),
                    recommendations.withoutGoogle,
                    t("Google サービスを含まないと確認できる、このPCで動く公式イメージはありません。", "No official image confirmed to exclude these services runs on this PC."),
                    statusOf, m, onChoose,
                )
            }
            if (twoColumns) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { google(Modifier.weight(1f)); plain(Modifier.weight(1f)) }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { google(Modifier.fillMaxWidth()); plain(Modifier.fillMaxWidth()) }
            }
        }

        ExpandableSection(
            t("条件を指定して探す", "Search by conditions"),
            showAll,
            { showAll = !showAll },
            subtitle = t("このPCで使えるイメージ ${runnable.size} 件", "${runnable.size} images can run on this PC"),
        ) {
            if (runnable.isEmpty()) {
                Banner(BannerKind.WARNING, t("このバージョンには、このPCで動作するイメージがありません。", "No image for this version can run on this PC."))
            }
            if (facets.google.size > 1) Facet(
                t("Google サービス", "Google services"),
                t("Google Play services などを含むかどうかです。", "Whether Google Play services and similar are included."),
                facets.google.map { Choice(it.value, googleLabel(it.value, strings), it.enabled) }, conditions.google,
            ) { conditions = conditions.copy(google = it) }
            if (facets.kind.size > 1) Facet(
                t("イメージの種類", "Image type"),
                t("AOSP: 基本的な Android 環境。Google APIs: Google Play services を含む環境。Google Play: さらに Play ストアも含む環境。", "AOSP: basic Android. Google APIs: includes Google Play services. Google Play: also includes the Play Store."),
                facets.kind.map { Choice(it.value, kindLabel(it.value, strings), it.enabled) }, conditions.kind,
            ) { conditions = conditions.copy(kind = it) }
            if (facets.abi.size + blockedAbis.size > 1) Facet(
                "ABI",
                t("イメージが対象とする CPU の種類です。このPCと同じ種類だけが実用的な速度で動きます。", "The CPU type the image is built for. Only the type matching this PC runs at a practical speed."),
                facets.abi.map { Choice(it.value, it.value.id, it.enabled) } +
                    blockedAbis.map { Choice(it, it.id + t("（このPCでは不可）", " (not on this PC)"), false) },
                conditions.abi,
            ) { conditions = conditions.copy(abi = it) }
            if (facets.origin.size > 1) Facet(
                t("配布元", "Source"),
                null,
                facets.origin.map { Choice(it.value, originLabel(it.value, strings), it.enabled) }, conditions.origin,
            ) { conditions = conditions.copy(origin = it) }

            matches.forEach { image ->
                ImageRow(lab, image, statusOf(image), published, onChoose, onDetails = { detail = image })
            }
        }
        Spacer(Modifier.height(4.dp))
    }

    detail?.let { image -> ImageDetailDialog(lab, image, published) { detail = null } }
}

private data class Choice<T>(val value: T, val label: String, val enabled: Boolean)

@Composable
private fun <T : Any> Facet(label: String, help: String?, choices: List<Choice<T>>, selected: T?, onSelect: (T?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TermLabel(label, help)
        WrapRow {
            choices.forEach { choice ->
                FilterChip(
                    selected = selected == choice.value,
                    enabled = choice.enabled || selected == choice.value,
                    onClick = { onSelect(if (selected == choice.value) null else choice.value) },
                    label = { Text(choice.label) },
                )
            }
        }
    }
}

@Composable
private fun RecommendationCard(
    title: String,
    forWhom: String,
    recommendation: Recommendation?,
    noneText: String,
    statusOf: (SystemImage) -> ImageStatus,
    modifier: Modifier,
    onChoose: (SystemImage) -> Unit,
) {
    val strings = LocalStrings.current
    val scheme = MaterialTheme.colorScheme
    val has = recommendation != null
    Surface(
        modifier,
        color = if (has) scheme.secondaryContainer else scheme.surfaceContainerHigh,
        contentColor = if (has) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (has) {
                    ShapedIcon(Icons.Outlined.Star, size = 32.dp, shape = MaterialShapes.Sunny.toShape(), container = scheme.primary, content = scheme.onPrimary)
                    Spacer(Modifier.width(8.dp))
                }
                Text(title, style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.weight(1f))
            }
            Text(forWhom, style = MaterialTheme.typography.bodySmall)
            if (recommendation == null) {
                Text(noneText, style = MaterialTheme.typography.bodyMedium)
            } else {
                val image = recommendation.image
                val status = statusOf(image)
                Text(imageTitle(image, strings), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(strings.t(recommendation.reasonJa, recommendation.reasonEn), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                WrapRow {
                    StatusPill(status)
                    image.sizeBytes?.let { Pill(formatBytes(it)) }
                    if (image.engine == EngineKind.QEMU) Pill("QEMU")
                    if (recommendation.isPreview) Pill(t("プレビュー", "Preview"), scheme.tertiaryContainer, scheme.onTertiaryContainer)
                }
                Spacer(Modifier.height(4.dp))
                PrimaryAction(t("これを使う", "Use this"), modifier = Modifier.fillMaxWidth()) { onChoose(image) }
            }
        }
    }
}

@Composable
private fun ImageRow(
    lab: DroidHub,
    image: SystemImage,
    status: ImageStatus,
    published: Boolean,
    onChoose: (SystemImage) -> Unit,
    onDetails: () -> Unit,
) {
    val strings = LocalStrings.current
    val tasks by lab.downloads.tasks.collectAsState()
    val progress by lab.images.progress.collectAsState()
    val compat = HostCompatibility.evaluate(image, lab.backend.host, published)
    val notify = LocalNotifier.current
    var licensing by remember { mutableStateOf(false) }
    val onThisPc = status == ImageStatus.INSTALLED || status == ImageStatus.TESTED
    val downloading = tasks.any { it.tag == image.id && it.state.isActive } || progress[image.id]?.running == true
    // Where it goes is asked first, with its usual place already filled in, so a plain click on Download is enough.
    var askLocation by remember { mutableStateOf(false) }
    var location by remember { mutableStateOf<java.nio.file.Path?>(null) }
    val getImage = { askLocation = true }
    if (askLocation) {
        AppDialog(
            t("ダウンロード", "Download"), { askLocation = false }, maxWidth = 560.dp, subtitle = imageTitle(image, strings),
            actions = {
                androidx.compose.material3.TextButton(onClick = { askLocation = false }) { Text(t("キャンセル", "Cancel")) }
                PrimaryAction(t("ダウンロード", "Download")) {
                    askLocation = false
                    runCatching { lab.images.download(image, location) }
                        .onSuccess { notify(strings.t("ダウンロードを開始しました: ", "Download started: ") + image.displayName) }
                        .onFailure { notify(it.message ?: "Error") }
                }
            },
        ) {
            image.sizeBytes?.let { Text(t("サイズ: ", "Size: ") + formatBytes(it), style = MaterialTheme.typography.bodySmall) }
            ImageLocationRow(lab, image, location) { location = it }
        }
    }
    // Sits inside the expandable section, so it steps down to stand apart from it.
    InsetPanel(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            // Fills the row until the buttons no longer fit beside it, and then they wrap below.
            Column(Modifier.weight(1f).widthIn(min = 200.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(imageTitle(image, strings), style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                WrapRow {
                    StatusPill(status)
                    Pill(image.source.displayName.removeSuffix(" (community)"))
                    image.sizeBytes?.let { Pill(formatBytes(it)) }
                    if (image.apiLabel != null && image.apiLabel != image.apiLevel?.toString()) Pill("API ${image.apiLabel}")
                    if (image.engine == EngineKind.QEMU) Pill("QEMU")
                    if (image.pageSize16k) Pill("16 KB page")
                    if (image.channel != ReleaseChannel.STABLE) Pill(t("プレビュー", "Preview"), MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                }
                if (compat.level == CompatLevel.SOFTWARE_ONLY) {
                    Text(strings.t(compat.ja, compat.en), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                image.note?.takeIf { image.downloadUrl == null && !onThisPc }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(Icons.Outlined.Info, t("詳細", "Details"), onClick = onDetails)
                when {
                    // These exist only as source code or a manual bundle, so the distributor's guide is all there is.
                    image.downloadUrl == null && !onThisPc -> OutlinedAction(t("手順を見る", "Guide"), Icons.Outlined.OpenInNew, enabled = image.originUrl != null) { image.originUrl?.let(::openUrl) }
                    else -> {
                        when {
                            onThisPc -> HoverTip(t("インストール済み", "Installed")) { Icon(Icons.Outlined.CheckCircle, t("インストール済み", "Installed"), tint = LocalExtended.current.success) }
                            downloading -> LoadingIndicator(Modifier.size(28.dp))
                            else -> IconAction(Icons.Outlined.FileDownload, t("入手のみ", "Download only")) {
                                if (lab.images.isLicenseAccepted(image.licenseId)) getImage() else licensing = true
                            }
                        }
                        Spacer(Modifier.width(4.dp))
                        TonalAction(t("選択", "Select")) { onChoose(image) }
                    }
                }
            }
        }
    }
    if (licensing) {
        LicenseDialog(
            licenseId = image.licenseId.orEmpty(),
            text = lab.images.licenseTextFor(image.licenseId).orEmpty(),
            onAccept = {
                lab.images.recordLicenseAcceptance(image.licenseId.orEmpty())
                licensing = false
                getImage()
            },
            onDecline = { licensing = false },
        )
    }
}

@Composable
fun ImageDetailDialog(lab: DroidHub, image: SystemImage, emulatorPublished: Boolean, onClose: () -> Unit) {
    val strings = LocalStrings.current
    val compat = HostCompatibility.evaluate(image, lab.backend.host, emulatorPublished)
    val boots by lab.images.boots.collectAsState()
    val last = boots.lastOrNull { it.imageId == image.id }
    val status = lab.images.statusOf(image)
    AppDialog(
        image.displayName,
        onClose,
        maxWidth = 640.dp,
        actions = { TonalAction(t("閉じる", "Close"), onClick = onClose) },
    ) {
        WrapRow {
            StatusPill(status)
        }
        image.note?.let { Banner(BannerKind.INFO, it) }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            InfoRow(t("Android バージョン", "Android version"), image.androidVersion ?: t("非公表", "Not published"))
            InfoRow("API Level", image.apiLabel ?: t("非公表", "Not published"))
            InfoRow(t("配布元", "Source"), image.source.displayName)
            InfoRow(t("ビルド番号", "Build"), image.buildNumber)
            InfoRow("ABI", image.abi.id)
            InfoRow(t("種類", "Type"), image.flavor.label + (image.sdkTagDisplay?.let { " ($it)" }.orEmpty()))
            InfoRow(t("フォームファクタ", "Form factor"), image.formFactor.label)
            InfoRow("GMS", triLabel(image.hasGms))
            InfoRow(t("Play ストア", "Play Store"), triLabel(image.hasPlayStore))
            InfoRow(t("仮想化エンジン", "Engine"), if (image.engine == EngineKind.GOOGLE_EMULATOR) "Google Android Emulator" else "QEMU")
            InfoRow(t("カーネル情報", "Kernel"), image.kernelInfo ?: t("配布情報に記載なし", "Not stated by the distributor"))
            InfoRow(t("イメージ形式", "Format"), image.format.label)
            InfoRow(t("サイズ", "Size"), image.sizeBytes?.let(::formatBytes))
            InfoRow(t("公開日", "Published"), image.publishedAt)
            InfoRow(t("ライセンス", "License"), image.licenseId)
            image.licenseNote?.let { InfoRow(t("ライセンス注記", "License note"), it) }
            InfoRow(t("配布元URL", "Source URL"), image.originUrl)
            InfoRow("Download URL", image.downloadUrl, mono = true)
            InfoRow(t("チェックサム", "Checksum"), image.checksum?.let { "${it.algo}: ${it.value}" }, mono = true)
            image.minEmulatorRevision?.let { InfoRow(t("必要な Emulator", "Required Emulator"), ">= $it") }
            InfoRow(t("このPCでの動作", "On this PC"), strings.t(compat.ja, compat.en))
            InfoRow(
                t("起動確認", "Boot check"),
                last?.let { (if (it.success) t("成功 ", "Success ") else t("失敗 ", "Failed ")) + formatDate(it.atMillis) + " (${it.hostLabel})" }
                    ?: t("このPCでは未確認", "Not checked on this PC"),
            )
        }
    }
}

@Composable
fun LicenseDialog(licenseId: String, text: String, onAccept: () -> Unit, onDecline: () -> Unit) {
    AppDialog(
        t("ライセンスの確認", "License agreement") + ": $licenseId",
        onDecline,
        maxWidth = 680.dp,
        actions = {
            androidx.compose.material3.TextButton(onClick = onDecline) { Text(t("同意しない", "Decline")) }
            PrimaryAction(t("同意して続ける", "Accept and continue"), onClick = onAccept)
        },
    ) {
        Text(t("続行するには以下の条件への同意が必要です。", "You must accept these terms to continue."), fontWeight = FontWeight.Medium)
        Text(text, style = MaterialTheme.typography.bodySmall)
    }
}
