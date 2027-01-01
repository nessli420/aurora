package com.aurora.music.desktop.audio.decode

import org.bytedeco.ffmpeg.avcodec.AVCodecParameters
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avformat.AVIOInterruptCB
import org.bytedeco.ffmpeg.avformat.AVStream
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVDictionaryEntry
import org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_PROP_LOSSLESS
import org.bytedeco.ffmpeg.global.avcodec.av_get_bits_per_sample
import org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc
import org.bytedeco.ffmpeg.global.avcodec.av_packet_free
import org.bytedeco.ffmpeg.global.avcodec.av_packet_unref
import org.bytedeco.ffmpeg.global.avcodec.avcodec_descriptor_get
import org.bytedeco.ffmpeg.global.avcodec.avcodec_get_name
import org.bytedeco.ffmpeg.global.avformat.AVIO_SEEKABLE_NORMAL
import org.bytedeco.ffmpeg.global.avformat.AVFMTCTX_UNSEEKABLE
import org.bytedeco.ffmpeg.global.avformat.AVFMT_DURATION_FROM_BITRATE
import org.bytedeco.ffmpeg.global.avformat.AVSEEK_FLAG_BACKWARD
import org.bytedeco.ffmpeg.global.avformat.AVSEEK_FLAG_BYTE
import org.bytedeco.ffmpeg.global.avformat.AV_DISPOSITION_ATTACHED_PIC
import org.bytedeco.ffmpeg.global.avformat.av_demuxer_iterate
import org.bytedeco.ffmpeg.global.avformat.av_find_best_stream
import org.bytedeco.ffmpeg.global.avformat.av_read_frame
import org.bytedeco.ffmpeg.global.avformat.av_seek_frame
import org.bytedeco.ffmpeg.global.avformat.avformat_alloc_context
import org.bytedeco.ffmpeg.global.avformat.avformat_close_input
import org.bytedeco.ffmpeg.global.avformat.avformat_find_stream_info
import org.bytedeco.ffmpeg.global.avformat.avformat_free_context
import org.bytedeco.ffmpeg.global.avformat.avformat_open_input
import org.bytedeco.ffmpeg.global.avformat.avio_size
import org.bytedeco.ffmpeg.global.avformat.avio_tell
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EINVAL
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EIO
import org.bytedeco.ffmpeg.global.avutil.AVERROR_ENOENT
import org.bytedeco.ffmpeg.global.avutil.AVERROR_ENOMEM
import org.bytedeco.ffmpeg.global.avutil.AVERROR_ENOSYS
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EOF
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EXIT
import org.bytedeco.ffmpeg.global.avutil.AVERROR_HTTP_SERVER_ERROR
import org.bytedeco.ffmpeg.global.avutil.AVERROR_HTTP_TOO_MANY_REQUESTS
import org.bytedeco.ffmpeg.global.avutil.AVMEDIA_TYPE_AUDIO
import org.bytedeco.ffmpeg.global.avutil.AV_NOPTS_VALUE
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_DBL
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_FLT
import org.bytedeco.ffmpeg.global.avutil.av_dict_free
import org.bytedeco.ffmpeg.global.avutil.av_dict_get
import org.bytedeco.ffmpeg.global.avutil.av_dict_iterate
import org.bytedeco.ffmpeg.global.avutil.AV_OPT_SEARCH_CHILDREN
import org.bytedeco.ffmpeg.global.avutil.av_dict_set
import org.bytedeco.ffmpeg.global.avutil.av_free
import org.bytedeco.ffmpeg.global.avutil.av_opt_get
import org.bytedeco.ffmpeg.global.avutil.av_get_bytes_per_sample
import org.bytedeco.ffmpeg.global.avutil.av_get_packed_sample_fmt
import org.bytedeco.ffmpeg.global.avutil.av_strerror
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.Pointer
import org.bytedeco.javacpp.PointerPointer
import java.io.File
import java.net.SocketException
import java.net.URI
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal class FfmpegInput(source: String, http: HttpOptions, val interrupt: AtomicBoolean) : AutoCloseable {
    val description = describe(source)
    val overHttp = isHttp(source)
    val format: AVFormatContext = avformat_alloc_context() ?: throw DecoderException("Could not allocate a demuxer")
    private var opened = false
    private var closed = false
    // hls and dash fetch their segments themselves; the byte reader only holds the playlist, which was read to its end long ago
    var segmented = false
        private set
    private var size = -1L
    // ffmpeg reads the first part of a wav twice. When a server refuses the second time, it stays further on in the song with
    // only what it had read ahead, and takes the length of the error page for that of the file
    val misplaced: Boolean
    val streamIndex: Int
    val stream: AVStream
    val parameters: AVCodecParameters
    val info: StreamInfo
    val tags: AudioTags

    init {
        try {
            format.interrupt_callback().callback(Interrupts)
            val options = AVDictionary(null as Pointer?)
            inputOptions(source, http).forEach { (key, value) -> av_dict_set(options, key, value, 0) }
            val url = BytePointer(ffmpegUrl(source), Charsets.UTF_8)
            val result = try {
                io { avformat_open_input(format, url, null, options) }
            } finally {
                av_dict_free(options)
                url.close()
            }
            if (result == AVERROR_EIO() && !interrupt.get() && source.startsWith("https://", ignoreCase = true)) {
                TrustedCertificates.problem(source)?.let { throw DecoderException("Could not open $description: ${it.message}", result, it) }
            }
            ok(result) { "Could not open $description" }
            opened = true
            segmented = format.iformat().name().string.split(',').any { it in SEEKS_BY_TIME }
            if (overHttp && !segmented) size = avio_size(format.pb())
            misplaced = overHttp && format.iformat().name().string == "wav" && size in 0 until avio_tell(format.pb())
            ok(fetch { avformat_find_stream_info(format, null as PointerPointer<*>?) }) { "Could not read $description" }
            if (interrupt.get()) throw DecoderInterruptedException()
            streamIndex = ok(av_find_best_stream(format, AVMEDIA_TYPE_AUDIO, -1, -1, null as PointerPointer<*>?, 0)) {
                "No audio stream in $description"
            }
            stream = format.streams(streamIndex)
            parameters = stream.codecpar()
            info = readInfo()
            tags = parseTags(readMetadata())
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    inline fun <T> io(block: () -> T): T {
        val outer = Interrupts.current.get()
        Interrupts.current.set(interrupt)
        try {
            return block()
        } finally {
            Interrupts.current.set(outer)
        }
    }

    inline fun ok(code: Int, what: () -> String): Int = if (code >= 0) code else throw failure(code, what())

    fun failure(code: Int, what: String): DecoderException {
        if (interrupt.get() || code == AVERROR_EXIT) return DecoderInterruptedException()
        val text = errorText(code)
        // a server that hangs up without an answer looks like the end of a file
        val lost = overHttp && (isSocketError(code) || !opened && code == AVERROR_EOF)
        return DecoderException("$what: $text", code, if (lost) SocketException(text) else null)
    }

    fun endOfInput(code: Int): Boolean {
        val io = format.pb()?.takeUnless { segmented } ?: return code == AVERROR_EOF
        return (code == AVERROR_EOF || io.eof_reached() != 0) && io.error() == 0
    }

    // when a dropped connection is answered with an error page, ffmpeg takes the end of that page for the end of the file
    fun cutOff(): Boolean = size > 0 && format.pb()?.let { it.eof_reached() != 0 && it.pos() < size } == true

    fun readPacket(packet: AVPacket): Int = fetch { av_read_frame(format, packet) }

    // with the connection gone, one call would wait out every segment that is left
    private inline fun fetch(read: () -> Int): Int {
        if (!segmented) return io(read)
        Interrupts.deadline.set(System.nanoTime() + SEGMENT_READ_NANOS)
        try {
            val result = io(read)
            return if (result == AVERROR_EXIT && !interrupt.get()) AVERROR_EIO() else result
        } finally {
            Interrupts.deadline.remove()
        }
    }

    fun cover(): ByteArray? {
        val pictures = (0 until format.nb_streams()).map { format.streams(it) }
            .filter { it.disposition() and AV_DISPOSITION_ATTACHED_PIC != 0 && it.attached_pic().size() > 0 }
        val front = pictures.firstOrNull { av_dict_get(it.metadata(), "comment", null, 0)?.value()?.string == "Cover (front)" }
            ?: pictures.firstOrNull()
            ?: return null
        val packet = front.attached_pic()
        // far beyond any real cover, and copying one could take all memory
        return if (packet.size() > 32 shl 20) null else ByteArray(packet.size()).also { packet.data().get(it) }
    }

    // the last block of icy metadata a radio stream sent, which carries the song it is playing; only on the reading thread,
    // since ffmpeg swaps the block out as it reads
    fun icyMetadata(): String? {
        if (!overHttp || format.pb() == null) return null
        val out = PointerPointer<BytePointer>(1L)
        try {
            if (av_opt_get(format, ICY_PACKET, AV_OPT_SEARCH_CHILDREN, out) < 0) return null
            val text = out.get(BytePointer::class.java, 0) ?: return null
            if (text.isNull) return null
            try {
                return decodeIcy(text.stringBytes).takeIf { it.isNotEmpty() }
            } finally {
                av_free(text)
            }
        } finally {
            out.close()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        if (opened) io { avformat_close_input(format) } else if (!format.isNull) avformat_free_context(format)
    }

    private fun readInfo(): StreamInfo {
        val rate = parameters.sample_rate()
        if (rate <= 0) throw DecoderException("Unknown sample rate in $description")
        val timeBase = stream.time_base()
        val duration = stream.duration()
        val durationMs = when {
            duration != AV_NOPTS_VALUE && duration > 0 -> duration * 1000 * timeBase.num() / timeBase.den()
            format.duration() != AV_NOPTS_VALUE && format.duration() > 0 -> format.duration() / 1000
            else -> -1L
        }
        val guessed = format.duration_estimation_method() == AVFMT_DURATION_FROM_BITRATE
        val countedMs = if (guessed && !overHttp) countedMs() else null
        return StreamInfo(
            codec = avcodec_get_name(parameters.codec_id()).string,
            container = format.iformat().name().string,
            sampleRate = rate,
            channels = parameters.ch_layout().nb_channels(),
            sampleFormat = sampleFormat(),
            bitrate = parameters.bit_rate().takeIf { it > 0 } ?: format.bit_rate().coerceAtLeast(0),
            durationMs = countedMs ?: durationMs,
            seekable = if (segmented) durationMs > 0 && seeksByTime() else format.pb()?.let { it.seekable() and AVIO_SEEKABLE_NORMAL != 0 } == true,
            durationGuessed = guessed && countedMs == null,
            speakers = speakersOf(parameters.ch_layout()),
        )
    }

    // a bare aac file or an old mp3 doesn't say how long it is, and a guess from its first seconds can be minutes off,
    // so its packets are counted. A constant bit rate shows in packets of one size and needs no counting, and a slow drive
    // must not hold the song up
    private fun countedMs(): Long? {
        val started = System.nanoTime()
        val packet = av_packet_alloc()
        var ticks = 0L
        var packets = 0
        var smallest = Int.MAX_VALUE
        var largest = 0
        try {
            while (true) {
                val result = io { av_read_frame(format, packet) }
                if (result < 0) {
                    if (result != AVERROR_EOF) ticks = 0
                    break
                }
                if (packet.stream_index() == streamIndex) {
                    ticks += packet.duration()
                    smallest = minOf(smallest, packet.size())
                    largest = maxOf(largest, packet.size())
                    packets++
                }
                av_packet_unref(packet)
                if (packets == CONSTANT_PACKETS && largest - smallest <= 1 || System.nanoTime() - started > COUNTING_NANOS) {
                    ticks = 0
                    break
                }
            }
        } finally {
            av_packet_free(packet)
        }
        if (interrupt.get()) throw DecoderInterruptedException()
        val start = stream.start_time().takeIf { it != AV_NOPTS_VALUE } ?: 0L
        if (io { av_seek_frame(format, streamIndex, start, AVSEEK_FLAG_BACKWARD) } < 0) {
            ok(io { av_seek_frame(format, -1, 0, AVSEEK_FLAG_BYTE) }) { "Could not read $description" }
        }
        val timeBase = stream.time_base()
        return (ticks * 1000 * timeBase.num() / timeBase.den()).takeIf { it > 0 }
    }

    // hls and dash read through their own playlists, so the byte reader says no, yet they seek by time to the right segment.
    // Bare mp3 segments carry no times though: ffmpeg counts them from zero after a seek and ends up at another place
    private fun seeksByTime() = format.ctx_flags() and AVFMTCTX_UNSEEKABLE == 0 && stream.time_base().den() != MP3_TIME_BASE

    private fun sampleFormat(): SourceSampleFormat {
        val codec = parameters.codec_id()
        val props = avcodec_descriptor_get(codec)?.props() ?: 0
        if (props and AV_CODEC_PROP_LOSSLESS == 0) return SourceSampleFormat(SampleKind.LOSSY, 0)
        val packed = av_get_packed_sample_fmt(parameters.format())
        val containerBits = av_get_bytes_per_sample(packed) * 8
        if (packed == AV_SAMPLE_FMT_FLT || packed == AV_SAMPLE_FMT_DBL) return SourceSampleFormat(SampleKind.FLOAT, containerBits)
        val bits = parameters.bits_per_raw_sample().takeIf { it > 0 } ?: av_get_bits_per_sample(codec).takeIf { it > 0 } ?: containerBits
        return SourceSampleFormat(SampleKind.INTEGER, bits)
    }

    private fun readMetadata(): Map<String, String> {
        val all = LinkedHashMap<String, String>()
        for (dictionary in listOf(format.metadata(), stream.metadata())) {
            var entry: AVDictionaryEntry? = null
            while (true) {
                entry = av_dict_iterate(dictionary, entry) ?: break
                all.putIfAbsent(entry.key().getString(Charsets.UTF_8).lowercase(Locale.ROOT), entry.value().getString(Charsets.UTF_8))
            }
        }
        return all
    }
}

// javacpp callback slots are allocated and freed without locking so every input shares one that is never freed
internal object Interrupts : AVIOInterruptCB.Callback_Pointer() {
    val current = ThreadLocal<AtomicBoolean?>()
    val deadline = ThreadLocal<Long?>()

    override fun call(opaque: Pointer?): Int =
        if (current.get()?.get() == true || deadline.get()?.let { System.nanoTime() - it > 0 } == true) 1 else 0
}

internal fun isHttp(source: String) = source.startsWith("http://", ignoreCase = true) || source.startsWith("https://", ignoreCase = true)

internal fun localPath(fileUri: String): String =
    try {
        Path.of(URI(fileUri)).toString()
    } catch (e: Exception) {
        throw DecoderException("Invalid file URI: $fileUri")
    }

internal fun ffmpegUrl(source: String): String = when {
    isHttp(source) -> source
    source.startsWith("file:", ignoreCase = true) -> "file:" + localPath(source)
    else -> "file:" + File(source).absolutePath
}

internal fun describe(source: String): String =
    if (!isHttp(source)) source
    else runCatching { URI(source).let { "${it.scheme}://${it.host}${it.rawPath.orEmpty()}" } }.getOrDefault("stream")

internal fun inputOptions(source: String, http: HttpOptions): List<Pair<String, String>> =
    if (isHttp(source)) httpOptions(source, http) else listOf("format_whitelist" to LOCAL_FORMATS)

// iptv providers give out addresses like https://host/live/name/password/1234.ts, also without the first word. radio servers
// number their streams too: /listen/station/320.mp3, /radio/8000/128.mp3 or /station/stream/1
private val LOGIN_IN_PATH = Regex("[^:]+://[^/]+/(?:live/|(?!live/|listen/|radio/\\d+/))[^/]+/(?!stream/)[^/]+/\\d+(?:\\.\\w+)?")

private fun httpOptions(source: String, http: HttpOptions): List<Pair<String, String>> = buildList {
    if (http.headers.isNotEmpty()) add("headers" to http.headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" })
    http.userAgent?.let { add("user_agent" to it) }
    add("rw_timeout" to (http.timeoutMs * 1000L).toString())
    // ffmpeg would take any certificate; http links get the check too, since they may lead to https. small stations often
    // sign their own, and an address without a login or key has nothing to keep from a stranger
    val bare = http.headers.isEmpty() && source.none { it == '?' || it == '@' } && !LOGIN_IN_PATH.matches(source)
    add("tls_verify" to if (http.live && bare) "0" else "1")
    (http.certificates ?: TrustedCertificates.file())?.let { add("ca_file" to it.path) }
    if (http.rangedRequests) add("request_size" to (4L shl 20).toString())
    if (http.reconnect) {
        add("reconnect" to "1")
        // some servers close a connection without saying so, which ffmpeg only finds out when it seeks
        add("reconnect_on_network_error" to "1")
        if (!http.patient) add("reconnect_max_retries" to "1")
        add("reconnect_delay_max" to "5")
        // a segment is left out for good once this is used up
        add("seg_max_retry" to "1")
        if (http.live) add("reconnect_streamed" to "1")
    }
}

// socket errors arrive as plain errno or winsock numbers, ffmpeg's own errors are far larger
internal fun isSocketError(code: Int): Boolean =
    code in -20_000..-1 && code != AVERROR_EINVAL() && code != AVERROR_ENOENT() && code != AVERROR_ENOMEM() && code != AVERROR_ENOSYS()

/** The server answered, but only to say that it can't right now. */
internal fun isServerBusy(error: Throwable): Boolean =
    error is DecoderException && (error.code == AVERROR_HTTP_SERVER_ERROR || error.code == AVERROR_HTTP_TOO_MANY_REQUESTS)

private val ICY_PACKET = BytePointer("icy_metadata_packet")
private val STREAM_TITLE = Regex("StreamTitle='(.*?)';(?=\\s*(?:[A-Za-z]+=|\u0000|$))", RegexOption.DOT_MATCHES_ALL)

// stations send utf-8 more often than not, and latin-1 when they don't
internal fun decodeIcy(bytes: ByteArray): String {
    val decoder = Charsets.UTF_8.newDecoder()
    return runCatching { decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrElse { String(bytes, Charsets.ISO_8859_1) }
}

// the song name out of an icy block such as StreamTitle='Artist - Title';StreamUrl='';
internal fun icyStreamTitle(block: String): String? =
    STREAM_TITLE.find(block)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

internal fun errorText(code: Int): String {
    val buffer = ByteArray(256)
    av_strerror(code, buffer, buffer.size.toLong())
    val end = buffer.indexOf(0).takeIf { it >= 0 } ?: buffer.size
    return String(buffer, 0, end, Charsets.UTF_8)
}

private val DECIMAL = Regex("[-+]?(?:\\d+(?:[.,]\\d*)?|[.,]\\d+)(?:[eE][-+]?\\d+)?")
private val INDEX = Regex("\\d+")

internal fun parseTags(all: Map<String, String>): AudioTags {
    fun text(vararg keys: String) = keys.firstNotNullOfOrNull { key -> all[key]?.trim()?.takeIf { it.isNotEmpty() } }
    fun decimal(vararg keys: String) = text(*keys)?.let { DECIMAL.find(it)?.value?.replace(',', '.')?.toFloatOrNull() }
    fun index(vararg keys: String) = text(*keys)?.let { INDEX.find(it)?.value?.toIntOrNull() }
    fun q78(key: String) = text(key)?.toIntOrNull()?.let { it / 256f }
    return AudioTags(
        title = text("title"),
        artist = text("artist"),
        album = text("album"),
        albumArtist = text("album_artist", "albumartist", "album artist"),
        track = index("track", "tracknumber"),
        disc = index("disc", "discnumber"),
        date = text("date", "year"),
        genre = text("genre"),
        trackGainDb = decimal("replaygain_track_gain"),
        albumGainDb = decimal("replaygain_album_gain"),
        trackPeak = decimal("replaygain_track_peak"),
        albumPeak = decimal("replaygain_album_peak"),
        r128TrackGainDb = q78("r128_track_gain"),
        r128AlbumGainDb = q78("r128_album_gain"),
        all = all,
    )
}

private const val SEGMENT_READ_NANOS = 20_000_000_000L
private const val MP3_TIME_BASE = 14_112_000
private const val CONSTANT_PACKETS = 200
private const val COUNTING_NANOS = 1_000_000_000L

// these open other files and addresses that are named inside, whatever the file itself is called; one that a stranger made
// must not send ffmpeg anywhere
private val NAMING_OTHERS = setOf("dash", "webm_dash_manifest", "hls", "imf", "concat", "image2", "sdp", "rtp", "rtsp", "sap", "vobsub", "mlv")

private val LOCAL_FORMATS: String by lazy {
    val names = LinkedHashSet<String>()
    PointerPointer<Pointer>(1L).put(0, null as Pointer?).use { place ->
        while (true) names += (av_demuxer_iterate(place) ?: break).name().string.split(',')
    }
    (names - NAMING_OTHERS).joinToString(",")
}

// demuxers that keep their own segment index and seek by timestamp, not by bytes
private val SEEKS_BY_TIME = setOf("hls", "dash")
