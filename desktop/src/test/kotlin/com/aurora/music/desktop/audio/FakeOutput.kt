package com.aurora.music.desktop.audio

import com.aurora.music.desktop.natives.AudioDevice
import com.aurora.music.desktop.natives.DeviceEvent
import com.aurora.music.desktop.natives.DeviceKind
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.desktop.natives.OutputStatus
import com.aurora.music.desktop.natives.WasapiException
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal class FakeBackend(
    var devices: List<AudioDevice> = listOf(AudioDevice("speakers", "Speakers", DeviceKind.SPEAKERS, true)),
    @Volatile var mixRate: Int = 48_000,
    private val exclusive: Set<Pair<Int, OutputEncoding>> = emptySet(),
    private val speed: Double = Double.POSITIVE_INFINITY,
    private val ringFrames: Int = 8_192,
    @Volatile var refuseExclusive: Boolean = false,
    private val tailFrames: Int = 0,
    // the rates at which it takes dop, and how
    private val dop: Map<Int, OutputEncoding> = emptyMap(),
) : OutputBackend {
    val opened = CopyOnWriteArrayList<FakeOutput>()
    @Volatile var hardware: HardwareVolume? = null
    @Volatile var stuck = false
    @Volatile var refuseDop = false
    val awake = CopyOnWriteArrayList<Boolean>()
    val probes = AtomicInteger()
    val listings = AtomicInteger()
    val refusals = AtomicInteger()
    private val listeners = CopyOnWriteArrayList<(DeviceEvent) -> Unit>()
    private val ids = AtomicLong()

    val last: FakeOutput get() = opened.last()

    override fun devices() = devices.also { listings.incrementAndGet() }
    override fun mixRate(deviceId: String?) = mixRate.also { probes.incrementAndGet() }
    override fun supportsExclusive(deviceId: String?, sampleRate: Int, encoding: OutputEncoding) =
        ((sampleRate to encoding) in exclusive).also { probes.incrementAndGet() }

    override fun open(deviceId: String?, exclusive: Boolean, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput {
        if (exclusive && refuseExclusive) throw WasapiException(WasapiException.DEVICE_IN_USE).also { refusals.incrementAndGet() }
        val resolved = deviceId ?: devices.firstOrNull { it.isDefault }?.id
        return FakeOutput(ids.incrementAndGet(), resolved, exclusive, sampleRate, encoding, ringFrames, speed, bufferMs, tailFrames).also { it.stuck = stuck; opened += it }
    }

    override fun dopEncoding(deviceId: String?, sampleRate: Int) = dop[sampleRate]

    override fun openDop(deviceId: String?, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput {
        if (refuseDop) throw WasapiException(0x88890008.toInt())
        val resolved = deviceId ?: devices.firstOrNull { it.isDefault }?.id
        return FakeOutput(ids.incrementAndGet(), resolved, true, sampleRate, encoding, ringFrames, speed, bufferMs, dop = true).also { opened += it }
    }

    override fun listen(listener: (DeviceEvent) -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    override fun keepAwake(enabled: Boolean) {
        awake += enabled
    }

    override fun hardwareVolume(deviceId: String) = hardware

    fun fire(event: DeviceEvent) {
        // the engine starts to listen on a thread of its own
        eventually { listeners.isNotEmpty() }
        listeners.forEach { it(event) }
    }
}

internal class FakeOutput(
    override val id: Long,
    override val deviceId: String?,
    override val exclusive: Boolean,
    override val sampleRate: Int,
    override val encoding: OutputEncoding,
    ringFrames: Int,
    private val speed: Double,
    val bufferMs: Int,
    // what the device still plays when it is told to stop
    private val tailFrames: Int = 0,
    override val dop: Boolean = false,
) : AudioOutput {
    private val frameBytes = encoding.bytesPerSample * 2
    private val ring = ByteArray(ringFrames * frameBytes)
    private val heard = ByteArrayOutputStream()
    private var read = 0
    private var buffered = 0
    private var played = 0L
    private var playing = false
    private var clock = 0L
    // a stream of dop goes on with dsd silence in a pause and when it runs dry
    private var started = false
    private var marker = 0x05
    private val written = ByteArrayOutputStream()
    @Volatile var closed = false; private set
    @Volatile var invalidated = false
    @Volatile var stuck = false
    @Volatile var underruns = 0L
    // like wasapi, which also counts the silence after the last sample
    @Volatile var countsTheEnd = false
    @Volatile var resumeFailure = 0
    @Volatile var flushes = 0; private set
    @Volatile var looks = 0; private set

    override fun write(bytes: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        if (invalidated) throw WasapiException(WasapiException.DEVICE_INVALIDATED)
        check(!closed)
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        var accepted = 0
        while (true) {
            synchronized(this) {
                advance()
                val count = minOf(length - accepted, ring.size - buffered)
                for (i in 0 until count) ring[(read + buffered + i) % ring.size] = bytes[offset + accepted + i]
                if (dop) written.write(bytes, offset + accepted, count)
                buffered += count
                accepted += count
            }
            if (accepted == length || System.nanoTime() >= deadline) return accepted
            Thread.sleep(1)
        }
    }

    @Synchronized
    override fun resume() {
        if (resumeFailure != 0) throw WasapiException(resumeFailure)
        advance()
        playing = true
        started = true
        clock = System.nanoTime()
    }

    @Synchronized
    override fun pause() {
        advance()
        playOut()
        playing = false
    }

    @Synchronized
    override fun flush() {
        playOut()
        playing = false
        read = 0
        buffered = 0
        played = 0
        flushes++
    }

    @Synchronized
    override fun status(): OutputStatus {
        looks++
        advance()
        if (countsTheEnd && playing && played > 0 && buffered == 0) underruns++
        return OutputStatus(played, (buffered / frameBytes).toLong(), underruns, playing, invalidated, exclusive, 0, 0,
            System.nanoTime(), 480, ring.size / frameBytes)
    }

    @Synchronized
    override fun close() {
        playOut()
        playing = false
        closed = true
    }

    @Synchronized
    fun heardBytes(): ByteArray = heard.toByteArray()

    /** All that dop was handed, also what a jump threw away. */
    @Synchronized
    fun writtenBytes(): ByteArray = written.toByteArray()

    fun heardFrames(): Long = synchronized(this) { heard.size() / frameBytes.toLong() }

    fun heardFloats(): FloatArray {
        val buffer = ByteBuffer.wrap(heardBytes()).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(buffer.remaining() / 4) { buffer.getFloat() }
    }

    fun heardInts(): IntArray {
        val buffer = ByteBuffer.wrap(heardBytes()).order(ByteOrder.LITTLE_ENDIAN)
        return IntArray(buffer.remaining() / 4) { buffer.getInt() }
    }

    private fun advance() {
        if (dop) return advanceDop()
        if (!playing || stuck) return
        val now = System.nanoTime()
        val frames = if (speed.isInfinite()) buffered / frameBytes
            else minOf(buffered / frameBytes.toLong(), ((now - clock) * sampleRate * speed / 1e9).toLong()).toInt()
        if (frames <= 0) return
        clock = if (speed.isInfinite() || frames == buffered / frameBytes) now else clock + (frames * 1e9 / sampleRate / speed).toLong()
        play(frames)
    }

    private fun advanceDop() {
        if (!started || closed) return
        val now = System.nanoTime()
        val waiting = if (playing) buffered / frameBytes else 0
        val due = if (speed.isInfinite()) waiting + 3 else ((now - clock) * sampleRate * speed / 1e9).toInt()
        clock = now
        val idle = byteArrayOf(0, 0x69, 0x69, 0).takeLast(encoding.bytesPerSample)
        val bytes = ByteArray(due.coerceAtLeast(0) * frameBytes) { idle[it % idle.size] }
        val count = minOf(due, waiting)
        for (i in 0 until count * frameBytes) bytes[i] = ring[(read + i) % ring.size]
        for (at in bytes.indices step frameBytes) {
            bytes[at + frameBytes / 2 - 1] = marker.toByte()
            bytes[at + frameBytes - 1] = marker.toByte()
            marker = marker xor 0xff
        }
        heard.write(bytes)
        read = (read + count * frameBytes) % ring.size
        buffered -= count * frameBytes
        played += count
    }

    private fun playOut() {
        if (playing && !stuck && tailFrames > 0) play(minOf(buffered / frameBytes, tailFrames))
    }

    private fun play(frames: Int) {
        val count = frames * frameBytes
        for (i in 0 until count) heard.write(ring[(read + i) % ring.size].toInt())
        read = (read + count) % ring.size
        buffered -= count
        played += frames
    }
}
