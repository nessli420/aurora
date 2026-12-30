package com.aurora.music.playback.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** stereo-linked true-peak limiter: the gain is down before a peak comes out, and what stays below the ceiling is only delayed. */
class LookaheadLimiter(rate: Int, ceilingDb: Double) {
    private val ceiling = 10.0.pow(ceilingDb / 20)
    private val target = ceiling * 10.0.pow(-MARGIN_DB / 20)
    private val first = max(8, (rate * LOOKAHEAD_SEC / 2).toInt())
    private val second = first + 1
    private val smoothing = first + second - 1
    val latencyFrames = smoothing + TAPS / 2
    private val window = smoothing + 2 + (rate * HOLD_SEC).toInt()
    private val release = 1 - exp(-1 / (RELEASE_SEC * rate))

    // the samples are kept twice, so the filter always reads one straight piece
    private val span = latencyFrames + TAPS
    private val left = DoubleArray(span * 2)
    private val right = DoubleArray(span * 2)
    private var write = 0

    private val before = DoubleArray(4)

    // the peaks that can still be the highest one of the window
    private val peaks = DoubleArray(window + 1)
    private val ages = LongArray(window + 1)
    private var head = 0
    private var count = 0
    private var frame = 0L

    private var envelope = 1.0
    private val firstRing = DoubleArray(first)
    private val secondRing = DoubleArray(second)
    private var firstAt = 0
    private var secondAt = 0
    private var firstSum = 0.0
    private var secondSum = 0.0
    private var open = 0

    /** how far the last block was turned down at most, zero or below. */
    var reductionDb = 0.0; private set

    init { reset() }

    fun process(samples: DoubleArray, frames: Int) {
        var lowest = 1.0
        for (i in 0 until frames) {
            write = if (write == 0) span - 1 else write - 1
            store(left, samples[i * 2]); store(right, samples[i * 2 + 1])
            val gain = smooth(follow(max(peak(left, 0), peak(right, 2))))
            if (gain < lowest) lowest = gain
            val at = write + latencyFrames
            samples[i * 2] = (left[at] * gain).coerceIn(-ceiling, ceiling)
            samples[i * 2 + 1] = (right[at] * gain).coerceIn(-ceiling, ceiling)
        }
        reductionDb = if (lowest < 1) 20 * log10(lowest) else 0.0
    }

    private fun store(ring: DoubleArray, sample: Double) {
        val size = abs(sample)
        // an equalizer fades to numbers so small that they cost a hundred times the work
        val value = if (size < 1e9 && size > 1e-30) sample else 0.0
        ring[write] = value; ring[write + span] = value
    }

    // the highest point from this sample up to the next one: read at every quarter, with a parabola through the tops
    private fun peak(ring: DoubleArray, channel: Int): Double {
        var middle = 0.0; var even = 0.0; var odd = 0.0
        var newer = write; var older = write + TAPS - 1
        for (tap in 0 until TAPS / 2) {
            val sum = ring[newer] + ring[older]; val difference = ring[newer] - ring[older]
            middle += MIDDLE[tap] * sum; even += EVEN[tap] * sum; odd += ODD[tap] * difference
            newer++; older--
        }
        val a = before[channel]; val b = before[channel + 1]; val c = ring[write + TAPS / 2]
        val first = even + odd; val last = even - odd
        before[channel] = middle; before[channel + 1] = last
        return max(max(top(a, b, c), top(b, c, first)), max(top(c, first, middle), top(first, middle, last)))
    }

    private fun top(a: Double, b: Double, c: Double): Double {
        val bend = if (b > 0) a - 2 * b + c else 2 * b - a - c
        return if (bend < 0 && (b - a) * (b - c) >= 0) abs(b) - (a - c) * (a - c) / (8 * bend) else abs(b)
    }

    private fun follow(peak: Double): Double {
        val size = peaks.size
        while (count > 0 && peaks[(head + count - 1) % size] <= peak) count--
        val at = (head + count) % size
        peaks[at] = peak; ages[at] = frame; count++
        if (ages[head] <= frame - window) { head = (head + 1) % size; count-- }
        frame++
        val top = peaks[head]
        val wanted = if (top > target) target / top else 1.0
        envelope = if (wanted <= envelope) wanted else envelope + (wanted - envelope) * release
        if (wanted == 1.0 && envelope > 1 - 1e-6) envelope = 1.0
        return envelope
    }

    // two averages in a row bend the gain without a corner
    private fun smooth(gain: Double): Double {
        if (gain != 1.0) open = 0
        else if (open == smoothing) return 1.0
        else if (++open == smoothing) {
            // exactly one again, so no rounding stays behind
            firstRing.fill(1.0); secondRing.fill(1.0); firstSum = first.toDouble(); secondSum = second.toDouble()
            return 1.0
        }
        firstSum += gain - firstRing[firstAt]; firstRing[firstAt] = gain
        if (++firstAt == first) firstAt = 0
        val average = firstSum / first
        secondSum += average - secondRing[secondAt]; secondRing[secondAt] = average
        if (++secondAt == second) secondAt = 0
        return min(1.0, secondSum / second)
    }

    fun reset() {
        left.fill(0.0); right.fill(0.0); before.fill(0.0); write = 0
        head = 0; count = 0; frame = 0; envelope = 1.0
        firstRing.fill(1.0); secondRing.fill(1.0); firstAt = 0; secondAt = 0
        firstSum = first.toDouble(); secondSum = second.toDouble(); open = smoothing
        reductionDb = 0.0
    }

    fun copyStateFrom(other: LookaheadLimiter) {
        if (other.span != span || other.window != window) return
        other.left.copyInto(left); other.right.copyInto(right); other.before.copyInto(before); write = other.write
        other.peaks.copyInto(peaks); other.ages.copyInto(ages); head = other.head; count = other.count; frame = other.frame
        envelope = other.envelope
        other.firstRing.copyInto(firstRing); other.secondRing.copyInto(secondRing)
        firstAt = other.firstAt; secondAt = other.secondAt; firstSum = other.firstSum; secondSum = other.secondSum; open = other.open
        reductionDb = other.reductionDb
    }

    private companion object {
        const val TAPS = 64
        const val LOOKAHEAD_SEC = .002
        const val HOLD_SEC = .016
        const val RELEASE_SEC = .1
        // more than the peak reading can miss
        const val MARGIN_DB = .05

        // the points at one and three quarters are each other's mirror image, so they share their sums
        val MIDDLE = DoubleArray(TAPS / 2) { filter(.5)[it] }
        val EVEN = filter(.25).let { h -> DoubleArray(TAPS / 2) { (h[it] + h[TAPS - 1 - it]) / 2 } }
        val ODD = filter(.25).let { h -> DoubleArray(TAPS / 2) { (h[it] - h[TAPS - 1 - it]) / 2 } }

        // tap 0 is the newest sample, the point lies between the two in the middle
        private fun filter(offset: Double): DoubleArray {
            val taps = DoubleArray(TAPS) { tap ->
                val x = TAPS / 2 - tap - offset
                val edge = (2 * x / TAPS).coerceIn(-1.0, 1.0)
                sin(PI * x) / (PI * x) * bessel(4.0 * sqrt(1 - edge * edge))
            }
            val sum = taps.sum()
            return DoubleArray(TAPS) { taps[it] / sum }
        }

        private fun bessel(x: Double): Double {
            var term = 1.0; var sum = 1.0; var k = 1
            while (term > sum * 1e-17) { term *= (x / 2 / k) * (x / 2 / k); sum += term; k++ }
            return sum
        }
    }
}
