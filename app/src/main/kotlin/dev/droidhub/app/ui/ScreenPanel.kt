package dev.droidhub.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ScreenShare
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.droidhub.app.mirror.MirrorPane
import dev.droidhub.model.DeviceRunState
import dev.droidhub.model.EmulatorDisplay
import dev.droidhub.services.DroidHub

/**
 * The screen panel on the right of the window, on every page: the chosen device's screen, mirrored and controlled.
 * When devices are shown inside the app, a device that has just started appears here by itself.
 */
@Composable
fun ScreenPanel(lab: DroidHub, modifier: Modifier = Modifier) {
    val ui = LocalAppUi.current
    val settings by lab.settings.collectAsState()
    val adb by lab.adb.state.collectAsState()
    val runtime by lab.devices.runtime.collectAsState()
    val devices by lab.devices.devices.collectAsState()
    val online = adb.devices.filter { it.isOnline }
    val embedded = settings.emulatorDisplay == EmulatorDisplay.EMBEDDED

    // The device's own name where DroidHub knows it, rather than "emulator-5554".
    fun label(serial: String): String =
        devices.firstOrNull { runtime[it.id]?.serial == serial }?.name
            ?: online.firstOrNull { it.serial == serial }?.model?.replace('_', ' ')
            ?: serial

    // Follow the list: keep the choice while it's connected, otherwise take the first device there is.
    LaunchedEffect(online.map { it.serial }) {
        if (ui.mirrorSerial == null || online.none { it.serial == ui.mirrorSerial }) ui.mirrorSerial = online.firstOrNull()?.serial
    }
    // Shown inside the app, a device that has just finished starting takes the panel.
    val ready = runtime.values.filter { it.state == DeviceRunState.RUNNING && it.bootVerified }.mapNotNull { it.serial }.toSet()
    val seen = remember { mutableSetOf<String>() }
    LaunchedEffect(ready) {
        val fresh = ready - seen
        seen.retainAll(ready)
        seen.addAll(ready)
        if (embedded) fresh.firstOrNull()?.let {
            ui.mirrorSerial = it
            ui.mirrorPaused = false
            if (it !in ui.mirrorAllowed) ui.mirrorAllowed += it
            if (!settings.screenPanelOpen) lab.updateSettings { s -> s.copy(screenPanelOpen = true) }
        }
    }
    val starting = if (embedded) devices.filter { d -> runtime[d.id]?.state.let { it == DeviceRunState.STARTING || it == DeviceRunState.BOOTING } } else emptyList()

    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        AnimatedContent(settings.screenPanelOpen, transitionSpec = { AppMotion.sharedAxis(forward = targetState) }, label = "screenPanel") { open ->
            if (!open) {
                Column(Modifier.fillMaxSize().padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconAction(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, t("画面パネルを開く", "Open the screen panel")) {
                        lab.updateSettings { it.copy(screenPanelOpen = true) }
                    }
                    MorphingIcon(Icons.AutoMirrored.Outlined.ScreenShare, if (online.isEmpty()) MaterialShapes.Circle else MaterialShapes.Cookie9Sided,
                        MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer, size = 36.dp)
                }
            } else {
                Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val serial = ui.mirrorSerial
                        if (online.size > 1 && serial != null) {
                            SelectField(t("端末", "Device"), serial, online.map { it.serial }, { it?.let(::label) ?: "—" }, Modifier.weight(1f)) { ui.mirrorSerial = it }
                        } else {
                            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                                Text(t("画面", "Screen"), style = MaterialTheme.typography.titleSmallEmphasized)
                                Text(serial?.let(::label) ?: t("接続中の端末はありません", "No device connected"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (serial != null) {
                            IconAction(if (ui.mirrorPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause, if (ui.mirrorPaused) t("表示を再開", "Resume") else t("表示を一時停止", "Pause")) {
                                ui.mirrorPaused = !ui.mirrorPaused
                            }
                        }
                        IconAction(Icons.AutoMirrored.Outlined.KeyboardArrowRight, t("画面パネルを閉じる", "Close the screen panel")) {
                            lab.updateSettings { it.copy(screenPanelOpen = false) }
                        }
                    }
                    starting.forEach { d ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(t("起動しています: ", "Starting: ") + d.name, style = MaterialTheme.typography.bodySmall)
                            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val serial = ui.mirrorSerial
                        when {
                            serial == null -> EmptyState(
                                Icons.Outlined.PhoneAndroid, t("端末がありません", "No device"),
                                if (embedded) t("端末を起動すると、ここに表示されます。", "Start a device and it appears here.")
                                else t("起動中の端末や USB で接続した端末を、ここに表示します。", "Running devices and phones connected over USB appear here."),
                            )
                            serial !in ui.mirrorAllowed -> Column(
                                Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                MorphingIcon(Icons.AutoMirrored.Outlined.ScreenShare, MaterialShapes.Cookie9Sided, MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer, size = 56.dp)
                                Text(label(serial), style = MaterialTheme.typography.titleSmallEmphasized)
                                Text(
                                    t(
                                        "画面を表示すると、端末に小さなサーバー（scrcpy）を一時的にコピーして実行します。表示を終えると端末から削除されます。",
                                        "Showing the screen copies a small server (scrcpy) to the device and runs it there for the time being. It's removed from the device when showing stops.",
                                    ),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                )
                                PrimaryAction(t("画面を表示", "Show screen"), Icons.AutoMirrored.Outlined.ScreenShare) { ui.mirrorAllowed += serial }
                            }
                            ui.mirrorPaused -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(t("表示を一時停止しています", "Paused"), style = MaterialTheme.typography.bodyMedium)
                                TonalAction(t("再開", "Resume"), Icons.Outlined.PlayArrow) { ui.mirrorPaused = false }
                            }
                            else -> key(serial) { MirrorPane(lab, serial, vertical = true) }
                        }
                    }
                }
            }
        }
    }
}

/** How wide the panel is in a window of [windowWidth], or zero where there's no room for it at all. */
fun screenPanelWidth(windowWidth: androidx.compose.ui.unit.Dp, open: Boolean): androidx.compose.ui.unit.Dp = when {
    windowWidth < 600.dp -> 0.dp
    !open -> 56.dp
    windowWidth >= 1280.dp -> 400.dp
    windowWidth >= 960.dp -> 340.dp
    else -> 56.dp
}
