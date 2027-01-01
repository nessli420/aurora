package com.aurora.music.playback.engine

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** How fast and how high a song plays. Both are whole steps, so that one divides by the other without a rest and every pitch has an exact filter. */
data class Pace internal constructor(internal val speedSteps: Int, internal val pitchSteps: Int) {
    init { require(speedSteps > 0 && pitchSteps > 0) { "Unsupported playback speed" } }

    val speed: Double get() = speedSteps / STEPS.toDouble()
    /** whether the pitch is not simply what the speed makes of it. */
    val stretches: Boolean get() = speedSteps != pitchSteps
    val changesPitch: Boolean get() = pitchSteps != STEPS
    internal val tempo: Double get() = speedSteps / pitchSteps.toDouble()

    /** the rate that a file of [rate] comes out at: where treble is raised, a low one needs more room above it. */
    fun rateOf(rate: Int): Int = if (pitchSteps > STEPS && rate < 44_100) rate * 2 else rate

    /** how many frames at [rateOf] the first [frames] of a file last. */
    fun framesOf(frames: Long, rate: Int): Long = (frames * (rateOf(rate) / rate) * STEPS + speedSteps - 1) / speedSteps

    companion object {
        internal const val STEPS = 1280
        val NONE = Pace(STEPS, STEPS)

        /** [semitones] only count while the pitch is kept, otherwise it follows the speed. */
        fun of(speed: Double, semitones: Int, keepPitch: Boolean): Pace = (speed * STEPS).roundToInt().let { steps ->
            Pace(steps, if (keepPitch) (STEPS * 2.0.pow(semitones / 12.0)).roundToInt() else steps)
        }
    }
}

/** Changes speed and pitch of a song before anything else is done to it. It wants more input whenever [step] has nothing left. */
class PaceStage(val sourceRate: Int, val pace: Pace, filter: ResamplerQuality = ResamplerQuality.HIGH) {
    val outputRate: Int = pace.rateOf(sourceRate)
    private val stretcher = if (pace.stretches) TimeStretcher(sourceRate).also { it.tempo = pace.tempo } else null
    private val converter = converter(pace, outputRate / sourceRate, filter)
    /** the filter it resamples with, or null where it does not. */
    val quality: ResamplerQuality? = converter?.quality
    val lookaheadFrames: Int = converter?.lookaheadFrames ?: 0
    /** the most frames one [step] writes. */
    val stepFrames: Int = if (stretcher == null || converter != null) STEP else stretcher.hopFrames
    private val between = DoubleArray(if (converter == null) 0 else (stretcher?.hopFrames ?: STEP) * 2)
    private var drawn = 0
    private var moved = 0
    // what waits where nothing is stretched
    private var held = DoubleArray(if (stretcher == null) STEP * 4 else 0)
    private var heldFrom = 0
    private var heldTo = 0
    private var ended = false

    val isEnded: Boolean get() = ended && (converter?.isEnded ?: stretcher?.isEnded ?: (heldFrom == heldTo))

    fun push(samples: DoubleArray, frames: Int, offset: Int = 0) {
        check(!ended) { "The end was already announced" }
        if (stretcher != null) return stretcher.push(samples, frames, offset)
        held.copyInto(held, 0, heldFrom * 2, heldTo * 2)
        heldTo -= heldFrom
        heldFrom = 0
        if ((heldTo + frames) * 2 > held.size) held = held.copyOf(max(held.size * 2, (heldTo + frames) * 2))
        samples.copyInto(held, heldTo * 2, offset * 2, (offset + frames) * 2)
        heldTo += frames
    }

    /** nothing follows any more: the steps after this give the rest. */
    fun finish() {
        ended = true
        stretcher?.finish()
    }

    fun step(out: DoubleArray, offset: Int = 0): Int {
        if (converter == null) return draw(out, offset)
        while (true) {
            val made = converter.readOutput(out, offset, STEP)
            if (made > 0) return made
            if (moved == drawn) {
                moved = 0
                drawn = draw(between, 0)
                if (drawn == 0) {
                    if (!ended || converter.isEnded) return 0
                    converter.queueEndOfInput()
                    continue
                }
            }
            moved += converter.queueInput(between, moved, drawn - moved)
        }
    }

    fun reset() {
        stretcher?.reset()
        converter?.reset()
        drawn = 0
        moved = 0
        heldFrom = 0
        heldTo = 0
        ended = false
    }

    private fun draw(out: DoubleArray, offset: Int): Int {
        if (stretcher != null) return stretcher.step(out, offset)
        val count = min(STEP, heldTo - heldFrom)
        held.copyInto(out, offset * 2, heldFrom * 2, (heldFrom + count) * 2)
        heldFrom += count
        return count
    }

    companion object {
        private const val STEP = 1024
        // only the ratio of its rates counts, so one filter does for every file
        private const val SCALE = 7

        /** builds the filter for [pace], which takes a moment, where nobody waits for it. */
        fun prepare(rate: Int, pace: Pace, filter: ResamplerQuality) { converter(pace, pace.rateOf(rate) / rate, filter) }

        private fun converter(pace: Pace, doubled: Int, filter: ResamplerQuality): BandlimitedResampler? =
            if (pace.pitchSteps == Pace.STEPS * doubled) null
            else BandlimitedResampler(pace.pitchSteps * SCALE, Pace.STEPS * doubled * SCALE, quality = filter)
    }
}
