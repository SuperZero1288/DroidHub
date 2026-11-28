package dev.droidhub.app.mirror

import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.ffmpeg.global.swscale
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.DoublePointer
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.javacpp.Loader
import org.bytedeco.javacpp.PointerPointer
import java.nio.file.Path

/** One decoded picture as 32-bit BGRA pixels, row after row with no padding. */
class DecodedFrame(val width: Int, val height: Int, val pixels: ByteArray)

/**
 * H.264 to pixels, through FFmpeg. Not thread-safe: one decoder per stream, used from the thread that reads it.
 */
class H264Decoder : AutoCloseable {
    private val context: AVCodecContext
    private val packet: AVPacket = avcodec.av_packet_alloc()
    private val frame: AVFrame = avutil.av_frame_alloc()
    private var scaler: SwsContext? = null
    private var target: BytePointer? = null
    private var targetSize = 0
    private var pixels = ByteArray(0)

    init {
        val codec = avcodec.avcodec_find_decoder(avcodec.AV_CODEC_ID_H264) ?: error("FFmpeg has no H.264 decoder")
        context = avcodec.avcodec_alloc_context3(codec)
        // Show each frame as soon as it's decoded rather than holding some back for reordering.
        context.flags(context.flags() or avcodec.AV_CODEC_FLAG_LOW_DELAY)
        check(avcodec.avcodec_open2(context, codec, null as AVDictionary?) >= 0) { "The H.264 decoder didn't open" }
    }

    /** Decodes [data] and hands over each picture that comes out. Usually one per packet, sometimes none. */
    fun decode(data: ByteArray, onFrame: (DecodedFrame) -> Unit) {
        if (avcodec.av_new_packet(packet, data.size) < 0) return
        packet.data().put(data, 0, data.size)
        val sent = avcodec.avcodec_send_packet(context, packet)
        avcodec.av_packet_unref(packet)
        if (sent < 0) return
        while (avcodec.avcodec_receive_frame(context, frame) >= 0) {
            onFrame(convert(frame))
        }
    }

    private fun convert(f: AVFrame): DecodedFrame {
        val w = f.width()
        val h = f.height()
        scaler = swscale.sws_getCachedContext(scaler, w, h, f.format(), w, h, avutil.AV_PIX_FMT_BGRA, swscale.SWS_BILINEAR, null, null, null as DoublePointer?)
        val size = w * h * 4
        if (size != targetSize) {
            target?.let { avutil.av_free(it) }
            target = BytePointer(avutil.av_malloc(size.toLong())).capacity(size.toLong())
            targetSize = size
            pixels = ByteArray(size)
        }
        val out = target!!
        // sws_scale reads four planes and four strides, even for a packed format that uses only the first.
        val planes = PointerPointer<BytePointer>(4L).put(0L, out)
        val strides = IntPointer(4L).put(0L, w * 4)
        swscale.sws_scale(scaler, f.data(), f.linesize(), 0, h, planes, strides)
        planes.close()
        strides.close()
        // A fresh array each time: the UI may still be drawing the previous one.
        val copy = ByteArray(size)
        out.position(0).get(copy, 0, size)
        return DecodedFrame(w, h, copy)
    }

    override fun close() {
        avcodec.avcodec_free_context(context)
        avcodec.av_packet_free(packet)
        avutil.av_frame_free(frame)
        scaler?.let { swscale.sws_freeContext(it) }
        target?.let { avutil.av_free(it) }
    }

    companion object {
        /**
         * Whether FFmpeg's native libraries are here and load, with their unpacked copies kept in [cache]. Windows on ARM
         * has none published, so there this is false and mirroring says so.
         */
        fun available(cache: Path): Boolean = loadFailure(cache) == null

        /** Why FFmpeg's libraries don't load, or null when they do. */
        fun loadFailure(cache: Path): Throwable? = runCatching {
            System.setProperty("org.bytedeco.javacpp.cachedir", cache.toString())
            Loader.load(avcodec::class.java)
            Loader.load(swscale::class.java)
        }.exceptionOrNull()
    }
}
