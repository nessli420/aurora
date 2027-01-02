package com.aurora.music.desktop.audio.decode

import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avutil.AVChannelLayout
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec.AVDISCARD_ALL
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
import org.bytedeco.ffmpeg.global.avformat.AVSEEK_FLAG_BYTE
import org.bytedeco.ffmpeg.global.avformat.av_seek_frame
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EAGAIN
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EOF
import org.bytedeco.ffmpeg.global.avutil.AVERROR_INVALIDDATA
import org.bytedeco.ffmpeg.global.avutil.AV_CHANNEL_ORDER_NATIVE
import org.bytedeco.ffmpeg.global.avutil.AV_CHANNEL_ORDER_UNSPEC
import org.bytedeco.ffmpeg.global.avutil.AV_NOPTS_VALUE
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_DBL
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_DBLP
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_FLT
import org.bytedeco.ffmpeg.global.avutil.av_channel_layout_copy
import org.bytedeco.ffmpeg.global.avutil.av_channel_layout_default
import org.bytedeco.ffmpeg.global.avutil.av_channel_layout_uninit
import org.bytedeco.ffmpeg.global.avutil.av_frame_alloc
import org.bytedeco.ffmpeg.global.avutil.av_frame_free
import org.bytedeco.ffmpeg.global.avutil.av_frame_unref
import org.bytedeco.ffmpeg.global.avutil.av_get_packed_sample_fmt
import org.bytedeco.ffmpeg.global.avutil.av_opt_set_double
import org.bytedeco.ffmpeg.global.avutil.av_opt_set_sample_fmt
import org.bytedeco.ffmpeg.global.avutil.av_sample_fmt_is_planar
import org.bytedeco.ffmpeg.global.swresample.swr_alloc_set_opts2
import org.bytedeco.ffmpeg.global.swresample.swr_convert
import org.bytedeco.ffmpeg.global.swresample.swr_free
import org.bytedeco.ffmpeg.global.swresample.swr_get_delay
import org.bytedeco.ffmpeg.global.swresample.swr_get_out_samples
import org.bytedeco.ffmpeg.global.swresample.swr_init
import org.bytedeco.ffmpeg.global.swresample.swr_set_matrix
import org.bytedeco.ffmpeg.swresample.SwrContext
import org.bytedeco.javacpp.DoublePointer
import org.bytedeco.javacpp.Pointer
import org.bytedeco.javacpp.PointerPointer
import com.aurora.music.data.CueClip
import com.aurora.music.playback.engine.FoldLimiter
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

class FfmpegDecoder private constructor(
    private val input: FfmpegInput,
    private val codec: AVCodecContext,
    private val interrupt: AtomicBoolean,
    clip: CueClip? = null,
) : SongDecoder {
    private val rate = playableRate(input.info.sampleRate)
    private val decimates = rate != input.info.sampleRate
    // a cue track is a range of the album file; positions and duration are reported relative to it
    private val clipStart = (clip?.startMs ?: 0L) * rate / 1000
    private val clipEnd = clip?.endMs?.let { it * rate / 1000 } ?: mp4End()
    private val whole = if (decimates) input.info.copy(sampleRate = rate, decimatedFrom = input.info.sampleRate) else input.info
    override val info: StreamInfo = if (clip == null) whole else whole.copy(
        durationMs = ((clip.endMs ?: input.info.durationMs.takeIf { it > 0 } ?: clip.startMs) - clip.startMs).coerceAtLeast(0),
        durationGuessed = clip.endMs == null && input.info.durationGuessed)
    override val tags: AudioTags get() = input.tags
    override val decoderName: String = codec.codec().name().string
    override val floats: Boolean = av_get_packed_sample_fmt(codec.sample_fmt()) == AV_SAMPLE_FMT_FLT
    @Volatile override var streamTitle: String? = null
        private set
    // radio streams name their songs in icy metadata, which only comes over http
    override val overHttp: Boolean = input.overHttp
    private var titleCheckedAt = 0L
    private var cursor = 0L
    override val positionFrames: Long get() = cursor - clipStart
    override val cutFromAlbum: Boolean get() = clipStart > 0

    private val again = AVERROR_EAGAIN()
    private val timeBaseNum: Long
    private val timeBaseDen: Long
    private val startPts: Long
    private val preroll = if (input.info.sampleFormat.lossless && !decimates) 0L else maxOf(input.parameters.seek_preroll().toLong(), rate / 5L)
    private val packet: AVPacket = av_packet_alloc()
    private val frame: AVFrame = av_frame_alloc()
    private val framePlanes: PointerPointer<*> = frame.data()
    private val frameLayout: AVChannelLayout = frame.ch_layout()
    private val stereo = AVChannelLayout().also { av_channel_layout_default(it, 2) }
    private val swr = SwrContext(null as Pointer?)
    private var swrFormat = -1
    private var swrRate = 0
    private var swrChannels = 0
    private var swrSpeakers = 0L
    private var fold: FoldLimiter? = null
    private var inlinePlanes = true
    private var capacity = 8192
    private var output = DoublePointer(capacity * 2L)
    private var outputPlanes = PointerPointer<DoublePointer>(1L).put(0, output)
    private var pending = DoubleArray(capacity * 2)
    private var pendingOffset = 0
    private var pendingFrames = 0
    private var nextFrame = 0L
    private var seekTarget = -1L
    private var ended = input.misplaced
    private var closed = false

    init {
        val timeBase = input.stream.time_base()
        timeBaseNum = timeBase.num().toLong()
        timeBaseDen = timeBase.den().toLong()
        startPts = input.stream.start_time().takeIf { it != AV_NOPTS_VALUE } ?: 0L
        for (i in 0 until input.format.nb_streams()) if (i != input.streamIndex) input.format.streams(i).discard(AVDISCARD_ALL)
    }

    // mp4 keeps encoder padding inside its last frame and ffmpeg only applies the edit list's start
    private fun mp4End(): Long {
        val duration = input.stream.duration()
        if (!input.info.container.startsWith("mov") || duration == AV_NOPTS_VALUE || duration <= 0) return -1L
        val base = input.stream.time_base()
        return duration * rate * base.num() / base.den()
    }

    override fun read(target: DoubleArray, maxFrames: Int): Int {
        check(!closed) { "Decoder is closed" }
        require(maxFrames in 0..target.size / 2)
        if (interrupt.get()) throw DecoderInterruptedException()
        val left = if (clipEnd >= 0) clipEnd - cursor else Long.MAX_VALUE
        if (left <= 0) return -1
        while (pendingFrames == 0) if (!decode()) return -1
        val count = min(min(maxFrames, pendingFrames).toLong(), left).toInt()
        System.arraycopy(pending, pendingOffset * 2, target, 0, count * 2)
        pendingOffset += count
        pendingFrames -= count
        cursor += count
        return count
    }

    override fun seekToFrame(frame: Long) {
        check(!closed) { "Decoder is closed" }
        if (interrupt.get()) throw DecoderInterruptedException()
        val target = frame.coerceAtLeast(0) + clipStart
        if (!input.info.seekable) return readUpTo(target)
        var from = (target - preroll).coerceAtLeast(0)
        val timestamp = startPts + Math.floorDiv(from * timeBaseDen, rate * timeBaseNum)
        var result = input.io { av_seek_frame(input.format, input.streamIndex, timestamp, AVSEEK_FLAG_BACKWARD) }
        if (result < 0 && !interrupt.get()) {
            // rewind and decode forward when the demuxer cannot seek by timestamp
            result = input.io { av_seek_frame(input.format, -1, 0, AVSEEK_FLAG_BYTE) }
            from = 0
        }
        input.ok(result) { "Could not seek ${input.description}" }
        avcodec_flush_buffers(codec)
        if (!swr.isNull) swr_free(swr)
        fold = null
        pendingOffset = 0
        pendingFrames = 0
        nextFrame = from
        seekTarget = target
        cursor = target
        ended = false
    }

    // a stream that can't jump ahead gets there by reading, and never back
    private fun readUpTo(target: Long) {
        if (target < cursor) throw DecoderException("Could not go back in ${input.description}")
        val dropped = DoubleArray(DROP_FRAMES * 2)
        while (cursor < target && read(dropped, min(target - cursor, DROP_FRAMES.toLong()).toInt()) >= 0) Unit
    }

    fun interrupt() = interrupt.set(true)

    override fun close() {
        if (closed) return
        closed = true
        av_packet_free(packet)
        av_frame_free(frame)
        avcodec_free_context(codec)
        if (!swr.isNull) swr_free(swr)
        av_channel_layout_uninit(stereo)
        stereo.close()
        outputPlanes.close()
        output.close()
        input.close()
    }

    private fun decode(): Boolean {
        if (ended) return false
        while (true) {
            val received = avcodec_receive_frame(codec, frame)
            when {
                received >= 0 -> {
                    val produced = try { convert() } finally { av_frame_unref(frame) }
                    if (produced) return true
                }
                received == again -> feed()
                received == AVERROR_EOF -> {
                    if (flushResampler() || flushFold()) return true
                    ended = true
                    return false
                }
                received != AVERROR_INVALIDDATA -> throw input.failure(received, "Could not decode ${input.description}")
            }
        }
    }

    private fun checkTitle() {
        val now = System.nanoTime()
        if (now - titleCheckedAt < TITLE_CHECK_NANOS) return
        titleCheckedAt = now
        val block = input.icyMetadata() ?: return
        streamTitle = icyStreamTitle(block) ?: ""
    }

    private fun feed() {
        while (true) {
            val read = input.readPacket(packet)
            if (read < 0) {
                if (interrupt.get() || !input.endOfInput(read)) throw input.failure(read, "Could not read ${input.description}")
                if (input.cutOff() || input.segmented && endsEarly()) throw StreamCutException("${input.description} ended early")
                avcodec_send_packet(codec, null as AVPacket?)
                return
            }
            if (packet.stream_index() != input.streamIndex) {
                av_packet_unref(packet)
                continue
            }
            if (overHttp) checkTitle()
            val sent = avcodec_send_packet(codec, packet)
            av_packet_unref(packet)
            if (sent < 0 && sent != AVERROR_INVALIDDATA) throw input.failure(sent, "Could not decode ${input.description}")
            return
        }
    }

    // a playlist's segments that could not be fetched are left out, and then it ends as if all was well
    private fun endsEarly(): Boolean {
        val lengthMs = input.info.durationMs
        return lengthMs > 0 && nextFrame * 1000 / rate < lengthMs - maxOf(EARLY_END_MS, lengthMs / 50)
    }

    private fun convert(): Boolean {
        val samples = frame.nb_samples()
        if (samples <= 0) return false
        val fresh = swr.isNull
        configureResampler()
        ensureCapacity(swr_get_out_samples(swr, samples))
        val planes = if (inlinePlanes) framePlanes else frame.extended_data()
        val converted = swr_convert(swr, outputPlanes, capacity, planes, samples)
        if (converted < 0) throw input.failure(converted, "Could not convert ${input.description}")
        val timestamp = frame.best_effort_timestamp()
        // decimating holds samples back, so later frames follow the first one instead of their own timestamps
        return accept(converted, if (timestamp == AV_NOPTS_VALUE || decimates && !fresh) nextFrame else framePosition(timestamp))
    }

    private fun flushResampler(): Boolean {
        if (swr.isNull || swr_get_delay(swr, rate.toLong()) <= 0) return false
        ensureCapacity(swr_get_out_samples(swr, 0))
        val flushed = swr_convert(swr, outputPlanes, capacity, null as PointerPointer<*>?, 0)
        return flushed > 0 && accept(flushed, nextFrame)
    }

    private fun flushFold(): Boolean {
        val fold = fold?.takeIf { it.holding } ?: return false
        ensureCapacity(fold.delayFrames)
        val back = fold.end(pending)
        return take(fold.offset, fold.delayFrames, nextFrame - back)
    }

    private fun accept(frames: Int, start: Long): Boolean {
        nextFrame = start + frames
        output.get(pending, 0, frames * 2)
        val fold = fold ?: return take(0, frames, start)
        val back = fold.process(pending, frames)
        return take(fold.offset, frames, start - back)
    }

    // the frames from first on are the sound that begins at start
    private fun take(first: Int, frames: Int, start: Long): Boolean {
        var skip = first
        if (seekTarget >= 0) {
            skip = (first + (seekTarget - start).coerceAtLeast(0)).coerceAtMost(frames.toLong()).toInt()
            if (skip == frames) return false
            cursor = start + skip - first
            seekTarget = -1
        }
        pendingOffset = skip
        pendingFrames = frames - skip
        return pendingFrames > 0
    }

    private fun framePosition(timestamp: Long): Long =
        Math.floorDiv((timestamp - startPts) * rate * timeBaseNum * 2 + timeBaseDen, timeBaseDen * 2)

    private fun configureResampler() {
        val format = frame.format()
        val inputRate = if (frame.sample_rate() > 0) frame.sample_rate() else codec.sample_rate()
        val channels = frameLayout.nb_channels()
        val speakers = speakersOf(frameLayout)
        if (!swr.isNull && format == swrFormat && inputRate == swrRate && channels == swrChannels && speakers == swrSpeakers) return
        if (channels <= 0) throw DecoderException("Unknown channel layout in ${input.description}")
        if (!swr.isNull) swr_free(swr)
        val layout = AVChannelLayout()
        try {
            if (channels > 2 && frameLayout.order() != AV_CHANNEL_ORDER_UNSPEC) {
                input.ok(av_channel_layout_copy(layout, frameLayout)) { "Could not read the channel layout of ${input.description}" }
            } else {
                av_channel_layout_default(layout, channels)
            }
            input.ok(swr_alloc_set_opts2(swr, stereo, AV_SAMPLE_FMT_DBL, rate, layout, format, inputRate, 0, null)) {
                "Could not configure the resampler for ${input.description}"
            }
            av_opt_set_sample_fmt(swr, "internal_sample_fmt", AV_SAMPLE_FMT_DBLP, 0)
            if (channels == 1) swr_set_matrix(swr, doubleArrayOf(1.0, 1.0), 1)
            if (channels > 2) {
                val downmix = foldOf(channels, speakers)
                if (downmix != null) swr_set_matrix(swr, downmix.matrix(), channels) else av_opt_set_double(swr, "rematrix_maxval", 1.0, 0)
                if (fold == null) fold = FoldLimiter(rate)
            }
            if (decimates) {
                // flat to 95 kHz at 352.8 kHz and about 130 dB down before anything could fold back
                av_opt_set_double(swr, "cutoff", 0.75, 0)
                av_opt_set_double(swr, "kaiser_beta", 14.0, 0)
            }
            input.ok(swr_init(swr)) { "Could not configure the resampler for ${input.description}" }
        } finally {
            av_channel_layout_uninit(layout)
            layout.close()
        }
        swrFormat = format
        swrRate = inputRate
        swrChannels = channels
        swrSpeakers = speakers
        inlinePlanes = av_sample_fmt_is_planar(format) == 0 || channels <= AVFrame.AV_NUM_DATA_POINTERS
    }

    private fun ensureCapacity(frames: Int) {
        if (frames <= capacity) return
        outputPlanes.close()
        output.close()
        capacity = maxOf(frames, capacity * 2)
        output = DoublePointer(capacity * 2L)
        outputPlanes = PointerPointer<DoublePointer>(1L).put(0, output)
        pending = DoubleArray(capacity * 2)
    }

    companion object {
        private const val EARLY_END_MS = 5_000L
        private const val DROP_FRAMES = 4096
        private const val CHAIN_MAX_RATE = 768_000
        private const val DECIMATED_MAX_RATE = 384_000

        // dsd256 and up decode to more than the chain and any device take
        private fun playableRate(rate: Int): Int =
            if (rate <= CHAIN_MAX_RATE) rate else generateSequence(rate) { it / 2 }.first { it <= DECIMATED_MAX_RATE }

        fun open(source: String, http: HttpOptions = HttpOptions(), interrupt: AtomicBoolean = AtomicBoolean()): FfmpegDecoder {
            FfmpegRuntime.init()
            val clip = CueClip.of(source)
            return open(FfmpegInput(clip?.source ?: source, http, interrupt), clip, interrupt)
        }

        /** Closes [input] when it fails. */
        internal fun open(input: FfmpegInput, clip: CueClip?, interrupt: AtomicBoolean): FfmpegDecoder {
            try {
                val decoder = avcodec_find_decoder(input.parameters.codec_id())
                    ?: throw DecoderException("No decoder for ${input.info.codec} in ${input.description}")
                val codec = avcodec_alloc_context3(decoder) ?: throw DecoderException("Could not allocate a decoder")
                try {
                    input.ok(avcodec_parameters_to_context(codec, input.parameters)) { "Could not configure the ${input.info.codec} decoder" }
                    codec.pkt_timebase(input.stream.time_base())
                    input.ok(avcodec_open2(codec, decoder, null as AVDictionary?)) { "Could not open the ${input.info.codec} decoder" }
                    val opened = FfmpegDecoder(input, codec, interrupt, clip)
                    try {
                        if (opened.clipStart > 0) opened.seekToFrame(0)
                    } catch (e: Throwable) {
                        opened.close()
                        throw e
                    }
                    return opened
                } catch (e: Throwable) {
                    avcodec_free_context(codec)
                    throw e
                }
            } catch (e: Throwable) {
                input.close()
                throw e
            }
        }

        fun probe(file: File, interrupt: AtomicBoolean = AtomicBoolean()): ProbeResult {
            FfmpegRuntime.init()
            return FfmpegInput(file.path, HttpOptions(), interrupt).use { ProbeResult(it.info, it.tags, it.cover()) }
        }
    }
}

internal fun speakersOf(layout: AVChannelLayout): Long = when (layout.order()) {
    AV_CHANNEL_ORDER_NATIVE -> layout.u_mask()
    AV_CHANNEL_ORDER_UNSPEC -> 0
    else -> -1
}

// how often a live stream is asked what it is playing
private const val TITLE_CHECK_NANOS = 500_000_000L
