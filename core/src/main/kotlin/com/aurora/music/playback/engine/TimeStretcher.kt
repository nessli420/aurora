package com.aurora.music.playback.engine

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** changes the tempo of stereo sound and keeps its pitch: pieces are repeated or left out where the waves fit together best (wsola). */
class TimeStretcher(private val rate: Int) {
    private val overlap = frames(OVERLAP_SEC)
    private val window = frames(WINDOW_SEC)
    // the first look runs on averages, only around its find every sample counts
    private val coarse = max(1, rate / COARSE_RATE)
    private val coarseOverlap = overlap / coarse
    private val wanted = DoubleArray(coarseOverlap * 2)
    private val region = DoubleArray((window * 2 / coarse + coarseOverlap) * 2)
    private val fade = DoubleArray(overlap) { 0.5 - 0.5 * cos(PI * (it + 0.5) / overlap) }
    // what would have come next had the last piece gone on
    private val next = DoubleArray(overlap * 2)
    private var input = DoubleArray((window * 2 + overlap + frames(LONGEST_HOP_SEC) * 3 + 8_192) * 2)
    private var inputFrames = 0
    private var position = 0.0
    private var joins = false
    private var likeness = 0.0
    private var ended = false
    private var left = 0L

    var tempo = 1.0
        set(value) {
            require(value > 0 && value.isFinite())
            field = value
        }

    /** the most frames one [step] writes. */
    val hopFrames: Int = frames(LONGEST_HOP_SEC)
    val isEnded: Boolean get() = ended && left <= 0

    private val hop: Int get() = min(hopFrames, frames((if (tempo <= 1) 0.045 + (1 - tempo) * 0.02 else 0.045 - (tempo - 1) * 0.015).coerceIn(0.03, LONGEST_HOP_SEC)))

    /** how many frames of input the next step still waits for. */
    fun needs(): Int = if (ended) 0 else missing()

    fun push(samples: DoubleArray, frames: Int, offset: Int = 0) {
        check(!ended) { "The end was already announced" }
        makeRoom(frames)
        samples.copyInto(input, inputFrames * 2, offset * 2, (offset + frames) * 2)
        inputFrames += frames
    }

    /** nothing follows any more: the steps after this give the rest, so all of it lasts input / tempo frames. */
    fun finish() {
        if (ended) return
        ended = true
        left = ((inputFrames - position) / tempo).roundToLong()
    }

    /** writes the next piece to [out] and returns its frames, or zero when more input is needed or all is out. */
    fun step(out: DoubleArray, offset: Int): Int {
        val short = missing()
        if (short > 0) {
            if (!isEnding()) return 0
            makeRoom(short)
            input.fill(0.0, inputFrames * 2, (inputFrames + short) * 2)
            inputFrames += short
        }
        val hop = hop
        val count = if (ended) min(hop.toLong(), left).toInt() else hop
        if (count <= 0) return 0
        val from = if (joins) bestStart() else position.toInt()
        input.copyInto(out, offset * 2, from * 2, (from + count) * 2)
        if (joins) join(out, offset, min(count, overlap))
        input.copyInto(next, 0, (from + hop) * 2, (from + hop + overlap) * 2)
        joins = true
        position += hop * tempo
        if (ended) left -= count
        return count
    }

    fun reset() {
        inputFrames = 0
        position = 0.0
        joins = false
        ended = false
        left = 0
    }

    private fun isEnding() = ended && left > 0

    // from 2.3 times the tempo on a step moves further than it looks, and the end must not lie behind it
    private fun missing() = (position.toInt() + max(window + hop + overlap, ceil(hop * tempo).toInt() + 1) - inputFrames).coerceAtLeast(0)

    private fun bestStart(): Int {
        val nominal = position.toInt()
        val first = max(0, nominal - window)
        val lags = (nominal + window - first) / coarse
        average(next, 0, wanted, coarseOverlap)
        average(input, first, region, lags + coarseOverlap)
        var found = 0
        var best = Double.NEGATIVE_INFINITY
        for (lag in 0..lags) {
            var dot = 0.0
            var energy = 0.0
            for (i in 0 until coarseOverlap * 2) {
                val value = region[lag * 2 + i]
                dot += value * wanted[i]
                energy += value * value
            }
            val score = dot / sqrt(energy + 1e-12)
            if (score > best) { best = score; found = lag }
        }
        val middle = first + found * coarse
        var start = middle
        var power = 0.0
        best = Double.NEGATIVE_INFINITY
        for (candidate in max(first, middle - coarse)..min(nominal + window, middle + coarse)) {
            var dot = 0.0
            var energy = 0.0
            val at = candidate * 2
            for (i in 0 until overlap * 2) {
                val value = input[at + i]
                dot += value * next[i]
                energy += value * value
            }
            val score = dot / sqrt(energy + 1e-12)
            if (score > best) { best = score; start = candidate }
        }
        for (value in next) power += value * value
        likeness = (best / sqrt(power + 1e-12)).coerceIn(0.0, 1.0)
        return start
    }

    // two waves that differ lose power in a plain fade, so the fade is lifted by as much as they differ
    private fun join(out: DoubleArray, offset: Int, count: Int) {
        for (frame in 0 until count) {
            val rise = fade[frame]
            val fall = 1 - rise
            val lift = 1 / sqrt(rise * rise + fall * fall + 2 * likeness * rise * fall)
            val at = (offset + frame) * 2
            out[at] = (next[frame * 2] * fall + out[at] * rise) * lift
            out[at + 1] = (next[frame * 2 + 1] * fall + out[at + 1] * rise) * lift
        }
    }

    private fun average(from: DoubleArray, firstFrame: Int, to: DoubleArray, count: Int) {
        var at = firstFrame * 2
        for (i in 0 until count) {
            var left = 0.0
            var right = 0.0
            repeat(coarse) {
                left += from[at++]
                right += from[at++]
            }
            to[i * 2] = left
            to[i * 2 + 1] = right
        }
    }

    private fun makeRoom(frames: Int) {
        if ((inputFrames + frames) * 2 <= input.size) return
        val drop = (position.toInt() - window).coerceIn(0, inputFrames)
        input.copyInto(input, 0, drop * 2, inputFrames * 2)
        inputFrames -= drop
        position -= drop
        if ((inputFrames + frames) * 2 > input.size) input = input.copyOf(max(input.size * 2, (inputFrames + frames) * 2))
    }

    private fun frames(seconds: Double) = max(16, (rate * seconds).roundToInt())

    private companion object {
        const val OVERLAP_SEC = 0.020
        const val WINDOW_SEC = 0.018
        const val LONGEST_HOP_SEC = 0.055
        const val COARSE_RATE = 16_000
    }
}
