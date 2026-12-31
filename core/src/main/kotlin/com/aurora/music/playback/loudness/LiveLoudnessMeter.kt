package com.aurora.music.playback.loudness

import com.aurora.music.data.LiveLoudness
import com.aurora.music.data.LoudnessSince
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * [LoudnessMeter] for sound that plays now and may never end: fixed memory, one audio thread adds without allocating, any thread reads.
 * Blocks are kept in steps of [STEP_LU], so the integrated loudness and the range stay within 0.1 LU of a meter that keeps them all.
 */
class LiveLoudnessMeter {
    private val leftFilter = KWeighting(48_000)
    private val rightFilter = KWeighting(48_000)
    private val leftPeak = TruePeak(48_000)
    private val rightPeak = TruePeak(48_000)
    private var rate = 0
    private var stepFrames = 0
    private var frames = 0
    private var heard = 0.0
    private var sumLeft = 0.0
    private var sumRight = 0.0
    private var sumBoth = 0.0
    // the last 100 ms steps
    private val energies = DoubleArray(SHORT_STEPS)
    private val lefts = DoubleArray(BLOCK_STEPS)
    private val rights = DoubleArray(BLOCK_STEPS)
    private val boths = DoubleArray(BLOCK_STEPS)
    private var steps = 0L
    // steps without a gap that belong to what counts
    private var run = 0L
    private var counted = 0L
    private val blocks = Histogram()
    private val shortBlocks = Histogram()
    private var since = LoudnessSince.WATCH
    // frames until the next song comes out, below zero when none is on its way
    private var songIn = -1L
    private var songWithFormat = false
    private var begun = 0
    @Volatile private var asked = 0

    // even while nothing is being written
    @Volatile private var revision = 0L
    @Volatile private var publishedMomentary = Double.NaN
    @Volatile private var publishedShort = Double.NaN
    @Volatile private var publishedIntegrated = Double.NaN
    @Volatile private var publishedRange = Double.NaN
    @Volatile private var publishedPeak = Double.NaN
    @Volatile private var publishedCorrelation = Double.NaN
    @Volatile private var publishedCounted = -1L
    @Volatile private var publishedSince = LoudnessSince.WATCH
    @Volatile private var publishedBegun = 0

    /** Counts from here on, whatever thread asks. */
    fun startOver() { asked++ }

    /** Before a run of [add], and of no effect while the rate stays. */
    fun prepare(sampleRate: Int) {
        if (asked != begun) { begun = asked; begin(LoudnessSince.HAND) }
        if (sampleRate == rate) return
        rate = sampleRate
        stepFrames = max(1, sampleRate / 10)
        leftFilter.configure(rate); rightFilter.configure(rate)
        leftPeak.configure(rate); rightPeak.configure(rate)
        jump()
    }

    /** What counted so far is over once [afterFrames] more went by, or with the next format if there is still sound of the old one to come. */
    fun songStarts(afterFrames: Long, withFormat: Boolean) {
        songWithFormat = withFormat
        songIn = if (withFormat) -1 else max(0, afterFrames)
    }

    fun formatStarts() {
        if (songWithFormat) songIn = 0
        songWithFormat = false
    }

    /** The song was cut off for another, whose first sound may wait for a network or the end of a pause: till then there is nothing to show. */
    fun songOver() {
        revision++
        publishedCounted = -1
        revision++
    }

    /** The sound that follows doesn't join on: the short windows fill again, what counts goes on. */
    fun jump() {
        if (songIn > 0) songIn = 0
        leftFilter.reset(); rightFilter.reset()
        leftPeak.jump(); rightPeak.jump()
        dropStep()
        steps = 0; run = 0
    }

    private fun dropStep() { frames = 0; heard = 0.0; sumLeft = 0.0; sumRight = 0.0; sumBoth = 0.0 }

    private fun begin(from: LoudnessSince) {
        since = from
        dropStep()
        run = 0; counted = 0
        blocks.clear(); shortBlocks.clear()
        leftPeak.forget(); rightPeak.forget()
        // the last samples before must not lend their height to what counts now
        leftPeak.jump(); rightPeak.jump()
    }

    /** A mono file goes in on both sides, as it is heard. */
    fun add(left: Double, right: Double) {
        if (songIn >= 0 && songIn-- == 0L) begin(LoudnessSince.SONG)
        leftPeak.add(left); rightPeak.add(right)
        val l = leftFilter.process(left); val r = rightFilter.process(right)
        heard += l * l + r * r
        sumLeft += left * left; sumRight += right * right; sumBoth += left * right
        if (++frames == stepFrames) finishStep()
    }

    private fun finishStep() {
        energies[(steps % SHORT_STEPS).toInt()] = heard / frames
        val at = (steps % BLOCK_STEPS).toInt()
        lefts[at] = sumLeft / frames; rights[at] = sumRight / frames; boths[at] = sumBoth / frames
        dropStep()
        steps++; run++; counted++
        val momentary = if (steps < BLOCK_STEPS) Double.NaN else last(BLOCK_STEPS)
        val short = if (steps < SHORT_STEPS) Double.NaN else last(SHORT_STEPS)
        if (run >= BLOCK_STEPS) blocks.add(momentary)
        if (run >= SHORT_STEPS) shortBlocks.add(short)
        revision++
        publishedMomentary = lufs(momentary)
        publishedShort = lufs(short)
        publishedIntegrated = lufs(blocks.integrated())
        publishedRange = shortBlocks.range()
        publishedPeak = 20 * log10(max(leftPeak.peak, rightPeak.peak))
        publishedCorrelation = correlation()
        publishedCounted = counted
        publishedSince = since
        publishedBegun = begun
        revision++
    }

    private fun last(count: Int): Double {
        var sum = 0.0
        for (i in 1..count) sum += energies[((steps - i) % SHORT_STEPS).toInt()]
        return sum / count
    }

    private fun correlation(): Double {
        if (steps < BLOCK_STEPS) return Double.NaN
        val left = lefts.sum() / BLOCK_STEPS; val right = rights.sum() / BLOCK_STEPS
        if (left < SILENT || right < SILENT) return Double.NaN
        return (boths.sum() / BLOCK_STEPS / sqrt(left * right)).coerceIn(-1.0, 1.0)
    }

    /** For whoever looks, null before the first 100 ms of a song that was skipped to. */
    fun snapshot(): LiveLoudness? {
        repeat(3) {
            val stamp = revision
            if (stamp and 1L != 0L || publishedCounted < 0) return@repeat
            // after a start over in a pause nothing counts, though no sound came by to say so
            val stale = publishedBegun != asked
            fun counts(value: Double) = value.takeUnless { stale || it.isNaN() }
            val result = LiveLoudness(known(publishedMomentary), known(publishedShort), counts(publishedIntegrated), counts(publishedRange),
                counts(publishedPeak), known(publishedCorrelation), if (stale) LoudnessSince.HAND else publishedSince,
                if (stale) 0 else publishedCounted * 100)
            if (revision == stamp) return result
        }
        return null
    }

    private fun known(value: Double) = value.takeUnless(Double::isNaN)

    // above the absolute gate only, each bin with the energy that fell into it
    private class Histogram {
        private val sums = DoubleArray(BINS)
        private val counts = IntArray(BINS)

        fun add(energy: Double) {
            val level = lufs(energy) - LOWEST
            if (!(level > 0)) return
            val bin = (level / STEP_LU).toInt().coerceAtMost(BINS - 1)
            sums[bin] += energy; counts[bin]++
        }

        fun clear() { sums.fill(0.0); counts.fill(0) }

        private fun counts(bin: Int, above: Double) = counts[bin] > 0 && sums[bin] / counts[bin] > above

        private fun mean(above: Double): Double {
            var sum = 0.0; var count = 0L
            for (bin in 0 until BINS) if (counts(bin, above)) { sum += sums[bin]; count += counts[bin] }
            return if (count == 0L) Double.NaN else sum / count
        }

        fun integrated(): Double = mean(mean(0.0) / 10)

        fun range(): Double {
            val gate = mean(0.0) / 100
            var count = 0L
            for (bin in 0 until BINS) if (counts(bin, gate)) count += counts[bin]
            if (count < 2) return Double.NaN
            return at(gate, Math.round((count - 1) * .95)) - at(gate, Math.round((count - 1) * .10))
        }

        private fun at(gate: Double, rank: Long): Double {
            var passed = 0L
            for (bin in 0 until BINS) if (counts(bin, gate)) {
                passed += counts[bin]
                if (passed > rank) return lufs(sums[bin] / counts[bin])
            }
            return Double.NaN
        }
    }

    companion object {
        const val STEP_LU = .025
        private const val LOWEST = -70.0
        // up to +20 LUFS, float samples can go above full scale
        private const val BINS = (90 / STEP_LU).toInt()
        private const val BLOCK_STEPS = 4
        private const val SHORT_STEPS = 30
        // -90 dBFS, the noise of 16 bits lies below it
        private const val SILENT = 1e-9

        // LoudnessMeter.lufs gives an object, and this runs on the audio thread
        private fun lufs(energy: Double): Double = if (energy.isNaN()) Double.NaN else -0.691 + 10 * log10(energy)
    }
}
