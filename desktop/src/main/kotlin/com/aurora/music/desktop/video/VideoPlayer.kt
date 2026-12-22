package com.aurora.music.desktop.video

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import com.aurora.music.desktop.audio.decode.HttpOptions
import com.aurora.music.desktop.audio.decode.Interrupts
import com.aurora.music.desktop.audio.decode.ffmpegUrl
import com.aurora.music.desktop.audio.decode.inputOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc
import org.bytedeco.ffmpeg.global.avcodec.av_packet_free
import org.bytedeco.ffmpeg.global.avcodec.av_packet_unref
import org.bytedeco.ffmpeg.global.avcodec.avcodec_alloc_context3
import org.bytedeco.ffmpeg.global.avcodec.avcodec_find_decoder
import org.bytedeco.ffmpeg.global.avcodec.avcodec_flush_buffers
import org.bytedeco.ffmpeg.global.avcodec.avcodec_free_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_open2
import org.bytedeco.ffmpeg.global.avcodec.avcodec_parameters_to_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_receive_frame
import org.bytedeco.ffmpeg.global.avcodec.avcodec_send_packet
import org.bytedeco.ffmpeg.global.avformat.AVSEEK_FLAG_BACKWARD
import org.bytedeco.ffmpeg.global.avformat.av_find_best_stream
import org.bytedeco.ffmpeg.global.avformat.av_read_frame
import org.bytedeco.ffmpeg.global.avformat.av_seek_frame
import org.bytedeco.ffmpeg.global.avformat.avformat_alloc_context
import org.bytedeco.ffmpeg.global.avformat.avformat_close_input
import org.bytedeco.ffmpeg.global.avformat.avformat_find_stream_info
import org.bytedeco.ffmpeg.global.avformat.avformat_open_input
import org.bytedeco.ffmpeg.global.avutil.AVMEDIA_TYPE_VIDEO
import org.bytedeco.ffmpeg.global.avutil.AV_NOPTS_VALUE
import org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_RGBA
import org.bytedeco.ffmpeg.global.avutil.av_dict_free
import org.bytedeco.ffmpeg.global.avutil.av_dict_set
import org.bytedeco.ffmpeg.global.avutil.av_frame_alloc
import org.bytedeco.ffmpeg.global.avutil.av_frame_free
import org.bytedeco.ffmpeg.global.swscale.SWS_BILINEAR
import org.bytedeco.ffmpeg.global.swscale.sws_freeContext
import org.bytedeco.ffmpeg.global.swscale.sws_getCachedContext
import org.bytedeco.ffmpeg.global.swscale.sws_scale
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.DoublePointer
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.javacpp.Pointer
import org.bytedeco.javacpp.PointerPointer
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.IRect
import org.jetbrains.skia.ImageInfo
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** A muted video drawn into compose: frames decode on their own thread and show when the clock reaches them. */
class VideoPlayer(private val url: String, private val http: HttpOptions = HttpOptions(), private val loop: Boolean = false,
    private val maxWidth: Int = 960) : AutoCloseable {
    private val mutableFrame = MutableStateFlow<ImageBitmap?>(null)
    val frame: StateFlow<ImageBitmap?> = mutableFrame.asStateFlow()
    private val mutableReady = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = mutableReady.asStateFlow()
    private val mutableFailed = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = mutableFailed.asStateFlow()
    @Volatile var width = 0
        private set
    @Volatile var height = 0
        private set
    // the frame's average colour, eased over a few frames, for backdrops that extend the picture
    @Volatile var tone = 0xFF000000.toInt()
        private set
    private val interrupt = AtomicBoolean()
    private val lock = Object()
    private val drawing = Any()
    @Volatile private var playing = false
    @Volatile private var speed = 1.0
    @Volatile private var anchorMedia = 0L
    @Volatile private var anchorWall = System.nanoTime()
    @Volatile private var pendingSeek: Long? = null
    @Volatile private var closed = false
    private val thread = Thread(::run, "aurora-video").apply { isDaemon = true; start() }

    val positionMs: Long get() = if (playing) anchorMedia + ((System.nanoTime() - anchorWall) / 1_000_000.0 * speed).toLong() else anchorMedia

    // the song repeats these ten times a second, and every new anchor cuts the clock down to whole milliseconds, so only a change sets one
    fun play() = synchronized(lock) { if (!playing) { anchorMedia = positionMs; anchorWall = System.nanoTime(); playing = true; lock.notifyAll() } }
    fun pause() = synchronized(lock) { if (playing) { anchorMedia = positionMs; anchorWall = System.nanoTime(); playing = false; lock.notifyAll() } }
    fun setSpeed(value: Float) = synchronized(lock) {
        val next = value.toDouble().coerceIn(0.25, 4.0)
        if (next != speed) { anchorMedia = positionMs; anchorWall = System.nanoTime(); speed = next; lock.notifyAll() }
    }
    fun seek(ms: Long) = synchronized(lock) {
        anchorMedia = ms.coerceAtLeast(0)
        anchorWall = System.nanoTime()
        pendingSeek = anchorMedia
        lock.notifyAll()
    }

    /** The only safe way to draw: hands out the newest picture and keeps the decoder from painting over it meanwhile. */
    fun withFrame(draw: (ImageBitmap) -> Unit) { synchronized(drawing) { mutableFrame.value?.let(draw) } }

    // a pause holds the frame back; false when a seek or closing makes it pointless
    private fun awaitTurn(ms: Long): Boolean = synchronized(lock) {
        while (!closed && pendingSeek == null) {
            val wait = ((ms - positionMs) / speed).toLong()
            if (playing && wait <= 0) return true
            if (playing) lock.wait(wait) else lock.wait()
        }
        false
    }

    private fun run() {
        val format: AVFormatContext = avformat_alloc_context() ?: return fail()
        var opened = false
        var codec: AVCodecContext? = null
        var sws: SwsContext? = null
        val packet = av_packet_alloc()
        val frame = av_frame_alloc()
        Interrupts.current.set(interrupt)
        try {
            format.interrupt_callback().callback(Interrupts)
            val options = AVDictionary(null as Pointer?)
            inputOptions(url, http.copy(rangedRequests = true)).forEach { (key, value) -> av_dict_set(options, key, value, 0) }
            val target = BytePointer(ffmpegUrl(url), Charsets.UTF_8)
            val result = try { avformat_open_input(format, target, null, options) } finally { av_dict_free(options); target.close() }
            if (result < 0) return fail()
            opened = true
            if (avformat_find_stream_info(format, null as PointerPointer<*>?) < 0) return fail()
            val index = av_find_best_stream(format, AVMEDIA_TYPE_VIDEO, -1, -1, null as PointerPointer<*>?, 0)
            if (index < 0) return fail()
            val stream = format.streams(index)
            val decoder = avcodec_find_decoder(stream.codecpar().codec_id()) ?: return fail()
            codec = avcodec_alloc_context3(decoder)
            if (avcodec_parameters_to_context(codec, stream.codecpar()) < 0) return fail()
            // one thread is enough up to 720p; each further one holds frames of its own, so not one for every core
            if (codec.width() > 1280) codec.thread_count(4)
            if (avcodec_open2(codec, decoder, null as AVDictionary?) < 0) return fail()
            val base = stream.time_base()
            val tick = base.num().toDouble() / base.den() * 1000.0
            val srcW = codec.width(); val srcH = codec.height()
            if (srcW <= 0 || srcH <= 0) return fail()
            val dstW = minOf(srcW, maxWidth) / 2 * 2
            val dstH = (srcH.toLong() * dstW / srcW).toInt() / 2 * 2
            width = dstW; height = dstH
            // two pictures take turns; a fresh native image per frame piled up gigabytes between collections
            val pictures = Array(2) { Picture(dstW, dstH) }
            var next = 0
            val context = codec
            var seekTarget = 0L
            var preview = true
            // a loop keeps one running timeline: each pass is shifted to start where the previous one ended
            var shift = 0L
            var first: Long? = null
            var end = 0L
            fun present() {
                while (avcodec_receive_frame(context, frame) >= 0) {
                    val pts = frame.best_effort_timestamp().takeIf { it != AV_NOPTS_VALUE } ?: frame.pts()
                    val raw = if (pts == AV_NOPTS_VALUE) null else (pts * tick).toLong()
                    if (first == null && raw != null) first = raw
                    val ms = raw?.plus(shift) ?: positionMs
                    val length = (frame.duration() * tick).toLong().takeIf { it > 0 } ?: 33L
                    end = ms + length
                    // after a seek, frames that end before the target are decoded but never shown
                    if (ms + length <= seekTarget) continue
                    // a frame more than a few frames late is skipped so a slow decoder catches up instead of lagging
                    val wait = ((ms - positionMs) / speed).toLong()
                    if (!preview && wait < -120 && playing) continue
                    if (!preview && !awaitTurn(ms) || pendingSeek != null) return
                    val picture = pictures[next]
                    next = 1 - next
                    sws = sws_getCachedContext(sws, srcW, srcH, frame.format(), dstW, dstH, AV_PIX_FMT_RGBA, SWS_BILINEAR, null, null, null as DoublePointer?)
                    sws_scale(sws, frame.data(), frame.linesize(), 0, srcH, picture.planes, picture.strides)
                    sampleTone(picture, ease = !preview)
                    synchronized(drawing) { mutableFrame.value = picture.bitmap.asComposeImageBitmap() }
                    mutableReady.value = true
                    preview = false
                    seekTarget = 0L
                }
            }
            while (!closed) {
                val seek = synchronized(lock) {
                    while (!playing && !preview && pendingSeek == null && !closed) lock.wait()
                    pendingSeek.also { pendingSeek = null }
                }
                if (closed) break
                if (seek != null) {
                    av_seek_frame(format, index, (seek / tick).toLong(), AVSEEK_FLAG_BACKWARD)
                    avcodec_flush_buffers(context)
                    seekTarget = seek
                    preview = true
                    shift = 0L
                }
                val read = av_read_frame(format, packet)
                if (read < 0) {
                    val start = first
                    if (!loop || start == null) { synchronized(lock) { lock.wait(250) }; continue }
                    avcodec_send_packet(context, null as AVPacket?)
                    present()
                    if (pendingSeek != null) continue
                    av_seek_frame(format, index, 0, AVSEEK_FLAG_BACKWARD)
                    avcodec_flush_buffers(context)
                    shift = end - start
                    continue
                }
                if (packet.stream_index() != index) { av_packet_unref(packet); continue }
                avcodec_send_packet(context, packet)
                av_packet_unref(packet)
                present()
            }
        } catch (_: InterruptedException) {
        } catch (_: Exception) {
            fail()
        } finally {
            Interrupts.current.set(null)
            sws?.let { sws_freeContext(it) }
            av_frame_free(frame)
            av_packet_free(packet)
            codec?.let { avcodec_free_context(it) }
            if (opened) avformat_close_input(format)
        }
    }

    private fun sampleTone(picture: Picture, ease: Boolean) {
        var r = 0L; var g = 0L; var b = 0L; var n = 0L
        for (i in 0 until picture.width * picture.height step 61) {
            val at = i / picture.width * picture.stride + i % picture.width * 4
            r += picture.pixels.get(at).toInt() and 255; g += picture.pixels.get(at + 1).toInt() and 255; b += picture.pixels.get(at + 2).toInt() and 255
            n++
        }
        if (n == 0L) return
        val weight = if (ease) 0.15f else 1f
        fun mix(old: Int, new: Long) = (old + ((new / n).toInt() - old) * weight).toInt()
        val old = tone
        tone = (0xFF shl 24) or (mix(old shr 16 and 255, r) shl 16) or (mix(old shr 8 and 255, g) shl 8) or mix(old and 255, b)
    }

    private fun fail() { mutableFailed.value = true }

    override fun close() {
        closed = true
        interrupt.set(true)
        synchronized(lock) { lock.notifyAll() }
    }

    // a bitmap ffmpeg paints straight into. it paints in blocks: without room behind a row it leaves out the end or writes over what comes next,
    // so the picture is cut out of a wider one
    private class Picture(val width: Int, val height: Int) {
        private val whole = Bitmap().also { check(it.allocPixels(ImageInfo((width + 15) / 16 * 16, height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL))) }
        val bitmap = Bitmap().also { check(whole.extractSubset(it, IRect.makeWH(width, height))) }
        val stride = whole.rowBytes
        private val memory = BytePointer(object : Pointer() { init { address = checkNotNull(whole.peekPixels()).addr } }).capacity(stride.toLong() * height)
        val pixels: ByteBuffer = memory.asByteBuffer()
        val planes = PointerPointer<BytePointer>(memory, null, null, null)
        val strides = IntPointer(stride, 0, 0, 0)
    }
}
