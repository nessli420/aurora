package com.aurora.music.desktop.audio.decode

import com.aurora.music.playback.dsd.DsdDecimator
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/** Where the bits of a song come from: bytes of the channels in turn, the first bit on top. Places count the bytes of one channel. */
internal interface DsdSource : AutoCloseable {
    val info: StreamInfo
    val tags: AudioTags
    val bitRate: Int
    val channels: Int
    val overHttp: Boolean
    val seekable: Boolean
    /** The song. A part of a longer recording has sound around it, from [first] to [last]. */
    val start: Long
    val end: Long
    val first: Long
    val last: Long
    /** Goes to [place] or a little before it, and says where that is. */
    fun seek(place: Long): Long
    /** The bytes that follow, at most [most] for each channel, or -1 at the end. */
    fun read(target: ByteArray, offset: Int, most: Int): Int
}

/** Decimates dsd with the filter that the Android app uses, or hands its bits on for dop. */
internal class DsdDecoder(private val source: DsdSource, raw: Boolean, private val interrupt: AtomicBoolean) : SongDecoder {
    private val channels = source.channels
    private val decimator = if (raw) null else DsdDecimator(source.bitRate, channels)
    private val step = decimator?.step ?: 2
    private val reach = decimator?.reach ?: 0
    private val rate = source.bitRate / 8 / step
    private val window = ByteArray((BLOCK * step + 2 * reach) * channels)
    // the window begins at this place and holds so many bytes of each channel
    private var from = source.start - reach
    private var held = 0
    private var sourceAt = source.first
    private var exhausted = false
    private var end = source.end
    private var cursor = 0L
    private var closed = false

    override val info: StreamInfo = source.info.copy(sampleRate = rate, channels = channels, sampleFormat = SourceSampleFormat(SampleKind.INTEGER, 1),
        dsdRate = source.bitRate, dop = raw,
        // ffmpeg knows the length of a whole file better than its blocks tell
        durationMs = if (source.end == Long.MAX_VALUE || source.start == 0L && source.end == source.last) source.info.durationMs else (source.end - source.start) * 8000 / source.bitRate)
    override val tags: AudioTags get() = source.tags
    override val decoderName = if (raw) "Raw DSD" else "Aurora DSD decimator"
    override val overHttp: Boolean get() = source.overHttp
    override val positionFrames: Long get() = cursor
    override val cutFromAlbum: Boolean get() = source.start > source.first

    init {
        if (source.start > source.first) goTo(from.coerceAtLeast(source.first))
    }

    override fun read(target: DoubleArray, maxFrames: Int): Int {
        check(!closed) { "Decoder is closed" }
        require(maxFrames in 0..target.size / 2)
        val place = source.start + cursor * step
        val wanted = left(place, maxFrames)
        if (wanted <= 0) return -1
        look(place - reach, wanted * step + 2 * reach)
        // the source may have ended sooner than it said
        val frames = left(place, wanted)
        if (frames <= 0) return -1
        if (decimator != null) decimator.decimate(window, 0, frames, target) else for (frame in 0 until frames) {
            for (side in 0..1) {
                val at = frame * 2 * channels + min(side, channels - 1)
                target[frame * 2 + side] = ((window[at].toInt() and 255 shl 8) or (window[at + channels].toInt() and 255)).toDouble()
            }
        }
        cursor += frames
        return frames
    }

    override fun seekToFrame(frame: Long) {
        check(!closed) { "Decoder is closed" }
        if (interrupt.get()) throw DecoderInterruptedException()
        val target = frame.coerceAtLeast(0)
        if (!source.seekable) {
            if (target < cursor) throw DecoderException("Could not go back in ${source.info.container}")
            val dropped = DoubleArray(BLOCK * 2)
            while (cursor < target && read(dropped, min(target - cursor, BLOCK.toLong()).toInt()) >= 0) Unit
            return
        }
        val place = source.start + target * step - reach
        exhausted = false
        held = 0
        from = place
        cursor = target
        if (place < source.last) goTo(place.coerceAtLeast(source.first))
    }

    override fun close() {
        if (closed) return
        closed = true
        source.close()
    }

    private fun left(place: Long, most: Int) = min(minOf(most, BLOCK).toLong(), if (end - place >= Long.MAX_VALUE / 2) Long.MAX_VALUE else (end - place + step - 1) / step).toInt()

    private fun goTo(place: Long) {
        if (source.seekable) sourceAt = source.seek(place)
        while (sourceAt < place) if (!take(0, min(place - sourceAt, BLOCK.toLong()).toInt())) return
    }

    private fun look(place: Long, count: Int) {
        val passed = (place - from).coerceIn(0, held.toLong()).toInt()
        if (passed > 0) {
            window.copyInto(window, 0, passed * channels, held * channels)
            held -= passed
        }
        from = place
        while (held < count) {
            val at = from + held
            if (at < source.first) idle(min(source.first - at, (count - held).toLong()).toInt())
            else if (exhausted || at >= source.last) idle(count - held)
            else {
                val before = sourceAt
                if (take(held, min(source.last - at, (count - held).toLong()).toInt())) held += (sourceAt - before).toInt()
            }
        }
    }

    private fun take(at: Int, most: Int): Boolean {
        if (interrupt.get()) throw DecoderInterruptedException()
        val count = source.read(window, at * channels, most)
        if (count < 0) {
            exhausted = true
            end = min(end, sourceAt)
            return false
        }
        sourceAt += count
        return true
    }

    private fun idle(count: Int) {
        window.fill(DSD_IDLE.toByte(), held * channels, (held + count) * channels)
        held += count
    }

    private companion object {
        const val BLOCK = 1024
    }
}

/** The bits of silence: as many ones as zeros, and nothing that could be heard. */
const val DSD_IDLE = 0x69
