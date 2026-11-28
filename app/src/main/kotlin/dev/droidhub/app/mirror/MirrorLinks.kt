package dev.droidhub.app.mirror

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.droidhub.adb.ScrcpyProtocol
import dev.droidhub.adb.ScrcpySession
import dev.droidhub.adb.parseWmSize
import dev.droidhub.engine.emulator.EmulatorControl
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import kotlin.math.abs
import kotlin.math.roundToInt
import org.jetbrains.skia.Image as SkiaImage

/** One way of seeing and using a device's screen. Input is fire-and-forget; [pump] blocks while pictures come. */
internal interface MirrorLink : AutoCloseable {
    val deviceName: String

    /** The picture is smaller than usual because the device's encoder only took small settings. */
    val reduced: Boolean

    /** Hands over each new picture until the link ends (throws) or [keepGoing] turns false. */
    fun pump(keepGoing: () -> Boolean, onFrame: (ImageBitmap, IntSize) -> Unit)

    /** The area the picture is shown in, in pixels, so the picture can be made to fit it. */
    fun viewport(width: Int, height: Int) = Unit

    /** ([x], [y]) from 0 to 1 across the picture as shown. */
    fun touch(action: Int, x: Float, y: Float)
    fun scroll(x: Float, y: Float, dx: Float, dy: Float)
    fun key(keycode: Int, metaState: Int)
    fun text(value: String)
    fun back()
    fun notifications()
    fun rotate()

    /** Folds a foldable emulator into a posture (1 closed, 2 half open, 3 open, 4 flipped). Nothing elsewhere. */
    fun posture(value: Int) = Unit

    /** What went wrong, in the other side's words, when [pump] ended early. */
    fun failure(): String? = null
    fun log(): List<String> = emptyList()
}

/** A phone, or an emulator without its gRPC service: scrcpy's server on the device, decoded with FFmpeg. */
internal class ScrcpyLink(private val session: ScrcpySession, private val send: (() -> Unit) -> Unit) : MirrorLink {
    override val deviceName: String get() = session.deviceName
    override val reduced: Boolean get() = session.settings.reduced

    @Volatile private var size = IntSize.Zero

    override fun pump(keepGoing: () -> Boolean, onFrame: (ImageBitmap, IntSize) -> Unit) {
        H264Decoder().use { decoder ->
            var config: ByteArray? = null
            while (keepGoing()) {
                when (val packet = session.readPacket()) {
                    is ScrcpyProtocol.Packet.Session -> size = IntSize(packet.width, packet.height)
                    is ScrcpyProtocol.Packet.Media -> if (packet.config) config = packet.data else {
                        // The parameter sets travel with the next frame, as scrcpy's own client does it.
                        val data = config?.let { it + packet.data } ?: packet.data
                        config = null
                        decoder.decode(data) { f ->
                            size = IntSize(f.width, f.height)
                            onFrame(SkiaImage.makeRaster(ImageInfo(f.width, f.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), f.pixels, f.width * 4).toComposeImageBitmap(), size)
                        }
                    }
                }
            }
        }
    }

    private fun message(bytes: ByteArray) = send { session.send(bytes) }

    override fun touch(action: Int, x: Float, y: Float) {
        val s = size.takeIf { it.width > 0 } ?: return
        message(ScrcpyProtocol.touch(action, (x * s.width).toInt(), (y * s.height).toInt(), s.width, s.height))
    }

    override fun scroll(x: Float, y: Float, dx: Float, dy: Float) {
        val s = size.takeIf { it.width > 0 } ?: return
        message(ScrcpyProtocol.scroll((x * s.width).toInt(), (y * s.height).toInt(), s.width, s.height, dx, dy))
    }

    override fun key(keycode: Int, metaState: Int) {
        message(ScrcpyProtocol.keycode(ScrcpyProtocol.ACTION_DOWN, keycode, metaState))
        message(ScrcpyProtocol.keycode(ScrcpyProtocol.ACTION_UP, keycode, metaState))
    }

    override fun text(value: String) = message(ScrcpyProtocol.text(value))

    override fun back() {
        message(ScrcpyProtocol.backOrScreenOn(ScrcpyProtocol.ACTION_DOWN))
        message(ScrcpyProtocol.backOrScreenOn(ScrcpyProtocol.ACTION_UP))
    }

    override fun notifications() = message(ScrcpyProtocol.expandNotifications())
    override fun rotate() = message(ScrcpyProtocol.rotate())
    override fun failure(): String? = session.serverError()
    override fun log(): List<String> = session.serverOutput()
    override fun close() = session.close()
}

/**
 * An emulator, through its own gRPC service: the picture comes from the emulator on the PC at the size the panel
 * shows it, whatever the Android version, and input goes in the same way. Nothing is copied onto the device.
 */
internal class EmulatorLink(
    private val control: EmulatorControl,
    override val deviceName: String,
    /** The display upright, in pixels. Input is given in these. A foldable's changes as it folds. */
    initialDisplay: IntSize,
    private val send: (() -> Unit) -> Unit,
    /** Runs a shell command on the device, for what the emulator's service has no call for. */
    private val shell: (String) -> String,
) : MirrorLink {
    override val reduced: Boolean get() = false

    @Volatile private var display = initialDisplay
    @Volatile private var box = IntSize(display.width / 2, display.height / 2)
    @Volatile private var stream: EmulatorControl.ScreenStream? = null
    @Volatile private var resizing = false
    @Volatile private var rotation = 0

    override fun viewport(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        // The picture is never asked for larger than the display itself; small changes keep the stream going.
        val longest = maxOf(display.width, display.height)
        val wanted = IntSize(width.coerceAtMost(longest), height.coerceAtMost(longest))
        if (abs(wanted.width - box.width) < box.width / 10 && abs(wanted.height - box.height) < box.height / 10) return
        box = wanted
        resizing = true
        stream?.close()
    }

    override fun pump(keepGoing: () -> Boolean, onFrame: (ImageBitmap, IntSize) -> Unit) {
        while (keepGoing()) {
            val current = control.screen(box.width, box.height)
            stream = current
            try {
                while (keepGoing()) {
                    val f = current.next()
                    rotation = f.rotation
                    val size = IntSize(f.width, f.height)
                    onFrame(SkiaImage.makeRaster(ImageInfo(f.width, f.height, ColorType.RGBA_8888, ColorAlphaType.OPAQUE), f.rgba, f.width * 4).toComposeImageBitmap(), size)
                }
            } catch (e: Exception) {
                // A new size was asked for: open the stream again at it. Anything else ends the link.
                if (!resizing) throw e
            } finally {
                current.close()
            }
            resizing = false
        }
    }

    private fun at(x: Float, y: Float) = EmulatorControl.toDisplay(x, y, rotation, display.width, display.height)

    override fun touch(action: Int, x: Float, y: Float) {
        val (dx, dy) = at(x, y)
        val buttons = if (action == ScrcpyProtocol.ACTION_UP) 0 else 1
        send { control.mouse(dx, dy, buttons) }
    }

    override fun scroll(x: Float, y: Float, dx: Float, dy: Float) {
        val (px, py) = at(x, y)
        // The wheel acts where the mouse is, so it's moved there first. One notch is 120, as on Windows.
        send {
            control.mouse(px, py, 0)
            control.wheel((dx * 120).roundToInt(), (dy * 120).roundToInt())
        }
    }

    override fun key(keycode: Int, metaState: Int) {
        val name = W3C_KEYS[keycode] ?: return
        send { control.key(name) }
    }

    override fun text(value: String) = send { control.type(value) }

    override fun back() = send { control.key("GoBack") }

    /**
     * Opens the shade. From Android 8.0 Android does it when asked (`cmd statusbar`). Before that, asking reports
     * success on a freshly started Android 5.0 without opening anything (measured), so a finger pulls it down instead,
     * from wherever the status bar is: Android's own display rotation says which edge that is, since an app that stays
     * upright keeps the status bar along the side of a turned picture.
     */
    override fun notifications() = send {
        val reply = shell("cmd statusbar expand-notifications")
        if (!reply.contains("not found", ignoreCase = true) && !reply.contains("Unknown", ignoreCase = true) && !reply.contains("Can't find", ignoreCase = true)) return@send
        val displayRotation = Regex("""SurfaceOrientation:\s*(\d)""").find(shell("dumpsys input"))?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val steps = 12
        for (i in 0..steps) {
            val (px, py) = EmulatorControl.toDisplay(0.5f, 0.7f * i / steps, displayRotation, display.width, display.height)
            control.mouse(px, py, 1)
            Thread.sleep(16)
        }
        val (px, py) = EmulatorControl.toDisplay(0.5f, 0.7f, displayRotation, display.width, display.height)
        control.mouse(px, py, 0)
    }

    override fun posture(value: Int) = send {
        control.setPosture(value)
        // Closed, a foldable uses its outer screen, and the emulator takes points on that one (measured: a click at
        // (100, 200) reached the outer screen's (100, 200)), while its service still reports the inner one. Android's
        // own size of the screen in use is what counts.
        Thread.sleep(1_000)
        parseWmSize(shell("wm size"), physical = true)?.let { (w, h) -> display = IntSize(w, h) }
    }

    /** A quarter turn to the left, the way the emulator's own toolbar turns it; the display follows. */
    override fun rotate() = send {
        val next = when (Math.floorMod(control.rotation().roundToInt(), 360)) {
            in 45 until 135 -> 180f
            in 135 until 225 -> -90f
            in 225 until 315 -> 0f
            else -> 90f
        }
        control.setRotation(next)
    }

    override fun close() = control.close()

    companion object {
        /** Android key codes the panel sends, as the W3C key names the emulator takes. */
        private val W3C_KEYS = mapOf(
            3 to "GoHome", 4 to "GoBack", 187 to "AppSwitch", 26 to "Power",
            24 to "AudioVolumeUp", 25 to "AudioVolumeDown", 224 to "WakeUp",
            66 to "Enter", 67 to "Backspace", 112 to "Delete", 61 to "Tab", 111 to "Escape",
            19 to "ArrowUp", 20 to "ArrowDown", 21 to "ArrowLeft", 22 to "ArrowRight",
            122 to "Home", 123 to "End", 92 to "PageUp", 93 to "PageDown",
        )
    }
}
