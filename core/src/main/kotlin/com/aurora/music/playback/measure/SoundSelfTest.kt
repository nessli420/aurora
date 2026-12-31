package com.aurora.music.playback.measure

import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.chain.PcmOutputEncoder
import com.aurora.music.playback.chain.holds
import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.AudioStreamFormat
import com.aurora.music.playback.engine.ChannelLayout
import com.aurora.music.playback.engine.OutputDither
import com.aurora.music.playback.engine.OutputDitherMode
import com.aurora.music.playback.engine.PcmBoundary
import com.aurora.music.playback.engine.PcmEncoding
import com.aurora.music.playback.engine.SamplePrecision
import com.aurora.music.playback.measure.AudioMeasure.FRAMES
import com.aurora.music.playback.measure.AudioMeasure.db
import com.aurora.music.playback.measure.AudioMeasure.ratio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** A number, or why there is none. */
sealed interface Measured<out T> {
    data class Value<T>(val value: T) : Measured<T>
    data class Missing(val why: LeftOut) : Measured<Nothing>
}

val <T> Measured<T>.orNull: T? get() = (this as? Measured.Value)?.value

/** In dB against the same side at 1 kHz. A side that is silent has no curve. */
class SoundResponse(val frequencies: DoubleArray, val left: DoubleArray?, val right: DoubleArray?) {
    private val all = listOfNotNull(left, right)
    val lowestDb: Double = all.minOf { it.min() }
    val highestDb: Double = all.maxOf { it.max() }
    /** both sides sound the same. */
    val alike: Boolean = left != null && right != null && left.indices.all { abs(left[it] - right[it]) < .05 }
}

class SoundGain(val leftDb: Double, val rightDb: Double)
/** noise and distortion between 20 Hz and 20 kHz against a 1 kHz tone, of the worse side. [distortionDb] is without the noise, null where only noise is left. */
class SoundTone(val levelDb: Double, val residueDb: Double, val distortionDb: Double?)
/** of the worse side between 20 Hz and 20 kHz, and the same weighted by what an ear hears. */
class SoundNoise(val rmsDb: Double, val heardDb: Double) { val silent: Boolean get() = rmsDb <= AudioMeasure.FLOOR_DB }
/** behind the volume of now, and at full volume, which nobody knows for settings that follow the volume. */
class SoundPeak(val db: Double, val fullDb: Double?) {
    val over: Boolean get() = db > 0
    val overAtFull: Boolean get() = fullDb != null && fullDb > 0
}
/** going [down], what is left of tones the new rate can't hold, otherwise of the mirror images above the old one. */
class SoundRate(val down: Boolean, val leftDb: Double)
enum class SoundChange { RATE, EFFECTS, VOLUME, DEPTH }
class SoundExact(val same: Boolean, val changes: List<SoundChange>)

class SoundTestResult(
    val setup: SoundTestSetup,
    val response: Measured<SoundResponse>,
    /** at 1 kHz and full volume. */
    val gain: Measured<SoundGain>,
    val loudTone: Measured<SoundTone>,
    val quietTone: Measured<SoundTone>,
    val noise: Measured<SoundNoise>,
    val peak: Measured<SoundPeak>,
    val rate: Measured<SoundRate>,
    val exact: Measured<SoundExact>,
    val delayMs: Double,
    /** the share of the playing time this device works on the sound. */
    val load: Double,
    val seconds: Double,
)

/** Plays test sounds through the sound settings, into numbers instead of an output. What plays meanwhile has its own chain. */
object SoundSelfTest {
    const val LIMIT_SECONDS = 10.0

    /** Stops soon after it is cancelled. Throws an [IllegalStateException] when the settings can't be prepared. */
    suspend fun run(setup: SoundTestSetup, limitSeconds: Double = LIMIT_SECONDS, onProgress: (Float) -> Unit = {}): SoundTestResult =
        withContext(Dispatchers.Default) {
            val context = currentCoroutineContext()
            SoundTestRun(setup, limitSeconds, { context.ensureActive() }, onProgress).result()
        }
}

private class SoundTestRun(private val setup: SoundTestSetup, private val limit: Double, private val alive: () -> Unit, private val onProgress: (Float) -> Unit) {
    private val from = setup.sourceRate
    private val to = setup.outputRate
    private val top = minOf(20_000.0, minOf(from, to) * 20_000.0 / 44_100)
    private val effects = setup.effects()
    private val volume = setup.volume.takeIf { it > 0 } ?: 1.0
    private val rounds = setup.sixteenBit && !PcmEncoding.SIGNED_16_LE.holds(setup.sourcePrecision)
    private val chain = ChainRender(setup.sound, from, to, setup.impulse, setup.policy, setup.encoding, if (rounds) SamplePrecision.PCM_SIGNED_16 else setup.sourcePrecision, {
        reverbSettings = setup.reverb
        setRackImpulses(setup.impulses)
        relativeVolume = setup.listening.gain; volumeFraction = setup.listening.fraction; fullScaleDb = setup.listening.fullScaleDb
    }, alive)
    private var started = 0L
    private var pace = 0.0
    private var done = 0f
    private var held = 0.0
    // the power of the noise on each side, and how loud the last tone was before the volume
    private val floors = DoubleArray(2)
    private var reachedDb = 0.0

    private fun <T> step(seconds: Double, share: Float, why: LeftOut? = null, measure: () -> Measured<T>): Measured<T> {
        alive()
        val from = System.nanoTime(); val spent = (from - started) / 1e9
        val result = when {
            why != null -> Measured.Missing(why)
            spent + seconds * pace > limit -> Measured.Missing(LeftOut.NO_TIME)
            // the next step is judged by what this one took with all its sums
            else -> measure().also { pace = (System.nanoTime() - from) / 1e9 / seconds }
        }
        done += share; onProgress(done.coerceAtMost(1f))
        return result
    }

    private fun reason(vararg reasons: LeftOut) = reasons.firstOrNull { it in effects }

    fun result(): SoundTestResult {
        chain.open()
        started = System.nanoTime()
        val crowd = setup.reverb.enabled && setup.reverb.concertPrefs.enabled && setup.reverb.concertPrefs.crowd > 0
        var noise = step(1.0, .12f) { noise() }
        held = chain.heldSeconds
        if (crowd) noise = Measured.Missing(LeftOut.ADDS_SOUND) else reason(LeftOut.SYSTEM_EFFECTS)?.let { noise = Measured.Missing(it) }
        val exact = step(.25, .03f, reason(LeftOut.SYSTEM_EFFECTS) ?: LeftOut.REPLAY_GAIN.takeIf { setup.sound.level.mode != 0 } ?: LeftOut.SILENT.takeIf { setup.volume <= 0 }) { exact() }
        val curve = reason(LeftOut.SYSTEM_EFFECTS, LeftOut.FOLLOWS_LEVEL, LeftOut.ADDS_SOUND, LeftOut.MOVES, LeftOut.RINGS, LeftOut.FOLLOWS_VOLUME, LeftOut.MIXES_SIDES)
        val both = step(2 * (1 + held), .25f, curve) { response() }
        val peak = step(LOUD_SECONDS * 2 * if (LeftOut.FOLLOWS_LEVEL in effects) 3 else 2, .25f, reason(LeftOut.SYSTEM_EFFECTS)) { peak() }
        var load = chain.load
        val tones = reason(LeftOut.SYSTEM_EFFECTS, LeftOut.FOLLOWS_LEVEL, LeftOut.ADDS_SOUND, LeftOut.MOVES, LeftOut.RINGS)
        val quiet = step(TONE_SETTLES + FRAMES / to.toDouble(), .12f, tones) { tone(-20.0) }
        val quietGain = reachedDb + 20
        val loud = step(TONE_SETTLES + FRAMES / to.toDouble(), .12f, tones) { tone(-1.0) }
        if (tones == null) load = minOf(load, chain.load)
        val rate = step(1.0, .11f, LeftOut.SAME_RATE.takeIf { from == to }) { rate() }
        // a curve that depends on the level would only be true for one level
        val gain = both.orNull?.second
        val bends = gain != null && quiet.orNull != null && abs(quietGain - max(gain.leftDb, gain.rightDb)) > .2
        fun <T> level(value: Measured<T>) = if (bends) Measured.Missing(LeftOut.FOLLOWS_LEVEL) else value
        return SoundTestResult(setup, level(both.map { it.first }), level(both.map { it.second }), loud, quiet, noise, peak, rate, exact,
            held * 1000, load, (System.nanoTime() - started) / 1e9)
    }

    private fun <T, R> Measured<T>.map(change: (T) -> R): Measured<R> = when (this) {
        is Measured.Value -> Measured.Value(change(value))
        is Measured.Missing -> this
    }

    private fun play(input: DoubleArray): DoubleArray = chain.render(input, tail = false)

    /** the last steps of the players: the volume, then the format of the output. */
    private fun delivered(samples: DoubleArray): DoubleArray = written(samples, setup.encoding, to, volume,
        if (chain.needsQuantization(volume)) setup.policy.ditherMode(setup.encoding) else OutputDitherMode.OFF)

    /** the 16-bit path of android rounds a song with more digits before the effects too. */
    private fun arrived(samples: DoubleArray): DoubleArray = if (!rounds) samples
        else written(samples, PcmEncoding.SIGNED_16_LE, from, 1.0, setup.policy.ditherMode(PcmEncoding.SIGNED_16_LE), keepsWhole = true, seed = OutputDither.EARLIER)

    private fun written(samples: DoubleArray, encoding: PcmEncoding, rate: Int, volume: Double, mode: OutputDitherMode, keepsWhole: Boolean = false, seed: Int = OutputDither.LAST): DoubleArray {
        val width = encoding.bytesPerSample
        val encoder = PcmOutputEncoder(seed); val bytes = ByteArray(BLOCK * 2 * width); val block = AudioBlock(AudioStreamFormat(rate, ChannelLayout.STEREO), BLOCK)
        val result = DoubleArray(samples.size)
        for (start in samples.indices step BLOCK * 2) {
            alive()
            val count = minOf(BLOCK * 2, samples.size - start)
            block.begin(count / 2)
            for (i in 0 until count) block.samples[i] = samples[start + i] * volume
            val whole = keepsWhole && (0 until count).all { val step = block.samples[it] * 32_768; step == round(step) }
            val size = encoder.encode(block, encoding, width, if (whole) OutputDitherMode.OFF else mode, bytes)
            PcmBoundary.decode(ByteBuffer.wrap(bytes, 0, size), encoding, block)
            block.samples.copyInto(result, start, 0, count)
        }
        return result
    }

    private fun side(stereo: DoubleArray, side: Int, first: Int, frames: Int) = DoubleArray(frames) { stereo.getOrElse((first + it) * 2 + side) { 0.0 } }

    /** the settled end, a filter that runs into the end of the sound is left out. */
    private fun settled(stereo: DoubleArray, side: Int, inputFrames: Int): DoubleArray =
        side(stereo, side, (inputFrames.toLong() * to / from).toInt() - FRAMES - to / 50, FRAMES)

    private fun inBand(levels: DoubleArray, without: Int = -1): Double {
        var power = 0.0
        for (i in (20.0 * FRAMES / to).toInt().coerceAtLeast(1)..(top * FRAMES / to).toInt()) if (i != without) power += levels[i] * levels[i]
        return sqrt(power)
    }

    private fun noise(): Measured<SoundNoise> {
        val frames = framesFor(.25)
        // one step of 24 bits, as a digital zero would pass the first rounding without its noise
        val heard = delivered(play(arrived(DoubleArray(frames * 2) { if (rounds) 1.0 / (1 shl 23) else 0.0 })))
        val sides = List(2) { settled(heard, it, frames) }
        for (side in 0..1) floors[side] = inBand(AudioMeasure.spectrum(sides[side])).pow(2)
        return Measured.Value(SoundNoise(db(sqrt(floors.max() / 2)), sides.maxOf { db(AudioMeasure.hearingWeighted(it, to)) }))
    }

    private fun framesFor(settles: Double) = ((settles + (FRAMES + to / 50) / to.toDouble()) * from).toInt() + 1

    private fun tone(level: Double): Measured<SoundTone> {
        val f = AudioMeasure.fitting(1_000.0, to); val frames = framesFor(TONE_SETTLES)
        val fade = from / 5
        val x = AudioMeasure.tone(f, from, frames, ratio(level))
        for (i in 0 until fade) x[i] *= sin(PI / 2 * i / fade).pow(2)
        val played = play(arrived(AudioMeasure.stereo(x))); val heard = delivered(played)
        val bin = (f * FRAMES / to).roundToInt()
        reachedDb = (0..1).maxOf { db(AudioMeasure.spectrum(settled(played, it, frames))[bin]) }
        val levels = List(2) { AudioMeasure.spectrum(settled(heard, it, frames)) }
        val sides = (0..1).filter { levels[it][bin] > ratio(level) * MUTED }
        if (sides.isEmpty()) return Measured.Missing(LeftOut.SILENT)
        val residues = sides.map { inBand(levels[it], bin) }
        // what is within 1 dB of the noise alone is noise
        val distortion = sides.indices.mapNotNull { i ->
            val power = residues[i].pow(2); val noise = floors[sides[i]]
            if (power > noise * 1.25) db(sqrt(power - noise) / levels[sides[i]][bin]) else null
        }
        return Measured.Value(SoundTone(sides.maxOf { db(levels[it][bin]) }, sides.indices.maxOf { db(residues[it] / levels[sides[it]][bin]) }, distortion.maxOrNull()))
    }

    // one side at a time, so ringing is not taken for a mix, and quiet enough that a limiter rests
    private fun impulse(side: Int, seconds: Int) = play(DoubleArray((from * (seconds + held)).toInt() * 2).also { it[from / 4 * 2 + side] = IMPULSE })

    private fun response(): Measured<Pair<SoundResponse, SoundGain>> {
        val frequencies = AudioMeasure.sweep(20.0, top, POINTS)
        val level = IMPULSE * to / from
        val curves = ArrayList<DoubleArray?>(); val gains = ArrayList<Double>()
        for (side in 0..1) {
            val y = impulse(side, 1)
            var own = side(y, side, 0, y.size / 2); val other = side(y, 1 - side, 0, y.size / 2)
            alive()
            if (AudioMeasure.response(own, listOf(1_000.0), to).first() - db(level) < db(MUTED)) { curves += null; gains += AudioMeasure.FLOOR_DB; continue }
            if (AudioMeasure.rms(other) > AudioMeasure.rms(own) * 1e-4) return Measured.Missing(LeftOut.MIXES_SIDES)
            // what still rings at the end would be missing in the curve
            val ringing = AudioMeasure.rms(own.copyOfRange(own.size * 9 / 10, own.size)) / AudioMeasure.rms(own)
            if (ringing > 3e-3) return Measured.Missing(LeftOut.RINGS)
            // a narrow band in the bass needs longer to be exact
            if (ringing > 1e-4) own = impulse(side, 3).let { side(it, side, 0, it.size / 2) }
            val gain = AudioMeasure.response(own, listOf(1_000.0), to).first() - db(level)
            curves += AudioMeasure.response(own, frequencies, to).let { heard -> DoubleArray(POINTS) { heard[it] - db(level) - gain } }
            gains += gain
        }
        if (curves.all { it == null }) return Measured.Missing(LeftOut.SILENT)
        return Measured.Value(SoundResponse(frequencies.toDoubleArray(), curves[0], curves[1]) to SoundGain(gains[0], gains[1]))
    }

    /** dense sound and then a tone through all frequencies, both with tops just below full scale. */
    private fun loud(): DoubleArray {
        val frames = (LOUD_SECONDS * from).toInt(); val x = DoubleArray(frames)
        val highest = minOf(14_000.0, minOf(from, to) * .4); val tones = 40
        for (n in 0 until tones) {
            alive()
            val f = 40.0 * (highest / 40).pow(n / (tones - 1.0)); val size = f.pow(-.3); val phase = PI * n * n / tones
            // each sample of a sine follows from the two before it
            val turn = 2 * PI * f / from; val next = 2 * cos(turn)
            var before = size * sin(phase - turn); var now = size * sin(phase)
            for (i in 0 until frames) { x[i] += now; val value = next * now - before; before = now; now = value }
        }
        val fade = from / 50
        for (i in 0 until fade) { val edge = sin(PI / 2 * i / fade).pow(2); x[i] *= edge; x[frames - 1 - i] *= edge }
        val scale = ratio(LOUD_DB) / top(x, from)
        for (i in x.indices) x[i] *= scale
        val octaves = ln(highest / 25); var turns = 0.0
        val sweep = DoubleArray(frames) { i ->
            turns += 25 * exp(octaves * i / frames) / from
            val edge = if (i < fade || i >= frames - fade) sin(PI / 2 * minOf(i, frames - 1 - i) / fade).pow(2) else 1.0
            ratio(LOUD_DB) * edge * sin(2 * PI * (turns % 1.0))
        }
        return x + sweep
    }

    // two steps are plenty where the samples are that close
    private fun top(x: DoubleArray, rate: Int) = AudioMeasure.truePeak(x, rate, if (rate <= 50_000) 16 else if (rate <= 100_000) 8 else 2, alive)

    private fun peak(): Measured<SoundPeak> {
        val x = loud(); val none = DoubleArray(x.size / 2)
        val sounds = mutableListOf({ AudioMeasure.stereo(x) }, { AudioMeasure.stereo(x, DoubleArray(x.size) { -x[it] }) })
        // one side alone is never louder than one of these two, unless a stage turns it down less
        if (LeftOut.FOLLOWS_LEVEL in effects) sounds += { AudioMeasure.stereo(x.copyOf(x.size / 2) + none, none + x.copyOf(x.size / 2)) }
        val known = ArrayList<DoubleArray>(); var highest = 0.0
        for (sound in sounds) {
            val y = play(sound())
            for (side in 0..1) {
                val heard = side(y, side, 0, y.size / 2)
                if (known.any { same(it, heard) }) continue
                known += heard; highest = max(highest, top(heard, to))
            }
        }
        return Measured.Value(SoundPeak(db(highest * setup.volume), db(highest).takeIf { LeftOut.FOLLOWS_VOLUME !in effects }))
    }

    // turned upside down it has the same peaks
    private fun same(a: DoubleArray, b: DoubleArray) = a.size == b.size && (a.indices.all { a[it] == b[it] } || a.indices.all { a[it] == -b[it] })

    private fun rate(): Measured<SoundRate> {
        val plain = ChainRender(DspChainSettings(), from, to, policy = setup.policy, alive = alive)
        if (to < from) {
            val frames = from / 4
            val worst = listOf(1.005, 1.05, 1.3, 1.8).map { it * to / 2 }.filter { it < from * .49 }.ifEmpty { listOf(from * .49) }.maxOf { f ->
                val x = AudioMeasure.tone(f, from, frames, .9)
                val left = AudioMeasure.left(plain.render(AudioMeasure.stereo(x)))
                AudioMeasure.rms(left.copyOfRange(to / 16, to * 3 / 16)) / AudioMeasure.rms(x)
            }
            return Measured.Value(SoundRate(true, db(worst)))
        }
        val f = AudioMeasure.fitting(minOf(from * .45, 20_000.0), to); val frames = framesFor(.1)
        val levels = AudioMeasure.spectrum(settled(plain.render(AudioMeasure.stereo(AudioMeasure.tone(f, from, frames, .9))), 0, frames))
        var mirrored = 0.0
        for (i in (from / 2.0 * FRAMES / to).toInt() + 1 until levels.size) mirrored += levels[i] * levels[i]
        return Measured.Value(SoundRate(false, db(sqrt(mirrored) / levels[(f * FRAMES / to).roundToInt()])))
    }

    private fun exact(): Measured<SoundExact> {
        val random = Random(7); val x = DoubleArray(from / 4 * 2)
        val steps = 2.0.pow(setup.sourcePrecision.significandBits - 1)
        for (i in x.indices) {
            // full scale, then the last few steps, then nothing
            val wide = random.nextDouble() * 2 - 1
            x[i] = when (setup.sourcePrecision) {
                SamplePrecision.FLOAT_64 -> wide
                SamplePrecision.FLOAT_32 -> wide.toFloat().toDouble()
                else -> floor(wide * steps) / steps
            }
            if (i > x.size / 2) x[i] = if (i > x.size * 3 / 4) 0.0 else floor(wide * 3) / steps
        }
        val y = delivered(play(arrived(x)))
        val same = from == to && y.size == x.size && x.indices.all { x[it] == y[it] }
        return Measured.Value(SoundExact(same, if (same) emptyList() else listOfNotNull(
            SoundChange.RATE.takeIf { from != to }, SoundChange.EFFECTS.takeIf { chain.report?.processingChangesSamples == true },
            SoundChange.VOLUME.takeIf { volume != 1.0 }, SoundChange.DEPTH.takeIf { !setup.encoding.holds(setup.sourcePrecision) })))
    }

    private companion object {
        const val BLOCK = 1024
        const val POINTS = 200
        const val IMPULSE = .01
        const val MUTED = 1e-6
        const val TONE_SETTLES = .5
        const val LOUD_SECONDS = .75
        const val LOUD_DB = -.1
    }
}
