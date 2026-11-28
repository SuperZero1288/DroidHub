package dev.droidhub.app.ui

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Keeps dialogs on screen long enough to animate out. A dialog usually disappears because its caller stopped composing
 * it, at which point it's too late to do anything. So dialogs are shown from here, near the root of the app, and stay
 * for the moment their exit takes.
 */
@Stable
class DialogHost {
    internal val entries = mutableStateListOf<DialogEntry>()
}

internal class DialogEntry {
    var content by mutableStateOf<@Composable () -> Unit>({})
    var onDismiss by mutableStateOf({})
    var visible by mutableStateOf(true)
}

val LocalDialogHost = staticCompositionLocalOf<DialogHost?> { null }

@Composable
fun DialogHost.Dialogs() {
    entries.toList().forEach { entry ->
        key(entry) {
            AnimatedDialog(entry.visible, entry.onDismiss, onGone = { entries.remove(entry) }, content = entry.content)
        }
    }
}

/**
 * The scrim only fades, as it's the background rather than an object. The sheet is what pops in. Compose's own dialog
 * animation is turned off because it moves everything inside the dialog as one piece, scrim included.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun AnimatedDialog(visible: Boolean, onDismiss: () -> Unit, onGone: () -> Unit, content: @Composable () -> Unit) {
    val state = remember { MutableTransitionState(false) }
    state.targetState = visible
    val transition = rememberTransition(state, "dialog")
    val scrim by transition.animateFloat({ AppMotion.gentleFade() }, "scrim") { if (it) 1f else 0f }
    val scale by transition.animateFloat({ if (targetState) AppMotion.pop() else AppMotion.quickFade() }, "scale") { if (it) 1f else 0.9f }
    val alpha by transition.animateFloat({ AppMotion.quickFade() }, "alpha") { if (it) 1f else 0f }

    if (!visible && state.isIdle && !state.currentState) LaunchedEffect(Unit) { onGone() }

    // The platform scrim is a rectangle, which would paint over the window's rounded corners, so this draws its own.
    Dialog(
        onDismissRequest = { if (visible) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, scrimColor = Color.Transparent, animateTransition = false),
    ) {
        Box(Modifier.fillMaxSize().clip(LocalWindowShape.current), contentAlignment = Alignment.Center) {
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer { this.alpha = scrim }
                    .background(Color.Black.copy(alpha = 0.6f))
                    .pointerInput(visible) { if (visible) detectTapGestures { onDismiss() } },
            )
            Box(
                Modifier.graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    this.alpha = alpha
                },
                contentAlignment = Alignment.Center,
            ) { content() }
            // What's on its way out no longer takes clicks: the action behind a button must not run twice.
            if (!visible) {
                Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume() } })
            }
        }
    }
}
