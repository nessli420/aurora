package com.aurora.music.playback.lossless

import com.aurora.music.playback.engine.PcmEncoding
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

interface ByteSource {
    /** -1 when nobody knows. */
    val length: Long
    fun read(position: Long, into: ByteArray, offset: Int = 0, count: Int = into.size)
    fun bytes(position: Long, count: Int): ByteArray = ByteArray(count).also { read(position, it) }
}

class ChannelSource(private val channel: SeekableByteChannel) : ByteSource {
    override val length: Long = channel.size()
    override fun bytes(position: Long, count: Int): ByteArray {
        // a damaged size must not cost the memory it speaks of
        if (position < 0 || position + count > length) throw EOFException()
        return super.bytes(position, count)
    }
    override fun read(position: Long, into: ByteArray, offset: Int, count: Int) {
        if (position < 0 || position + count > length) throw EOFException()
        val out = ByteBuffer.wrap(into, offset, count)
        channel.position(position)
        while (out.hasRemaining()) if (channel.read(out) <= 0) throw EOFException()
    }
}

/** The file may be fine, but nothing here can play it. */
class UnsupportedLosslessException(message: String) : IOException(message)

class LosslessInfo(
    val codec: String,
    val sampleRate: Int,
    val channels: Int,
    /** as the file states it, [encoding] may be wider. */
    val bits: Int,
    val encoding: PcmEncoding,
    val frames: Long,
    /** wavpack without its correction file is not what went in. */
    val lossy: Boolean = false,
) {
    val float get() = encoding == PcmEncoding.FLOAT_32_LE
    val frameBytes get() = encoding.bytesPerSample * channels
    val durationUs get() = timeUs(frames)

    init {
        if (sampleRate !in 1_000..768_000 || channels !in 1..8 || frames < 1) throw UnsupportedLosslessException("Unsupported $codec format.")
    }

    /** The same with only the first [most] frames, for a file that ends too early. */
    internal fun upTo(most: Long) = if (most >= frames) this else LosslessInfo(codec, sampleRate, channels, bits, encoding, most, lossy)

    fun timeUs(frame: Long) = frame / sampleRate * 1_000_000 + frame % sampleRate * 1_000_000 / sampleRate
    fun frameAt(timeUs: Long) = (timeUs / 1_000_000 * sampleRate + (timeUs % 1_000_000 * sampleRate + 500_000) / 1_000_000).coerceIn(0, frames)
}

/**
 * Decodes a file without reading it: [wantedAt] and [wanted] say which bytes [feed] needs next, zero bytes when all is over.
 * So the same code serves a file, which is read as it likes, and a player, which hands over what it has loaded.
 */
abstract class LosslessStream(val info: LosslessInfo) {
    var wantedAt = 0L; private set
    var wanted = 0; private set
    /** the frame that [read] gives next. */
    var frame = 0L; private set

    // whole frames, floats as their bits
    protected var block = IntArray(0)
    protected var blockStart = 0L
    private var blockAt = 0
    private var blockFrames = 0

    /** Takes the bytes that were asked for, fewer only when the file ends there. They may be used until the next call. */
    abstract fun feed(bytes: ByteArray, size: Int)

    /** Fills [block] from [blockStart] on and returns its frames, 0 when it needs more bytes. */
    protected abstract fun decode(): Int

    /** Goes to a place from which [frame] can be reached. */
    protected abstract fun locate(frame: Long)

    /** Where a player should start to load for [frame]. */
    abstract fun filePosition(frame: Long): Long

    fun seek(to: Long) {
        frame = to.coerceIn(0, info.frames)
        blockAt = 0; blockFrames = 0
        if (frame == info.frames) want(wantedAt, 0) else locate(frame)
    }

    /** Little endian samples, as many whole frames as fit. Returns the frames, 0 when more bytes are needed, [SKIPPED] on the way to a target. */
    fun read(into: ByteArray): Int {
        while (true) {
            if (blockAt >= blockFrames) {
                if (frame >= info.frames) { want(wantedAt, 0); return 0 }
                blockAt = 0
                blockFrames = decode()
                if (blockFrames == 0) return 0
            }
            val ahead = frame - (blockStart + blockAt)
            if (ahead >= blockFrames - blockAt) { blockAt = blockFrames; return SKIPPED }
            // a missing part is left out, the rest keeps its place in time
            if (ahead > 0) blockAt += ahead.toInt() else frame = blockStart + blockAt
            val count = minOf((blockFrames - blockAt).toLong(), (into.size / info.frameBytes).toLong(), info.frames - frame).toInt()
            if (count <= 0) { blockAt = blockFrames; continue }
            pack(into, count * info.channels)
            blockAt += count; frame += count
            return count
        }
    }

    private fun pack(into: ByteArray, samples: Int) {
        var from = blockAt * info.channels
        var at = 0
        val width = info.encoding.bytesPerSample
        repeat(samples) {
            var value = block[from++]
            repeat(width) { into[at++] = value.toByte(); value = value shr 8 }
        }
    }

    protected fun want(position: Long, count: Int) { wantedAt = position; wanted = count }

    companion object { const val SKIPPED = -1 }
}

object LosslessFormats {
    const val HEAD_BYTES = 12
    /** the names of files that [open] knows. */
    val EXTENSIONS = setOf("aiff", "aif", "aifc", "ape", "wv", "tta")

    /** Whether a file that starts like this, after an id3 tag, is one of these. */
    fun knows(head: ByteArray, at: Int = 0): Boolean = head.size >= at + HEAD_BYTES && when (head.text(at, 4)) {
        "FORM" -> head.text(at + 8, 4).let { it == "AIFF" || it == "AIFC" }
        "MAC ", "TTA1", "wvpk" -> true
        else -> false
    }

    /** The bytes of an id3 tag at the start of a file, 0 without one. */
    fun id3Bytes(head: ByteArray): Int {
        if (head.size < 10 || head.text(0, 3) != "ID3" || (6..9).any { head[it] < 0 }) return 0
        var length = 0
        for (i in 6..9) length = length shl 7 or head[i].toInt()
        return 10 + length + if (head[3].toInt() == 4 && head[5].toInt() and 16 != 0) 10 else 0
    }

    /** Where the format starts, -1 when it is none of these. */
    internal fun start(source: ByteSource): Long {
        if (source.length in 0L until HEAD_BYTES) return -1
        val head = source.bytes(0, HEAD_BYTES)
        val start = id3Bytes(head).toLong()
        if (start == 0L) return if (knows(head)) 0 else -1
        if (source.length in 0L until start + HEAD_BYTES) return -1
        return if (knows(source.bytes(start, HEAD_BYTES))) start else -1
    }

    /** null when it is none of these formats. */
    fun open(source: ByteSource): LosslessStream? {
        val start = start(source)
        if (start < 0) return null
        return when (source.bytes(start, 4).text(0, 4)) {
            "FORM" -> AiffStream.open(source, start)
            "MAC " -> ApeStream.open(source, start)
            "TTA1" -> TtaStream.open(source, start)
            else -> WavPackStream.open(source, start)
        }
    }
}

/** Reads a file from its start to its end, or from any frame. */
class LosslessReader(private val source: ByteSource, private val stream: LosslessStream) {
    val info get() = stream.info
    val frame get() = stream.frame
    private var buffer = ByteArray(0)

    fun seek(frame: Long) = stream.seek(frame)

    /** Returns the frames, 0 at the end. */
    fun read(into: ByteArray): Int {
        while (true) {
            val count = stream.read(into)
            if (count == LosslessStream.SKIPPED) continue
            if (count > 0 || stream.wanted == 0) return count
            if (buffer.size < stream.wanted) buffer = ByteArray(stream.wanted)
            val size = minOf(stream.wanted.toLong(), source.length - stream.wantedAt).coerceAtLeast(0).toInt()
            source.read(stream.wantedAt.coerceAtMost(source.length), buffer, 0, size)
            stream.feed(buffer, size)
        }
    }

    companion object {
        fun open(source: ByteSource): LosslessReader? = LosslessFormats.open(source)?.let { LosslessReader(source, it) }
    }
}

internal fun ByteArray.text(at: Int, count: Int) = String(this, at, count, Charsets.ISO_8859_1)
internal fun ByteArray.u8(at: Int) = this[at].toInt() and 255
internal fun ByteArray.le16(at: Int) = u8(at) or (u8(at + 1) shl 8)
internal fun ByteArray.le32(at: Int) = le16(at) or (le16(at + 2) shl 16)
internal fun ByteArray.leLong(at: Int) = le32(at).toLong() and 0xffffffffL
internal fun ByteArray.be16(at: Int) = (u8(at) shl 8) or u8(at + 1)
internal fun ByteArray.be32(at: Int) = (be16(at) shl 16) or be16(at + 2)
internal fun ByteArray.beLong(at: Int) = be32(at).toLong() and 0xffffffffL

/** Bits from the lowest to the highest of each byte. Past the end they are zero and [overrun] says so. */
internal class LowBits(private val bytes: ByteArray, private var at: Int, private val end: Int) {
    private var held = 0L
    private var count = 0
    val overrun get() = at - count / 8 > end

    private fun fill() {
        while (count <= 56) {
            if (at < end) held = held or (bytes[at].toLong() and 255 shl count)
            at++; count += 8
        }
    }
    fun bit(): Int {
        if (count == 0) fill()
        val value = held.toInt() and 1
        held = held ushr 1; count--
        return value
    }
    fun bits(n: Int): Int {
        if (n == 0) return 0
        if (count < n) fill()
        val value = (held and (-1L ushr 64 - n)).toInt()
        held = held ushr n; count -= n
        return value
    }
    /** How many ones come before the next zero, which is taken too; [most] when there are that many, and then nothing after them. */
    fun ones(most: Int): Int {
        var found = 0
        while (true) {
            if (count == 0) fill()
            val run = minOf(java.lang.Long.numberOfTrailingZeros(held.inv()), count, most - found)
            held = if (run == 64) 0 else held ushr run
            count -= run; found += run
            if (found == most) return found
            if (count > 0) { held = held ushr 1; count--; return found }
        }
    }
}
