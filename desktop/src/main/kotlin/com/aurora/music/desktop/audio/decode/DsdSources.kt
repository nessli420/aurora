package com.aurora.music.desktop.audio.decode

import com.aurora.music.data.CueClip
import com.aurora.music.playback.dsd.DsdFormat
import com.aurora.music.playback.dsd.DstFrameDecoder
import com.aurora.music.playback.sacd.SacdFileInput
import com.aurora.music.playback.sacd.SacdImage
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_DSD_LSBF_PLANAR
import org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_DSD_MSBF
import org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_DSD_MSBF_PLANAR
import org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_DST
import org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc
import org.bytedeco.ffmpeg.global.avcodec.av_packet_free
import org.bytedeco.ffmpeg.global.avcodec.av_packet_unref
import org.bytedeco.ffmpeg.global.avformat.AVSEEK_FLAG_BACKWARD
import org.bytedeco.ffmpeg.global.avformat.av_seek_frame
import org.bytedeco.ffmpeg.global.avformat.avformat_flush
import org.bytedeco.ffmpeg.global.avformat.avio_seek
import org.bytedeco.ffmpeg.global.avutil.AV_NOPTS_VALUE
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import kotlin.math.min

/** Puts silence in the place of a damaged frame, unless too many follow each other for a song to be left. */
private class Damage {
    private var anyGood = false
    private var inARow = 0

    fun mend(frame: ByteArray, load: () -> Unit) {
        try {
            load()
            anyGood = true
            inARow = 0
        } catch (e: RuntimeException) {
            val unknown = e is UnsupportedOperationException
            if (!unknown && e !is IllegalArgumentException || ++inARow > if (unknown && !anyGood) MOST_UNKNOWN else MOST) throw e
            frame.fill(DSD_IDLE.toByte())
        }
    }

    private companion object {
        // one second
        const val MOST = 75
        // a song of a kind that can't be read at all should say so soon
        const val MOST_UNKNOWN = 3
    }
}

/** The bits of a dsf or dff file, or of a part of it, which FFmpeg takes out of their container but leaves as they are. */
internal class DsdPackets(private val input: FfmpegInput, clip: CueClip?) : DsdSource {
    private val codec = input.parameters.codec_id()
    private val planar = codec != AV_CODEC_ID_DSD_MSBF
    private val reversed = codec == AV_CODEC_ID_DSD_LSBF_PLANAR
    override val channels = input.info.channels
    override val bitRate = input.info.sampleRate * 8
    override val info: StreamInfo get() = input.info
    override val tags: AudioTags get() = input.tags
    override val overHttp: Boolean get() = input.overHttp
    override val seekable: Boolean get() = input.info.seekable
    override val first = 0L
    override val last: Long = input.stream.duration().takeIf { it != AV_NOPTS_VALUE && it > 0 }?.let { it * input.stream.time_base().num() * (bitRate / 8) / input.stream.time_base().den() }
        ?: Long.MAX_VALUE
    // dop takes 2 bytes at a time
    override val start = clip?.let { it.startMs * (bitRate / 8) / 1000 / 2 * 2 } ?: 0L
    override val end = clip?.endMs?.let { min(last, it * (bitRate / 8) / 1000 / 2 * 2) } ?: last
    private val dst = if (codec == AV_CODEC_ID_DST) DstFrameDecoder(channels) else null
    private val damage = Damage()
    private val packet: AVPacket = av_packet_alloc()
    private var data = ByteArray(0)
    private var bytes = ByteArray(0)
    private var offset = 0
    private var left = 0
    private var place = 0L
    // where the file's first bits are
    private var dataAt = -1L

    override fun read(target: ByteArray, offset: Int, most: Int): Int {
        while (left == 0) if (!next()) return -1
        val count = min(most, left)
        bytes.copyInto(target, offset, this.offset * channels, (this.offset + count) * channels)
        this.offset += count
        left -= count
        place += count
        return count
    }

    override fun seek(place: Long): Long {
        if (dataAt < 0 && !next()) return this.place
        left = 0
        val block = if (dst != null) DstFrameDecoder.CHANNEL_BYTES else if (planar) input.parameters.block_align() / channels else 1
        val at = place / block * block
        if (dst != null) {
            val base = input.stream.time_base()
            input.ok(input.io { av_seek_frame(input.format, input.streamIndex, at * base.den() / (bitRate / 8) / base.num(), AVSEEK_FLAG_BACKWARD) }) { "Could not seek ${input.description}" }
            this.place = -1
            if (!next()) this.place = place
            return this.place
        }
        // ffmpeg would read through the file up to there
        input.ok(input.io { avformat_flush(input.format) }) { "Could not seek ${input.description}" }
        val moved = input.io { avio_seek(input.format.pb(), dataAt + at * channels, 0) }
        if (moved < 0) throw input.failure(moved.toInt(), "Could not seek ${input.description}")
        this.place = at
        return at
    }

    override fun close() {
        av_packet_free(packet)
        input.close()
    }

    private fun next(): Boolean {
        while (true) {
            val read = input.readPacket(packet)
            if (read < 0) {
                if (input.interrupt.get() || !input.endOfInput(read)) throw input.failure(read, "Could not read ${input.description}")
                if (input.cutOff()) throw StreamCutException("${input.description} ended early")
                return false
            }
            try {
                if (packet.stream_index() != input.streamIndex || packet.size() <= 0) continue
                if (dataAt < 0) dataAt = packet.pos()
                // a seek only tells with the first packet where it landed
                if (place < 0) place = packet.pts() * input.stream.time_base().num() * (bitRate / 8) / input.stream.time_base().den()
                unpack(packet.size())
                return true
            } finally {
                av_packet_unref(packet)
            }
        }
    }

    private fun unpack(size: Int) {
        offset = 0
        if (dst != null) {
            val frame = ByteArray(size).also { packet.data().get(it) }
            if (bytes.size != dst.frameBytes) bytes = ByteArray(dst.frameBytes)
            try { damage.mend(bytes) { dst.decode(frame, bytes) } } catch (e: Exception) { throw DecoderException("Could not decode ${input.description}: ${e.message}", cause = e) }
            left = DstFrameDecoder.CHANNEL_BYTES
            return
        }
        if (bytes.size < size) { bytes = ByteArray(size); data = ByteArray(size) }
        left = size / channels
        if (!planar) {
            packet.data().get(bytes, 0, size)
            return
        }
        packet.data().get(data, 0, size)
        for (channel in 0 until channels) for (i in 0 until left) {
            val value = data[channel * left + i]
            bytes[i * channels + channel] = if (reversed) REVERSED[value.toInt() and 255] else value
        }
    }

    companion object {
        private val REVERSED = ByteArray(256) { (Integer.reverse(it) ushr 24).toByte() }
        private val CODECS = setOf(AV_CODEC_ID_DSD_LSBF_PLANAR, AV_CODEC_ID_DSD_MSBF_PLANAR, AV_CODEC_ID_DSD_MSBF, AV_CODEC_ID_DST)

        // our filter takes a whole core of a slow computer at dsd1024
        private const val MOST = 22_579_200

        // more channels, dsd1024 and rates of the 48 khz family are left to ffmpeg's own decoder
        fun fit(input: FfmpegInput): Boolean = input.parameters.codec_id().let { codec ->
            codec in CODECS && input.info.container in setOf("dsf", "iff") && input.info.channels in 1..2 &&
                DsdFormat.supportsBitRate(input.info.sampleRate * 8) && input.info.sampleRate * 8 <= MOST && (codec != AV_CODEC_ID_DST || input.info.sampleRate * 8 == 2_822_400)
        }
    }
}

/** A track of a disc image, or with none named all of them. */
internal class SacdSource(file: File, track: Int?) : DsdSource {
    private val input: SacdFileInput
    private val image: SacdImage
    private val dst: DstFrameDecoder?
    override val bitRate = 2_822_400
    override val channels = 2
    override val overHttp = false
    override val seekable = true
    override val start: Long
    override val end: Long
    override val first: Long
    override val last: Long
    override val info: StreamInfo
    override val tags: AudioTags
    private val damage = Damage()
    private val bytes = ByteArray(FRAME * 2)
    private var loaded = -1
    private var place: Long

    init {
        input = try { SacdFileInput(FileChannel.open(file.toPath())) } catch (e: IOException) { throw DecoderException("Could not open $file: ${e.message}", cause = e) }
        try {
            image = SacdImage(input)
            val disc = image.disc
            val tracks = disc.tracks
            val index = if (track == null) 0 else tracks.indexOfFirst { it.number == track }.also { require(it >= 0) { "The disc has no track $track" } }
            val head = tracks[index]
            val tail = if (track == null) tracks.last() else head
            start = head.firstFrame.toLong() * FRAME
            end = (tail.firstFrame + tail.frames).toLong() * FRAME
            // where the next track goes straight on, the filter hears it already, so that nothing is cut between them
            first = if (tracks.any { it.firstFrame + it.frames == head.firstFrame }) start - FRAME else start
            last = if (tracks.any { it.firstFrame == tail.firstFrame + tail.frames }) end + FRAME else end
            dst = if (disc.frameFormat == 0) DstFrameDecoder(2) else null
            info = StreamInfo(if (dst != null) "dst" else "dsd_msbf", "sacd", bitRate / 8, 2, SourceSampleFormat(SampleKind.INTEGER, 1),
                bitRate * 2L, (end - start) * 8000 / bitRate, true)
            tags = AudioTags(title = head.title.takeIf { track != null }, artist = head.artist.ifBlank { null }, album = disc.album.ifBlank { null },
                albumArtist = disc.artist.ifBlank { null }, track = head.number.takeIf { track != null })
        } catch (e: Exception) {
            input.close()
            throw e as? DecoderException ?: DecoderException("Could not open $file: ${e.message}", cause = e)
        }
        place = first
    }

    override fun seek(place: Long): Long = place.also { this.place = it }

    override fun read(target: ByteArray, offset: Int, most: Int): Int {
        if (place >= last) return -1
        val frame = (place / FRAME).toInt()
        if (loaded != frame) {
            load(frame)
            loaded = frame
        }
        val inside = (place % FRAME).toInt()
        val count = min(most, FRAME - inside)
        bytes.copyInto(target, offset, inside * 2, (inside + count) * 2)
        place += count
        return count
    }

    override fun close() = input.close()

    private fun load(frame: Int) {
        loaded = -1
        // a pause between two tracks
        if (image.disc.tracks.none { frame in it.firstFrame until it.firstFrame + it.frames }) return bytes.fill(DSD_IDLE.toByte())
        try {
            damage.mend(bytes) { if (dst != null) dst.decode(image.compressedFrame(frame), bytes) else image.rawFrame(frame).copyInto(bytes) }
        } catch (e: Exception) {
            // the song is whole without its neighbours, which only the filter hears
            if (frame < start / FRAME || frame >= end / FRAME) return bytes.fill(DSD_IDLE.toByte())
            throw DecoderException("Could not read the disc image: ${e.message}", cause = e)
        }
    }

    private companion object {
        const val FRAME = DstFrameDecoder.CHANNEL_BYTES
    }
}
