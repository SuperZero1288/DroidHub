package dev.droidhub.app.ui

import dev.droidhub.model.Foldables
import dev.droidhub.model.FoldableModel
import dev.droidhub.model.DeviceShape
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.droidhub.catalog.CatalogFilters
import dev.droidhub.catalog.CategoryCatalogs
import dev.droidhub.catalog.CompatLevel
import dev.droidhub.catalog.HostCompatibility
import dev.droidhub.catalog.ImageRecommender
import dev.droidhub.catalog.SdkToolPackage
import dev.droidhub.catalog.VersionEntry
import dev.droidhub.catalog.emulatorMeeting
import dev.droidhub.catalog.kind
import dev.droidhub.model.Abi
import dev.droidhub.model.DeviceCategory
import dev.droidhub.model.DevicePreset
import dev.droidhub.model.DevicePresets
import dev.droidhub.model.DeviceProfile
import dev.droidhub.model.EngineKind
import dev.droidhub.model.GpuMode
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.ImageStatusResolver
import dev.droidhub.model.NetworkMode
import dev.droidhub.model.QemuDisplay
import dev.droidhub.model.QemuGpu
import dev.droidhub.model.ReleaseChannel
import dev.droidhub.model.SystemImage
import dev.droidhub.model.needsNewerEmulatorThan
import dev.droidhub.platform.splitArguments
import dev.droidhub.platform.toPositiveIntOr
import dev.droidhub.services.DroidHub
import kotlinx.coroutines.launch

private data class Resolution(val label: String, val w: Int, val h: Int, val dpi: Int)

private fun resolutionsFor(category: DeviceCategory?): List<Resolution> = when (category) {
    DeviceCategory.TABLET -> listOf(
        Resolution("Tablet 2560x1600 (320dpi)", 2560, 1600, 320),
        Resolution("Tablet 1920x1200 (240dpi)", 1920, 1200, 240),
        Resolution("Tablet 1280x800 (160dpi)", 1280, 800, 160),
    )
    DeviceCategory.TV -> listOf(
        Resolution("TV 1080p 1920x1080 (320dpi)", 1920, 1080, 320),
        Resolution("TV 720p 1280x720 (213dpi)", 1280, 720, 213),
        Resolution("TV 4K 3840x2160 (640dpi)", 3840, 2160, 640),
    )
    DeviceCategory.WEAR -> listOf(
        Resolution("Wear Large Round 454x454 (320dpi)", 454, 454, 320),
        Resolution("Wear Small Round 384x384 (320dpi)", 384, 384, 320),
    )
    DeviceCategory.CAR -> listOf(
        Resolution("Automotive 1408x792 (160dpi)", 1408, 792, 160),
        Resolution("Automotive 1920x1080 (160dpi)", 1920, 1080, 160),
        Resolution("Automotive 1024x768 (160dpi)", 1024, 768, 160),
    )
    DeviceCategory.PC -> listOf(
        Resolution("Desktop 1920x1080 (160dpi)", 1920, 1080, 160),
        Resolution("Desktop 2560x1440 (160dpi)", 2560, 1440, 160),
        Resolution("Desktop 1280x720 (160dpi)", 1280, 720, 160),
    )
    else -> listOf(
        Resolution("Phone 1080x2400 (420dpi)", 1080, 2400, 420),
        Resolution("Phone 1080x1920 (420dpi)", 1080, 1920, 420),
        Resolution("Phone 720x1280 (320dpi)", 720, 1280, 320),
        Resolution("Small 480x800 (240dpi)", 480, 800, 240),
        Resolution("Legacy 320x480 (160dpi)", 320, 480, 160),
    )
}

/** The values in "advanced settings", shared by the create and edit dialogs. */
@Stable
class DeviceFormState(preset: DevicePreset) {
    var cpu by mutableStateOf(preset.cpuCores.toString())
    var ram by mutableStateOf(preset.ramMb.toString())
    var storage by mutableStateOf(preset.storageMb.toString())
    var width by mutableStateOf(preset.widthPx.toString())
    var height by mutableStateOf(preset.heightPx.toString())
    var dpi by mutableStateOf(preset.dpi.toString())
    var network by mutableStateOf(NetworkMode.FULL)
    var gpu by mutableStateOf(GpuMode.AUTO)
    var extra by mutableStateOf("")
    var qemuGpu by mutableStateOf<QemuGpu?>(null)
    var qemuDisplay by mutableStateOf(QemuDisplay.DEFAULT)
    var bootFromIso by mutableStateOf(true)

    fun apply(preset: DevicePreset) {
        cpu = preset.cpuCores.toString()
        ram = preset.ramMb.toString()
        storage = preset.storageMb.toString()
        width = preset.widthPx.toString()
        height = preset.heightPx.toString()
        dpi = preset.dpi.toString()
    }

    fun load(p: DeviceProfile) {
        cpu = p.cpuCores.toString(); ram = p.ramMb.toString(); storage = p.storageMb.toString()
        width = p.widthPx.toString(); height = p.heightPx.toString(); dpi = p.dpi.toString()
        network = p.network; gpu = p.gpu; extra = p.extraArgs.joinToString(" ")
        qemuGpu = p.qemu?.gpu; qemuDisplay = p.qemu?.display ?: QemuDisplay.DEFAULT; bootFromIso = p.qemu?.bootFromIso ?: true
    }

    fun applyTo(base: DeviceProfile, preset: DevicePreset): DeviceProfile = base.copy(
        cpuCores = cpu.toPositiveIntOr(preset.cpuCores),
        ramMb = ram.toPositiveIntOr(preset.ramMb),
        storageMb = storage.toPositiveIntOr(preset.storageMb),
        widthPx = width.toPositiveIntOr(preset.widthPx),
        heightPx = height.toPositiveIntOr(preset.heightPx),
        dpi = dpi.toPositiveIntOr(preset.dpi),
        network = network,
        gpu = gpu,
        extraArgs = splitArguments(extra),
    )
}

/**
 * Basic settings are all a beginner needs: device type, Android version, the recommended image and a name, each
 * already filled in. Everything else waits inside "advanced settings", which holds suggested values too.
 */
@Composable
fun CreateDeviceDialog(
    lab: DroidHub,
    request: CreateDeviceRequest,
    onCreatedOrQueued: () -> Unit,
    onOpenCatalog: () -> Unit,
    onClose: () -> Unit,
) {
    val strings = LocalStrings.current
    val notify = LocalNotifier.current
    val scope = rememberCoroutineScope()
    val settings by lab.settings.collectAsState()
    val catalog by lab.catalog.collectAsState()
    val installed by lab.images.installed.collectAsState()
    val boots by lab.images.boots.collectAsState()
    val engines by lab.devices.engineStatus.collectAsState()
    val qemu by lab.qemuSetup.state.collectAsState()
    val host = lab.backend.host
    val published = catalog.snapshot.emulatorPublishedForHost
    val installedIds = remember(installed) { installed.map { it.imageId }.toSet() }
    val statusOf: (SystemImage) -> ImageStatus = { ImageStatusResolver.resolve(it, it.id in installedIds, boots) }
    val all = remember(catalog, installed) { (catalog.snapshot.images + installed.map { it.metadata }).distinctBy { it.id } }

    var category by remember { mutableStateOf(request.category ?: request.image?.let(DeviceCategory::of) ?: DeviceCategory.PHONE) }
    // A phone can be foldable: there are no foldable images, only definitions of the device run on a phone image.
    var shape by remember { mutableStateOf(DeviceShape.STANDARD) }
    var foldableId by remember { mutableStateOf<String?>(null) }
    val model: FoldableModel? = if (category != DeviceCategory.PHONE || shape == DeviceShape.STANDARD) null
        else Foldables.of(shape).firstOrNull { it.id == foldableId } ?: Foldables.of(shape).firstOrNull()
    var includePreviews by remember { mutableStateOf(settings.includePreviewChannels || request.image?.channel?.let { it != ReleaseChannel.STABLE } == true) }

    val entries = remember(all, category, includePreviews, published, model) {
        val images = CategoryCatalogs.filter(
            CategoryCatalogs.imagesFor(category, all),
            CatalogFilters(includePreviews = includePreviews, runnableOnly = true),
            host, published, statusOf,
        ).filter { (it.downloadUrl != null || it.id in installedIds) && (model == null || model.supports(it)) }
        CategoryCatalogs.build(category, images, host, published, statusOf)
    }

    var versionKey by remember { mutableStateOf(request.image?.let { i -> i.apiLevel?.let { "api-$it" } ?: "unversioned-${i.source}" }) }
    val entry: VersionEntry? = entries.versions.firstOrNull { it.key == versionKey }
        ?: entries.versions.firstOrNull { it.recommended }
        ?: entries.versions.firstOrNull()

    val recommendations = remember(entry, boots, installedIds, published) {
        entry?.let { ImageRecommender.recommend(it.images, host, published, statusOf) }
    }
    var chosenId by remember { mutableStateOf(request.image?.id) }
    val image: SystemImage? = entry?.images?.firstOrNull { it.id == chosenId }
        ?: recommendations?.withGoogle?.image
        ?: recommendations?.withoutGoogle?.image
        ?: entry?.images?.firstOrNull()

    val preset = remember(category, image?.id, model) {
        DevicePresets.fitted(DevicePresets.forCategory(category), image).let { p ->
            model?.let { p.copy(widthPx = it.widthPx, heightPx = it.heightPx, dpi = it.dpi) } ?: p
        }
    }
    val form = remember { DeviceFormState(preset) }
    var lastPreset by remember { mutableStateOf(preset) }
    if (lastPreset != preset) {
        // A new device type or image brings its own suggested values.
        form.apply(preset)
        lastPreset = preset
    }

    var nameEdited by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val suggestedName = (entry?.release?.let { "Android ${it.version} " } ?: "") + (model?.name ?: category.title())
    if (!nameEdited && name != suggestedName) name = suggestedName

    var advanced by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var licenseQueue by remember { mutableStateOf<List<String>>(emptyList()) }
    /** Where a downloaded image goes. Null is its usual place. */
    var imageLocation by remember(image?.id) { mutableStateOf<java.nio.file.Path?>(null) }
    /** Where the device's own data goes. Null is the device data folder in Settings. */
    var deviceLocation by remember { mutableStateOf<java.nio.file.Path?>(null) }

    val onThisPc = image != null && image.id in installedIds
    val emulatorMissing = image?.engine == EngineKind.GOOGLE_EMULATOR && engines[EngineKind.GOOGLE_EMULATOR]?.available == false
    val adbMissing = image?.engine == EngineKind.GOOGLE_EMULATOR && lab.paths.adb == null
    val qemuMissing = image?.engine == EngineKind.QEMU && !qemu.installed
    val tools = catalog.snapshot.tools
    fun latestTool(path: String): SdkToolPackage? = tools.firstOrNull { it.path == path && it.channel == ReleaseChannel.STABLE && it.archive != null }
    // An image can declare a newer Emulator than the one installed. Running that pair can crash, so it's updated too.
    val emulatorOutdated = image?.engine == EngineKind.GOOGLE_EMULATOR && image.needsNewerEmulatorThan(engines[EngineKind.GOOGLE_EMULATOR]?.version)
    val emulatorPackage = tools.emulatorMeeting(image?.minEmulatorRevision)
    val toolsToFetch = buildList {
        if (emulatorMissing || emulatorOutdated) emulatorPackage?.let(::add)
        if (adbMissing) latestTool("platform-tools")?.let(::add)
    }

    fun proceed() {
        val selected = image ?: return
        saving = true
        error = null
        scope.launch {
            try {
                toolsToFetch.forEach { lab.images.downloadTool(it) }
                if (selected.id !in installedIds) lab.images.download(selected, imageLocation)
                val base = DeviceProfile(
                    id = "", name = name.trim(), engine = selected.engine, imageId = selected.id, image = selected, hardware = preset.hardware,
                    foldableId = model?.id, location = deviceLocation?.toString(),
                )
                val profile = form.applyTo(base, preset)
                val finished = lab.devices.createOrQueue(profile.withQemuDefaults(form, lab, selected))
                notify(
                    if (finished != null) strings.t("作成しました: ", "Created: ") + finished.name
                    else strings.t("ダウンロード後に自動で作成します: ", "It will be created after the download: ") + profile.name,
                )
                onCreatedOrQueued()
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                saving = false
            }
        }
    }

    /** Terms are accepted one at a time, in the user's own dialog. Declining stops everything. */
    fun confirmLicensesThenProceed() {
        val needed = (listOfNotNull(image?.takeIf { it.id !in installedIds }?.licenseId) + toolsToFetch.mapNotNull { it.licenseId })
            .distinct().filterNot { lab.images.isLicenseAccepted(it) }
        if (needed.isEmpty()) proceed() else licenseQueue = needed
    }

    AppDialog(
        title = t("端末を作成", "Create device"),
        subtitle = t("基本設定だけで作成できます。おすすめの値が入っています。", "The basics are enough. Recommended values are already filled in."),
        onDismiss = onClose,
        maxWidth = 720.dp,
        headerAction = { IconAction(Icons.Outlined.Close, t("閉じる", "Close"), onClick = onClose) },
        actions = {
            TextButton(onClick = onClose) { Text(t("キャンセル", "Cancel")) }
            PrimaryAction(
                when {
                    image == null -> t("作成", "Create")
                    onThisPc -> t("作成", "Create")
                    else -> t("ダウンロードして作成", "Download and create")
                },
                enabled = !saving && image != null && name.isNotBlank() && !qemuMissing,
            ) { confirmLicensesThenProceed() }
        },
    ) {
        TermLabel(t("端末の種類", "Device type"))
        CategorySelector(category) {
            category = it
            versionKey = null
            chosenId = null
        }
        AnimatedVisibility(
            category == DeviceCategory.PHONE,
            enter = expandVertically(AppMotion.settle()) + fadeIn(AppMotion.effects()),
            exit = shrinkVertically(AppMotion.settle()) + fadeOut(AppMotion.fastEffects()),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ShapeSelector(shape) {
                    shape = it
                    foldableId = null
                    versionKey = null
                    chosenId = null
                }
                AnimatedContent(model, transitionSpec = { fadeIn(AppMotion.effects()) togetherWith fadeOut(AppMotion.fastEffects()) }, label = "foldableModel") { current ->
                    if (current != null) FoldableModelField(current) { foldableId = it.id; versionKey = null; chosenId = null }
                }
            }
        }

        if (entries.versions.isEmpty()) {
            EmptyState(
                Icons.Outlined.Inventory2,
                t("このPCで使える ${category.tabLabel} 向けイメージがありません", "No ${category.tabLabel} images can run on this PC"),
                t("カタログで配布状況を確認できます。", "You can check what's published in the catalog."),
                action = { TonalAction(t("カタログを開く", "Open catalog"), onClick = onOpenCatalog) },
            )
        } else {
            SelectField(
                t("Android バージョン", "Android version"),
                entry,
                entries.versions,
                { e ->
                    when {
                        e == null -> "—"
                        e.release == null -> e.source?.displayName ?: strings.t("バージョン非公表の配布物", "Builds without a published version")
                        else -> "Android ${e.release!!.version} (API ${e.release!!.apiLevel})" + if (e.recommended) strings.t("  おすすめ", "  Recommended") else ""
                    }
                },
                Modifier.fillMaxWidth(),
            ) { e ->
                versionKey = e?.key
                chosenId = null
            }

            TermLabel(
                t("おすすめイメージ", "Recommended image"),
                t("イメージは端末の中身です。「Google サービスあり」は Play ストアや Google ログインを使うアプリ向けです。", "The image is what runs on the device. \"With Google services\" is for apps using the Play Store or Google sign-in."),
            )
            val google = recommendations?.withGoogle
            val plain = recommendations?.withoutGoogle
            BoxWithConstraints {
                val two = maxWidth >= 520.dp && google != null && plain != null
                val first: @Composable (Modifier) -> Unit = { m ->
                    google?.let { ChoiceCard(t("Google サービスあり", "With Google services"), imageTitle(it.image, strings), strings.t(it.reasonJa, it.reasonEn), image?.id == it.image.id, m) { chosenId = it.image.id } }
                }
                val second: @Composable (Modifier) -> Unit = { m ->
                    plain?.let { ChoiceCard(t("Google サービスなし", "Without Google services"), imageTitle(it.image, strings), strings.t(it.reasonJa, it.reasonEn), image?.id == it.image.id, m) { chosenId = it.image.id } }
                }
                if (two) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { first(Modifier.weight(1f)); second(Modifier.weight(1f)) }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { first(Modifier.fillMaxWidth()); second(Modifier.fillMaxWidth()) }
                }
            }
            if (google == null && plain == null) {
                Text(
                    t("このバージョンには、おすすめできる公式イメージがありません。下のボタンから選んでください。", "This version has no official image to recommend. Choose one with the button below."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (image != null && image.id != google?.image?.id && image.id != plain?.image?.id) {
                ChoiceCard(t("選択中のイメージ", "Selected image"), imageTitle(image, strings), image.source.displayName, true, Modifier.fillMaxWidth()) {}
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                image?.let {
                    Text(
                        if (onThisPc) t("このPCにインストール済みです", "Already on this PC")
                        else t("ダウンロード: ", "Download: ") + formatBytes(it.sizeBytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
                TextButton(onClick = { picking = true }) { Text(t("他のイメージから選ぶ", "Choose another image")) }
            }
            if (image != null && !onThisPc) {
                ImageLocationRow(lab, image, imageLocation) { imageLocation = it }
            }
        }

        OutlinedTextField(
            name,
            { name = it; nameEdited = true },
            label = { Text(t("端末名", "Device name")) },
            singleLine = true,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth(),
        )
        DeviceLocationRow(lab, deviceLocation) { deviceLocation = it }

        if (emulatorMissing || adbMissing) {
            Banner(
                BannerKind.INFO,
                t("Android Emulator などの必要なツールも一緒に導入します。", "The required tools, including the Android Emulator, are installed along with it."),
            )
        }
        if (emulatorOutdated) {
            val installed = engines[EngineKind.GOOGLE_EMULATOR]?.version.orEmpty()
            val required = image?.minEmulatorRevision.orEmpty()
            if (emulatorPackage != null) {
                Banner(
                    BannerKind.INFO,
                    t("Android Emulator も ${emulatorPackage.revision} に更新します", "Android Emulator is also updated to ${emulatorPackage.revision}"),
                    detail = t(
                        "このイメージには $required 以上が必要です（現在 $installed）。SDK を共有する Android Studio も同じ Emulator を使います。",
                        "This image needs $required or later (currently $installed). Android Studio sharing this SDK uses the same Emulator.",
                    ),
                )
            } else {
                Banner(
                    BannerKind.WARNING,
                    t("このイメージに必要な Android Emulator が見つかりません", "The Android Emulator this image needs wasn't found"),
                    detail = t(
                        "$required 以上が必要ですが（現在 $installed）、このPC向けに配布されているものを確認できません。作成しても起動できません。",
                        "It needs $required or later (currently $installed), and no such package could be found for this PC. A device made from it won't start.",
                    ),
                )
            }
        }
        if (qemuMissing) {
            Banner(BannerKind.WARNING, t("このイメージの実行には QEMU が必要です。先に導入してください。", "This image runs in QEMU. Install it first."))
            QemuSetupPanel(lab)
        }
        image?.let { HostCompatibility.evaluate(it, host, published) }?.takeIf { it.level == CompatLevel.SOFTWARE_ONLY }?.let {
            Banner(BannerKind.WARNING, strings.t(it.ja, it.en))
        }

        ExpandableSection(
            t("詳細設定", "Advanced settings"),
            advanced,
            { advanced = !advanced },
            subtitle = t("CPU、メモリー、画面、ネットワークなど。変更しなくても動きます。", "CPU, memory, screen, network and more. Fine to leave as they are."),
        ) {
            if (entry != null && image != null) {
                ImageVariantFields(entry, image, installedIds) { chosenId = it.id }
            }
            DeviceSettingsFields(form, image?.engine, category, showIsoOption = false, frozeAboveRamMb = DevicePresets.frozeAboveRamMb(image), foldable = model)
            WrapRowPreview(includePreviews) { includePreviews = it }
        }
        error?.let { Banner(BannerKind.ERROR, it) }
    }

    if (picking && entry != null) {
        ImagePickerDialog(lab, category, entry, onChoose = { chosenId = it.id; picking = false }, onDismiss = { picking = false })
    }
    licenseQueue.firstOrNull()?.let { id ->
        LicenseDialog(
            id,
            lab.images.licenseTextFor(id).orEmpty(),
            onAccept = {
                lab.images.recordLicenseAcceptance(id)
                val rest = licenseQueue.drop(1)
                licenseQueue = rest
                if (rest.isEmpty()) proceed()
            },
            onDecline = { licenseQueue = emptyList() },
        )
    }
}

@Composable
private fun WrapRowPreview(value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(value, onChange)
        Text(t("プレビュー版の Android も選択肢に含める", "Include preview versions of Android"), style = MaterialTheme.typography.bodyMedium)
    }
}

/** Ordinary, opening sideways like a book, or folding in half lengthwise. */
@Composable
private fun ShapeSelector(selected: DeviceShape, onSelect: (DeviceShape) -> Unit) {
    val strings = LocalStrings.current
    TermLabel(
        t("端末の形", "Shape"),
        t("フォルダブルは、普通のスマートフォン用イメージに折りたたみの仕組みを加えて動かします。対応する Android は新しいものだけです。", "A foldable runs an ordinary phone image with a hinge added. Only recent Android versions support it."),
    )
    Segmented(DeviceShape.entries, selected, { s ->
        when (s) {
            DeviceShape.STANDARD -> strings.t("ストレート", "Standard")
            DeviceShape.FOLD -> strings.t("横開き（Fold）", "Opens sideways (Fold)")
            DeviceShape.FLIP -> strings.t("縦折り（Flip）", "Folds in half (Flip)")
        }
    }, onSelect)
}

/** The models of the chosen shape, with what each needs and how its screens are laid out. */
@Composable
private fun FoldableModelField(model: FoldableModel, onSelect: (FoldableModel) -> Unit) {
    val strings = LocalStrings.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SelectField(
            t("機種", "Model"),
            model,
            Foldables.of(model.shape),
            { m -> m?.let { it.name + strings.t("（API ${it.minApi} 以上）", " (API ${it.minApi} or later)") } ?: "—" },
            Modifier.fillMaxWidth(),
        ) { m -> m?.let(onSelect) }
        Text(foldableScreens(model), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "Open 2076 × 2152 · closed 1080 × 2424 (outer screen)", or the flip's single screen. */
@Composable
internal fun foldableScreens(model: FoldableModel): String {
    val open = "${model.widthPx} × ${model.heightPx}"
    return model.folded?.let { t("開いたとき $open・閉じたとき ${it.width} × ${it.height}（外側の画面）", "Open $open · closed ${it.width} × ${it.height} (outer screen)") }
        ?: t("画面 $open（半分に折りたたむ）", "Screen $open (folds in half)")
}

/** Six connected toggle buttons. They wrap to two rows when the window is narrow. */
@Composable
private fun CategorySelector(selected: DeviceCategory, onSelect: (DeviceCategory) -> Unit) {
    BoxWithConstraints {
        val rows = if (maxWidth >= 480.dp) listOf(DeviceCategory.entries) else DeviceCategory.entries.chunked(3)
        Column(verticalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            rows.forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                    row.forEachIndexed { index, item ->
                        ToggleButton(
                            checked = selected == item,
                            onCheckedChange = { onSelect(item) },
                            shapes = when (index) {
                                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                row.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                            },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(item.icon(), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(item.tabLabel, maxLines = 1, overflow = TextOverflow.Clip, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceCard(heading: String, title: String, detail: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        color = if (selected) scheme.secondaryContainer else scheme.surfaceContainerHigh,
        contentColor = if (selected) scheme.onSecondaryContainer else scheme.onSurface,
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(heading, style = MaterialTheme.typography.labelMedium)
                Text(title, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(detail, style = MaterialTheme.typography.bodySmall)
            }
            if (selected) Icon(Icons.Outlined.Check, t("選択中", "Selected"), Modifier.size(20.dp), tint = scheme.primary)
        }
    }
}

/** ABI and engine only change among images of the same kind, so advanced users can't pick a mismatched combination. */
@Composable
private fun ImageVariantFields(entry: VersionEntry, image: SystemImage, installedIds: Set<String>, onSelect: (SystemImage) -> Unit) {
    val sameKind = entry.images.filter { it.kind == image.kind && it.hasGms == image.hasGms && it.pageSize16k == image.pageSize16k && it.apiLabel == image.apiLabel }
    val abis: List<Abi> = sameKind.map { it.abi }.distinct()
    val engineOptions = entry.images.filter { it.hasGms == image.hasGms }.map { it.engine }.distinct()
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        SelectField(
            "ABI", image.abi, abis, Abi::id, Modifier.weight(1f), enabled = abis.size > 1,
        ) { abi -> sameKind.firstOrNull { it.abi == abi }?.let(onSelect) }
        HelpTip(t("イメージが対象とする CPU の種類です。このPCで動くものだけを選べます。", "The CPU type the image is built for. Only those that run on this PC can be chosen."))
        SelectField(
            t("仮想化エンジン", "Virtualization engine"),
            image.engine,
            engineOptions,
            { if (it == EngineKind.GOOGLE_EMULATOR) "Android Emulator" else "QEMU" },
            Modifier.weight(1f),
            enabled = engineOptions.size > 1,
        ) { engine ->
            entry.images.firstOrNull { it.engine == engine && it.hasGms == image.hasGms }?.let(onSelect)
        }
        HelpTip(t("端末を動かすソフトです。イメージごとに決まっていて、公式イメージは Android Emulator、PC 向け移植版は QEMU を使います。", "The software that runs the device. It depends on the image: official images use the Android Emulator, PC ports use QEMU."))
    }
    if (image.id !in installedIds && image.licenseNote != null) {
        Text(image.licenseNote!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** CPU, memory, screen, graphics, network and start options. Used when creating and when editing. */
@Composable
fun DeviceSettingsFields(form: DeviceFormState, engine: EngineKind?, category: DeviceCategory?, showIsoOption: Boolean, frozeAboveRamMb: Int? = null, foldable: FoldableModel? = null) {
    val strings = LocalStrings.current
    val cores = Runtime.getRuntime().availableProcessors()
    val resolutions = remember(category) { resolutionsFor(category) }
    TermLabel(t("性能", "Performance"), t("RAM は端末が使うメモリー、ストレージは端末内の保存容量です。増やすほどこのPCの資源を使います。", "RAM is the device's memory and storage is its internal space. Higher values use more of this PC's resources."))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        NumberField(t("CPU コア数", "CPU cores"), form.cpu, Modifier.weight(1f), suffix = "/ $cores") { form.cpu = it }
        NumberField("RAM", form.ram, Modifier.weight(1f), suffix = "MB") { form.ram = it }
        NumberField(t("ストレージ", "Storage"), form.storage, Modifier.weight(1f), suffix = "MB") { form.storage = it }
    }
    if (frozeAboveRamMb != null && (form.ram.toIntOrNull() ?: 0) > frozeAboveRamMb) {
        Banner(
            BannerKind.WARNING,
            t("この RAM では起動の途中で止まることがあります", "This much RAM can freeze it while starting"),
            detail = t(
                "この Android では RAM 4096 MB で起動が止まりました。${DevicePresets.OLD_ANDROID_RAM_MB} MB をおすすめします。",
                "This Android version froze with 4096 MB of RAM. ${DevicePresets.OLD_ANDROID_RAM_MB} MB is recommended.",
            ),
            action = { TonalAction(t("${DevicePresets.OLD_ANDROID_RAM_MB} MB にする", "Use ${DevicePresets.OLD_ANDROID_RAM_MB} MB")) { form.ram = DevicePresets.OLD_ANDROID_RAM_MB.toString() } },
        )
    }
    TermLabel(t("画面", "Screen"), t("DPI は画面の細かさです。大きいほど文字やボタンが大きく表示されます。", "DPI is how fine the screen is. Higher values show text and buttons larger."))
    if (foldable != null) {
        // The hinge and the outer screen are laid out on this exact screen, so it isn't changed by hand.
        Text(
            t("フォルダブルの画面は機種の定義に従います: ", "A foldable's screen follows its definition: ") + foldableScreens(foldable),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else SelectField(
        t("解像度", "Resolution"),
        resolutions.firstOrNull { it.w.toString() == form.width && it.h.toString() == form.height && it.dpi.toString() == form.dpi },
        resolutions,
        { it?.label ?: strings.t("カスタム", "Custom") },
        Modifier.fillMaxWidth(),
    ) { p -> if (p != null) { form.width = p.w.toString(); form.height = p.h.toString(); form.dpi = p.dpi.toString() } }
    if (foldable == null) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        NumberField(t("幅", "Width"), form.width, Modifier.weight(1f), suffix = "px") { form.width = it }
        NumberField(t("高さ", "Height"), form.height, Modifier.weight(1f), suffix = "px") { form.height = it }
        NumberField("DPI", form.dpi, Modifier.weight(1f)) { form.dpi = it }
    }
    TermLabel(t("グラフィックとネットワーク", "Graphics and network"), t("GPU は描画の方法です。表示が乱れるときは Software を試してください。ネットワークは通信速度の再現に使います。", "GPU is how the screen is drawn. Try Software if the display glitches. Network simulates connection speeds."))
    val networkOptions = if (engine == EngineKind.QEMU) listOf(NetworkMode.FULL, NetworkMode.NONE) else NetworkMode.entries.filter { it != NetworkMode.NONE }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SelectField(t("ネットワーク", "Network"), form.network, networkOptions, { it.label }, Modifier.weight(1f)) { form.network = it }
        if (engine != EngineKind.QEMU) {
            SelectField("GPU", form.gpu, GpuMode.entries, { it.label }, Modifier.weight(1f)) { form.gpu = it }
        }
    }
    if (engine == EngineKind.QEMU) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SelectField("GPU", form.qemuGpu, listOf<QemuGpu?>(null) + QemuGpu.entries, { it?.label ?: strings.t("推奨（イメージに合わせる）", "Recommended for this image") }, Modifier.weight(1f)) { form.qemuGpu = it }
            SelectField(t("表示方式", "Display"), form.qemuDisplay, QemuDisplay.entries, { it.name }, Modifier.weight(1f)) { form.qemuDisplay = it }
        }
        if (showIsoOption) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(form.bootFromIso, { form.bootFromIso = it })
                Text(t("ISO から起動する（インストール後はオフ）", "Boot from ISO (turn off after installing)"))
            }
        }
    }
    OutlinedTextField(
        form.extra, { form.extra = it },
        label = { Text(t("その他の起動オプション", "Other start options")) },
        supportingText = { Text(t("シェルを介さず、そのままエンジンへ渡します", "Passed directly to the engine, without a shell")) },
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
    )
}

/** QEMU devices need their distribution's defaults merged with what the form chose. */
private fun DeviceProfile.withQemuDefaults(form: DeviceFormState, lab: DroidHub, image: SystemImage): DeviceProfile {
    if (engine != EngineKind.QEMU) return this
    val installed = lab.images.find(image.id)
    val starting = qemu ?: installed?.let { dev.droidhub.engine.qemu.QemuProfiles.defaultsFor(it) }
    return copy(qemu = starting?.copy(gpu = form.qemuGpu ?: starting.gpu, display = form.qemuDisplay, bootFromIso = form.bootFromIso))
}

/** Editing keeps the image and shows the settings directly, since whoever opens it came here to change them. */
@Composable
fun EditDeviceDialog(lab: DroidHub, device: DeviceProfile, onClose: () -> Unit) {
    val strings = LocalStrings.current
    val notify = LocalNotifier.current
    val scope = rememberCoroutineScope()
    val category = device.image?.let(DeviceCategory::of)
    val preset = remember(device.id) { DevicePresets.forCategory(category ?: DeviceCategory.PHONE) }
    val form = remember(device.id) { DeviceFormState(preset).also { it.load(device) } }
    var name by remember(device.id) { mutableStateOf(device.name) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AppDialog(
        t("端末の設定変更", "Edit device"),
        onClose,
        subtitle = device.image?.displayName,
        maxWidth = 720.dp,
        actions = {
            TextButton(onClick = onClose) { Text(t("キャンセル", "Cancel")) }
            PrimaryAction(t("保存", "Save"), enabled = !saving && name.isNotBlank()) {
                saving = true
                error = null
                scope.launch {
                    try {
                        val updated = form.applyTo(device.copy(name = name.trim()), preset)
                        val withQemu = if (updated.engine == EngineKind.QEMU) {
                            updated.copy(qemu = updated.qemu?.let { it.copy(gpu = form.qemuGpu ?: it.gpu, display = form.qemuDisplay, bootFromIso = form.bootFromIso) })
                        } else updated
                        lab.devices.updateSettings(withQemu)
                        notify(strings.t("保存しました: ", "Saved: ") + name)
                        onClose()
                    } catch (e: Exception) {
                        error = e.message ?: e.javaClass.simpleName
                    } finally {
                        saving = false
                    }
                }
            }
        },
    ) {
        OutlinedTextField(name, { name = it }, label = { Text(t("端末名", "Device name")) }, singleLine = true, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth())
        DeviceSettingsFields(form, device.engine, category, showIsoOption = device.qemu?.isoPath != null, frozeAboveRamMb = DevicePresets.frozeAboveRamMb(device.image), foldable = device.foldable)
        error?.let { Banner(BannerKind.ERROR, it) }
    }
}
