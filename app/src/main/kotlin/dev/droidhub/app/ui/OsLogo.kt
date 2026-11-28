package dev.droidhub.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.res.loadXmlImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.droidhub.catalog.OsFamily
import org.xml.sax.InputSource

/**
 * The platform logo of an Android release, from the Android Open Source Project (Apache-2.0, see platlogos/NOTICE.txt).
 *
 * [scale] crops artwork drawn for a larger canvas, such as adaptive icons, whose outer third is only a safe zone.
 */
private data class PlatformLogo(val file: String, val background: Color, val scale: Float = 1f)

private val DarkTile = Color(0xFF1B1B1F)

private fun platformLogo(apiLevel: Int): PlatformLogo? = when (apiLevel) {
    37 -> PlatformLogo("api37.xml", DarkTile, 1.5f)
    36 -> PlatformLogo("api36.xml", DarkTile, 1.5f)
    35 -> PlatformLogo("api35.xml", DarkTile, 1.5f)
    34 -> PlatformLogo("api34.xml", DarkTile, 1.5f)
    33 -> PlatformLogo("api33.xml", Color(0xFF3F2E55), 1f)
    31, 32 -> PlatformLogo("api31.xml", Color(0xFF7D6B91), 1f)
    30 -> PlatformLogo("api30.xml", Color(0xFF000000))
    29 -> PlatformLogo("api29.xml", Color(0xFF202124), 0.8f)
    28 -> PlatformLogo("api28.xml", Color(0xFFFFFFFF), 1.1f)
    26, 27 -> PlatformLogo("api26.xml", Color(0xFFFFFFFF), 0.9f)
    24, 25 -> PlatformLogo("api24.xml", Color(0xFFFFFFFF), 0.9f)
    // These two are white shapes: their release drew them on a colour, and this is one of Lollipop's own flavors.
    23 -> PlatformLogo("api23.xml", Color(0xFF3F51B5), 0.9f)
    21, 22 -> PlatformLogo("api21.xml", Color(0xFF9C27B0), 0.92f)
    19, 20 -> PlatformLogo("api19.png", Color(0xFF000000), 0.8f)
    16, 17, 18 -> PlatformLogo("api16.png", Color(0xFF000000), 0.8f)
    14, 15 -> PlatformLogo("api14.png", Color(0xFF000000), 0.7f)
    else -> null
}

/**
 * The Android robot as Google publishes it in its brand guidelines, for releases without platform artwork. Reuse is
 * licensed under CC BY 3.0, credited in Settings and the README.
 */
private val AndroidRobot: ImageVector by lazy {
    ImageVector.Builder("AndroidRobot", 152.dp, 89.dp, 152f, 89f).apply {
        addPath(addPathNodes(ROBOT_HEAD), fill = SolidColor(Color(0xFF34A853)))
        addPath(addPathNodes(ROBOT_EYES), fill = SolidColor(Color(0xFF202124)))
    }.build()
}

private const val ROBOT_HEAD = "M151.025 85.224q-.071-.464-.147-.92a75.665 75.665 0 0 0-7.546-22.597 76.5 76.5 0 0 0-5.511-8.995 76 76 0 0 0-8.322-9.808 76.034 76.034 0 0 0-13.398-10.626q.042-.074.085-.148 2.286-3.948 4.572-7.897l4.47-7.712a3946 3946 0 0 0 3.208-5.54q.38-.658.604-1.355a6.97 6.97 0 0 0-.652-5.702 6.9 6.9 0 0 0-2.406-2.398 7 7 0 0 0-2.954-.95 7 7 0 0 0-2.376.206 6.93 6.93 0 0 0-4.22 3.227q-1.606 2.77-3.208 5.54l-4.47 7.712c-1.523 2.634-3.05 5.263-4.573 7.897q-.25.43-.5.865c-.232-.092-.46-.184-.692-.272-8.398-3.205-17.511-4.958-27.036-4.958q-.39-.001-.78.004A75.7 75.7 0 0 0 50.977 25q-1.317.46-2.608.968-.234-.404-.467-.806-2.286-3.95-4.573-7.897l-4.47-7.713a4385 4385 0 0 1-3.208-5.54A6.93 6.93 0 0 0 29.055.58a6.9 6.9 0 0 0-2.954.95 6.92 6.92 0 0 0-3.157 4.185 6.96 6.96 0 0 0 .703 5.27l3.208 5.54 4.47 7.713c1.523 2.634 3.05 5.263 4.573 7.897.01.022.025.044.036.066a76.3 76.3 0 0 0-13.527 10.711 76.5 76.5 0 0 0-8.322 9.808 75.4 75.4 0 0 0-5.51 8.995 75.7 75.7 0 0 0-7.546 22.597 76.038 76.038 0 0 0-.581 4.247h151a77 77 0 0 0-.434-3.327z"
private const val ROBOT_EYES = "M115.225 67.663c3.022-2.012 3.461-6.668.981-10.4-2.48-3.73-6.939-5.123-9.96-3.11-3.021 2.012-3.46 6.668-.98 10.4 2.479 3.73 6.938 5.123 9.959 3.11M46.762 64.564c2.48-3.73 2.04-8.387-.98-10.4-3.022-2.012-7.481-.619-9.96 3.112s-2.041 8.387.98 10.4 7.48.62 9.96-3.112"

/** The text credit Google's terms for the robot require wherever it's shown. */
const val ANDROID_ROBOT_CREDIT =
    "The Android robot is reproduced or modified from work created and shared by Google and used according to terms described in the Creative Commons 3.0 Attribution License."

const val PLATFORM_LOGO_CREDIT =
    "Android release logos: Copyright (C) The Android Open Source Project, licensed under the Apache License, Version 2.0."

/**
 * The logo at the start of a catalog row: the Android release's own logo in a circle. A small badge says when the
 * system isn't plain Android, such as a TV image or a PC port. Distributors with no published Android version, whose
 * logos have no usage terms that could be confirmed, get a letter mark instead.
 */
@Composable
fun OsLogo(family: OsFamily, apiLevel: Int?, modifier: Modifier = Modifier, size: Dp = 56.dp) {
    Box(modifier.size(size)) {
        val logo = apiLevel?.let(::platformLogo)
        when {
            logo != null -> ReleaseLogo(logo, size)
            family == OsFamily.BLISS_OS -> Monogram("B", Color(0xFF3F51B5), size)
            family == OsFamily.LINEAGE_OS -> Monogram("L", Color(0xFF167C80), size)
            family == OsFamily.ANDROID_X86 -> Monogram("x86", Color(0xFF1E5AA8), size)
            family == OsFamily.CUSTOM -> Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurfaceVariant, shape = CircleShape) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.InsertDriveFile, null, Modifier.size(size * 0.5f)) }
            }
            else -> Surface(Modifier.fillMaxSize(), color = Color(0xFFE8F5EC), shape = CircleShape) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(AndroidRobot, "Android", Modifier.size(width = size * 0.66f, height = size * 0.39f), tint = Color.Unspecified)
                }
            }
        }
        val badge = when (family) {
            OsFamily.ANDROID_TV -> Icons.Outlined.Tv
            OsFamily.WEAR_OS -> Icons.Outlined.Watch
            OsFamily.AUTOMOTIVE -> Icons.Outlined.DirectionsCar
            OsFamily.ANDROID_DESKTOP -> Icons.Outlined.DesktopWindows
            else -> null
        }
        val scheme = MaterialTheme.colorScheme
        badge?.let {
            Surface(Modifier.size(size * 0.42f).align(Alignment.BottomEnd), color = scheme.primary, contentColor = scheme.onPrimary, shape = CircleShape) {
                Box(contentAlignment = Alignment.Center) { Icon(it, null, Modifier.size(size * 0.26f)) }
            }
        }
        if (logo != null && family == OsFamily.ANDROID_X86) {
            Surface(Modifier.align(Alignment.BottomEnd), color = scheme.primary, contentColor = scheme.onPrimary, shape = RoundedCornerShape(50)) {
                Text("x86", Modifier.padding(horizontal = 4.dp), fontSize = (size.value * 0.2f).sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ReleaseLogo(logo: PlatformLogo, size: Dp) {
    val painter = rememberLogoPainter(logo.file)
    Box(Modifier.size(size).clip(CircleShape).background(logo.background), contentAlignment = Alignment.Center) {
        Image(
            painter,
            null,
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = logo.scale
                scaleY = logo.scale
            },
        )
    }
}

@Composable
private fun rememberLogoPainter(file: String): Painter {
    val path = "platlogos/$file"
    if (file.endsWith(".xml")) {
        val density = LocalDensity.current
        val vector = remember(path) { openLogo(path).use { loadXmlImageVector(InputSource(it), density) } }
        return rememberVectorPainter(vector)
    }
    return remember(path) { BitmapPainter(openLogo(path).use { loadImageBitmap(it) }) }
}

private fun openLogo(path: String) =
    checkNotNull(PlatformLogo::class.java.classLoader.getResourceAsStream(path)) { "Missing resource: $path" }

@Composable
private fun Monogram(text: String, container: Color, size: Dp) {
    Surface(Modifier.fillMaxSize(), color = container, contentColor = Color.White, shape = CircleShape) {
        Box(contentAlignment = Alignment.Center) {
            Text(text, fontWeight = FontWeight.Bold, fontSize = if (text.length > 1) (size.value * 0.34f).sp else (size.value * 0.5f).sp, maxLines = 1)
        }
    }
}
