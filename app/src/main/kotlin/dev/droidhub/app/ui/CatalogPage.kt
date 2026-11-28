package dev.droidhub.app.ui

import androidx.compose.material.icons.outlined.DevicesFold
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.droidhub.catalog.CatalogFilters
import dev.droidhub.catalog.CategoryCatalogs
import dev.droidhub.catalog.ImageOrigin
import dev.droidhub.catalog.OsFamily
import dev.droidhub.catalog.VersionEntry
import dev.droidhub.catalog.osFamily
import dev.droidhub.model.Abi
import dev.droidhub.model.AndroidReleases
import dev.droidhub.model.DeviceCategory
import dev.droidhub.model.FormFactor
import dev.droidhub.model.ImageSource
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.ImageStatusResolver
import dev.droidhub.model.ReleaseChannel
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import dev.droidhub.platform.QemuSetupAction
import dev.droidhub.services.DroidHub
import dev.droidhub.services.QemuSetupPhase
import dev.droidhub.services.QemuSetupState

/**
 * Six separate catalogs, one per device type. An image is shown in the catalog its SDK tag belongs to and nowhere
 * else. Choosing a version opens the selection dialog rather than a list of images.
 */
@Composable
fun CatalogPage(lab: DroidHub) {
    val catalog by lab.catalog.collectAsState()
    val installed by lab.images.installed.collectAsState()
    val boots by lab.images.boots.collectAsState()
    val settings by lab.settings.collectAsState()
    val qemu by lab.qemuSetup.state.collectAsState()
    val ui = LocalAppUi.current
    val snapshot = catalog.snapshot
    val category = ui.catalogCategory

    var filters by remember { mutableStateOf(CatalogFilters(includePreviews = settings.includePreviewChannels, runnableOnly = !settings.showUnsupportedImages)) }
    var filtersOpen by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<VersionEntry?>(null) }

    val installedIds = remember(installed) { installed.map { it.imageId }.toSet() }
    val statusOf: (SystemImage) -> ImageStatus = { image -> ImageStatusResolver.resolve(image, image.id in installedIds, boots) }
    val host = lab.backend.host
    val published = snapshot.emulatorPublishedForHost

    // Installed images stay listed even if the distributor stops publishing them, and custom images only exist here.
    val all = remember(snapshot, installed) { (snapshot.images + installed.map { it.metadata }).distinctBy { it.id } }
    val categoryImages = remember(all, category) { CategoryCatalogs.imagesFor(category, all) }
    val entries = remember(categoryImages, filters, boots, installedIds, published) {
        CategoryCatalogs.build(
            category,
            CategoryCatalogs.filter(categoryImages, filters, host, published, statusOf),
            host, published, statusOf,
        )
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader(
            t("Android カタログ", "Android Catalog"),
            t("端末の種類と Android バージョンを選びます", "Choose a device type and an Android version"),
        ) {
            if (catalog.refreshing) LoadingIndicator(Modifier.size(32.dp))
            OutlinedAction(t("更新", "Refresh"), Icons.Outlined.Refresh, enabled = !catalog.refreshing) { lab.refreshCatalog() }
        }

        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val tabs: @Composable () -> Unit = {
                DeviceCategory.entries.forEach { item ->
                    Tab(
                        selected = category == item,
                        onClick = {
                            ui.catalogCategory = item
                            // Filters depend on the category: an ABI chosen under TV may not exist under Wear.
                            filters = filters.copy(apiLevel = null, origin = null, google = null, abi = null, installed = null, bootChecked = null)
                        },
                        text = { Text(item.tabLabel, maxLines = 1) },
                        icon = { Icon(item.icon(), null) },
                    )
                }
            }
            val selected = DeviceCategory.entries.indexOf(category)
            if (maxWidth < 480.dp) {
                // Six equal tabs would cut their labels off, so a narrow window scrolls them instead.
                PrimaryScrollableTabRow(selectedTabIndex = selected, containerColor = Color.Transparent, edgePadding = 8.dp, divider = {}, tabs = tabs)
            } else {
                PrimaryTabRow(selectedTabIndex = selected, containerColor = Color.Transparent, modifier = Modifier.padding(horizontal = sideGutter(maxWidth)), divider = {}, tabs = tabs)
            }
        }

        val listState = rememberLazyListState()
        AnimatedContent(
            targetState = category,
            transitionSpec = { AppMotion.pageChange() },
            label = "category",
            modifier = Modifier.weight(1f),
        ) { current ->
            BoxWithConstraints(Modifier.fillMaxSize()) {
                if (current != category) return@BoxWithConstraints
                // Long rows are hard to follow across a very wide window, so the list keeps a comfortable width.
                val gutter = sideGutter(maxWidth)
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = gutter, end = gutter, top = 16.dp, bottom = PageGutter),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(key = "intro") {
                        CategoryIntro(current, entries.versions.firstOrNull { it.recommended }) { entry -> picking = entry }
                        Spacer(Modifier.height(12.dp))
                    }
                    item(key = "imageLocation") {
                        // Where downloads from this page go, unless one is given its own place when it starts.
                        InsetPanel(Modifier.fillMaxWidth()) { DefaultImageLocationRow(lab) }
                        Spacer(Modifier.height(12.dp))
                    }
                    if (current == DeviceCategory.PC && !qemu.installed) {
                        item(key = "qemu") {
                            QemuNeededBanner(lab, qemu)
                            Spacer(Modifier.height(12.dp))
                        }
                    }
                    item(key = "filters") {
                        FilterBar(current, all, filters, filtersOpen, { filtersOpen = !filtersOpen }) { filters = it }
                        Spacer(Modifier.height(12.dp))
                    }
                    snapshot.sources.filter { !it.ok || it.fromCache }.forEach { s ->
                        item(key = "source-${s.source}") {
                            Banner(
                                if (s.ok) BannerKind.INFO else BannerKind.WARNING,
                                s.source.displayName + ": " + if (s.ok) t("キャッシュを表示中（オフライン）", "Showing cached data (offline)") else t("取得できませんでした", "Couldn't fetch"),
                                detail = s.error,
                            )
                            Spacer(Modifier.height(12.dp))
                        }
                    }
                    when {
                        snapshot.images.isEmpty() && catalog.refreshing -> item(key = "loading") {
                            Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                LoadingIndicator(Modifier.size(64.dp))
                                Text(t("配布元から情報を取得しています…", "Fetching from distributors…"))
                            }
                        }
                        entries.versions.isEmpty() -> item(key = "empty") {
                            NoImages(current, categoryImages.isEmpty(), filters) { filters = it }
                        }
                        else -> itemsIndexed(entries.versions, key = { _, it -> it.key }) { index, entry ->
                            // Filtering moves the rows that stay into place rather than cutting to the new list.
                            Column(Modifier.animateItem()) {
                                VersionRow(entry, first = index == 0, last = index == entries.versions.lastIndex, statusOf, onClick = { picking = entry })
                                if (index != entries.versions.lastIndex) Spacer(Modifier.height(2.dp))
                            }
                        }
                    }
                    if (current == DeviceCategory.PHONE && entries.withoutImages.isNotEmpty() && !filters.isActive) {
                        item(key = "history") {
                            Spacer(Modifier.height(12.dp))
                            VersionsWithoutImages(entries.withoutImages.map { it.apiLevel }, snapshot.sdkPlatformApis)
                        }
                    }
                }
                ListScrollbar(listState)
            }
        }
    }

    picking?.let { entry ->
        ImagePickerDialog(
            lab = lab,
            category = category,
            entry = entry,
            onChoose = { image ->
                picking = null
                ui.createRequest = CreateDeviceRequest(category, image)
            },
            onDismiss = { picking = null },
        )
    }
}

@Composable
private fun CategoryIntro(category: DeviceCategory, recommended: VersionEntry?, onPick: (VersionEntry) -> Unit) {
    val (ja, en) = when (category) {
        DeviceCategory.PHONE -> "一般的な Android アプリの開発や動作確認に使います。迷ったらここから始めましょう。" to "For developing and testing ordinary Android apps. Start here if you're not sure."
        DeviceCategory.TABLET -> "大きな画面向けのレイアウトを確認できる、タブレット専用のイメージです。" to "Tablet-specific images for checking layouts on large screens."
        DeviceCategory.TV -> "リモコンで操作するテレビ向けの環境です。スマートフォン用イメージとは画面も操作も異なります。" to "For TVs operated with a remote. Screens and input differ from phone images."
        DeviceCategory.WEAR -> "腕時計向けの Wear OS です。丸い小さな画面で動作を確認できます。" to "Wear OS for watches. Check your app on a small round screen."
        DeviceCategory.CAR -> "車載ディスプレイ向けの Android Automotive OS です。" to "Android Automotive OS for in-car displays."
        DeviceCategory.PC -> "パソコン向けの Android です。Android Desktop は Android Emulator、Android-x86 などは QEMU で動かします。" to "Android for PCs. Android Desktop runs in the Android Emulator; Android-x86 and similar run in QEMU."
    }
    Surface(color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer, shape = MaterialTheme.shapes.large) {
        BoxWithConstraints {
            val narrow = maxWidth < 640.dp
            val text: @Composable () -> Unit = {
                Column {
                    Text(category.title(), style = MaterialTheme.typography.titleLargeEmphasized)
                    Text(t(ja, en), style = MaterialTheme.typography.bodyMedium)
                }
            }
            val action: @Composable () -> Unit = {
                recommended?.release?.let { release ->
                    PrimaryAction(t("おすすめ: Android ${release.version}", "Recommended: Android ${release.version}"), Icons.Outlined.Star) { onPick(recommended) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                ShapedIcon(
                    category.icon(), size = 64.dp, shape = MaterialShapes.Cookie12Sided.toShape(),
                    container = MaterialTheme.colorScheme.primary, content = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(16.dp))
                if (narrow) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { text(); action() }
                } else {
                    Box(Modifier.weight(1f)) { text() }
                    Spacer(Modifier.width(16.dp))
                    action()
                }
            }
        }
    }
}

@Composable
private fun QemuNeededBanner(lab: DroidHub, state: QemuSetupState) {
    val strings = LocalStrings.current
    Banner(
        if (state.phase == QemuSetupPhase.FAILED) BannerKind.ERROR else BannerKind.INFO,
        when {
            state.busy -> strings.t(state.stepJa.orEmpty(), state.stepEn.orEmpty())
            state.phase == QemuSetupPhase.FAILED -> state.diagnosis?.let { strings.t(it.titleJa, it.titleEn) }.orEmpty()
            else -> t("Android-x86 などの実行には QEMU が必要です", "Android-x86 and similar need QEMU")
        },
        detail = state.diagnosis?.takeIf { state.phase == QemuSetupPhase.FAILED }?.let { strings.t(it.remedyJa, it.remedyEn) },
        action = {
            if (state.busy) LoadingIndicator(Modifier.size(28.dp))
            else if (state.plan?.available == true) PrimaryAction(t("QEMU をインストール", "Install QEMU")) { lab.qemuSetup.start(QemuSetupAction.INSTALL) }
        },
    )
}

/** Filters appear only when this device type really has more than one option for them. */
@Composable
private fun FilterBar(
    category: DeviceCategory,
    all: List<SystemImage>,
    filters: CatalogFilters,
    open: Boolean,
    onToggle: () -> Unit,
    onChange: (CatalogFilters) -> Unit,
) {
    val options = remember(category, all) { CategoryCatalogs.filterOptions(category, all) }
    val strings = LocalStrings.current
    val any = t("すべて", "All")
    val active = listOf(filters.apiLevel, filters.origin, filters.google, filters.abi, filters.installed, filters.bootChecked).count { it != null } + if (filters.foldable) 1 else 0
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SearchField(
                filters.query,
                { onChange(filters.copy(query = it)) },
                t("バージョン、API、配布元で検索", "Search by version, API or source"),
                Modifier.weight(1f).widthIn(max = 640.dp),
            )
            FilterChip(
                selected = open || active > 0,
                onClick = onToggle,
                label = { Text(t("絞り込み", "Filters") + if (active > 0) " ($active)" else "") },
                leadingIcon = { Icon(Icons.Outlined.FilterList, null, Modifier.size(18.dp)) },
            )
        }
        AnimatedVisibility(
            open,
            enter = expandVertically(AppMotion.settle()) + fadeIn(AppMotion.gentleFade()),
            exit = shrinkVertically(AppMotion.settle()) + fadeOut(AppMotion.quickFade()),
        ) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (options.apiLevels.size > 1) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SelectField(
                                t("Android バージョン", "Android version"), filters.apiLevel, listOf<Int?>(null) + options.apiLevels,
                                { api -> api?.let { "Android ${AndroidReleases.versionForApi(it) ?: "API $it"}" } ?: any },
                                Modifier.widthIn(max = 280.dp).fillMaxWidth(0.6f),
                            ) { onChange(filters.copy(apiLevel = it)) }
                            SelectField(
                                "API Level", filters.apiLevel, listOf<Int?>(null) + options.apiLevels,
                                { api -> api?.toString() ?: any },
                                Modifier.width(140.dp),
                            ) { onChange(filters.copy(apiLevel = it)) }
                        }
                    }
                    if (options.origins.size > 1) ChoiceRow(t("配布元", "Source"), options.origins, filters.origin, { originLabel(it, strings) }) { onChange(filters.copy(origin = it)) }
                    if (options.google.size > 1) ChoiceRow(
                        t("Google サービス", "Google services"), options.google, filters.google,
                        { googleLabel(it, strings) },
                        help = t("Google Play services などを含むかどうかです。Google のログインや地図を使うアプリには「あり」が必要です。", "Whether Google Play services and similar are included. Apps using Google sign-in or Maps need it."),
                    ) { onChange(filters.copy(google = it)) }
                    if (options.abis.size > 1) ChoiceRow(
                        "ABI", options.abis, filters.abi, Abi::id,
                        help = t("イメージが対象とする CPU の種類です。このPCと同じ種類のものが高速に動作します。", "The CPU type the image is built for. The type matching this PC runs fastest."),
                    ) { onChange(filters.copy(abi = it)) }
                    ChoiceRow(t("インストール", "Installed"), listOf(true, false), filters.installed, { if (it) strings.t("済み", "Installed") else strings.t("未インストール", "Not installed") }) { onChange(filters.copy(installed = it)) }
                    ChoiceRow(t("起動確認", "Boot check"), listOf(true, false), filters.bootChecked, { if (it) strings.t("確認済み", "Confirmed") else strings.t("未確認", "Not confirmed") }) { onChange(filters.copy(bootChecked = it)) }
                    WrapRow {
                        // Foldables run ordinary phone images, so they're a filter here rather than a tab of their own.
                        if (category == DeviceCategory.PHONE) FilterChip(
                            filters.foldable, { onChange(filters.copy(foldable = !filters.foldable)) },
                            { Text(t("フォルダブルに使える", "Usable for foldables")) },
                            leadingIcon = { Icon(Icons.Outlined.DevicesFold, null, Modifier.size(18.dp)) },
                        )
                        FilterChip(filters.includePreviews, { onChange(filters.copy(includePreviews = !filters.includePreviews)) }, { Text(t("プレビュー版を含む", "Include previews")) })
                        FilterChip(!filters.runnableOnly, { onChange(filters.copy(runnableOnly = !filters.runnableOnly)) }, { Text(t("このPCで動かないものも表示", "Show images that can't run here")) })
                    }
                }
            }
        }
    }
}

@Composable
private fun <T : Any> ChoiceRow(label: String, options: List<T>, selected: T?, display: (T) -> String, help: String? = null, onSelect: (T?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TermLabel(label, help)
        WrapRow {
            options.forEach { option ->
                FilterChip(selected == option, { onSelect(if (selected == option) null else option) }, { Text(display(option)) })
            }
        }
    }
}

fun originLabel(origin: ImageOrigin, strings: Strings): String = when (origin) {
    ImageOrigin.GOOGLE -> strings.t("Google 公式", "Google official")
    ImageOrigin.OTHER_OFFICIAL -> strings.t("その他の公式配布元", "Other official sources")
    ImageOrigin.THIRD_PARTY -> strings.t("第三者ビルド", "Third-party builds")
    ImageOrigin.CUSTOM -> strings.t("カスタムイメージ", "Custom images")
}

fun googleLabel(value: TriState, strings: Strings): String = when (value) {
    TriState.YES -> strings.t("Google サービスあり", "With Google services")
    TriState.NO -> strings.t("Google サービスなし", "Without Google services")
    TriState.UNKNOWN -> strings.t("配布情報に記載なし", "Not stated")
}

/** The names shown on a row: the product for Wear OS, otherwise the Android version or the distributor. */
private fun VersionEntry.title(): String {
    val wear = images.firstNotNullOfOrNull { image -> image.sdkTagDisplay?.substringBefore(" - ")?.takeIf { it.startsWith("Wear OS") } }
    return wear ?: release?.let { "Android ${it.version}" } ?: requireNotNull(source).displayName
}

/** Systems available in a row, when the Android version alone doesn't say which product it is. */
private fun VersionEntry.products(): List<String> = images.mapNotNull { image ->
    when {
        image.source != ImageSource.GOOGLE_EMULATOR -> image.source.displayName.removeSuffix(" (community)")
        image.sdkTag.orEmpty().startsWith("google-tv") -> "Google TV"
        image.sdkTag == "android-tv" -> "Android TV"
        image.formFactor == FormFactor.DESKTOP -> "Android Desktop"
        else -> null
    }
}.distinct()

/**
 * A row of the segmented list: the OS logo, what the version is, what it offers. Only the group's outer corners are
 * fully rounded, which makes the versions read as one list; a hovered row brightens to show it responds.
 */
@Composable
private fun VersionRow(entry: VersionEntry, first: Boolean, last: Boolean, statusOf: (SystemImage) -> ImageStatus, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val release = entry.release
    val installed = entry.images.count { statusOf(it).let { s -> s == ImageStatus.INSTALLED || s == ImageStatus.TESTED } }
    val tested = entry.images.any { statusOf(it) == ImageStatus.TESTED }
    val preview = entry.images.all { it.channel != ReleaseChannel.STABLE }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val base = if (entry.recommended) scheme.secondaryContainer else scheme.surfaceContainerLow
    val color by animateColorAsState(if (hovered && !entry.recommended) scheme.surfaceContainerHigh else base, MaterialTheme.motionScheme.defaultEffectsSpec())
    val outer = 24.dp
    val inner = 6.dp
    Surface(
        onClick = onClick,
        interactionSource = interaction,
        color = color,
        contentColor = if (entry.recommended) scheme.onSecondaryContainer else scheme.onSurface,
        shape = RoundedCornerShape(topStart = if (first) outer else inner, topEnd = if (first) outer else inner, bottomStart = if (last) outer else inner, bottomEnd = if (last) outer else inner),
        modifier = Modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints {
            val wide = maxWidth >= 680.dp
            val pills: @Composable () -> Unit = {
                WrapRow {
                    if (entry.recommended) Pill(t("おすすめ", "Recommended"), scheme.primary, scheme.onPrimary)
                    if (preview) Pill(t("プレビュー", "Preview"), scheme.tertiaryContainer, scheme.onTertiaryContainer)
                    entry.products().forEach { Pill(it) }
                    if (entry.images.any { it.hasGms == TriState.YES }) Pill(t("Google あり", "With Google"))
                    if (entry.images.any { it.hasGms == TriState.NO }) Pill(t("Google なし", "No Google"))
                    if (installed > 0) Pill(t("導入済み $installed", "Installed $installed"), scheme.primaryContainer, scheme.onPrimaryContainer)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                OsLogo(entry.osFamily, entry.release?.apiLevel, size = 44.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(entry.title(), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (tested) Icon(Icons.Outlined.CheckCircle, t("起動確認済み", "Boot confirmed"), Modifier.size(18.dp), tint = LocalExtended.current.success)
                    }
                    Text(
                        if (release != null) listOfNotNull(release.codename, "API ${release.apiLevel}", release.released).joinToString(" · ")
                        else t("Android バージョン非公表 · ${entry.images.size} 件", "Android version not published · ${entry.images.size} builds"),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (entry.recommended) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!wide) { Spacer(Modifier.height(4.dp)); pills() }
                }
                if (wide) {
                    Spacer(Modifier.width(12.dp))
                    Box(Modifier.widthIn(max = 420.dp), contentAlignment = Alignment.CenterEnd) { pills() }
                }
                Spacer(Modifier.width(8.dp))
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun NoImages(category: DeviceCategory, nothingPublished: Boolean, filters: CatalogFilters, onChange: (CatalogFilters) -> Unit) {
    when {
        nothingPublished -> EmptyState(
            category.icon(),
            t("この種類に対応するイメージはありません", "No images exist for this device type"),
            t("配布元の情報に ${category.tabLabel} 向けのイメージが見つかりませんでした。別の端末用イメージを代わりに表示することはしません。", "The distributors list no ${category.tabLabel} images. Images for other device types aren't shown in their place."),
        )
        filters.isActive -> EmptyState(
            Icons.Outlined.FilterList,
            t("条件に合うイメージがありません", "No images match these filters"),
            action = { TonalAction(t("絞り込みを解除", "Clear filters")) { onChange(CatalogFilters(includePreviews = filters.includePreviews, runnableOnly = filters.runnableOnly)) } },
        )
        else -> EmptyState(
            Icons.Outlined.Inventory2,
            t("このPCで動作するイメージがありません", "No images can run on this PC"),
            t("このPCの OS と CPU に対応するイメージが配布されていないか、プレビュー版のみです。", "Nothing is published for this PC's OS and CPU, or only previews are."),
            action = {
                WrapRow {
                    TonalAction(t("プレビュー版を含める", "Include previews")) { onChange(filters.copy(includePreviews = true)) }
                    OutlinedAction(t("動かないものも表示", "Show all")) { onChange(filters.copy(runnableOnly = false)) }
                }
            },
        )
    }
}

/** The rest of Android's history stays visible, clearly separate from what can be chosen. */
@Composable
private fun VersionsWithoutImages(apiLevels: List<Int>, sdkPlatformApis: Set<Int>) {
    var open by remember { mutableStateOf(false) }
    ExpandableSection(
        t("配布イメージのない Android バージョン (${apiLevels.size})", "Android versions without images (${apiLevels.size})"),
        open,
        { open = !open },
        subtitle = t("仮想端末として使えるイメージが配布されていません", "No image is published for use as a virtual device"),
    ) {
        BoxWithConstraints {
            // As many even columns as fit, so that the versions line up however wide the window is.
            val columns = (maxWidth / 250.dp).toInt().coerceIn(1, 4)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                apiLevels.chunked(columns).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { api -> HistoricVersion(api, api in sdkPlatformApis, Modifier.weight(1f)) }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        Text(
            t("「SDK Platform のみ」は、アプリ開発用の SDK はあっても端末イメージがないバージョンです。", "\"SDK Platform only\" means an SDK exists for building apps, but no device image does."),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A version that can't be chosen, so it has no arrow or hover response, and its logo is dimmed. */
@Composable
private fun HistoricVersion(api: Int, sdkPlatformOnly: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val version = AndroidReleases.versionForApi(api) ?: "API $api"
    Surface(modifier, color = scheme.surfaceContainerHighest, shape = MaterialTheme.shapes.small) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            OsLogo(OsFamily.ANDROID, api, Modifier.graphicsLayer { alpha = 0.7f }, size = 32.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Android $version", style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "API $api" + if (sdkPlatformOnly) " · " + t("SDK Platform のみ", "SDK Platform only") else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
