package dev.droidhub.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import kotlinx.coroutines.delay
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

/**
 * The app's motion vocabulary, taken from Material 3 Expressive's motion scheme (`MotionScheme.expressive()`), so that
 * the app's own animations move like the Material components around them.
 *
 * Spatial springs move, scale and rotate things. They overshoot a little, which is what gives Expressive its lively
 * feel. Effects springs change colour and opacity and never overshoot, because those have no meaning past their limits.
 * Each comes in three speeds: fast for small things such as icons and buttons, default for cards and panels, and slow
 * for anything that fills the window.
 */
object AppMotion {
    fun <T> fastSpatial(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.6f, stiffness = 800f)
    fun <T> spatial(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.8f, stiffness = 380f)
    fun <T> slowSpatial(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.8f, stiffness = 200f)
    fun <T> fastEffects(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 3800f)
    fun <T> effects(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 1600f)
    fun <T> slowEffects(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 800f)

    /** Lands with a visible bounce. For small things that move or grow into place. */
    fun <T> pop(): FiniteAnimationSpec<T> = fastSpatial()

    /** The default spatial speed without its overshoot. For sizes, which must never pass below zero. */
    fun <T> settle(): FiniteAnimationSpec<T> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 380f)

    fun <T> quickFade(): FiniteAnimationSpec<T> = fastEffects()

    fun <T> gentleFade(): FiniteAnimationSpec<T> = effects()

    /** A new page rises into place on the slow spring, while the old one gets out of the way quickly. */
    fun pageChange(): ContentTransform =
        (slideInVertically(slowSpatial()) { it / 14 } + scaleIn(slowSpatial(), initialScale = 0.94f, transformOrigin = TransformOrigin(0.5f, 0.2f)) + fadeIn(effects())) togetherWith
            (scaleOut(fastEffects(), targetScale = 0.98f, transformOrigin = TransformOrigin(0.5f, 0.2f)) + fadeOut(fastEffects()))

    /** Material's shared axis: the next step comes in from the side it's heading to, the previous one leaves the other way. */
    fun sharedAxis(forward: Boolean): ContentTransform {
        val direction = if (forward) 1 else -1
        return (slideInHorizontally(spatial()) { direction * it / 6 } + fadeIn(effects())) togetherWith
            (slideOutHorizontally(spatial()) { -direction * it / 8 } + fadeOut(fastEffects()))
    }
}

/**
 * Items of a list come in one after another, each rising a little into place. Only the first few wait their turn,
 * so a long list doesn't keep someone waiting for its end.
 */
fun Modifier.staggeredEntrance(index: Int): Modifier = composed {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(index.coerceIn(0, 8) * 45L)
        progress.animateTo(1f, AppMotion.spatial())
    }
    graphicsLayer {
        val p = progress.value
        alpha = p.coerceIn(0f, 1f)
        translationY = (1f - p) * 24.dp.toPx()
        scaleX = 0.96f + 0.04f * p
        scaleY = 0.96f + 0.04f * p
    }
}

/** [morph] drawn at [progress], scaled to the size it's given and turned by [rotation] degrees about its centre. */
class MorphShape(private val morph: Morph, private val progress: Float, private val rotation: Float = 0f) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = Path()
        morph.asCubics(progress).forEachIndexed { i, c ->
            if (i == 0) path.moveTo(c.anchor0X * size.width, c.anchor0Y * size.height)
            path.cubicTo(
                c.control0X * size.width, c.control0Y * size.height,
                c.control1X * size.width, c.control1Y * size.height,
                c.anchor1X * size.width, c.anchor1Y * size.height,
            )
        }
        path.close()
        if (rotation != 0f) {
            path.transform(Matrix().apply { translate(size.width / 2, size.height / 2); rotateZ(rotation); translate(-size.width / 2, -size.height / 2) })
        }
        return Outline.Generic(path)
    }
}

/**
 * An icon whose container changes shape when its meaning does, such as from waiting to done. The new outline grows
 * out of the old one on the spatial spring, turning a little as it goes, instead of one shape replacing another.
 */
@Composable
fun MorphingIcon(
    icon: ImageVector?,
    polygon: RoundedPolygon,
    container: Color,
    content: Color,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    contentDescription: String? = null,
) {
    var from by remember { mutableStateOf(polygon) }
    var to by remember { mutableStateOf(polygon) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(polygon) {
        if (polygon == to) return@LaunchedEffect
        from = to
        to = polygon
        progress.snapTo(0f)
        progress.animateTo(1f, AppMotion.spatial())
    }
    val morph = remember(from, to) { Morph(from, to) }
    val background by animateColorAsState(container, AppMotion.effects(), label = "morphContainer")
    val tint by animateColorAsState(content, AppMotion.effects(), label = "morphContent")
    val shape = MorphShape(morph, progress.value.coerceIn(0f, 1.08f), rotation = (1f - progress.value) * -40f)
    Box(modifier.size(size).clip(shape).background(background), contentAlignment = Alignment.Center) {
        AnimatedContent(
            icon,
            transitionSpec = { (scaleIn(AppMotion.fastSpatial(), initialScale = 0.4f) + fadeIn(AppMotion.fastEffects())) togetherWith (scaleOut(AppMotion.fastEffects(), targetScale = 0.4f) + fadeOut(AppMotion.fastEffects())) },
            label = "morphIcon",
        ) { current -> if (current != null) Icon(current, contentDescription, Modifier.size(size * 0.5f), tint = tint) }
    }
}

/** Something appearing on its own, such as a notice, pops into place instead of just being there. */
fun Modifier.popIn(): Modifier = composed {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, AppMotion.pop()) }
    graphicsLayer {
        val p = progress.value
        scaleX = 0.92f + 0.08f * p
        scaleY = 0.92f + 0.08f * p
        alpha = p.coerceIn(0f, 1f)
    }
}

/** A short explanation that appears on hover, for controls that show only an icon. */
@Composable
fun HoverTip(text: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    TooltipArea(
        tooltip = { TipBubble(text) },
        delayMillis = 350,
        tooltipPlacement = TooltipPlacement.ComponentRect(
            anchor = Alignment.BottomCenter,
            alignment = Alignment.BottomCenter,
            offset = DpOffset(0.dp, 6.dp),
        ),
        modifier = modifier,
        content = content,
    )
}

@Composable
fun TipBubble(text: String) {
    val state = remember { MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(
        visibleState = state,
        enter = scaleIn(AppMotion.pop(), initialScale = 0.8f, transformOrigin = TransformOrigin(0.5f, 0f)) + fadeIn(AppMotion.quickFade()),
        exit = fadeOut(AppMotion.quickFade()),
    ) {
        Surface(
            Modifier.widthIn(max = 320.dp),
            color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            shape = MaterialTheme.shapes.small,
            shadowElevation = 4.dp,
        ) {
            Text(text, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** An icon-only button. It always says what it does on hover, and its corners respond to the press. */
@Composable
fun IconAction(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    HoverTip(label, modifier) {
        IconButton(onClick = onClick, shapes = IconButtonDefaults.shapes(), enabled = enabled) {
            if (tint == Color.Unspecified) Icon(icon, label) else Icon(icon, label, tint = tint)
        }
    }
}
