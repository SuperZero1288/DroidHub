package dev.droidhub.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.FilterNone
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.toShape

/** What the app needs from the real window. Tests and previews provide their own. */
class WindowChrome(
    /** False where the OS keeps its own buttons, as on macOS. */
    val ownButtons: Boolean,
    /** Space to leave at the start of the bar for the OS's own buttons. */
    val leadingInset: Dp,
    val isMaximized: Boolean,
    val onMinimize: () -> Unit,
    val onToggleMaximize: () -> Unit,
    val onClose: () -> Unit,
    /** Makes its content drag the window, for an OS with no way to hand the drag over to the system. */
    val dragArea: @Composable (@Composable () -> Unit) -> Unit = { it() },
    /** Hands a drag in progress over to the OS, so window managers and snapping see a normal window move. */
    val startSystemDrag: (() -> Unit)? = null,
    /** The app draws the window's own corners. Zero where the OS draws them, or when maximized. */
    val cornerRadius: Dp = 0.dp,
    /** A fixed-size window, such as the setup, has no maximize button and doesn't maximize on a double click. */
    val resizable: Boolean = true,
)

/**
 * Material 3's "extra large increased" corner. The page sheet inside uses this minus its 8dp margin, so both curves
 * share a centre instead of looking pinched.
 */
val WindowCornerRadius: Dp = 32.dp

/** The window's outline, so that anything covering the whole window, such as a dialog's scrim, can follow it. */
val LocalWindowShape = staticCompositionLocalOf<Shape> { RectangleShape }

val TitleBarHeight: Dp = 44.dp

/**
 * Double click to maximize and drag to move. It only watches, consuming nothing, so that a [WindowChrome.dragArea]
 * around it still sees every press: taking the press here is what once stopped the window from moving at all.
 */
private suspend fun PointerInputScope.titleBarGestures(chrome: WindowChrome) {
    var lastRelease = Long.MIN_VALUE / 2
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (chrome.resizable && down.uptimeMillis - lastRelease <= viewConfiguration.doubleTapTimeoutMillis) {
            lastRelease = Long.MIN_VALUE / 2
            chrome.onToggleMaximize()
            return@awaitEachGesture
        }
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) {
                lastRelease = change.uptimeMillis
                break
            }
            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                chrome.startSystemDrag?.invoke()
                break
            }
        }
    }
}

/**
 * The window's title bar, drawn on the same colour as the navigation so the two read as one surface with the page
 * sheet sitting on top. It dims when the window loses focus, as a native title bar does.
 */
@Composable
fun AppTitleBar(chrome: WindowChrome, title: String = "DroidHub") {
    val focused = LocalWindowInfo.current.isWindowFocused
    val content by animateColorAsState(
        MaterialTheme.colorScheme.onSurface.copy(alpha = if (focused) 1f else 0.5f),
        AppMotion.gentleFade(),
        label = "titleBar",
    )
    Row(Modifier.fillMaxWidth().height(TitleBarHeight), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
            chrome.dragArea {
                Row(
                    Modifier.fillMaxWidth().fillMaxHeight().pointerInput(chrome) { titleBarGestures(chrome) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spacer(Modifier.width(chrome.leadingInset))
                    ShapedIcon(
                        Icons.Outlined.Android, size = 24.dp, shape = MaterialShapes.Sunny.toShape(),
                        container = MaterialTheme.colorScheme.primary, content = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(title, style = MaterialTheme.typography.titleSmallEmphasized, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (chrome.ownButtons) {
            // A little in from the edge, so the last button clears the window's rounded corner.
            Row(Modifier.padding(end = 14.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                CaptionButton(Icons.Rounded.Remove, t("最小化", "Minimize"), content, onClick = chrome.onMinimize)
                if (chrome.resizable) {
                    CaptionButton(
                        if (chrome.isMaximized) Icons.Rounded.FilterNone else Icons.Rounded.CropSquare,
                        if (chrome.isMaximized) t("元に戻す", "Restore") else t("最大化", "Maximize"),
                        content,
                        onClick = chrome.onToggleMaximize,
                    )
                }
                CaptionButton(Icons.Rounded.Close, t("閉じる", "Close"), content, danger = true, onClick = chrome.onClose)
            }
        }
    }
}

/** A round Material icon button whose shape squares off and shrinks slightly under the pointer, like the app's others. */
@Composable
private fun CaptionButton(icon: ImageVector, label: String, tint: Color, danger: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val background by animateColorAsState(
        when {
            hovered && danger -> scheme.error
            hovered -> scheme.onSurface.copy(alpha = 0.12f)
            else -> Color.Transparent
        },
        AppMotion.quickFade(),
        label = "captionBackground",
    )
    val iconColor by animateColorAsState(if (hovered && danger) scheme.onError else tint, AppMotion.quickFade(), label = "captionIcon")
    val corner by animateDpAsState(
        when {
            pressed -> 8.dp
            hovered -> 12.dp
            else -> 16.dp
        },
        AppMotion.pop(),
        label = "captionCorner",
    )
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, AppMotion.pop(), label = "captionScale")
    HoverTip(label) {
        Box(
            Modifier.size(32.dp)
                .scale(scale)
                .clip(RoundedCornerShape(corner))
                .background(background)
                .hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, label, Modifier.size(18.dp), tint = iconColor)
        }
    }
}
