package dev.droidhub.adb

import dev.droidhub.platform.Exec
import dev.droidhub.platform.ManagedProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.file.Path
import kotlin.random.Random

/**
 * The client side of scrcpy's protocol, as its server v5.0.1 speaks it (doc/develop.md and the server's
 * ControlMessageReader in that release). The server runs on the device and is Genymobile's own, unmodified build.
 */
object ScrcpyProtocol {
    const val VERSION = "5.0.1"

    /** The oldest Android the server runs on: 5.0 (scrcpy's README, "Requirements"). */
    const val MIN_SDK = 21

    /**
     * Below Android 7.0 the server can't shrink the video by itself after an encoder error: that path uses a class
     * Android 6 and older don't have (`java.util.function.Predicate`), and the server dies of NoClassDefFoundError.
     */
    const val SELF_DOWNSIZE_MIN_SDK = 24

    /** How the video is encoded. [codecOptions] goes to the server as `video_codec_options`, as "key=value,...". */
    data class VideoSettings(
        val maxSize: Int = 1280,
        val bitRate: Int = 8_000_000,
        val maxFps: Int = 60,
        val codecOptions: String? = null,
        val downsizeOnError: Boolean = true,
        /** True for the small settings every H.264 encoder takes, chosen after the normal ones failed. */
        val reduced: Boolean = false,
    )

    // H.264 Baseline Level 2 (ITU-T H.264 Table A-1): 396 macroblocks a frame, 11 880 a second, 2 Mbit/s.
    private const val LEVEL2_FRAME_MBS = 396
    private const val LEVEL2_MBS_PER_SECOND = 11_880
    private const val LEVEL2_BIT_RATE = 2_000_000
    private const val MB = 16

    /**
     * Settings within H.264 Level 2, for a screen of [width] by [height] (either way round). Android 5.x's software
     * encoder (`OMX.google.h264.encoder`) offers no higher level: AOSP left the rest out as too slow
     * (lollipop-release, SoftAVCEncoder.cpp). Asking for more fails with "Failed to initialize the encoder: -8"
     * (AVCENC_LEVEL_FAIL).
     *
     * The frame is the largest the level allows, worked out the way the server scales and rounds it (Size.constrain:
     * the longer side becomes the maximum size, the other follows the screen's shape, both rounded down to 16). The
     * frame rate goes to the encoder too: the server always declares 60, which on its own breaks the level.
     */
    fun level2(width: Int?, height: Int?): VideoSettings {
        val long = maxOf(width ?: 0, height ?: 0)
        val short = minOf(width ?: 0, height ?: 0)
        // A size that fits any shape from square (19 × 19 macroblocks) to 9:21, for when the screen's size couldn't be read.
        var maxSize = 304
        if (short > 0) {
            var candidate = long / MB * MB
            while (candidate >= MB) {
                val other = maxOf(short * candidate / long / MB * MB, MB)
                if ((candidate / MB) * (other / MB) <= LEVEL2_FRAME_MBS) {
                    maxSize = candidate
                    break
                }
                candidate -= MB
            }
        }
        val fps = LEVEL2_MBS_PER_SECOND / LEVEL2_FRAME_MBS // 30: the frame is at most 396 macroblocks.
        return VideoSettings(
            maxSize = maxSize,
            bitRate = LEVEL2_BIT_RATE,
            maxFps = fps,
            codecOptions = "frame-rate=$fps",
            downsizeOnError = false,
            reduced = true,
        )
    }

    const val CODEC_H264 = 0x68323634

    // Android's MotionEvent and KeyEvent constants, which the server passes on as they are.
    const val ACTION_DOWN = 0
    const val ACTION_UP = 1
    const val ACTION_MOVE = 2
    const val BUTTON_PRIMARY = 1
    const val KEYCODE_WAKEUP = 224

    /** scrcpy's own id for the mouse. Its clicks are injected as a finger, which is what apps expect on a phone. */
    const val POINTER_ID_MOUSE = -1L

    private const val TYPE_INJECT_KEYCODE = 0
    private const val TYPE_INJECT_TEXT = 1
    private const val TYPE_INJECT_TOUCH_EVENT = 2
    private const val TYPE_INJECT_SCROLL_EVENT = 3
    private const val TYPE_BACK_OR_SCREEN_ON = 4
    private const val TYPE_EXPAND_NOTIFICATION_PANEL = 5
    private const val TYPE_ROTATE_DEVICE = 11

    fun keycode(action: Int, keycode: Int, metaState: Int = 0, repeat: Int = 0): ByteArray =
        ByteBuffer.allocate(14).put(TYPE_INJECT_KEYCODE.toByte()).put(action.toByte()).putInt(keycode).putInt(repeat).putInt(metaState).array()

    fun text(text: String): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8).let { if (it.size > MAX_TEXT) it.copyOf(MAX_TEXT) else it }
        return ByteBuffer.allocate(5 + bytes.size).put(TYPE_INJECT_TEXT.toByte()).putInt(bytes.size).put(bytes).array()
    }

    /** A touch at ([x], [y]) on a frame of [width] by [height], which the server maps onto the real screen. */
    fun touch(action: Int, x: Int, y: Int, width: Int, height: Int, pointerId: Long = POINTER_ID_MOUSE, pressure: Float = if (action == ACTION_UP) 0f else 1f, buttons: Int = if (action == ACTION_UP) 0 else BUTTON_PRIMARY): ByteArray =
        ByteBuffer.allocate(32)
            .put(TYPE_INJECT_TOUCH_EVENT.toByte()).put(action.toByte()).putLong(pointerId)
            .putInt(x).putInt(y).putShort(width.toShort()).putShort(height.toShort())
            .putShort(u16FixedPoint(pressure)).putInt(if (action == ACTION_UP) BUTTON_PRIMARY else 0).putInt(buttons)
            .array()

    /** [h] and [v] in scroll steps, positive up and right; the server's range is -16 to 16. */
    fun scroll(x: Int, y: Int, width: Int, height: Int, h: Float, v: Float): ByteArray =
        ByteBuffer.allocate(21)
            .put(TYPE_INJECT_SCROLL_EVENT.toByte()).putInt(x).putInt(y).putShort(width.toShort()).putShort(height.toShort())
            .putShort(i16FixedPoint(h / 16f)).putShort(i16FixedPoint(v / 16f)).putInt(0)
            .array()

    fun backOrScreenOn(action: Int): ByteArray = byteArrayOf(TYPE_BACK_OR_SCREEN_ON.toByte(), action.toByte())
    fun expandNotifications(): ByteArray = byteArrayOf(TYPE_EXPAND_NOTIFICATION_PANEL.toByte())
    fun rotate(): ByteArray = byteArrayOf(TYPE_ROTATE_DEVICE.toByte())

    private const val MAX_TEXT = 300

    fun u16FixedPoint(value: Float): Short = if (value >= 1f) 0xFFFF.toShort() else (value.coerceAtLeast(0f) * 65536f).toInt().toShort()
    fun i16FixedPoint(value: Float): Short = if (value >= 1f) 0x7FFF.toShort() else (value.coerceIn(-1f, 1f) * 32768f).toInt().coerceIn(-32768, 32767).toShort()

    // ---- The video stream ----

    sealed interface Packet {
        /** A new capture session: the frames that follow have this size, as after a rotation. */
        data class Session(val width: Int, val height: Int) : Packet

        /** Encoded data. A config packet carries the codec's parameter sets for the frames that follow. */
        data class Media(val config: Boolean, val keyFrame: Boolean, val pts: Long, val data: ByteArray) : Packet
    }

    /** Reads one packet: a 12-byte header, then the payload for media packets. Session packets have the MSB set. */
    fun readPacket(input: DataInputStream): Packet {
        val header = ByteArray(12)
        input.readFully(header)
        val b = ByteBuffer.wrap(header)
        val first = b.getLong(0)
        if (first < 0 && (header[0].toInt() and 0xFF) == 0x80) {
            return Packet.Session(b.getInt(4), b.getInt(8))
        }
        val size = b.getInt(8)
        if (size < 0 || size > 64 * 1024 * 1024) throw IOException("Bad packet size $size")
        val data = ByteArray(size)
        input.readFully(data)
        return Packet.Media(
            config = first and (1L shl 62) != 0L,
            keyFrame = first and (1L shl 61) != 0L,
            pts = first and ((1L shl 61) - 1),
            data = data,
        )
    }
}

/**
 * One mirroring connection: the server pushed and started over adb, a video socket that delivers packets, and a
 * control socket for input. [close] ends the server too, which removes itself from the device (`cleanup=true`).
 */
class ScrcpySession private constructor(
    val deviceName: String,
    val codec: Int,
    /** What the video was asked to be. [ScrcpyProtocol.VideoSettings.reduced] when the encoder only took small settings. */
    val settings: ScrcpyProtocol.VideoSettings,
    private val video: Socket,
    private val control: Socket,
    private val server: ManagedProcess,
    private val onClose: suspend () -> Unit,
) : AutoCloseable {
    private val input = DataInputStream(video.getInputStream().buffered(1 shl 16))
    private val output: OutputStream = control.getOutputStream()
    private val lock = Any()

    /** Packets read ahead while waiting for the first picture; they're handed out first. */
    private val readAhead = ArrayDeque<ScrcpyProtocol.Packet>()

    fun readPacket(): ScrcpyProtocol.Packet = readAhead.removeFirstOrNull() ?: ScrcpyProtocol.readPacket(input)

    /** What the server printed, newest last: why it stopped, when the stream ends early. */
    fun serverOutput(): List<String> = server.recentLines()

    /** The server's own explanation of an error, such as "Capture/encoding error: ...", if it gave one. */
    fun serverError(): String? = serverOutput().map { it.trim() }
        .lastOrNull { it.startsWith("[server] ERROR:") && "Exception on thread" !in it }
        ?.removePrefix("[server] ERROR:")?.trim()

    /** A sleeping screen mirrors as black, or not at all, so it's woken first. WAKEUP does nothing to a screen that's on. */
    fun wake() {
        runCatching {
            send(ScrcpyProtocol.keycode(ScrcpyProtocol.ACTION_DOWN, ScrcpyProtocol.KEYCODE_WAKEUP))
            send(ScrcpyProtocol.keycode(ScrcpyProtocol.ACTION_UP, ScrcpyProtocol.KEYCODE_WAKEUP))
        }
    }

    /** Reads until the first encoded picture, keeping what it read for [readPacket]. Throws if the stream ends first. */
    private fun awaitFirstPicture(timeoutMillis: Int) {
        video.soTimeout = timeoutMillis
        try {
            while (true) {
                val packet = ScrcpyProtocol.readPacket(input)
                readAhead.addLast(packet)
                if (packet is ScrcpyProtocol.Packet.Media && !packet.config) return
            }
        } finally {
            video.soTimeout = 0
        }
    }

    fun send(message: ByteArray) {
        synchronized(lock) {
            output.write(message)
            output.flush()
        }
    }

    override fun close() {
        runCatching { video.close() }
        runCatching { control.close() }
        server.destroy(force = true)
        kotlinx.coroutines.runBlocking { runCatching { onClose() } }
    }

    companion object {
        private const val REMOTE = "/data/local/tmp/droidhub-scrcpy-server.jar"

        /**
         * Pushes [serverJar], starts it and connects. The video's longer side is capped at [VideoSettings.maxSize],
         * which keeps decoding light; its bit rate is in bits per second.
         */
        suspend fun start(adb: AdbClient, serial: String, serverJar: Path, scope: CoroutineScope, settings: ScrcpyProtocol.VideoSettings = ScrcpyProtocol.VideoSettings()): ScrcpySession = withContext(Dispatchers.IO) {
            val video = settings
            val bin = adb.resolved?.toString() ?: throw AdbException("adb not found")
            val push = Exec.run(listOf(bin, "-s", serial, "push", serverJar.toString(), REMOTE), timeoutMillis = 60_000)
            if (!push.isSuccess) throw AdbException("Couldn't copy the mirroring server to the device: ${push.combined.trim()}")
            val scid = Random.nextInt(0, Int.MAX_VALUE)
            val socketName = "scrcpy_%08x".format(scid)
            val forward = Exec.run(listOf(bin, "-s", serial, "forward", "tcp:0", "localabstract:$socketName"), timeoutMillis = 20_000)
            val port = forward.stdout.trim().toIntOrNull() ?: throw AdbException("adb forward failed: ${forward.combined.trim()}")
            val removeForward: suspend () -> Unit = { Exec.run(listOf(bin, "-s", serial, "forward", "--remove", "tcp:$port"), timeoutMillis = 10_000) }
            val command = "CLASSPATH=$REMOTE app_process / com.genymobile.scrcpy.Server ${ScrcpyProtocol.VERSION} " +
                "scid=%08x log_level=info tunnel_forward=true audio=false control=true cleanup=true clipboard_autosync=false ".format(scid) +
                "video_codec=h264 max_size=${video.maxSize} video_bit_rate=${video.bitRate} max_fps=${video.maxFps} " +
                "downsize_on_error=${video.downsizeOnError}" +
                (video.codecOptions?.let { " video_codec_options=$it" } ?: "")
            val server = ManagedProcess.start(listOf(bin, "-s", serial, "shell", command), scope, charset = Charsets.UTF_8)
            try {
                // The forward accepts at once even before the server listens; only the dummy byte proves it's there.
                val video = connectWhenReady(port, server)
                val control = Socket().apply { connect(InetSocketAddress("127.0.0.1", port), 5_000); tcpNoDelay = true }
                val stream = DataInputStream(video.getInputStream())
                val nameBytes = ByteArray(64).also { stream.readFully(it) }
                val name = String(nameBytes, Charsets.UTF_8).substringBefore('\u0000')
                val codec = stream.readInt()
                ScrcpySession(name, codec, settings, video, control, server, removeForward)
            } catch (e: Exception) {
                server.destroy(force = true)
                removeForward()
                throw if (e is IOException) AdbException("The mirroring server didn't start: ${server.recentLines().takeLast(5).joinToString(" ").ifBlank { e.message.orEmpty() }}") else e
            }
        }

        /**
         * Starts mirroring the way that works on this device, for a device running API level [sdk].
         *
         * From Android 7.0 the server copes with an encoder that refuses its settings by itself. Before that it can't
         * (it crashes trying, see [ScrcpyProtocol.SELF_DOWNSIZE_MIN_SDK]), so it's told to stop instead, and if the
         * encoder refused before the first picture, it's started once more within H.264 Level 2, which Android 5.x's
         * software encoder needs. [onRetry] is called before that second start.
         */
        suspend fun open(
            adb: AdbClient,
            serial: String,
            serverJar: Path,
            scope: CoroutineScope,
            sdk: Int?,
            onRetry: () -> Unit = {},
        ): ScrcpySession = withContext(Dispatchers.IO) {
            val selfDownsize = sdk == null || sdk >= ScrcpyProtocol.SELF_DOWNSIZE_MIN_SDK
            val first = start(adb, serial, serverJar, scope, ScrcpyProtocol.VideoSettings(downsizeOnError = selfDownsize)).also { it.wake() }
            if (selfDownsize) return@withContext first
            val refused = try {
                first.awaitFirstPicture(FIRST_PICTURE_TIMEOUT_MS)
                return@withContext first
            } catch (e: IOException) {
                val error = first.serverError()
                runCatching { first.close() }
                if (error == null || "Capture/encoding error" !in error) {
                    throw AdbException(error ?: "The mirroring server stopped before the first picture: ${e.message ?: e.javaClass.simpleName}")
                }
                error
            }
            onRetry()
            val size = adb.screenSize(serial)
            val second = start(adb, serial, serverJar, scope, ScrcpyProtocol.level2(size?.first, size?.second)).also { it.wake() }
            try {
                second.awaitFirstPicture(FIRST_PICTURE_TIMEOUT_MS)
                second
            } catch (e: IOException) {
                val error = second.serverError()
                runCatching { second.close() }
                throw AdbException("${error ?: e.message ?: e.javaClass.simpleName} (first try: $refused)")
            }
        }

        private const val FIRST_PICTURE_TIMEOUT_MS = 15_000

        private suspend fun connectWhenReady(port: Int, server: ManagedProcess): Socket {
            val deadline = System.currentTimeMillis() + 15_000
            var last: Exception? = null
            while (System.currentTimeMillis() < deadline) {
                if (!server.isAlive) throw IOException("The server ended")
                val socket = Socket()
                try {
                    socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
                    socket.soTimeout = 2_000
                    if (socket.getInputStream().read() == 0) {
                        socket.soTimeout = 0
                        socket.tcpNoDelay = true
                        return socket
                    }
                    throw EOFException("No dummy byte")
                } catch (e: Exception) {
                    last = e
                    runCatching { socket.close() }
                    delay(150)
                }
            }
            throw IOException("Timed out connecting to the mirroring server", last)
        }
    }
}
