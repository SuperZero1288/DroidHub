package dev.droidhub.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PriorityHigh
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import dev.droidhub.platform.AppInstallStep
import dev.droidhub.platform.AppInstaller
import dev.droidhub.platform.InstalledApp
import dev.droidhub.platform.QemuSetupAction
import dev.droidhub.services.DroidHub
import dev.droidhub.services.ItemRun
import dev.droidhub.services.ItemState
import dev.droidhub.services.ItemStatus
import dev.droidhub.services.RunPhase
import dev.droidhub.services.SetupItem
import dev.droidhub.services.SetupRunner
import dev.droidhub.services.SetupStates
import kotlinx.coroutines.launch
import java.nio.file.Path

/**
 * What a setup screen chose and is doing. The window's setup and the app's own "tools" dialog share it, so both look
 * and behave the same.
 */
@Stable
class SetupController(
    val lab: DroidHub,
    val installer: AppInstaller?,
    /** The app this setup would install. Null when it doesn't install the app, such as inside the app itself. */
    val payload: Path?,
    val version: String,
) {
    val runner = SetupRunner(lab, installer, payload, version)
    val includesApp: Boolean get() = installer != null && payload != null

    /** What's switched on among the items that aren't installed yet. Others aren't chosen: they show their own state. */
    var selected by mutableStateOf(setOf(SetupItem.APP, SetupItem.EMULATOR, SetupItem.PLATFORM_TOOLS))
    var desktopShortcut by mutableStateOf(true)
    var app by mutableStateOf<InstalledApp?>(null)
        private set

    /** Licences waiting for the user's own click, and what runs once they're all accepted. */
    var licenseQueue by mutableStateOf<List<String>>(emptyList())
    private var pending: (() -> Unit)? = null

    init {
        refreshApp()
        desktopShortcut = app == null || installer?.hasDesktopShortcut() == true
    }

    fun refreshApp() {
        app = installer?.installed()
    }

    fun appStatus(): ItemStatus? {
        if (!includesApp) return null
        val current = app
        return ItemStatus(SetupItem.APP, SetupStates.of(current != null, current?.version, version, checking = false), current?.version, version)
    }

    /** Starts [items], first asking for any SDK terms not accepted yet. Declining starts nothing. */
    fun start(items: List<SetupItem>, statuses: List<ItemStatus>) {
        if (items.isEmpty() || runner.busy) return
        val byItem = statuses.associateBy { it.item }
        val tools = items.mapNotNull { item -> byItem[item]?.tool?.let { item to it } }.toMap()
        val qemu = if (byItem[SetupItem.QEMU]?.state == ItemState.UPDATE_AVAILABLE) QemuSetupAction.UPDATE else QemuSetupAction.INSTALL
        val run = {
            lab.scope.launch {
                runner.run(items, tools, qemu, desktopShortcut)
                refreshApp()
            }
            Unit
        }
        val needed = tools.values.mapNotNull { it.licenseId }.distinct().filterNot { lab.images.isLicenseAccepted(it) }
        if (needed.isEmpty()) run() else {
            pending = run
            licenseQueue = needed
        }
    }

    fun acceptLicense(id: String) {
        lab.images.recordLicenseAcceptance(id)
        licenseQueue = licenseQueue.drop(1)
        if (licenseQueue.isEmpty()) pending?.invoke().also { pending = null }
    }

    fun declineLicenses() {
        licenseQueue = emptyList()
        pending = null
    }

    /**
     * Items that would be installed by the main button. DroidHub itself is one whenever this setup would put it in place:
     * not there yet, older than this setup, or of a version that can't be read. Tools are only when switched on and not
     * there yet, since an update of a tool changes the SDK that Android Studio shares and is asked for in its own row.
     */
    fun chosen(statuses: List<ItemStatus>): List<SetupItem> =
        statuses.filter { status ->
            if (status.item == SetupItem.APP) status.state in APP_REPLACED
            else status.state == ItemState.NOT_INSTALLED && status.item in selected
        }.map { it.item }

    /** True when the main button would update the DroidHub that's there, rather than install it new. */
    fun updatesApp(statuses: List<ItemStatus>): Boolean =
        statuses.any { it.item == SetupItem.APP && (it.state == ItemState.UPDATE_AVAILABLE || it.state == ItemState.INSTALLED_UNKNOWN) }

    private companion object {
        val APP_REPLACED = setOf(ItemState.NOT_INSTALLED, ItemState.UPDATE_AVAILABLE, ItemState.INSTALLED_UNKNOWN)
    }
}

/** Every item's current state, worked out again whenever something it depends on changes. */
@Composable
fun rememberSetupStatuses(controller: SetupController): List<ItemStatus> {
    val lab = controller.lab
    val catalog by lab.catalog.collectAsState()
    val qemu by lab.qemuSetup.state.collectAsState()
    val engines by lab.devices.engineStatus.collectAsState()
    val runs by controller.runner.runs.collectAsState()
    val app = controller.app
    return remember(catalog, qemu, engines, runs, app) {
        listOfNotNull(controller.appStatus()) + SetupStates.tools(lab)
    }
}

/** The list itself: one row per item, each animating in turn as it first appears. */
@Composable
fun SetupItemList(controller: SetupController, statuses: List<ItemStatus>) {
    val runs by controller.runner.runs.collectAsState()
    val busy = runs.values.any { it.phase == RunPhase.RUNNING || it.phase == RunPhase.WAITING }
    // Two columns, every card the same size: each reports the height its own content needs, and all of them are laid
    // out as tall as the tallest. When one card's progress opens, the whole grid grows with it and shrinks back after.
    val heights = remember { mutableStateMapOf<SetupItem, Int>() }
    val tallest = heights.filterKeys { key -> statuses.any { it.item == key } }.values.maxOrNull() ?: 0
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        statuses.chunked(2).forEachIndexed { rowIndex, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEachIndexed { columnIndex, status ->
                    SetupItemCard(
                        controller, status, runs[status.item],
                        selected = status.item == SetupItem.APP || status.item in controller.selected,
                        enabled = !busy,
                        onSelect = { on -> controller.selected = if (on) controller.selected + status.item else controller.selected - status.item },
                        onRun = { controller.start(listOf(status.item), statuses) },
                        tallest = tallest,
                        onNaturalHeight = { h -> if (heights[status.item] != h) heights[status.item] = h },
                        modifier = Modifier.weight(1f).staggeredEntrance(rowIndex * 2 + columnIndex),
                    )
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
    controller.licenseQueue.firstOrNull()?.let { id ->
        LicenseDialog(id, controller.lab.images.licenseTextFor(id).orEmpty(), onAccept = { controller.acceptLicense(id) }, onDecline = { controller.declineLicenses() })
    }
}

/** Marks each card of the grid, so a test can check that they all come out the same size. */
internal const val SETUP_CARD_TAG = "setupCard"

private data class ItemLook(val polygon: RoundedPolygon, val icon: ImageVector)

@Composable
private fun SetupItemCard(
    controller: SetupController,
    status: ItemStatus,
    run: ItemRun?,
    selected: Boolean,
    enabled: Boolean,
    onSelect: (Boolean) -> Unit,
    onRun: () -> Unit,
    tallest: Int,
    onNaturalHeight: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val ext = LocalExtended.current
    val item = status.item
    val phase = run?.phase
    val canChoose = status.state == ItemState.NOT_INSTALLED && item != SetupItem.APP && phase == null
    // The icon's outline says where the item stands: a circle while waiting, a turning flower while working, a
    // many-sided cookie when it's in place, and a burst when something needs attention.
    val look = when {
        phase == RunPhase.FAILED -> ItemLook(MaterialShapes.SoftBurst, Icons.Outlined.PriorityHigh)
        phase == RunPhase.DONE -> ItemLook(MaterialShapes.Cookie9Sided, Icons.Outlined.Check)
        phase == RunPhase.RUNNING -> ItemLook(MaterialShapes.Flower, itemIcon(item))
        status.state == ItemState.INSTALLED || status.state == ItemState.NEWER_INSTALLED -> ItemLook(MaterialShapes.Cookie9Sided, Icons.Outlined.Check)
        status.state == ItemState.UPDATE_AVAILABLE -> ItemLook(MaterialShapes.Gem, Icons.Outlined.SystemUpdateAlt)
        selected && status.state == ItemState.NOT_INSTALLED -> ItemLook(MaterialShapes.Cookie4Sided, itemIcon(item))
        else -> ItemLook(MaterialShapes.Circle, itemIcon(item))
    }
    val (container, content) = when {
        phase == RunPhase.FAILED -> scheme.errorContainer to scheme.onErrorContainer
        phase == RunPhase.DONE || status.state == ItemState.INSTALLED || status.state == ItemState.NEWER_INSTALLED -> ext.successContainer to ext.onSuccessContainer
        phase == RunPhase.RUNNING || status.state == ItemState.UPDATE_AVAILABLE -> scheme.primary to scheme.onPrimary
        selected && status.state == ItemState.NOT_INSTALLED -> scheme.primaryContainer to scheme.onPrimaryContainer
        else -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
    }
    val rowColor by animateColorAsState(
        if (phase == RunPhase.RUNNING) scheme.surfaceContainerHigh else scheme.surfaceContainerLow,
        AppMotion.effects(), label = "setupRow",
    )

    Surface(
        modifier.heightIn(min = 156.dp).testTag(SETUP_CARD_TAG),
        color = rowColor,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            Modifier.matchTallest(tallest, onNaturalHeight)
                .animateContentSize(AppMotion.settle())
                .then(if (canChoose && enabled) Modifier.clickable(role = Role.Switch) { onSelect(!selected) } else Modifier)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                MorphingIcon(look.icon, look.polygon, container, content, size = 44.dp)
                Spacer(Modifier.weight(1f))
                AnimatedContent(
                    trailingKey(status, phase),
                    transitionSpec = { (scaleIn(AppMotion.fastSpatial(), initialScale = 0.7f) + fadeIn(AppMotion.fastEffects())) togetherWith (scaleOut(AppMotion.fastEffects(), targetScale = 0.7f) + fadeOut(AppMotion.fastEffects())) },
                    contentAlignment = Alignment.TopEnd,
                    label = "setupTrailing",
                ) { key ->
                    Trailing(key, selected, enabled, onSelect, onRun)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(itemTitle(item), style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(itemDescription(item), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                versionLine(status)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            if (item != SetupItem.APP && status.state != ItemState.UNAVAILABLE) {
                val installed = status.state == ItemState.INSTALLED || status.state == ItemState.UPDATE_AVAILABLE ||
                    status.state == ItemState.INSTALLED_UNKNOWN || status.state == ItemState.NEWER_INSTALLED
                ToolLocation(controller.lab, item, installed, enabled = enabled && phase != RunPhase.RUNNING, compact = true)
            }
            AnimatedVisibility(
                visible = phase == RunPhase.RUNNING || phase == RunPhase.FAILED,
                enter = expandVertically(AppMotion.settle()) + fadeIn(AppMotion.effects()),
                exit = shrinkVertically(AppMotion.settle()) + fadeOut(AppMotion.fastEffects()),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { RunDetail(controller, item, run, onRun) }
            }
            if (status.state == ItemState.UNAVAILABLE && phase == null) {
                val note = LocalStrings.current.t(status.noteJa ?: "", status.noteEn ?: "").ifBlank { null }
                Text(
                    note ?: t("配布元の情報を取得できません。インターネット接続を確認してください。", "Couldn't reach the distributor. Check your internet connection."),
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Measures the content at the height it needs, tells [onNaturalHeight], and takes up at least [tallest]. The reported
 * height never depends on [tallest], so the cards settle on the largest one without feeding back on each other.
 */
private fun Modifier.matchTallest(tallest: Int, onNaturalHeight: (Int) -> Unit): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0))
    onNaturalHeight(placeable.height)
    val height = constraints.constrainHeight(maxOf(placeable.height, tallest, constraints.minHeight))
    layout(constraints.constrainWidth(placeable.width), height) { placeable.place(0, 0) }
}

/** What the right side of a row shows. A key, so that changing from one to another animates. */
private enum class TrailingKey { CHOOSE, REQUIRED, INSTALLED, NEWER, UPDATE, REINSTALL, UNKNOWN, CHECKING, UNAVAILABLE, WAITING, RUNNING, DONE, FAILED }

private fun trailingKey(status: ItemStatus, phase: RunPhase?): TrailingKey = when (phase) {
    RunPhase.WAITING -> TrailingKey.WAITING
    RunPhase.RUNNING -> TrailingKey.RUNNING
    RunPhase.DONE -> TrailingKey.DONE
    RunPhase.FAILED -> TrailingKey.FAILED
    null -> when (status.state) {
        ItemState.CHECKING -> TrailingKey.CHECKING
        ItemState.NOT_INSTALLED -> if (status.item == SetupItem.APP) TrailingKey.REQUIRED else TrailingKey.CHOOSE
        ItemState.INSTALLED -> TrailingKey.INSTALLED
        ItemState.NEWER_INSTALLED -> TrailingKey.NEWER
        ItemState.UPDATE_AVAILABLE -> TrailingKey.UPDATE
        ItemState.INSTALLED_UNKNOWN -> if (status.item == SetupItem.APP) TrailingKey.REINSTALL else TrailingKey.UNKNOWN
        ItemState.UNAVAILABLE -> TrailingKey.UNAVAILABLE
    }
}

@Composable
private fun Trailing(key: TrailingKey, selected: Boolean, enabled: Boolean, onSelect: (Boolean) -> Unit, onRun: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ext = LocalExtended.current
    when (key) {
        TrailingKey.CHOOSE -> {
            val label = t("インストールする", "Install")
            HoverTip(label) { Switch(selected, onSelect, enabled = enabled, modifier = Modifier.semantics { contentDescription = label }) }
        }
        TrailingKey.REQUIRED -> Pill(t("インストールします", "Will be installed"), scheme.primaryContainer, scheme.onPrimaryContainer)
        TrailingKey.INSTALLED -> Pill(t("インストール済み", "Installed"), ext.successContainer, ext.onSuccessContainer)
        TrailingKey.NEWER -> Pill(t("より新しい版がインストール済み", "A newer version is installed"), ext.successContainer, ext.onSuccessContainer)
        TrailingKey.UPDATE -> PrimaryAction(t("更新", "Update"), Icons.Outlined.SystemUpdateAlt, enabled = enabled, onClick = onRun)
        TrailingKey.REINSTALL -> TonalAction(t("入れ直す", "Reinstall"), Icons.Outlined.Replay, enabled = enabled, onClick = onRun)
        TrailingKey.UNKNOWN -> Pill(t("インストール済み", "Installed"), scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
        TrailingKey.CHECKING -> Row(verticalAlignment = Alignment.CenterVertically) {
            LoadingIndicator(Modifier.size(28.dp))
            Spacer(Modifier.width(6.dp))
            Text(t("確認中", "Checking"), style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
        }
        TrailingKey.UNAVAILABLE -> Pill(t("今は入手できません", "Not available now"), scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
        TrailingKey.WAITING -> Pill(t("順番待ち", "Waiting"), scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
        TrailingKey.RUNNING -> LoadingIndicator(Modifier.size(36.dp))
        TrailingKey.DONE -> Pill(t("完了", "Done"), ext.successContainer, ext.onSuccessContainer)
        TrailingKey.FAILED -> Pill(t("失敗", "Failed"), scheme.error, scheme.onError)
    }
}

/** Progress while it runs, on the same cards the app uses everywhere else, and what went wrong if it failed. */
@Composable
private fun RunDetail(controller: SetupController, item: SetupItem, run: ItemRun?, onRetry: () -> Unit) {
    val lab = controller.lab
    val strings = LocalStrings.current
    when (item) {
        SetupItem.APP -> if (run?.phase == RunPhase.RUNNING) {
            val steps = listOf(AppInstallStep.CHECKING, AppInstallStep.REMOVING_PREVIOUS, AppInstallStep.COPYING, AppInstallStep.REGISTERING)
            ProgressCard(
                title = "DroidHub ${controller.version}",
                stages = listOf(t("確認", "Check"), t("旧版の削除", "Remove old"), t("コピー", "Copy"), t("登録", "Register")),
                current = steps.indexOf(run.step ?: AppInstallStep.CHECKING).coerceAtLeast(0),
                running = true,
                fraction = run.fraction,
            )
        }
        SetupItem.EMULATOR, SetupItem.PLATFORM_TOOLS -> {
            val path = if (item == SetupItem.EMULATOR) "emulator" else "platform-tools"
            rememberTransfers(lab).openForTool(path)?.let { TransferCard(lab, it) }
        }
        SetupItem.QEMU -> {
            val qemu by lab.qemuSetup.state.collectAsState()
            if (qemu.busy || qemu.phase == dev.droidhub.services.QemuSetupPhase.FAILED) QemuProgressCard(lab, qemu)
        }
    }
    if (run?.phase == RunPhase.FAILED) {
        val blocked = run.blockedBy
        Banner(
            BannerKind.ERROR,
            if (blocked.isNotEmpty()) t("DroidHub が起動しています", "DroidHub is running") else t("インストールできませんでした", "Couldn't install it"),
            detail = if (blocked.isNotEmpty()) {
                t("DroidHub を終了してから、もう一度お試しください。", "Close DroidHub, then try again.") + "\n" +
                    blocked.joinToString("\n") { "${it.name}  ·  PID ${it.pid}" }
            } else run.error,
            action = { TextButton(onClick = { controller.runner.forget(item); onRetry() }) { Text(strings.t("再試行", "Try again")) } },
        )
    }
}

private fun itemIcon(item: SetupItem): ImageVector = when (item) {
    SetupItem.APP -> Icons.Outlined.Android
    SetupItem.EMULATOR -> Icons.Outlined.PhoneAndroid
    SetupItem.PLATFORM_TOOLS -> Icons.Outlined.Terminal
    SetupItem.QEMU -> Icons.Outlined.Memory
}

@Composable
private fun itemTitle(item: SetupItem): String = when (item) {
    SetupItem.APP -> "DroidHub"
    SetupItem.EMULATOR -> "Android Emulator"
    SetupItem.PLATFORM_TOOLS -> "Android SDK Platform-Tools"
    SetupItem.QEMU -> "QEMU"
}

@Composable
private fun itemDescription(item: SetupItem): String = when (item) {
    SetupItem.APP -> t("このアプリ本体です。", "The app itself.")
    SetupItem.EMULATOR -> t("Google 公式の仮想端末を動かします。公式イメージに必要です。", "Runs Google's official virtual devices. Needed for official images.")
    SetupItem.PLATFORM_TOOLS -> t("adb などの開発用ツールです。アプリのインストールや画面の確認に使います。", "Tools such as adb, for installing apps and looking at devices.")
    SetupItem.QEMU -> t("Android-x86 や Bliss OS など、PC 向けの Android を動かします。", "Runs Android for PCs, such as Android-x86 and Bliss OS.")
}

@Composable
private fun versionLine(status: ItemStatus): String? {
    val installed = status.installedVersion
    val latest = status.latestVersion
    return when (status.state) {
        ItemState.UPDATE_AVAILABLE -> t("インストール済み $installed → 最新 $latest", "Installed $installed → latest $latest")
        ItemState.INSTALLED -> installed?.let { t("バージョン $it", "Version $it") }
        ItemState.NEWER_INSTALLED -> t("インストール済み $installed（このセットアップは $latest）", "Installed $installed (this setup has $latest)")
        ItemState.INSTALLED_UNKNOWN -> (installed?.let { t("バージョン $it · ", "Version $it · ") } ?: "") + t("最新か確認できません", "Couldn't tell whether it's the latest")
        ItemState.NOT_INSTALLED -> latest?.let { t("最新 $it", "Latest $it") }
        else -> null
    }
}
