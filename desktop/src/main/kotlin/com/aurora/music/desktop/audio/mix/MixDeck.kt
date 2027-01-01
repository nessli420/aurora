package com.aurora.music.desktop.audio.mix

import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.decode.openSong
import com.aurora.music.desktop.audio.decode.SongDecoder
import com.aurora.music.desktop.audio.decode.HttpOptions
import com.aurora.music.mix.MixClip
import com.aurora.music.playback.engine.BandlimitedResampler
import com.aurora.music.playback.engine.BiquadCoefficients
import com.aurora.music.playback.engine.PrecisionDspCoeffBuilder
import com.aurora.music.playback.engine.ResamplerQuality
import com.aurora.music.playback.engine.TimeStretcher
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToLong

// catmull-rom interpolation at an arbitrary ratio, for the pitch half of a speed and pitch change
internal class CubicResampler {
    private var buffer = DoubleArray(8192)
    private var frames = 0
    private var position = 1.0
    var step = 1.0

    fun push(samples: DoubleArray, count: Int, offset: Int = 0) {
        if ((frames + count) * 2 > buffer.size) buffer = buffer.copyOf(max(buffer.size * 2, (frames + count) * 2))
        samples.copyInto(buffer, frames * 2, offset * 2, (offset + count) * 2)
        frames += count
    }

    fun read(out: DoubleArray, offset: Int, max: Int): Int {
        var produced = 0
        while (produced < max && position + 2 < frames) {
            val i = position.toInt()
            val t = position - i
            for (c in 0..1) {
                val p0 = buffer[(i - 1) * 2 + c]; val p1 = buffer[i * 2 + c]; val p2 = buffer[(i + 1) * 2 + c]; val p3 = buffer[(i + 2) * 2 + c]
                out[(offset + produced) * 2 + c] = p1 + 0.5 * t * (p2 - p0 + t * (2 * p0 - 5 * p1 + 4 * p2 - p3 + t * (3 * (p1 - p2) + p3 - p0)))
            }
            produced++
            position += step
        }
        val drop = (position.toInt() - 2).coerceAtLeast(0)
        if (drop > 4096) {
            buffer.copyInto(buffer, 0, drop * 2, frames * 2)
            frames -= drop
            position -= drop
        }
        return produced
    }
}

private class Biquad(var c: BiquadCoefficients) {
    private val x1 = DoubleArray(2); private val x2 = DoubleArray(2); private val y1 = DoubleArray(2); private val y2 = DoubleArray(2)
    fun tick(input: Double, channel: Int): Double {
        val output = c.b0 * input + c.b1 * x1[channel] + c.b2 * x2[channel] - c.a1 * y1[channel] - c.a2 * y2[channel]
        x2[channel] = x1[channel]; x1[channel] = input; y2[channel] = y1[channel]; y1[channel] = output
        return output
    }
}

/** One clip's audio from its source to the mix bus, at the output rate. The thread that renders it is the one that closes it. */
internal class MixDeck private constructor(clip: MixClip, private val decoder: SongDecoder, private val outputRate: Int, startOffsetSec: Double,
    quality: ResamplerQuality) : AutoCloseable {
    var clip: MixClip = clip
        set(value) { field = value; configure() }
    private val rate = decoder.info.sampleRate
    /** how far the stereo of a surround file can go over the peak of its channels. */
    val rise: Double = decoder.info.downmix?.rise ?: 1.0
    // resampled before it is stretched: the search in a hi-res file costs more than a core can give
    private val resampler = if (rate == outputRate) null else BandlimitedResampler(rate, outputRate, quality = quality)
    private val stretcher = TimeStretcher(outputRate)
    private val cubic = CubicResampler()
    private val block = DoubleArray(BLOCK * 2)
    private val source = DoubleArray(BLOCK * 2)
    private val stretched = DoubleArray(stretcher.hopFrames * 2)
    private var decoded = 0
    private var queued = 0
    private var sourceFrames = 0L
    /** its source has ended for good, so a later cue-out needs a new deck. */
    var spent = false; private set
    private val endFrame: Long get() = (clip.cueOutSec * rate).toLong()
    private val bass = Biquad(BiquadCoefficients.IDENTITY)
    private val mid = Biquad(BiquadCoefficients.IDENTITY)
    private val treble = Biquad(BiquadCoefficients.IDENTITY)
    private var preamp = 1.0
    private var leftGain = 1.0
    private var rightGain = 1.0
    var bassCutDb = 0f
        set(value) { if (field != value) { field = value; configure() } }
    private var modeKey = Pair(1.0, 1.0)

    init {
        val start = clip.cueInSec + startOffsetSec * clip.speed
        sourceFrames = (start * rate).roundToLong()
        if (sourceFrames > 0) decoder.seekToFrame(sourceFrames)
        configure()
    }

    private fun configure() {
        val c = clip
        bass.c = PrecisionDspCoeffBuilder.band(1, 150.0, (c.bassDb + bassCutDb).toDouble(), 0.7, outputRate)
        mid.c = PrecisionDspCoeffBuilder.band(0, 1200.0, c.midDb.toDouble(), 0.7, outputRate)
        treble.c = PrecisionDspCoeffBuilder.band(2, 6000.0, c.trebleDb.toDouble(), 0.7, outputRate)
        preamp = 10.0.pow(-max(0f, max(c.bassDb, max(c.midDb, c.trebleDb))) / 20.0)
        leftGain = if (c.pan > 0) 1.0 - c.pan else 1.0
        rightGain = if (c.pan < 0) 1.0 + c.pan else 1.0
        val pitch = 2.0.pow(c.pitchSemitones / 12.0)
        val speed = c.speed.toDouble()
        modeKey = speed to pitch
        stretcher.tempo = speed / pitch
        cubic.step = pitch
    }

    private val plain: Boolean get() = abs(modeKey.first - 1.0) < 1e-6 && abs(modeKey.second - 1.0) < 1e-6

    // frames of the file up to the clip's cue-out, or -1 once there is nothing more
    private fun decode(frames: Int): Int {
        val allowed = minOf(endFrame - sourceFrames, frames.toLong(), BLOCK.toLong()).toInt()
        val count = if (allowed > 0) decoder.read(block, allowed) else -1
        if (count > 0) sourceFrames += count
        return count
    }

    // the same at the output rate
    private fun read(out: DoubleArray, offset: Int, frames: Int): Int {
        val resampler = resampler ?: return decode(frames).also { if (it > 0) block.copyInto(out, offset * 2, 0, it * 2) }
        while (true) {
            val count = resampler.readOutput(out, offset, frames)
            if (count > 0) return count
            if (resampler.isEnded) return -1
            if (queued == decoded) {
                queued = 0
                decoded = decode(BLOCK).coerceAtLeast(0)
                if (decoded == 0) { resampler.queueEndOfInput(); spent = true; continue }
            }
            queued += resampler.queueInput(block, queued, decoded - queued)
        }
    }

    /** Fills out with the next frames of the clip, already equalised and panned, and with silence once it has ended. */
    fun render(out: DoubleArray, frames: Int) {
        var produced = 0
        while (produced < frames) {
            if (plain) {
                val count = read(out, produced, frames - produced)
                if (count < 0) break
                produced += count
                continue
            }
            produced += cubic.read(out, produced, frames - produced)
            if (produced >= frames) break
            val made = stretcher.step(stretched, 0)
            if (made > 0) { cubic.push(stretched, made); continue }
            if (stretcher.isEnded) break
            val count = read(source, 0, BLOCK)
            if (count < 0) { stretcher.finish(); spent = true } else stretcher.push(source, count)
        }
        for (i in produced until frames) { out[i * 2] = 0.0; out[i * 2 + 1] = 0.0 }
        for (i in 0 until produced) {
            var left = out[i * 2] * preamp
            var right = out[i * 2 + 1] * preamp
            left = treble.tick(mid.tick(bass.tick(left, 0), 0), 0) * leftGain
            right = treble.tick(mid.tick(bass.tick(right, 1), 1), 1) * rightGain
            out[i * 2] = left.coerceIn(-CEILING, CEILING)
            out[i * 2 + 1] = right.coerceIn(-CEILING, CEILING)
        }
    }

    override fun close() {
        runCatching { decoder.close() }
    }

    companion object {
        private const val BLOCK = 4096
        private val CEILING = 10.0.pow(-0.5 / 20.0)

        /** Blocks while a stream connects and while the deck reads from it, until [interrupt] is set. */
        fun open(clip: MixClip, stream: ResolvedStream, outputRate: Int, startOffsetSec: Double, interrupt: AtomicBoolean = AtomicBoolean(),
            quality: ResamplerQuality = ResamplerQuality.HIGH): MixDeck {
            val decoder = openSong(stream.url, HttpOptions(stream.headers, stream.userAgent), interrupt)
            return try { MixDeck(clip, decoder, outputRate, startOffsetSec, quality) } catch (e: Throwable) { decoder.close(); throw e }
        }
    }
}
