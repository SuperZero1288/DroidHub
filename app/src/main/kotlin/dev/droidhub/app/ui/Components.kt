package dev.droidhub.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tablet
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.droidhub.model.DeviceCategory
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.SystemImage
import dev.droidhub.model.TriState
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.text.DecimalFormat

@Composable
fun t(ja: String, en: String): String = LocalStrings.current.t(ja, en)

/** A notice from anywhere in the UI; rendered by the app's snackbar. */
val LocalNotifier = compositionLocalOf<(String) -> Unit> { {} }

val LocalPageGutter = compositionLocalOf { 32.dp }

val PageGutter: Dp
    @Composable get() = LocalPageGutter.current

@Composable
fun PageHeader(title: String, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 16.dp)) {
        val narrow = maxWidth < 640.dp
        val gutter = sideGutter(maxWidth)
        val titles: @Composable (Modifier) -> Unit = { m ->
            Column(m) {
                Text(title, style = MaterialTheme.typography.headlineMediumEmphasized, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                subtitle?.let {
                    Spacer(Modifier.height(2.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (narrow) {
            // Actions move below the title, where they can wrap, rather than squeezing it to nothing.
            Column(Modifier.padding(horizontal = gutter), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                titles(Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
            }
        } else {
            Row(Modifier.padding(horizontal = gutter), verticalAlignment = Alignment.CenterVertically) {
                titles(Modifier.weight(1f))
                Spacer(Modifier.width(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
            }
        }
    }
}

/** Page body that scrolls, with a desktop scrollbar. Very wide windows keep a comfortable reading width. */
@Composable
fun ScrollPage(content: @Composable ColumnScope.() -> Unit) {
    val state = rememberScrollState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gutter = sideGutter(maxWidth)
        Column(
            Modifier.fillMaxSize().verticalScroll(state).padding(start = gutter, end = gutter, bottom = PageGutter),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
        VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

val MaxContentWidth: Dp = 1320.dp

/** The side margin that keeps a page's header, tabs and body lined up, and within a readable width on any window. */
@Composable
fun sideGutter(width: Dp): Dp = maxOf(PageGutter, (width - MaxContentWidth) / 2)

@Composable
fun BoxScope.ListScrollbar(state: LazyListState) {
    VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
}

/** A tonal container. Hierarchy comes from surface steps rather than outlines. */
@Composable
fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        Column(Modifier.animateContentSize(AppMotion.settle()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleMediumEmphasized, modifier = Modifier.weight(1f))
                    action?.invoke()
                }
            }
            content()
        }
    }
}

/** A container nested inside a card, one tonal step higher. */
@Composable
fun InsetPanel(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier, color = color, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.animateContentSize(AppMotion.settle()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/** An icon inside one of Material's expressive shapes, used as the visual anchor of a card. */
@Composable
fun ShapedIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    shape: Shape = MaterialShapes.Cookie9Sided.toShape(),
    container: Color = MaterialTheme.colorScheme.primaryContainer,
    content: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    Box(modifier.size(size).clip(shape), contentAlignment = Alignment.Center) {
        Surface(Modifier.matchParentSize(), color = container) {}
        Icon(icon, null, Modifier.size(size * 0.52f), tint = content)
    }
}

@Composable
fun StatTile(label: String, value: String, icon: ImageVector, modifier: Modifier = Modifier) {
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            ShapedIcon(icon)
            Spacer(Modifier.width(14.dp))
            Column {
                // A number that changes rolls to its new value, up when it grows and down when it shrinks.
                AnimatedContent(
                    value,
                    transitionSpec = {
                        val up = (targetState.toIntOrNull() ?: 0) >= (initialState.toIntOrNull() ?: 0)
                        (slideInVertically(AppMotion.pop()) { if (up) it else -it } + fadeIn(AppMotion.quickFade())) togetherWith
                            (slideOutVertically(AppMotion.settle()) { if (up) -it else it } + fadeOut(AppMotion.quickFade()))
                    },
                    label = "stat",
                ) { Text(it, style = MaterialTheme.typography.headlineSmallEmphasized) }
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

enum class BannerKind { INFO, WARNING, ERROR, SUCCESS }

@Composable
fun Banner(kind: BannerKind, text: String, modifier: Modifier = Modifier, detail: String? = null, action: (@Composable () -> Unit)? = null) {
    val scheme = MaterialTheme.colorScheme
    val ext = LocalExtended.current
    val (bg, fg, icon) = when (kind) {
        BannerKind.INFO -> Triple(scheme.secondaryContainer, scheme.onSecondaryContainer, Icons.Outlined.Info)
        BannerKind.WARNING -> Triple(ext.warningContainer, ext.onWarningContainer, Icons.Outlined.WarningAmber)
        BannerKind.ERROR -> Triple(scheme.errorContainer, scheme.onErrorContainer, Icons.Outlined.ErrorOutline)
        BannerKind.SUCCESS -> Triple(ext.successContainer, ext.onSuccessContainer, Icons.Outlined.CheckCircle)
    }
    val background by animateColorAsState(bg, AppMotion.gentleFade(), label = "banner")
    Surface(modifier.popIn().fillMaxWidth(), color = background, contentColor = fg, shape = MaterialTheme.shapes.medium) {
        Row(Modifier.animateContentSize(AppMotion.settle()).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            action?.invoke()
        }
    }
}

/** Compact pill for statuses and attributes. */
@Composable
fun Pill(text: String, container: Color = MaterialTheme.colorScheme.surfaceContainerHigh, content: Color = MaterialTheme.colorScheme.onSurface) {
    val background by animateColorAsState(container, AppMotion.gentleFade(), label = "pill")
    val foreground by animateColorAsState(content, AppMotion.gentleFade(), label = "pillText")
    Surface(color = background, contentColor = foreground, shape = RoundedCornerShape(50)) {
        Text(
            text,
            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
fun StatusPill(status: ImageStatus) {
    val scheme = MaterialTheme.colorScheme
    val ext = LocalExtended.current
    val label = when (status) {
        ImageStatus.AVAILABLE -> "Available"
        ImageStatus.INSTALLED -> "Installed"
        ImageStatus.EXPERIMENTAL -> "Experimental"
        ImageStatus.SOURCE_ONLY -> "Source Only"
        ImageStatus.UNAVAILABLE -> "Unavailable"
        ImageStatus.TESTED -> "Tested"
    }
    val (bg, fg) = when (status) {
        ImageStatus.AVAILABLE -> scheme.surfaceContainerHighest to scheme.onSurface
        ImageStatus.INSTALLED -> scheme.primaryContainer to scheme.onPrimaryContainer
        ImageStatus.EXPERIMENTAL -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        ImageStatus.SOURCE_ONLY -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
        ImageStatus.UNAVAILABLE -> scheme.errorContainer to scheme.onErrorContainer
        ImageStatus.TESTED -> ext.successContainer to ext.onSuccessContainer
    }
    Pill(label, bg, fg)
}

@Composable
fun triLabel(value: TriState): String = when (value) {
    TriState.YES -> t("あり", "Yes")
    TriState.NO -> t("なし", "No")
    TriState.UNKNOWN -> t("不明", "Unknown")
}

@Composable
fun InfoRow(label: String, value: String?, mono: Boolean = false) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        val name: @Composable (Modifier) -> Unit = { m ->
            Text(label, m, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val content: @Composable (Modifier) -> Unit = { m ->
            Text(value ?: "—", m, style = MaterialTheme.typography.bodySmall, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default)
        }
        if (maxWidth < 340.dp) {
            Column { name(Modifier); content(Modifier) }
        } else {
            Row { name(Modifier.width(150.dp)); content(Modifier.weight(1f)) }
        }
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, detail: String? = null, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(
        modifier.popIn().fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ShapedIcon(icon, size = 72.dp, container = MaterialTheme.colorScheme.surfaceContainerHigh, content = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title, style = MaterialTheme.typography.titleMediumEmphasized)
        detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        action?.let { Spacer(Modifier.height(6.dp)); it() }
    }
}

/**
 * A modal sized to the window, so it stays usable from a small window to a maximized one. The body scrolls and the
 * action row stays visible.
 */
@Composable
fun AppDialog(
    title: String,
    onDismiss: () -> Unit,
    maxWidth: Dp = 620.dp,
    subtitle: String? = null,
    headerAction: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheet: @Composable () -> Unit = { AppDialogSheet(title, subtitle, headerAction, actions, maxWidth, content) }
    val host = LocalDialogHost.current
    if (host == null) {
        // Outside the app's root, such as the prompt on exit. It still animates in, but simply goes when it's done.
        AnimatedDialog(visible = true, onDismiss, onGone = {}, content = sheet)
        return
    }
    val entry = remember(host) { DialogEntry() }
    SideEffect {
        entry.content = sheet
        entry.onDismiss = onDismiss
    }
    DisposableEffect(host, entry) {
        entry.content = sheet
        entry.onDismiss = onDismiss
        host.entries += entry
        onDispose { entry.visible = false }
    }
}

@Composable
private fun AppDialogSheet(
    title: String,
    subtitle: String?,
    headerAction: (@Composable () -> Unit)?,
    actions: (@Composable RowScope.() -> Unit)?,
    sheetMaxWidth: Dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.padding(24.dp), contentAlignment = Alignment.Center) {
        Surface(
            Modifier.widthIn(max = sheetMaxWidth).heightIn(max = this.maxHeight),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.extraLarge,
            shadowElevation = 12.dp,
        ) {
            Column {
                Row(Modifier.fillMaxWidth().padding(start = 28.dp, end = 20.dp, top = 24.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.headlineSmallEmphasized)
                        subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    headerAction?.invoke()
                }
                val scroll = rememberScrollState()
                Box(Modifier.weight(1f, fill = false)) {
                    Column(
                        Modifier.verticalScroll(scroll).padding(horizontal = 28.dp).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = content,
                    )
                    // In its own layer: taking the body's height, it must not make the dialog taller than its content.
                    Box(Modifier.matchParentSize()) {
                        VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 4.dp))
                    }
                }
                if (actions != null) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 12.dp, bottom = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) { actions() }
                } else {
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AppDialog(
        title,
        onDismiss,
        maxWidth = 480.dp,
        actions = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(t("キャンセル", "Cancel")) }
            Button(
                onClick = onConfirm,
                shapes = ButtonDefaults.shapes(),
                colors = if (destructive) ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ) else ButtonDefaults.buttonColors(),
            ) { Text(confirmLabel) }
        },
    ) { Text(body, style = MaterialTheme.typography.bodyMedium) }
}

/** Primary action whose corners respond to the press, the signature expressive motion. */
@Composable
fun PrimaryAction(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = modifier, enabled = enabled, shapes = ButtonDefaults.shapes()) { ActionLabel(text, icon) }
}

@Composable
fun TonalAction(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, modifier = modifier, enabled = enabled, shapes = ButtonDefaults.shapes()) { ActionLabel(text, icon) }
}

@Composable
fun OutlinedAction(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = modifier, enabled = enabled, shapes = ButtonDefaults.shapes()) { ActionLabel(text, icon) }
}

@Composable
private fun ActionLabel(text: String, icon: ImageVector?) {
    icon?.let { Icon(it, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
    Text(text, maxLines = 1)
}

/** A hover hint that explains a term in plain language, so forms stay short without leaving beginners behind. */
@Composable
fun HelpTip(text: String, modifier: Modifier = Modifier) {
    TooltipArea(
        tooltip = { TipBubble(text) },
        delayMillis = 200,
        tooltipPlacement = TooltipPlacement.CursorPoint(),
        modifier = modifier,
    ) {
        Icon(Icons.AutoMirrored.Outlined.HelpOutline, text, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A label with an optional explanation of the term beside it. */
@Composable
fun TermLabel(text: String, help: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text, style = MaterialTheme.typography.labelLarge)
        help?.let { HelpTip(it) }
    }
}

/** Content that stays out of the way until asked for. Beginners never need to open it. */
@Composable
fun ExpandableSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, motion.defaultEffectsSpec())
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium) {
        Column {
            Row(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
                    subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                Icon(Icons.Outlined.ExpandMore, null, Modifier.rotate(rotation))
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
            ) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
            }
        }
    }
}

/** Read-only dropdown form field. */
@Composable
fun <T> SelectField(
    label: String,
    value: T,
    options: List<T>,
    display: (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val arrow by animateFloatAsState(if (open) 180f else 0f, AppMotion.pop(), label = "arrow")
    Box(modifier) {
        OutlinedTextField(
            value = display(value),
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, null, Modifier.rotate(arrow)) },
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth(),
        )
        // The text field consumes clicks, so a transparent layer owns them.
        Box(Modifier.matchParentSize().padding(top = 8.dp).clip(MaterialTheme.shapes.small).clickable(enabled = enabled) { open = true })
        DropdownMenu(open, { open = false }, Modifier.heightIn(max = 360.dp).widthIn(min = 220.dp)) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(display(option), style = MaterialTheme.typography.bodyMedium) }, onClick = {
                    open = false
                    onSelect(option)
                })
            }
        }
    }
}

/**
 * A pill-shaped field for searching and filtering. Unlike Material's text field, it gives the pill's curve room, so
 * neither the icon nor the text sits against the rounded edge.
 */
@Composable
fun SearchField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = Icons.Outlined.Search,
    textStyle: TextStyle = MaterialTheme.typography.bodyMedium,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val border by animateColorAsState(if (focused) scheme.primary else Color.Transparent, AppMotion.gentleFade(), label = "fieldBorder")
    val width by animateDpAsState(if (focused) 2.dp else 0.dp, AppMotion.settle(), label = "fieldBorderWidth")
    Surface(
        modifier,
        color = scheme.surfaceContainerHigh,
        shape = RoundedCornerShape(50),
        border = if (width > 0.dp) BorderStroke(width, border) else null,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = textStyle.copy(color = scheme.onSurface),
            cursorBrush = SolidColor(scheme.primary),
            interactionSource = interaction,
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { field ->
                Row(Modifier.heightIn(min = 48.dp).padding(start = 22.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    icon?.let {
                        Icon(it, null, Modifier.size(20.dp), tint = scheme.onSurfaceVariant)
                        Spacer(Modifier.width(12.dp))
                    }
                    Box(Modifier.weight(1f)) {
                        if (value.isEmpty()) Text(placeholder, style = textStyle, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                    AnimatedVisibility(
                        value.isNotEmpty(),
                        enter = scaleIn(AppMotion.pop()) + fadeIn(AppMotion.quickFade()),
                        exit = scaleOut(AppMotion.quickFade()) + fadeOut(AppMotion.quickFade()),
                    ) { IconAction(Icons.Outlined.Clear, t("消去", "Clear")) { onChange("") } }
                    if (value.isEmpty()) Spacer(Modifier.width(16.dp))
                }
            },
        )
    }
}

@Composable
fun NumberField(label: String, value: String, modifier: Modifier = Modifier, suffix: String? = null, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { v -> if (v.length <= 7 && v.all(Char::isDigit)) onChange(v) },
        label = { Text(label) },
        singleLine = true,
        suffix = suffix?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        shape = MaterialTheme.shapes.small,
        modifier = modifier,
    )
}

@Composable
fun WrapRow(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

fun DeviceCategory.icon(): ImageVector = when (this) {
    DeviceCategory.PHONE -> Icons.Outlined.PhoneAndroid
    DeviceCategory.TABLET -> Icons.Outlined.Tablet
    DeviceCategory.TV -> Icons.Outlined.Tv
    DeviceCategory.WEAR -> Icons.Outlined.Watch
    DeviceCategory.CAR -> Icons.Outlined.DirectionsCar
    DeviceCategory.PC -> Icons.Outlined.DesktopWindows
}

/** The name on tabs and buttons. These stay in English in both languages, matching how the products are named. */
val DeviceCategory.tabLabel: String
    get() = when (this) {
        DeviceCategory.PHONE -> "Phone"
        DeviceCategory.TABLET -> "Tablet"
        DeviceCategory.TV -> "TV"
        DeviceCategory.WEAR -> "Wear"
        DeviceCategory.CAR -> "Car"
        DeviceCategory.PC -> "PC"
    }

@Composable
fun DeviceCategory.title(): String = when (this) {
    DeviceCategory.PHONE -> t("スマートフォン", "Phone")
    DeviceCategory.TABLET -> t("タブレット", "Tablet")
    DeviceCategory.TV -> "Android TV / Google TV"
    DeviceCategory.WEAR -> "Wear OS"
    DeviceCategory.CAR -> "Android Automotive OS"
    DeviceCategory.PC -> t("PC 向け Android", "Android for PCs")
}

fun SystemImage.categoryIcon(): ImageVector = (DeviceCategory.of(this) ?: DeviceCategory.PC).icon()

/** False when another program is holding the clipboard. See [ResilientClipboard]. */
fun copyToClipboard(text: String): Boolean {
    repeat(3) { attempt ->
        try {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
            return true
        } catch (_: IllegalStateException) {
            if (attempt < 2) Thread.sleep(50)
        }
    }
    return false
}

fun openUrl(url: String) {
    runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI.create(url)) }
}

private val ONE_DECIMAL = DecimalFormat("0.0")

fun formatBytes(bytes: Long?): String {
    val b = bytes ?: return "—"
    return when {
        b < 1024 -> "$b B"
        b < 1024L * 1024 -> "${ONE_DECIMAL.format(b / 1024.0)} KB"
        b < 1024L * 1024 * 1024 -> "${ONE_DECIMAL.format(b / (1024.0 * 1024))} MB"
        else -> "${ONE_DECIMAL.format(b / (1024.0 * 1024 * 1024))} GB"
    }
}

fun formatDuration(seconds: Long?): String {
    val s = seconds ?: return "—"
    return when {
        s < 60 -> "${s}s"
        s < 3600 -> "${s / 60}m ${s % 60}s"
        else -> "${s / 3600}h ${(s % 3600) / 60}m"
    }
}

fun formatDate(millis: Long?): String =
    millis?.takeIf { it > 0 }?.let {
        java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
    } ?: "—"

