package com.aurora.music.playback.lossless

import android.net.Uri
import android.os.Parcel
import android.os.Parcelable
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import com.aurora.music.playback.engine.PcmEncoding
import java.io.EOFException
import java.io.IOException

/** AIFF, Monkey's Audio, WavPack and TTA, which neither Android nor the bundled FFmpeg opens. They leave here as pcm. */
@UnstableApi
class LosslessExtractor : Extractor {
    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private val loaded = LoadedBytes()
    private var stream: LosslessStream? = null
    private var startUs = 0L
    private var bytes = ByteArray(0)
    private var bytesAt = 0L
    private var bytesHeld = 0
    private var pcm = ByteArray(0)
    private val packet = ParsableByteArray()

    override fun sniff(input: ExtractorInput): Boolean = try {
        val head = ByteArray(LosslessFormats.HEAD_BYTES)
        input.peekFully(head, 0, head.size)
        val tag = LosslessFormats.id3Bytes(head)
        if (tag == 0) LosslessFormats.knows(head) else if (tag > MAX_TAG) false else {
            input.advancePeekPosition(tag - head.size)
            input.peekFully(head, 0, head.size)
            LosslessFormats.knows(head)
        }
    } catch (_: EOFException) { false } finally { input.resetPeekPosition() }

    override fun init(output: ExtractorOutput) { this.output = output }
    override fun release() = Unit

    override fun seek(position: Long, timeUs: Long) {
        startUs = timeUs
        stream?.let { it.seek(it.info.frameAt(timeUs)) }
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = try {
        val playing = stream
        if (playing == null) open(input, seekPosition) else play(playing, input, seekPosition)
    } catch (failure: UnsupportedLosslessException) {
        throw ParserException.createForUnsupportedContainerFeature(failure.message)
    } catch (failure: EOFException) {
        throw ParserException.createForMalformedContainer("Truncated audio file.", failure)
    }

    private fun open(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (input.length != C.LENGTH_UNSET.toLong()) loaded.length = input.length
        val opened = try { LosslessFormats.open(loaded) } catch (missing: MissingBytes) {
            if (away(input, missing.position, seekPosition)) return Extractor.RESULT_SEEK
            loaded.load(input, missing.count)
            return Extractor.RESULT_CONTINUE
        } ?: throw ParserException.createForMalformedContainer("Unknown lossless file.", null)
        stream = opened
        val info = opened.info
        pcm = ByteArray(FRAMES * info.frameBytes)
        val rate = if (loaded.length > 0) loaded.length * 8 * info.sampleRate / info.frames else C.RATE_UNSET_INT.toLong()
        track = output.track(0, C.TRACK_TYPE_AUDIO)
        track.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setContainerMimeType("audio/x-${info.codec.lowercase()}")
            .setSampleRate(info.sampleRate).setChannelCount(info.channels).setPcmEncoding(info.pcmEncoding)
            .setAverageBitrate(rate.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()).setMaxInputSize(pcm.size)
            .setMetadata(Metadata(LosslessSourceInfo(info.codec, info.bits, info.float, info.lossy))).build())
        output.endTracks()
        output.seekMap(object : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = info.durationUs
            override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                val frame = info.frameAt(timeUs)
                return SeekMap.SeekPoints(SeekPoint(info.timeUs(frame), opened.filePosition(frame)))
            }
        })
        if (startUs > 0) opened.seek(info.frameAt(startUs))
        return Extractor.RESULT_CONTINUE
    }

    private fun play(stream: LosslessStream, input: ExtractorInput, seekPosition: PositionHolder): Int {
        val frames = stream.read(pcm)
        if (frames > 0) {
            val size = frames * stream.info.frameBytes
            packet.reset(pcm, size)
            track.sampleData(packet, size)
            track.sampleMetadata(stream.info.timeUs(stream.frame - frames), C.BUFFER_FLAG_KEY_FRAME, size, 0, null)
        }
        // on the way to a target the loader gets its turn, a frame can hold half a minute
        if (frames != 0) return Extractor.RESULT_CONTINUE
        if (stream.wanted == 0) return Extractor.RESULT_END_OF_INPUT
        val before = bytes
        if (bytes.size < stream.wanted) bytes = ByteArray(stream.wanted)
        // a frame of an ape file starts in the last bytes of the one before
        val again = (bytesAt + bytesHeld - stream.wantedAt).takeIf { stream.wantedAt >= bytesAt && it > 0 }?.coerceAtMost(stream.wanted.toLong())?.toInt() ?: 0
        if (again > 0) System.arraycopy(before, (stream.wantedAt - bytesAt).toInt(), bytes, 0, again)
        // what the headers were read from also holds the first samples
        val have = if (again > 0) again else loaded.copy(stream.wantedAt, bytes, stream.wanted)
        if (have == 0) loaded.clear()
        bytesAt = stream.wantedAt
        bytesHeld = have
        if (have < stream.wanted && away(input, stream.wantedAt + have, seekPosition)) return Extractor.RESULT_SEEK
        bytesHeld += input.fill(bytes, stream.wanted, have)
        stream.feed(bytes, bytesHeld)
        return Extractor.RESULT_CONTINUE
    }

    // a short way is read over, a new connection costs more
    private fun away(input: ExtractorInput, position: Long, seekPosition: PositionHolder): Boolean {
        val ahead = position - input.position
        if (ahead in 0..NEAR) {
            input.skipFully(ahead.toInt(), true)
            return false
        }
        seekPosition.position = position
        return true
    }

    private companion object {
        const val FRAMES = 4096
        const val NEAR = 128 * 1024L
        const val MAX_TAG = 16 shl 20
    }
}

@get:UnstableApi
val LosslessInfo.pcmEncoding: Int get() = when (encoding) {
    PcmEncoding.SIGNED_16_LE -> C.ENCODING_PCM_16BIT
    PcmEncoding.SIGNED_24_LE -> C.ENCODING_PCM_24BIT
    PcmEncoding.SIGNED_32_LE -> C.ENCODING_PCM_32BIT
    else -> C.ENCODING_PCM_FLOAT
}

private class MissingBytes(val position: Long, val count: Int) : IOException()

// adds to the bytes from [from] on, fewer than asked for only at the end of the file
private fun ExtractorInput.fill(into: ByteArray, count: Int, from: Int = 0): Int {
    var size = from
    while (size < count) {
        val read = read(into, size, count - size)
        if (read == C.RESULT_END_OF_INPUT) break
        size += read
    }
    return size - from
}

// the headers are read as if the whole file was there, and again from the start when a part of it was not
@UnstableApi
private class LoadedBytes : ByteSource {
    private class Part(val at: Long, val bytes: ByteArray, val size: Int)
    private val parts = ArrayList<Part>()
    private var held = 0L
    override var length = -1L

    override fun bytes(position: Long, count: Int): ByteArray {
        val part = find(position, count)
        return ByteArray(count).also { System.arraycopy(part.bytes, (position - part.at).toInt(), it, 0, count) }
    }

    override fun read(position: Long, into: ByteArray, offset: Int, count: Int) {
        val part = find(position, count)
        System.arraycopy(part.bytes, (position - part.at).toInt(), into, offset, count)
    }

    private fun find(position: Long, count: Int): Part {
        if (position < 0 || count < 0 || length in 0L until position + count) throw EOFException()
        if (count > MOST) throw IOException("Damaged audio file.")
        return parts.firstOrNull { position >= it.at && position + count <= it.at + it.size } ?: throw MissingBytes(position, count)
    }

    fun load(input: ExtractorInput, count: Int) {
        val at = input.position
        val bytes = ByteArray(maxOf(count, 32 * 1024))
        val size = input.fill(bytes, bytes.size)
        if (size < bytes.size) length = at + size
        held += size
        if (held > MOST || size == 0) throw IOException("Damaged audio file.")
        parts += Part(at, bytes, size)
    }

    fun copy(position: Long, into: ByteArray, count: Int): Int {
        val part = parts.firstOrNull { position >= it.at && position < it.at + it.size } ?: return 0
        val have = minOf(count.toLong(), part.at + part.size - position).toInt()
        System.arraycopy(part.bytes, (position - part.at).toInt(), into, 0, have)
        return have
    }

    fun clear() = parts.clear()

    private companion object { const val MOST = 48 shl 20 }
}

/** What the file held before it became pcm. */
@UnstableApi
data class LosslessSourceInfo(val codec: String, val bits: Int, val float: Boolean, val lossy: Boolean) : Metadata.Entry {
    val label get() = if (lossy) "$codec LOSSY" else codec
    override fun describeContents(): Int = 0
    override fun writeToParcel(destination: Parcel, flags: Int) {
        destination.writeString(codec); destination.writeInt(bits); destination.writeInt(if (float) 1 else 0); destination.writeInt(if (lossy) 1 else 0)
    }
    companion object {
        @JvmField val CREATOR = object : Parcelable.Creator<LosslessSourceInfo> {
            override fun createFromParcel(source: Parcel) = LosslessSourceInfo(source.readString().orEmpty(), source.readInt(), source.readInt() != 0, source.readInt() != 0)
            override fun newArray(size: Int): Array<LosslessSourceInfo?> = arrayOfNulls(size)
        }
        fun from(format: Format?): LosslessSourceInfo? {
            val metadata = format?.metadata ?: return null
            for (i in 0 until metadata.length()) (metadata[i] as? LosslessSourceInfo)?.let { return it }
            return null
        }
    }
}

@UnstableApi
class LosslessExtractorsFactory(private val delegate: ExtractorsFactory = DefaultExtractorsFactory()) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> = arrayOf(LosslessExtractor(), *delegate.createExtractors())
    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        arrayOf(LosslessExtractor(), *delegate.createExtractors(uri, responseHeaders))
}
