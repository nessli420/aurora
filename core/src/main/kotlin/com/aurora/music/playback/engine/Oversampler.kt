package com.aurora.music.playback.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One channel at 2x, 4x or 8x its rate, in steps of two. Every step is a linear phase half-band filter, so half of its taps
 * are zero and the middle one is a plain delay. Flat to 0.4535 of the sample rate, 100 dB down from 0.5465 on.
 */
internal class Oversampler(val factor: Int) {
    private val ups: Array<HalfBandUp>
    private val downs: Array<HalfBandDown>
    private val work: Array<DoubleArray>
    private var padded = 0.0
    val latencyFrames = latencyFrames(factor)

    init {
        val steps = steps(factor)
        ups = Array(steps) { HalfBandUp(FILTERS[it], MAX_FRAMES shl it) }
        downs = Array(steps) { HalfBandDown(FILTERS[it], MAX_FRAMES shl it) }
        work = Array(steps) { DoubleArray(MAX_FRAMES shl (it + 1)) }
    }

    /** [count] samples of [input] at the higher rate, to be changed in place before [lower] takes them. */
    fun raise(input: DoubleArray, count: Int): DoubleArray {
        var source = input
        for (step in ups.indices) { ups[step].process(source, work[step], count shl step); source = work[step] }
        return source
    }

    fun lower(output: DoubleArray, count: Int) {
        for (step in downs.indices.reversed()) {
            val target = if (step == 0) output else work[step - 1]
            downs[step].process(work[step], target, count shl step)
            // half a frame here makes the whole delay a round number
            if (step > 0 && step == downs.lastIndex) {
                val last = (count shl step) - 1
                val next = target[last]
                System.arraycopy(target, 0, target, 1, last)
                target[0] = padded; padded = next
            }
        }
    }

    fun reset() { ups.forEach { it.reset() }; downs.forEach { it.reset() }; padded = 0.0 }

    fun copyStateFrom(previous: Oversampler) {
        require(factor == previous.factor)
        for (i in ups.indices) { ups[i].copyStateFrom(previous.ups[i]); downs[i].copyStateFrom(previous.downs[i]) }
        padded = previous.padded
    }

    companion object {
        const val MAX_FRAMES = 256
        private val FILTERS = arrayOf(halfBand(77, 10.8), halfBand(15, 11.0), halfBand(9, 11.0))

        private fun steps(factor: Int): Int { require(factor in listOf(2, 4, 8)); return factor.countTrailingZeroBits() }

        fun latencyFrames(factor: Int): Int = when (steps(factor)) { 1 -> 77; 2 -> 85; else -> 87 }

        /** every second tap up to the middle, the other half mirrors them. */
        private fun halfBand(half: Int, beta: Double): DoubleArray {
            val taps = DoubleArray((half + 1) / 2) {
                val x = it * 2 - half
                val edge = x / (half + 1.0)
                sin(PI * x / 2) / (PI * x) * bessel(beta * sqrt(1 - edge * edge))
            }
            val sum = taps.sum() * 4
            for (i in taps.indices) taps[i] /= sum
            return taps
        }

        private fun bessel(x: Double): Double {
            var term = 1.0; var sum = 1.0; var k = 1
            while (abs(term) > sum * 1e-18) { term *= (x / (2 * k)) * (x / (2 * k)); sum += term; k++ }
            return sum
        }
    }
}

/** [taps] are those left of the middle, which adds up with their mirror image to a half. */
private fun folded(taps: DoubleArray, history: DoubleArray, first: Int): Double {
    val last = first + taps.size * 2 - 1
    var sum = 0.0
    for (i in taps.indices) sum += taps[i] * (history[first + i] + history[last - i])
    return sum
}

private class HalfBandUp(private val taps: DoubleArray, maximum: Int) {
    private val before = taps.size * 2 - 1
    private val history = DoubleArray(before + maximum)
    fun process(input: DoubleArray, output: DoubleArray, count: Int) {
        System.arraycopy(input, 0, history, before, count)
        val middle = taps.size
        for (i in 0 until count) {
            output[i * 2] = 2 * folded(taps, history, i)
            output[i * 2 + 1] = history[i + middle]
        }
        System.arraycopy(history, count, history, 0, before)
    }
    fun reset() = history.fill(0.0)
    fun copyStateFrom(previous: HalfBandUp) { previous.history.copyInto(history, endIndex = before) }
}

private class HalfBandDown(private val taps: DoubleArray, maximum: Int) {
    private val before = taps.size * 2 - 1
    private val history = DoubleArray(before + maximum)
    private val between = DoubleArray(taps.size + maximum)
    fun process(input: DoubleArray, output: DoubleArray, count: Int) {
        for (i in 0 until count) { history[before + i] = input[i * 2]; between[taps.size + i] = input[i * 2 + 1] }
        for (i in 0 until count) output[i] = folded(taps, history, i) + .5 * between[i]
        System.arraycopy(history, count, history, 0, before)
        System.arraycopy(between, count, between, 0, taps.size)
    }
    fun reset() { history.fill(0.0); between.fill(0.0) }
    fun copyStateFrom(previous: HalfBandDown) {
        previous.history.copyInto(history, endIndex = before); previous.between.copyInto(between, endIndex = taps.size)
    }
}
