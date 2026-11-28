package dev.droidhub.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import dev.droidhub.adb.ApkResources
import dev.droidhub.adb.AppVisual
import dev.droidhub.adb.AppVisualReader
import dev.droidhub.adb.InstalledApk
import dev.droidhub.services.DroidHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.Path
import org.jetbrains.skia.PathFillMode
import org.jetbrains.skia.RRect
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

/** An app's icon and name, once read. A null image means it can't be drawn without Android, such as a vector icon. */
data class AppLook(val image: ImageBitmap?, val label: String?)

/**
 * Icons of the apps on a device, read from their APKs a few at a time and kept on disk, so a list opens instantly the
 * second time. An updated app has a new APK path, which makes it a new entry.
 */
class AppIconCache(private val lab: DroidHub) {
    private val reader = AppVisualReader(lab.adbClient)
    private val memory = ConcurrentHashMap<String, AppLook>()
    private val gate = Semaphore(3)
    private val folder get() = lab.paths.cache.resolve("app-icons")

    fun cached(apk: InstalledApk): AppLook? = memory[key(apk)]

    suspend fun load(serial: String, apk: InstalledApk): AppLook = withContext(Dispatchers.IO) {
        val key = key(apk)
        memory[key]?.let { return@withContext it }
        val png = folder.resolve("$key.png")
        val labelFile = folder.resolve("$key.label")
        if (labelFile.exists()) {
            val look = AppLook(png.takeIf { it.exists() }?.let { decode(it.readBytes()) }, labelFile.readText().ifBlank { null })
            memory[key] = look
            return@withContext look
        }
        val visual = gate.withPermit { runCatching { reader.read(serial, apk) }.getOrNull() }
        val bytes = visual?.let { runCatching { render(it) }.getOrNull() }
        folder.createDirectories()
        bytes?.let { png.writeBytes(it) }
        labelFile.writeText(visual?.label.orEmpty())
        val look = AppLook(bytes?.let(::decode), visual?.label)
        memory[key] = look
        look
    }

    private fun key(apk: InstalledApk): String =
        MessageDigest.getInstance("SHA-1").digest("${apk.packageName}|${apk.path}".toByteArray()).joinToString("") { "%02x".format(it) }.take(24)

    private fun decode(bytes: ByteArray): ImageBitmap? = runCatching { SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

    companion object {
        private const val SIZE = 96

        /**
         * Draws the icon as the launcher would: a picture as it is, or an adaptive icon's two layers in the middle
         * two thirds of their area, which is the part a launcher shows, inside a rounded square.
         */
        fun render(visual: AppVisual): ByteArray? {
            val icon = visual.icon ?: return null
            fun picture(file: String) = visual.pictures[file]?.let { runCatching { SkiaImage.makeFromEncoded(it) }.getOrNull() }
            val surface = Surface.makeRasterN32Premul(SIZE, SIZE)
            val canvas = surface.canvas
            val full = Rect.makeWH(SIZE.toFloat(), SIZE.toFloat())
            // A vector fills the icon, or for an adaptive layer, the middle 72 of its 108 units, as a launcher crops it.
            fun vector(file: String, crop: Boolean): Boolean {
                val shape = visual.vectors[file] ?: return false
                canvas.save()
                val inset = if (crop) 18f / 108f else 0f
                val visibleW = shape.viewportWidth * (1 - 2 * inset)
                val visibleH = shape.viewportHeight * (1 - 2 * inset)
                canvas.scale(SIZE / visibleW, SIZE / visibleH)
                canvas.translate(-shape.viewportWidth * inset, -shape.viewportHeight * inset)
                for (p in shape.paths) {
                    val path = runCatching { Path.makeFromSVGString(p.data) }.getOrNull() ?: continue
                    path.fillMode = if (p.evenOdd) PathFillMode.EVEN_ODD else PathFillMode.WINDING
                    val m = p.matrix
                    canvas.save()
                    canvas.concat(Matrix33(m[0], m[2], m[4], m[1], m[3], m[5], 0f, 0f, 1f))
                    p.fill?.let { canvas.drawPath(path, Paint().apply { color = it; isAntiAlias = true }) }
                    val stroke = p.stroke
                    if (stroke != null && p.strokeWidth > 0f) {
                        canvas.drawPath(path, Paint().apply { color = stroke; isAntiAlias = true; mode = PaintMode.STROKE; strokeWidth = p.strokeWidth })
                    }
                    canvas.restore()
                }
                canvas.restore()
                return true
            }
            when (icon) {
                is ApkResources.Icon.Picture -> {
                    val image = picture(icon.file) ?: return null
                    canvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), full, SamplingMode.LINEAR, Paint(), true)
                }
                is ApkResources.Icon.Vector -> if (!vector(icon.file, crop = false)) return null
                is ApkResources.Icon.Adaptive -> {
                    if (icon.foreground is ApkResources.Layer.Unknown) return null
                    canvas.clipRRect(RRect.makeXYWH(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), SIZE * 0.3f), true)
                    fun layer(layer: ApkResources.Layer) {
                        when (layer) {
                            is ApkResources.Layer.Color -> canvas.drawRect(full, Paint().apply { color = layer.argb })
                            is ApkResources.Layer.Picture -> picture(layer.file)?.let { image ->
                                val inset = 18f / 108f
                                val src = Rect.makeLTRB(image.width * inset, image.height * inset, image.width * (1 - inset), image.height * (1 - inset))
                                canvas.drawImageRect(image, src, full, SamplingMode.LINEAR, Paint(), true)
                            }
                            is ApkResources.Layer.Vector -> vector(layer.file, crop = true)
                            ApkResources.Layer.Unknown -> canvas.drawRect(full, Paint().apply { color = 0xFFFFFFFF.toInt() })
                        }
                    }
                    layer(icon.background)
                    layer(icon.foreground)
                }
            }
            return surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)?.bytes
        }
    }
}

/** An app's icon, or its initial in a coloured shape until the icon is read, or when it can't be drawn here. */
@Composable
fun AppIcon(cache: AppIconCache, serial: String, apk: InstalledApk, size: Dp = 36.dp, onLabel: (String?) -> Unit = {}) {
    val look by produceState(cache.cached(apk), serial, apk) {
        value = cache.load(serial, apk).also { onLabel(it.label) }
    }
    val image = look?.image
    if (image != null) {
        Image(image, null, Modifier.size(size).clip(MaterialTheme.shapes.small).popIn())
    } else {
        val hue = (apk.packageName.hashCode() and 0xFFFFFF)
        val scheme = MaterialTheme.colorScheme
        val container = listOf(scheme.primaryContainer, scheme.secondaryContainer, scheme.tertiaryContainer)[Math.floorMod(hue, 3)]
        Box(Modifier.size(size).clip(MaterialShapes.Cookie9Sided.toShape()).background(container), contentAlignment = Alignment.Center) {
            Text(
                (look?.label ?: apk.packageName.substringAfterLast('.')).take(1).uppercase(),
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
            )
        }
    }
}
