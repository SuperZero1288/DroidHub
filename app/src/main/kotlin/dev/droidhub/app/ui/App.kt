package dev.droidhub.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.automirrored.outlined.MenuOpen
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.WideNavigationRailValue
import androidx.compose.material3.rememberWideNavigationRailState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.unit.dp
import dev.droidhub.download.isActive
import dev.droidhub.model.DeviceCategory
import dev.droidhub.model.SystemImage
import dev.droidhub.services.DroidHub
import kotlinx.coroutines.launch

enum class Page(val icon: ImageVector, val ja: String, val en: String, val shortJa: String, val shortEn: String) {
    DASHBOARD(Icons.Outlined.Dashboard, "ダッシュボード", "Dashboard", "ホーム", "Home"),
    CATALOG(Icons.Outlined.Android, "Android カタログ", "Android Catalog", "カタログ", "Catalog"),
    DEVICES(Icons.Outlined.PhoneAndroid, "マイデバイス", "My Devices", "端末", "Devices"),
    IMAGES(Icons.Outlined.Inventory2, "イメージ管理", "Image Manager", "イメージ", "Images"),
    DOWNLOADS(Icons.Outlined.Download, "ダウンロード", "Downloads", "取得", "Downloads"),
    ADB(Icons.Outlined.BugReport, "ADB とデバッグ", "ADB & Debugging", "ADB", "ADB"),
    SETTINGS(Icons.Outlined.Settings, "設定", "Settings", "設定", "Settings"),
}

/** Opens the device creation flow, optionally with the device type and image already chosen. */
data class CreateDeviceRequest(val category: DeviceCategory? = null, val image: SystemImage? = null)

/** UI state that outlives a page, so returning to the catalog keeps the chosen device type. */
@Stable
class AppUiState {
    var catalogCategory by mutableStateOf(DeviceCategory.PHONE)
    var createRequest by mutableStateOf<CreateDeviceRequest?>(null)
    var toolSetup by mutableStateOf(false)

    /** The first-start setup was asked for again from Settings. */
    var initialSetup by mutableStateOf(false)

    /** A device and tab for the ADB page to open on, set by whoever navigates there. */
    var adbFocus by mutableStateOf<Pair<String, AdbTab>?>(null)

    /** The device the screen panel shows, and whether its mirroring is paused. */
    var mirrorSerial by mutableStateOf<String?>(null)
    var mirrorPaused by mutableStateOf(false)

    /**
     * Devices the user asked to see. Mirroring copies a small server onto the device and runs it there, so it never
     * starts on a phone or an emulator by itself: only on these, and on emulators the app itself started to show inside.
     */
    val mirrorAllowed = androidx.compose.runtime.mutableStateListOf<String>()
}

val LocalAppUi = compositionLocalOf { AppUiState() }

@Composable
fun DroidHubApp(lab: DroidHub, initialPage: Page = Page.DASHBOARD, chrome: WindowChrome? = null) {
    val settings by lab.settings.collectAsState()
    var page by remember { mutableStateOf(initialPage) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val ui = remember { AppUiState() }
    val dialogs = remember { DialogHost() }
    val notify: (String) -> Unit = { message -> scope.launch { snackbar.showSnackbar(message, withDismissAction = true) } }

    DroidHubTheme(settings.theme, settings.language, settings.themeColor) {
        val windowShape = remember(chrome?.cornerRadius) { chrome?.cornerRadius?.takeIf { it > 0.dp }?.let { RoundedCornerShape(it) } ?: RectangleShape }
        val strings = LocalStrings.current
        val systemClipboard = LocalClipboard.current
        val clipboard = remember(systemClipboard) {
            ResilientClipboard(systemClipboard) {
                notify(strings.t("クリップボードを別のアプリが使用中のため、コピーできませんでした", "Another app is using the clipboard, so nothing was copied"))
            }
        }
        CompositionLocalProvider(
            LocalNotifier provides notify,
            LocalAppUi provides ui,
            LocalWindowShape provides windowShape,
            LocalClipboard provides clipboard,
            LocalDialogHost provides dialogs,
        ) {
            Scaffold(
                modifier = Modifier.clip(windowShape),
                snackbarHost = { SnackbarHost(snackbar) },
                // The navigation sits on the window colour and the page is a raised sheet beside it.
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(Modifier.fillMaxSize()) {
                    chrome?.let { AppTitleBar(it) }
                    // The first-start setup takes the whole window until it's finished or skipped, and again when
                    // Settings asks for it.
                    val initialSetup = !settings.initialSetupDone || ui.initialSetup
                    if (initialSetup) {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            InitialSetup(lab, topInset = if (chrome != null) 0.dp else 8.dp) { ui.initialSetup = false }
                        }
                    } else BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        // A tiling window manager can hand out any size. The rail gives way to a bottom bar when it
                        // would take too large a share of the width.
                        val phoneLike = maxWidth < 600.dp
                        val windowWidth = maxWidth
                        val wide = maxWidth >= 1080.dp
                        CompositionLocalProvider(LocalPageGutter provides if (maxWidth < 760.dp) 16.dp else 32.dp) {
                            if (phoneLike) {
                                Column(Modifier.fillMaxSize()) {
                                    Surface(
                                        Modifier.weight(1f).fillMaxWidth().padding(horizontal = 4.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        shape = RoundedCornerShape(24.dp),
                                    ) {
                                        PageContent(lab, page) { page = it }
                                    }
                                    BottomNavigation(lab, page, onCreate = { ui.createRequest = CreateDeviceRequest() }) { page = it }
                                }
                            } else {
                                Row(Modifier.fillMaxSize()) {
                                    // The rail animates each item's minimum height toward this size with a spring. At the
                                    // app's usual 0dp the spring overshoots below zero, and the negative size ends the app.
                                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 48.dp) {
                                        AppNavigation(lab, page, wide, onCreate = { ui.createRequest = CreateDeviceRequest() }) { page = it }
                                    }
                                    Surface(
                                        Modifier.weight(1f).fillMaxHeight().padding(top = if (chrome != null) 0.dp else 8.dp, end = 8.dp, bottom = 8.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        shape = RoundedCornerShape(WindowCornerRadius - 8.dp),
                                    ) {
                                        PageContent(lab, page) { page = it }
                                    }
                                    // Fixed to the window's right edge, beside every page.
                                    val panelWidth by animateDpAsState(screenPanelWidth(windowWidth, settings.screenPanelOpen), AppMotion.settle(), label = "screenPanelWidth")
                                    if (panelWidth > 0.dp) {
                                        ScreenPanel(lab, Modifier.width(panelWidth).fillMaxHeight().padding(top = if (chrome != null) 0.dp else 8.dp, end = 8.dp, bottom = 8.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                val toolSetup = remember { SetupController(lab, installer = null, payload = null, version = System.getProperty("droidhub.version") ?: "dev") }
                // Offered by itself once, and only when something a device needs is missing. Afterwards it's on the Dashboard.
                val catalog by lab.catalog.collectAsState()
                LaunchedEffect(catalog.refreshing, catalog.snapshot.tools.size, settings.toolSetupOffered, settings.initialSetupDone) {
                    if (!settings.initialSetupDone || settings.toolSetupOffered || catalog.refreshing || catalog.snapshot.tools.isEmpty()) return@LaunchedEffect
                    val missing = dev.droidhub.services.SetupStates.tools(lab).any {
                        it.state == dev.droidhub.services.ItemState.NOT_INSTALLED && it.item != dev.droidhub.services.SetupItem.QEMU
                    }
                    lab.updateSettings { it.copy(toolSetupOffered = true) }
                    if (missing) ui.toolSetup = true
                }
                if (ui.toolSetup) ToolSetupDialog(toolSetup) { ui.toolSetup = false }
                ui.createRequest?.let { request ->
                    CreateDeviceDialog(
                        lab,
                        request,
                        onCreatedOrQueued = { ui.createRequest = null; page = Page.DEVICES },
                        onOpenCatalog = { ui.createRequest = null; page = Page.CATALOG },
                        onClose = { ui.createRequest = null },
                    )
                }
                dialogs.Dialogs()
            }
        }
    }
}

@Composable
private fun PageContent(lab: DroidHub, page: Page, navigate: (Page) -> Unit) {
    AnimatedContent(
        targetState = page,
        transitionSpec = { AppMotion.pageChange() },
        label = "page",
    ) { current ->
        Box(Modifier.fillMaxSize()) {
            when (current) {
                Page.DASHBOARD -> DashboardPage(lab, navigate)
                Page.CATALOG -> CatalogPage(lab)
                Page.DEVICES -> DevicesPage(lab, navigate)
                Page.IMAGES -> ImagesPage(lab, navigate)
                Page.DOWNLOADS -> DownloadsPage(lab)
                Page.ADB -> AdbPage(lab)
                Page.SETTINGS -> SettingsPage(lab)
            }
        }
    }
}

@Composable
private fun activeDownloads(lab: DroidHub): Int {
    val tasks by lab.downloads.tasks.collectAsState()
    return tasks.count { it.state.isActive }
}

/** Navigation for narrow windows. It scrolls sideways when even the icons don't fit. */
@Composable
private fun BottomNavigation(lab: DroidHub, page: Page, onCreate: () -> Unit, onSelect: (Page) -> Unit) {
    val active = activeDownloads(lab)
    val strings = LocalStrings.current
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconAction(Icons.Outlined.Add, strings.t("端末を作成", "New device"), tint = scheme.primary, onClick = onCreate)
        Page.entries.forEach { item ->
            val selected = page == item
            val container by animateColorAsState(if (selected) scheme.secondaryContainer else Color.Transparent, AppMotion.gentleFade(), label = "navItem")
            val tint by animateColorAsState(if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant, AppMotion.gentleFade(), label = "navItemIcon")
            val horizontal by animateDpAsState(if (selected) 16.dp else 10.dp, AppMotion.settle(), label = "navItemWidth")
            val iconScale by animateFloatAsState(if (selected) 1.1f else 1f, AppMotion.pop(), label = "navItemScale")
            HoverTip(strings.t(item.ja, item.en)) {
                Surface(
                    onClick = { onSelect(item) },
                    color = container,
                    contentColor = tint,
                    shape = RoundedCornerShape(50),
                ) {
                    Box(Modifier.padding(horizontal = horizontal, vertical = 8.dp).scale(iconScale)) {
                        if (item == Page.DOWNLOADS && active > 0) {
                            BadgedBox(badge = { Badge { Text("$active") } }) { Icon(item.icon, strings.t(item.ja, item.en)) }
                        } else {
                            Icon(item.icon, strings.t(item.ja, item.en))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Material 3 Expressive's wide navigation rail: a labelled list in a wide window that condenses to icons in a small
 * one. The user can also switch it by hand.
 */
@Composable
private fun AppNavigation(lab: DroidHub, page: Page, wide: Boolean, onCreate: () -> Unit, onSelect: (Page) -> Unit) {
    val active = activeDownloads(lab)
    val strings = LocalStrings.current
    val state = rememberWideNavigationRailState(if (wide) WideNavigationRailValue.Expanded else WideNavigationRailValue.Collapsed)
    val scope = rememberCoroutineScope()
    LaunchedEffect(wide) { if (wide) state.expand() else state.collapse() }
    val expanded = state.targetValue == WideNavigationRailValue.Expanded

    WideNavigationRail(
        state = state,
        colors = WideNavigationRailDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        header = {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconAction(
                        if (expanded) Icons.AutoMirrored.Outlined.MenuOpen else Icons.Outlined.Menu,
                        t("ナビゲーションの切り替え", "Toggle navigation"),
                    ) { scope.launch { if (expanded) state.collapse() else state.expand() } }
                }
                Spacer(Modifier.height(12.dp))
                HoverTip(t("端末を作成", "New device")) {
                    ExtendedFloatingActionButton(
                        text = { Text(t("端末を作成", "New device"), maxLines = 1) },
                        icon = { Icon(Icons.Outlined.Add, t("端末を作成", "New device")) },
                        onClick = onCreate,
                        expanded = expanded,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Spacer(Modifier.height(4.dp))
            }
        },
    ) {
        // Scrolls so that every page stays reachable in the smallest window.
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Page.entries.forEach { item ->
                if (item == Page.SETTINGS) Spacer(Modifier.size(16.dp))
                val label = if (expanded) strings.t(item.ja, item.en) else strings.t(item.shortJa, item.shortEn)
                WideNavigationRailItem(
                    railExpanded = expanded,
                    selected = page == item,
                    onClick = { onSelect(item) },
                    icon = {
                        if (item == Page.DOWNLOADS && active > 0) {
                            BadgedBox(badge = { Badge { Text("$active") } }) { Icon(item.icon, null) }
                        } else Icon(item.icon, null)
                    },
                    label = { Text(label, maxLines = 1) },
                )
            }
        }
    }
}
