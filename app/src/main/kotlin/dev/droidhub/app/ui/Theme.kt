package dev.droidhub.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.remember
import com.materialkolor.hct.Hct
import com.materialkolor.scheme.SchemeTonalSpot
import dev.droidhub.model.AppLanguage
import dev.droidhub.model.AppSettings
import dev.droidhub.model.ThemeMode
import java.util.Locale

private val Light: ColorScheme = lightColorScheme(
    primary = Color(0xFF006C51),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF9CF4D2),
    onPrimaryContainer = Color(0xFF002116),
    inversePrimary = Color(0xFF55DBAB),
    secondary = Color(0xFF4A6358),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCCE9DA),
    onSecondaryContainer = Color(0xFF062017),
    tertiary = Color(0xFF9C4327),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDBD0),
    onTertiaryContainer = Color(0xFF3A0B00),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF6FBF6),
    onBackground = Color(0xFF171D1A),
    surface = Color(0xFFF6FBF6),
    onSurface = Color(0xFF171D1A),
    surfaceVariant = Color(0xFFDBE5DE),
    onSurfaceVariant = Color(0xFF3F4944),
    surfaceTint = Color(0xFF006C51),
    outline = Color(0xFF6F7973),
    outlineVariant = Color(0xFFBFC9C2),
    surfaceDim = Color(0xFFD6DBD7),
    surfaceBright = Color(0xFFF6FBF6),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F5F0),
    surfaceContainer = Color(0xFFE9EFEA),
    surfaceContainerHigh = Color(0xFFE3E9E4),
    surfaceContainerHighest = Color(0xFFDEE4DF),
)

private val Dark: ColorScheme = darkColorScheme(
    primary = Color(0xFF55DBAB),
    onPrimary = Color(0xFF00382A),
    primaryContainer = Color(0xFF00513D),
    onPrimaryContainer = Color(0xFF76F8C6),
    inversePrimary = Color(0xFF006C51),
    secondary = Color(0xFFB0CDBF),
    onSecondary = Color(0xFF1C352B),
    secondaryContainer = Color(0xFF334B41),
    onSecondaryContainer = Color(0xFFCCE9DA),
    tertiary = Color(0xFFFFB59E),
    onTertiary = Color(0xFF5E1700),
    tertiaryContainer = Color(0xFF7C2D12),
    onTertiaryContainer = Color(0xFFFFDBD0),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0F1512),
    onBackground = Color(0xFFDEE4DF),
    surface = Color(0xFF0F1512),
    onSurface = Color(0xFFDEE4DF),
    surfaceVariant = Color(0xFF3F4944),
    onSurfaceVariant = Color(0xFFBFC9C2),
    surfaceTint = Color(0xFF55DBAB),
    outline = Color(0xFF89938D),
    outlineVariant = Color(0xFF3F4944),
    surfaceDim = Color(0xFF0F1512),
    surfaceBright = Color(0xFF353B37),
    surfaceContainerLowest = Color(0xFF0A0F0D),
    surfaceContainerLow = Color(0xFF171D1A),
    surfaceContainer = Color(0xFF1B211E),
    surfaceContainerHigh = Color(0xFF252B28),
    surfaceContainerHighest = Color(0xFF303633),
)

/** Generous corners with clear steps between levels, so nesting a container inside a card reads as hierarchy. */
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

/** Compile-time checked translations: every string in the UI is written as a ja/en pair at its call site. */
class Strings(val japanese: Boolean) {
    fun t(ja: String, en: String): String = if (japanese) ja else en
}

val LocalStrings = staticCompositionLocalOf { Strings(japanese = true) }

/** Semantic colours Material 3 doesn't define. */
data class ExtendedColors(
    val success: Color,
    val onSuccessContainer: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
)

private val LightExtended = ExtendedColors(Color(0xFF1B7F4F), Color(0xFF002111), Color(0xFFB2F1C9), Color(0xFF8A6100), Color(0xFFFFE08F), Color(0xFF261A00))
private val DarkExtended = ExtendedColors(Color(0xFF7FDBA4), Color(0xFFB2F1C9), Color(0xFF00522E), Color(0xFFEFC14B), Color(0xFF5C4300), Color(0xFFFFDF9B))

val LocalExtended = staticCompositionLocalOf { LightExtended }

fun resolveJapanese(language: AppLanguage): Boolean = when (language) {
    AppLanguage.JA -> true
    AppLanguage.EN -> false
    AppLanguage.SYSTEM -> Locale.getDefault().language == "ja"
}

/** The OS's accent colour, for themes that follow it. Provided by the window; tests and other OSes have none. */
val LocalSystemAccent = staticCompositionLocalOf<Int?> { null }

/** Colours offered as they are, before any custom one. Each makes a whole scheme through Material's own algorithm. */
val ThemeSeeds: List<Pair<String, Int>> = listOf(
    "#1E88E5" to 0x1E88E5, // blue
    "#3F51B5" to 0x3F51B5, // indigo
    "#7E57C2" to 0x7E57C2, // purple
    "#D81B60" to 0xD81B60, // pink
    "#E53935" to 0xE53935, // red
    "#F4511E" to 0xF4511E, // orange
    "#C0A000" to 0xC0A000, // yellow
    "#00897B" to 0x00897B, // teal
    "#6D4C41" to 0x6D4C41, // brown
)

/** "#RRGGBB" as 0xRRGGBB, or null when it isn't one. */
fun parseHexColor(text: String?): Int? =
    text?.trim()?.removePrefix("#")?.takeIf { it.length == 6 && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } }?.toInt(16)

/**
 * A full Material 3 scheme from one colour, using Material's tonal-spot scheme: the same algorithm Android uses for
 * wallpaper colours, so contrast between each pair of roles holds whatever colour is chosen.
 */
fun schemeFromSeed(rgb: Int, dark: Boolean): ColorScheme {
    val s = SchemeTonalSpot(Hct.fromInt(0xFF000000.toInt() or rgb), dark, 0.0)
    fun c(argb: Int) = Color(argb)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c(s.primary), onPrimary = c(s.onPrimary), primaryContainer = c(s.primaryContainer), onPrimaryContainer = c(s.onPrimaryContainer),
        inversePrimary = c(s.inversePrimary),
        secondary = c(s.secondary), onSecondary = c(s.onSecondary), secondaryContainer = c(s.secondaryContainer), onSecondaryContainer = c(s.onSecondaryContainer),
        tertiary = c(s.tertiary), onTertiary = c(s.onTertiary), tertiaryContainer = c(s.tertiaryContainer), onTertiaryContainer = c(s.onTertiaryContainer),
        error = c(s.error), onError = c(s.onError), errorContainer = c(s.errorContainer), onErrorContainer = c(s.onErrorContainer),
        background = c(s.background), onBackground = c(s.onBackground),
        surface = c(s.surface), onSurface = c(s.onSurface), surfaceVariant = c(s.surfaceVariant), onSurfaceVariant = c(s.onSurfaceVariant),
        surfaceTint = c(s.surfaceTint), inverseSurface = c(s.inverseSurface), inverseOnSurface = c(s.inverseOnSurface),
        outline = c(s.outline), outlineVariant = c(s.outlineVariant), scrim = c(s.scrim),
        surfaceBright = c(s.surfaceBright), surfaceDim = c(s.surfaceDim),
        surfaceContainerLowest = c(s.surfaceContainerLowest), surfaceContainerLow = c(s.surfaceContainerLow),
        surfaceContainer = c(s.surfaceContainer), surfaceContainerHigh = c(s.surfaceContainerHigh), surfaceContainerHighest = c(s.surfaceContainerHighest),
    )
}

@Composable
fun DroidHubTheme(theme: ThemeMode, language: AppLanguage, themeColor: String? = null, content: @Composable () -> Unit) {
    val dark = when (theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val seed = if (themeColor == AppSettings.SYSTEM_ACCENT) LocalSystemAccent.current else parseHexColor(themeColor)
    val colors = remember(seed, dark) { seed?.let { schemeFromSeed(it, dark) } ?: if (dark) Dark else Light }
    CompositionLocalProvider(
        LocalStrings provides Strings(resolveJapanese(language)),
        LocalExtended provides if (dark) DarkExtended else LightExtended,
    ) {
        MaterialExpressiveTheme(
            colorScheme = colors,
            motionScheme = MotionScheme.expressive(),
            shapes = AppShapes,
        ) {
            // Desktop pointers don't need Material's 48dp touch target padding, which wastes dense toolbars.
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp, content = content)
        }
    }
}
