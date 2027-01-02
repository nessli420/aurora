package com.aurora.music.playback.proof

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** the checker's end of a tap. */
interface ProofReader {
    /** copies as many whole records as fit to the start of [into] and returns their bytes. */
    fun read(into: ByteBuffer): Int

    /** whether something other than samples got lost since the last call, so that nothing before it counts. */
    fun takeBroken(): Boolean

    /** the stream is gone; what is left can still be read. */
    val closed: Boolean
}

/** records from one thread to another. Neither waits, and what does not fit is left out. Create it on the reading side, which clears its memory. */
class ProofRing(bytes: Int) : ProofReader {
    private val size = (maxOf(bytes, 2 * ProofHeader.LARGEST) + 7) / 8 * 8
    private val data = ByteArray(size).apply { fill(0) }
    private val view = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    private val written = AtomicLong()
    private val taken = AtomicLong()
    private val broken = AtomicBoolean()
    // of the writing thread
    private var end = 0L
    // where the frames end that did not fit, -1 after some that did
    private var missedTo = -1L
    private var missedEpoch = 0
    private var missedSong = 0
    @Volatile override var closed = false
        private set

    fun close() { closed = true }

    /** little-endian samples of [source] from [at] on. */
    fun push(source: ByteBuffer, at: Int, frames: Int, encoding: ProofEncoding, channels: Int, epoch: Int, song: Int, frame: Long, flags: Int = 0) =
        parts(frames, encoding, channels, flags) { done, count, marks ->
            val bytes = count * channels * encoding.bytes
            if (!fits(bytes)) miss(frame + done, count, epoch, song, marks, encoding, channels)
            else {
                val offset = ((end + ProofHeader.SIZE) % size).toInt()
                val first = minOf(bytes, size - offset)
                val position = source.position()
                source.position(at + done * channels * encoding.bytes)
                source.get(data, offset, first)
                if (bytes > first) source.get(data, 0, bytes - first)
                source.position(position)
                commit(bytes, encoding, channels, marks, count, epoch, song, frame + done)
            }
        }

    /** interleaved [samples] with a full scale of 1, kept as int32 where they have such values. */
    fun push(samples: DoubleArray, frames: Int, channels: Int, epoch: Int, song: Int, frame: Long, flags: Int = 0) =
        parts(frames, ProofEncoding.S32, channels, flags) { done, count, marks ->
            val bytes = count * channels * 4
            if (!fits(bytes)) miss(frame + done, count, epoch, song, marks, ProofEncoding.S32, channels)
            else {
                val whole = pack(samples, done * channels, count * channels)
                // one value between the steps is enough, as such a song is not compared at all
                if (!whole) fill(count * channels, Float.NaN.toRawBits())
                commit(bytes, if (whole) ProofEncoding.S32 else ProofEncoding.F32, channels, marks, count, epoch, song, frame + done)
            }
        }

    /** frames without their samples. */
    fun note(frame: Long, frames: Int, epoch: Int, song: Int, flags: Int, encoding: ProofEncoding = ProofEncoding.S32, channels: Int = 2) {
        if (size - (end - taken.get()) < ProofHeader.SIZE) broken.set(true)
        else commit(0, encoding, channels, flags, frames, epoch, song, frame)
    }

    // one note is enough for blocks in a row, so that they don't use up the room for notes
    private fun miss(frame: Long, frames: Int, epoch: Int, song: Int, flags: Int, encoding: ProofEncoding, channels: Int) {
        if (flags != 0 || frame != missedTo || epoch != missedEpoch || song != missedSong) note(frame, frames, epoch, song, flags, encoding, channels)
        // a mark does not make the checker drop older samples, so the next block has to
        missedTo = if (flags and ProofFlags.LEFT_OUT != 0) -1 else frame + frames
        missedEpoch = epoch
        missedSong = song
    }

    override fun takeBroken(): Boolean = broken.getAndSet(false)

    override fun read(into: ByteBuffer): Int {
        into.clear()
        var at = taken.get()
        val limit = written.get()
        while (at != limit) {
            val offset = (at % size).toInt()
            val length = ProofHeader.padded(view.getInt(offset))
            if (length > into.remaining()) break
            val first = minOf(length, size - offset)
            into.put(data, offset, first)
            into.put(data, 0, length - first)
            at += length
        }
        taken.lazySet(at)
        return into.position()
    }

    private inline fun parts(frames: Int, encoding: ProofEncoding, channels: Int, flags: Int, part: (done: Int, count: Int, flags: Int) -> Unit) {
        val most = (ProofHeader.LARGEST - ProofHeader.SIZE) / (channels * encoding.bytes)
        var done = 0
        while (done < frames) {
            val count = minOf(frames - done, most)
            part(done, count, if (done == 0) flags else flags and (ProofFlags.LOST or ProofFlags.LEFT_OUT))
            done += count
        }
    }

    private fun fits(bytes: Int) = size - (end - taken.get()) >= ProofHeader.padded(bytes) + NOTES

    private fun pack(samples: DoubleArray, from: Int, count: Int): Boolean {
        var at = ((end + ProofHeader.SIZE) % size).toInt()
        for (i in from until from + count) {
            val value = samples[i] * FULL_SCALE
            val whole = value.toInt()
            if (whole.toDouble() != value) return false
            view.putInt(at, whole)
            at += 4
            if (at == size) at = 0
        }
        return true
    }

    private fun fill(count: Int, value: Int) {
        var at = ((end + ProofHeader.SIZE) % size).toInt()
        repeat(count) {
            view.putInt(at, value)
            at += 4
            if (at == size) at = 0
        }
    }

    private fun commit(bytes: Int, encoding: ProofEncoding, channels: Int, flags: Int, frames: Int, epoch: Int, song: Int, frame: Long) {
        fun at(field: Int) = ((end + field) % size).toInt()
        view.putInt(at(0), bytes)
        view.putShort(at(4), encoding.ordinal.toShort())
        view.putShort(at(6), channels.toShort())
        view.putInt(at(8), flags)
        view.putInt(at(12), frames)
        view.putInt(at(16), epoch)
        view.putInt(at(20), song)
        view.putLong(at(24), frame)
        for (i in ProofHeader.SIZE + bytes until ProofHeader.padded(bytes)) data[at(i)] = 0
        if (bytes > 0) missedTo = -1
        end += ProofHeader.padded(bytes)
        written.lazySet(end)
    }

    companion object {
        /** kept free of samples, for what may not get lost. */
        const val NOTES = 4096
    }
}
