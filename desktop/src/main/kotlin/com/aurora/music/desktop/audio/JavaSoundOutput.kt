package com.aurora.music.desktop.audio

import com.aurora.music.desktop.linux.SleepInhibitor
import com.aurora.music.desktop.mac.MacSleepInhibitor
import com.aurora.music.desktop.platform.HostPlatform
import com.aurora.music.desktop.natives.AudioDevice
import com.aurora.music.desktop.natives.DeviceEvent
import com.aurora.music.desktop.natives.DeviceKind
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.desktop.natives.OutputStatus
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.Mixer
import javax.sound.sampled.SourceDataLine
import kotlin.math.roundToLong

/** [held] frames are kept back from the line, which can't take back what it has, so that a pause can still end them softly. */
class JavaSoundOutput(
    private val line: SourceDataLine,
    override val deviceId: String?,
    override val sampleRate: Int,
    override val id: Long = ids.incrementAndGet(),
    private val held: Int = 0,
) : AudioOutput {
    override val exclusive: Boolean get() = false
    override val encoding: OutputEncoding get() = OutputEncoding.F32

    private val lineFormat = line.format
    private val channels = lineFormat.channels
    private val inFrameBytes = channels * OutputEncoding.F32.bytesPerSample
    private val outFrameBytes = lineFormat.frameSize
    private val outSampleBytes = outFrameBytes / channels
    private val passthrough = lineFormat.encoding == AudioFormat.Encoding.PCM_FLOAT
    private val lineFrames = line.bufferSize / outFrameBytes
    private val ringFrames = lineFrames + held
    private val ring = ByteArray(ringFrames * inFrameBytes)
    private val samples = ByteBuffer.wrap(ring).order(ByteOrder.LITTLE_ENDIAN)
    private val scratch = ByteArray(lineFrames * outFrameBytes)
    private val converted = ByteBuffer.wrap(scratch).order(ByteOrder.LITTLE_ENDIAN)
    private val rampFrames = maxOf(1, sampleRate * RAMP_MS / 1000)
    private var ringAt = 0
    private var waiting = 0
    // how loud the next frame is in parts of the ramp, and where that goes
    private var rampAt = rampFrames
    private var falling = false
    private var written = 0L
    private var base = 0L
    @Volatile private var playing = false

    @Volatile
    private var closed = false

    init {
        if (held > 0) Thread(::feed, "aurora-line").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        val deadline = System.nanoTime() + timeoutMs.coerceAtLeast(0) * 1_000_000L
        val frames = length / inFrameBytes
        var accepted = 0
        while (true) {
            synchronized(this) {
                check(!closed) { "Audio output is closed." }
                val count = minOf(frames - accepted, line.available() / outFrameBytes + held - waiting)
                if (count > 0) {
                    store(bytes, offset + accepted * inFrameBytes, count)
                    written += count
                    accepted += count
                    push(waiting)
                }
            }
            if (accepted == frames || (timeoutMs >= 0 && System.nanoTime() >= deadline)) return accepted * inFrameBytes
            Thread.sleep(1)
        }
    }

    @Synchronized
    override fun resume() {
        check(!closed) { "Audio output is closed." }
        push(waiting)
        line.start()
        playing = true
    }

    @Synchronized
    override fun pause() {
        if (closed) return
        fall()
        line.stop()
        playing = false
    }

    @Synchronized
    override fun flush() {
        if (closed) return
        fall()
        line.stop()
        line.flush()
        playing = false
        waiting = 0
        rampAt = rampFrames
        written = 0
        base = line.longFramePosition
    }

    @Synchronized
    override fun status(): OutputStatus {
        check(!closed) { "Audio output is closed." }
        val played = (line.longFramePosition - base).coerceIn(0, written - waiting)
        return OutputStatus(
            framesPlayed = played,
            framesBuffered = written - played,
            underruns = null,
            playing = playing,
            deviceInvalidated = false,
            exclusive = false,
            lastError = 0,
            latencyMicros = lineFrames * 1_000_000L / sampleRate,
            positionNanos = System.nanoTime(),
            deviceBufferFrames = lineFrames,
            ringFrames = ringFrames,
        )
    }

    @Synchronized
    override fun close() {
        if (closed) return
        runCatching { fall() }
        closed = true
        runCatching { line.stop() }
        runCatching { line.flush() }
        line.close()
    }

    private fun feed() {
        while (!closed) {
            synchronized(this) { if (playing && !closed) push(waiting) }
            Thread.sleep(if (playing) FEED_MS else IDLE_MS)
        }
    }

    private fun store(bytes: ByteArray, offset: Int, frames: Int) {
        val at = (ringAt + waiting) % ringFrames
        val first = minOf(frames, ringFrames - at)
        System.arraycopy(bytes, offset, ring, at * inFrameBytes, first * inFrameBytes)
        System.arraycopy(bytes, offset + first * inFrameBytes, ring, 0, (frames - first) * inFrameBytes)
        waiting += frames
    }

    // hands the line as much of the next frames as it takes at once
    private fun push(most: Int): Int {
        var done = 0
        while (true) {
            val count = minOf(minOf(most - done, waiting, ringFrames - ringAt), minOf(line.available() / outFrameBytes, lineFrames))
            if (count <= 0) return done
            convert(count)
            line.write(scratch, 0, count * outFrameBytes)
            ringAt = (ringAt + count) % ringFrames
            waiting -= count
            done += count
        }
    }

    // what plays on falls to silence behind the frames the line already has; whatever follows rises again
    private fun fall() {
        if (held == 0 || !playing) return
        falling = true
        rampAt = rampFrames
        var left = minOf(rampFrames, waiting)
        val deadline = System.nanoTime() + (lineFrames + rampFrames) * 1_000_000_000L / sampleRate + SLACK_NANOS
        while (left > 0 && System.nanoTime() < deadline) {
            val pushed = push(left)
            left -= pushed
            if (pushed == 0) Thread.sleep(1)
        }
        while (line.longFramePosition - base < written - waiting && System.nanoTime() < deadline) Thread.sleep(1)
        falling = false
        rampAt = 0
    }

    private fun convert(frames: Int) {
        val from = ringAt * inFrameBytes
        val ramps = falling || rampAt < rampFrames
        if (passthrough && !ramps) {
            System.arraycopy(ring, from, scratch, 0, frames * inFrameBytes)
            return
        }
        val bits = outSampleBytes * 8
        val peak = (1L shl (bits - 1)) - 1
        var at = 0
        for (frame in 0 until frames) {
            val gain = if (ramps) nextGain() else 1.0
            for (channel in 0 until channels) {
                val value = samples.getFloat(from + (frame * channels + channel) * 4)
                if (passthrough) {
                    converted.putFloat(at, (value * gain).toFloat())
                    at += 4
                    continue
                }
                val sample = (value.coerceIn(-1f, 1f) * gain * peak).roundToLong()
                for (byte in 0 until outSampleBytes) scratch[at++] = (sample shr (byte * 8)).toByte()
            }
        }
    }

    private fun nextGain(): Double {
        if (falling) rampAt = maxOf(0, rampAt - 1)
        val rise = rampAt.toDouble() / rampFrames
        if (!falling && rampAt < rampFrames) rampAt++
        return rise * rise * (3 - 2 * rise)
    }

    companion object {
        private val ids = AtomicLong()
        private const val RAMP_MS = 8
        private const val FEED_MS = 5L
        private const val IDLE_MS = 50L
        private const val SLACK_NANOS = 20_000_000L
    }
}

object JavaSoundBackend : OutputBackend {
    private const val CHANNELS = 2
    private const val LEAST_LINE_MS = 80
    private const val MOST_LINE_MS = 120
    private const val LEAST_HELD_MS = 20
    private val SAMPLE_BITS = listOf(32, 24, 16)
    private val watcher = DeviceWatcher(::devices)
    private val inhibitor: (Boolean) -> Unit by lazy {
        if (HostPlatform.isMac) MacSleepInhibitor()::set else SleepInhibitor()::set
    }
    private val awake = AwakeHolds { inhibitor(it) }

    override fun devices(): List<AudioDevice> {
        val mixers = playbackMixers()
        val default = mixers.firstOrNull { it.name.startsWith("default") } ?: mixers.firstOrNull()
        return mixers.map { AudioDevice(it.name, it.description.ifBlank { it.name }, DeviceKind.UNKNOWN, it == default) }
    }

    override val exclusiveAvailable: Boolean get() = false

    override fun mixRate(deviceId: String?): Int? = null

    override fun supportsExclusive(deviceId: String?, sampleRate: Int, encoding: OutputEncoding) = false

    override fun open(deviceId: String?, exclusive: Boolean, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput {
        require(!exclusive) { "Exclusive mode is not available on this system." }
        require(encoding == OutputEncoding.F32) { "Shared output takes 32-bit float samples." }
        val mixer = deviceId?.let { id -> playbackMixers().firstOrNull { it.name == id } }?.let(AudioSystem::getMixer)
        val format = formats(sampleRate).firstOrNull { supported(mixer, it) }
            ?: throw IllegalStateException("No supported audio format at $sampleRate Hz.")
        val info = DataLine.Info(SourceDataLine::class.java, format)
        val line = (mixer?.getLine(info) ?: AudioSystem.getLine(info)) as SourceDataLine
        fun frames(ms: Int) = (sampleRate.toLong() * ms / 1000).toInt().coerceAtLeast(1)
        line.open(format, frames(lineMs(bufferMs)) * format.frameSize)
        val held = (frames(bufferMs) - line.bufferSize / format.frameSize).coerceAtLeast(frames(LEAST_HELD_MS))
        return JavaSoundOutput(line, mixer?.mixerInfo?.name, sampleRate, held = held)
    }

    // a pause takes as long as the line's part of the buffer, so most of it stays outside
    internal fun lineMs(bufferMs: Int) = minOf(bufferMs, (bufferMs / 3).coerceIn(LEAST_LINE_MS, MOST_LINE_MS))

    // a line on the system's own choice doesn't say which device that is
    override fun reportedId(deviceId: String?, exclusive: Boolean, devices: List<AudioDevice>): String? = deviceId

    override fun listen(listener: (DeviceEvent) -> Unit): AutoCloseable = watcher.listen(listener)

    override fun keepAwake(enabled: Boolean) = keepAwake(enabled, this)

    override fun keepAwake(enabled: Boolean, holder: Any) = awake.hold(holder, enabled)

    private fun formats(sampleRate: Int): List<AudioFormat> =
        listOf(AudioFormat(AudioFormat.Encoding.PCM_FLOAT, sampleRate.toFloat(), 32, CHANNELS, CHANNELS * 4, sampleRate.toFloat(), false)) +
            SAMPLE_BITS.map { AudioFormat(sampleRate.toFloat(), it, CHANNELS, true, false) }

    private fun supported(mixer: Mixer?, format: AudioFormat): Boolean {
        val info = DataLine.Info(SourceDataLine::class.java, format)
        return runCatching { mixer?.isLineSupported(info) ?: AudioSystem.isLineSupported(info) }.getOrDefault(false)
    }

    private fun playbackMixers(): List<Mixer.Info> = runCatching {
        AudioSystem.getMixerInfo().filter { info ->
            runCatching { AudioSystem.getMixer(info).sourceLineInfo.any { SourceDataLine::class.java.isAssignableFrom(it.lineClass) } }.getOrDefault(false)
        }
    }.getOrDefault(emptyList())
}
