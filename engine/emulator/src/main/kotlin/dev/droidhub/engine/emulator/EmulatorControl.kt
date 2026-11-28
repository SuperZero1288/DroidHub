package dev.droidhub.engine.emulator

import io.grpc.CallOptions
import io.grpc.Context
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.ClientInterceptors
import io.grpc.Channel
import io.grpc.okhttp.OkHttpChannelBuilder
import io.grpc.stub.ClientCalls
import io.grpc.stub.MetadataUtils
import io.grpc.stub.StreamObserver
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText

/** A running emulator's gRPC service, as its discovery file describes it. [consolePort] is 5554 for "emulator-5554". */
data class EmulatorEndpoint(val grpcPort: Int, val token: String?, val consolePort: Int, val pid: Long?)

/**
 * Finds a running emulator's gRPC service. Every emulator writes `pid_<pid>.ini` into a discovery folder while it runs,
 * with its ports and an access token, which is what Android Studio reads too. The folder depends on the OS and the
 * emulator's environment ([dev.droidhub.platform.HostBackend.emulatorDiscoveryDirs]).
 */
object EmulatorDiscovery {
    fun parse(text: String): Map<String, String> = text.lineSequence()
        .mapNotNull { line -> line.indexOf('=').takeIf { it > 0 }?.let { line.substring(0, it).trim() to line.substring(it + 1).trim() } }
        .toMap()

    fun endpoint(values: Map<String, String>, pid: Long?): EmulatorEndpoint? {
        val grpc = values["grpc.port"]?.toIntOrNull() ?: return null
        val console = values["port.serial"]?.toIntOrNull() ?: return null
        return EmulatorEndpoint(grpc, values["grpc.token"]?.ifBlank { null }, console, pid)
    }

    /** The console port of an adb serial such as "emulator-5554", or null for anything else. */
    fun consolePort(serial: String): Int? = serial.removePrefix("emulator-").takeIf { it != serial }?.toIntOrNull()

    /**
     * The service of the emulator whose console is [consolePort]. A file whose process has ended is left over from an
     * emulator that didn't clean up, and is passed over.
     */
    fun find(
        dirs: List<Path>,
        consolePort: Int,
        isAlive: (Long) -> Boolean = { pid -> ProcessHandle.of(pid).map { it.isAlive }.orElse(false) },
    ): EmulatorEndpoint? = dirs.asSequence()
        .filter { runCatching { it.isDirectory() }.getOrDefault(false) }
        .flatMap { dir -> runCatching { dir.listDirectoryEntries("pid_*.ini") }.getOrDefault(emptyList()).asSequence() }
        .mapNotNull { file ->
            val pid = file.name.removePrefix("pid_").removeSuffix(".ini").toLongOrNull()
            runCatching { endpoint(parse(file.readText()), pid) }.getOrNull()
        }
        .firstOrNull { it.consolePort == consolePort && (it.pid == null || isAlive(it.pid)) }
}

/** One picture of the screen: RGBA, [width] × [height], shown turned by [rotation] quarter turns (0 is upright). */
class EmulatorFrame(val width: Int, val height: Int, val rotation: Int, val rgba: ByteArray, val seq: Int)

/**
 * The emulator's own screen and input, over its gRPC service (`emulator_controller.proto`, shipped in the SDK's
 * `emulator/lib`). The picture comes from the emulator on the PC, so it doesn't depend on the Android version or its
 * video encoder, and nothing is copied onto the device.
 */
class EmulatorControl(endpoint: EmulatorEndpoint) : AutoCloseable {
    private val managed: ManagedChannel = OkHttpChannelBuilder.forAddress("127.0.0.1", endpoint.grpcPort)
        .usePlaintext()
        .maxInboundMessageSize(256 shl 20)
        .build()
    private val channel: Channel = endpoint.token?.let { token ->
        val headers = Metadata().apply { put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer $token") }
        ClientInterceptors.intercept(managed, MetadataUtils.newAttachHeadersInterceptor(headers))
    } ?: managed

    private val inputLock = Any()
    private var input: StreamObserver<ByteArray>? = null

    /**
     * The size of the main display in pixels, upright, or null if the emulator didn't say. The display list needs the
     * emulator's multi-display feature, which older system images (Android 5.0) don't have; the hardware settings
     * (`hw.lcd.width`, `hw.lcd.height`) in its status are there for every image.
     */
    fun displaySize(): Pair<Int, Int>? =
        runCatching { configuredDisplaySize() }.getOrNull() ?: hardwareDisplaySize()

    private fun hardwareDisplaySize(): Pair<Int, Int>? {
        val values = HashMap<String, String>()
        // EmulatorStatus: 5 hardwareConfig { repeated 1 Entry { 1 key, 2 value } }, 7 and 8 maps (entries alike).
        for ((field, value) in ProtoReader(unary("getStatus", ByteArray(0))).fields()) {
            if (value !is ByteArray) continue
            val entries = when (field) {
                5 -> ProtoReader(value).fields().filter { it.first == 1 }.map { it.second as ByteArray }
                7, 8 -> listOf(value)
                else -> emptyList()
            }
            for (entry in entries) {
                var key = ""; var text = ""
                for ((f, v) in ProtoReader(entry).fields()) when (f) {
                    1 -> key = String(v as ByteArray, Charsets.UTF_8)
                    2 -> text = String(v as ByteArray, Charsets.UTF_8)
                }
                values[key] = text
            }
        }
        val width = values["hw.lcd.width"]?.toIntOrNull() ?: return null
        val height = values["hw.lcd.height"]?.toIntOrNull() ?: return null
        return width to height
    }

    private fun configuredDisplaySize(): Pair<Int, Int>? {
        val reply = unary("getDisplayConfigurations", ByteArray(0))
        for ((field, value) in ProtoReader(reply).fields()) {
            if (field != 1 || value !is ByteArray) continue
            var width = 0; var height = 0; var display = 0
            for ((f, v) in ProtoReader(value).fields()) when (f) {
                1 -> width = (v as Long).toInt()
                2 -> height = (v as Long).toInt()
                5 -> display = (v as Long).toInt()
            }
            if (display == 0 && width > 0 && height > 0) return width to height
        }
        return null
    }

    /**
     * Pictures of the screen, each at most [maxWidth] × [maxHeight] with the screen's shape kept (the emulator scales
     * them). A new one comes whenever the screen changes. [close] on the result ends it.
     */
    fun screen(maxWidth: Int, maxHeight: Int): ScreenStream {
        val request = Proto().varint(1, FORMAT_RGBA8888).varint(3, maxWidth.toLong()).varint(4, maxHeight.toLong()).bytes()
        val context = Context.current().withCancellation()
        val previous = context.attach()
        try {
            val replies = ClientCalls.blockingServerStreamingCall(channel, method("streamScreenshot", MethodDescriptor.MethodType.SERVER_STREAMING), CallOptions.DEFAULT, request)
            return ScreenStream(context, replies)
        } finally {
            context.detach(previous)
        }
    }

    class ScreenStream internal constructor(private val context: Context.CancellableContext, private val replies: Iterator<ByteArray>) : AutoCloseable {
        /** The next picture; blocks until there is one. Throws when the stream has ended. */
        fun next(): EmulatorFrame {
            if (!replies.hasNext()) throw java.io.EOFException("The emulator ended the screen stream")
            return parseImage(replies.next())
        }

        override fun close() {
            context.cancel(null)
        }
    }

    /** The mouse at ([x], [y]) in upright display pixels. Button 1 held is a finger on the screen. */
    fun mouse(x: Int, y: Int, buttons: Int) = sendInput(3, Proto().varint(1, x.toLong()).varint(2, y.toLong()).varint(3, buttons.toLong()))

    /** The wheel: positive [dy] scrolls up, in the emulator's steps. */
    fun wheel(dx: Int, dy: Int) = sendInput(6, Proto().varint(1, dx.toLong()).varint(2, dy.toLong()))

    /** A key by its W3C name ("GoHome", "GoBack", "AppSwitch", "Enter", "a" ...), pressed and released. */
    fun key(name: String) = sendInput(1, Proto().varint(2, KEY_PRESS).string(4, name))

    /** Characters typed one by one. The emulator turns printable ASCII into key presses and drops the rest. */
    fun type(text: String) = sendInput(1, Proto().varint(2, KEY_PRESS).string(5, text))

    /** The device's rotation about the screen's axis, in degrees: 0 is upright, 90 a quarter turn to the left. */
    fun rotation(): Float {
        val reply = unary("getPhysicalModel", Proto().varint(1, PHYSICAL_ROTATION).bytes())
        for ((field, value) in ProtoReader(reply).fields()) if (field == 3 && value is ByteArray) {
            return ProtoReader(value).floats(1).getOrNull(2) ?: 0f
        }
        return 0f
    }

    /** Turns the device to [degrees] about the screen's axis, the way tilting a phone does. The display follows it. */
    fun setRotation(degrees: Float) {
        val value = Proto().packedFloats(1, floatArrayOf(0f, 0f, degrees))
        unary("setPhysicalModel", Proto().varint(1, PHYSICAL_ROTATION).message(3, value).bytes())
    }

    /**
     * Folds a foldable into [posture]: 1 closed, 2 half open, 3 open, 4 flipped (`Posture.PostureValue`). The emulator
     * turns the hinge to that posture's angle and switches to the display the definition uses for it.
     */
    fun setPosture(posture: Int) {
        unary("setPosture", Proto().varint(3, posture.toLong()).bytes())
    }

    private fun sendInput(field: Int, event: Proto) {
        val message = Proto().message(field, event).bytes()
        synchronized(inputLock) {
            val stream = input ?: ClientCalls.asyncClientStreamingCall(
                channel.newCall(method("streamInputEvent", MethodDescriptor.MethodType.CLIENT_STREAMING), CallOptions.DEFAULT),
                object : StreamObserver<ByteArray> {
                    override fun onNext(value: ByteArray) = Unit
                    override fun onError(t: Throwable) { synchronized(inputLock) { input = null } }
                    override fun onCompleted() { synchronized(inputLock) { input = null } }
                },
            ).also { input = it }
            stream.onNext(message)
        }
    }

    private fun unary(name: String, request: ByteArray): ByteArray =
        ClientCalls.blockingUnaryCall(channel, method(name, MethodDescriptor.MethodType.UNARY), CallOptions.DEFAULT.withDeadlineAfter(10, TimeUnit.SECONDS), request)

    override fun close() {
        synchronized(inputLock) {
            runCatching { input?.onCompleted() }
            input = null
        }
        managed.shutdownNow()
        runCatching { managed.awaitTermination(2, TimeUnit.SECONDS) }
    }

    companion object {
        private const val SERVICE = "android.emulation.control.EmulatorController"
        private const val FORMAT_RGBA8888 = 1L
        private const val KEY_PRESS = 2L
        private const val PHYSICAL_ROTATION = 1L

        private object Bytes : MethodDescriptor.Marshaller<ByteArray> {
            override fun stream(value: ByteArray): InputStream = ByteArrayInputStream(value)
            override fun parse(stream: InputStream): ByteArray = stream.readAllBytes()
        }

        private fun method(name: String, type: MethodDescriptor.MethodType): MethodDescriptor<ByteArray, ByteArray> =
            MethodDescriptor.newBuilder<ByteArray, ByteArray>()
                .setType(type)
                .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE, name))
                .setRequestMarshaller(Bytes)
                .setResponseMarshaller(Bytes)
                .build()

        /**
         * Where a point on a picture lands on the display, for [mouse]: ([u], [v]) from 0 to 1 across the picture as
         * shown, turned by [rotation] quarter turns, on a display of [width] × [height] upright. The emulator takes
         * upright display pixels whatever the device's rotation (measured: a click at (100, 200) reached the
         * touchscreen at the same place with the device turned). Turning by one quarter is to the left, as a phone held
         * upright and turned anticlockwise: the display's right edge is then the picture's top.
         */
        fun toDisplay(u: Float, v: Float, rotation: Int, width: Int, height: Int): Pair<Int, Int> {
            val x = u.coerceIn(0f, 1f)
            val y = v.coerceIn(0f, 1f)
            val (nx, ny) = when (Math.floorMod(rotation, 4)) {
                1 -> (1f - y) to x
                2 -> (1f - x) to (1f - y)
                3 -> y to (1f - x)
                else -> x to y
            }
            return (nx * (width - 1)).toInt() to (ny * (height - 1)).toInt()
        }

        /** `Image`: 1 format { 2 rotation { 1 rotation }, 3 width, 4 height }, 4 image, 5 seq. */
        fun parseImage(bytes: ByteArray): EmulatorFrame {
            var width = 0; var height = 0; var rotation = 0; var seq = 0
            var pixels = ByteArray(0)
            for ((field, value) in ProtoReader(bytes).fields()) when (field) {
                1 -> for ((f, v) in ProtoReader(value as ByteArray).fields()) when (f) {
                    2 -> for ((rf, rv) in ProtoReader(v as ByteArray).fields()) if (rf == 1) rotation = (rv as Long).toInt()
                    3 -> width = (v as Long).toInt()
                    4 -> height = (v as Long).toInt()
                }
                4 -> pixels = value as ByteArray
                5 -> seq = (value as Long).toInt()
            }
            return EmulatorFrame(width, height, rotation, pixels, seq)
        }
    }
}

/** Just enough of the protobuf wire format for the few messages used here. Zero values are left out, as proto3 does. */
internal class Proto {
    private val out = ByteArrayOutputStream()

    private fun raw(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun tag(field: Int, wire: Int) = raw(((field shl 3) or wire).toLong())

    fun varint(field: Int, value: Long) = apply { if (value != 0L) { tag(field, 0); raw(value) } }

    fun string(field: Int, value: String) = apply { if (value.isNotEmpty()) lengthDelimited(field, value.toByteArray(Charsets.UTF_8)) }

    fun message(field: Int, value: Proto) = apply { lengthDelimited(field, value.bytes()) }

    fun packedFloats(field: Int, values: FloatArray) = apply {
        val data = java.nio.ByteBuffer.allocate(values.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        values.forEach { data.putFloat(it) }
        lengthDelimited(field, data.array())
    }

    private fun lengthDelimited(field: Int, bytes: ByteArray) {
        tag(field, 2)
        raw(bytes.size.toLong())
        out.write(bytes)
    }

    fun bytes(): ByteArray = out.toByteArray()
}

/** Reads a message's fields in order: varints as Long, length-delimited values as ByteArray, fixed ones as Long. */
internal class ProtoReader(private val bytes: ByteArray) {
    private var pos = 0

    private fun raw(): Long {
        var shift = 0
        var result = 0L
        while (true) {
            val b = bytes[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
    }

    fun fields(): List<Pair<Int, Any>> {
        pos = 0
        val result = ArrayList<Pair<Int, Any>>()
        while (pos < bytes.size) {
            val key = raw()
            val field = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> result += field to raw()
                1 -> { result += field to java.nio.ByteBuffer.wrap(bytes, pos, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).long; pos += 8 }
                2 -> {
                    val length = raw().toInt()
                    result += field to bytes.copyOfRange(pos, pos + length)
                    pos += length
                }
                5 -> { result += field to (java.nio.ByteBuffer.wrap(bytes, pos, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL); pos += 4 }
                else -> throw IllegalArgumentException("Unsupported wire type in field $field")
            }
        }
        return result
    }

    /** A packed `repeated float` field. */
    fun floats(field: Int): List<Float> = fields().filter { it.first == field }.flatMap { (_, v) ->
        when (v) {
            is ByteArray -> java.nio.ByteBuffer.wrap(v).order(java.nio.ByteOrder.LITTLE_ENDIAN).let { b -> List(v.size / 4) { b.float } }
            is Long -> listOf(Float.fromBits(v.toInt()))
            else -> emptyList()
        }
    }
}
