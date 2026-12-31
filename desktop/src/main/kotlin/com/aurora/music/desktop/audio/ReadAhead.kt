package com.aurora.music.desktop.audio

import com.aurora.music.desktop.audio.decode.DecoderInterruptedException
import com.aurora.music.desktop.audio.decode.FfmpegDecoder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.min

/** Decodes a song ahead into a bounded buffer on a thread of its own, so a slow disk or server never holds the audio thread up. */
internal class ReadAhead(private val decoder: FfmpegDecoder, rate: Int, private val interrupt: AtomicBoolean, private val readers: Executor) {
    private val size = min(rate * BUFFER_SECONDS, MOST_FRAMES)
    // what was taken last stays a little, for a pause that goes back to what was heard
    private val history = min(rate, size / 4)
    private val chunk = DoubleArray(DECODE_FRAMES * 2)
    private val titles = ConcurrentLinkedQueue<Title>()
    private var lastTitle: String? = null
    // held by whoever uses the decoder
    private val gate = ReentrantLock()
    private val reading = AtomicBoolean()
    @Volatile private var reader: Thread? = null
    @Volatile private var resting = false
    @Volatile private var halting = false
    @Volatile private var closing = false
    private var closed = false
    @Volatile private var ring: DoubleArray? = null
    @Volatile private var origin = decoder.positionFrames
    @Volatile private var written = 0L
    @Volatile private var kept = 0L
    @Volatile private var ended = false
    @Volatile private var failure: Exception? = null
    @Volatile private var readSince = 0L
    private var taken = 0L

    val positionFrames: Long get() = origin + taken

    var streamTitle: String? = null
        get() {
            while (true) {
                val next = titles.peek()?.takeIf { it.frame <= taken } ?: return field
                field = next.text
                titles.poll()
            }
        }
        private set

    fun start() {
        if (closing || ended || !reading.compareAndSet(false, true)) return
        try { readers.execute(::run) } catch (e: RuntimeException) {
            reading.set(false)
            throw e
        }
    }

    /** The next frames, 0 while there are none yet, or -1 at the end. Never waits. */
    fun read(target: DoubleArray, max: Int): Int {
        val over = ended
        val available = written - taken
        val source = ring
        if (available > 0 && source != null) {
            val count = min(available, max.toLong()).toInt()
            val at = (taken % size).toInt()
            val first = min(count, size - at)
            System.arraycopy(source, at * 2, target, 0, first * 2)
            System.arraycopy(source, 0, target, first * 2, (count - first) * 2)
            taken += count
            if (taken - history > kept) kept = taken - history
            if (resting && room() >= size / 4) LockSupport.unpark(reader)
            return count
        }
        if (!over) return 0
        failure?.let { throw it }
        return -1
    }

    /** Goes to [frame] if that is in the buffer. */
    fun skipTo(frame: Long): Boolean {
        val at = frame - origin
        if (at < kept || at > written) return false
        taken = at
        return true
    }

    /** Runs [move] with the decoder at rest, and starts over from where that leaves it. */
    fun <T> moved(move: () -> T): T {
        halting = true
        LockSupport.unpark(reader)
        while (!gate.tryLock(10, TimeUnit.MILLISECONDS)) {
            if (!stuck(STUCK_NANOS)) continue
            interrupt.set(true)
            throw DecoderInterruptedException()
        }
        try {
            return move()
        } finally {
            origin = decoder.positionFrames
            taken = 0
            kept = 0
            written = 0
            ended = false
            failure = null
            titles.clear()
            halting = false
            gate.unlock()
            tidy()
        }
    }

    fun interruptIfStuck(limitNanos: Long) {
        if (stuck(limitNanos)) interrupt.set(true)
    }

    fun close() {
        closing = true
        interrupt.set(true)
        LockSupport.unpark(reader)
        // the file is free when this returns, unless a server holds the reader up
        if (gate.tryLock(CLOSE_MS, TimeUnit.MILLISECONDS)) try { shut() } finally { gate.unlock() }
    }

    private fun run() {
        gate.lock()
        try {
            reader = Thread.currentThread()
            val target = ring ?: DoubleArray(size * 2).also { ring = it }
            while (!halting && !closing) {
                if (room() < DECODE_FRAMES) rest() else if (!decode(target)) break
            }
        } finally {
            reader = null
            reading.set(false)
            gate.unlock()
            tidy()
        }
    }

    private fun rest() {
        resting = true
        if (room() < DECODE_FRAMES) LockSupport.parkNanos(this, REST_NANOS)
        resting = false
    }

    private fun decode(target: DoubleArray): Boolean {
        readSince = System.nanoTime()
        val count = try {
            decoder.read(chunk, DECODE_FRAMES)
        } catch (e: Throwable) {
            failure = e as? Exception ?: IllegalStateException(e)
            -1
        } finally {
            readSince = 0
        }
        if (count < 0) {
            ended = true
            return false
        }
        // a seek only tells with the first sound where it really landed
        if (written == 0L) origin = decoder.positionFrames - count
        val at = (written % size).toInt()
        val first = min(count, size - at)
        System.arraycopy(chunk, 0, target, at * 2, first * 2)
        System.arraycopy(chunk, first * 2, target, 0, (count - first) * 2)
        decoder.streamTitle?.takeIf { it != lastTitle }?.let {
            lastTitle = it
            titles += Title(written, it)
        }
        written += count
        return true
    }

    private fun room() = size - (written - kept)

    private fun stuck(limitNanos: Long): Boolean {
        val since = readSince
        return since != 0L && System.nanoTime() - since > limitNanos
    }

    private fun tidy() {
        if (closing && gate.tryLock()) try { shut() } finally { gate.unlock() }
    }

    private fun shut() {
        if (closed) return
        closed = true
        decoder.close()
    }

    private class Title(val frame: Long, val text: String)

    private companion object {
        const val BUFFER_SECONDS = 4
        const val MOST_FRAMES = 480_000
        const val REST_NANOS = 1_000_000_000L
        const val STUCK_NANOS = 300_000_000L
        const val CLOSE_MS = 50L
    }
}
