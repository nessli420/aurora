package com.aurora.music.playback.engine

import com.aurora.music.data.CrossfeedModel
import com.aurora.music.playback.DspCoeffBuilder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/** what crosses over: [share] of the bass, falling off from the cutoff on, [delay] frames late. */
class CrossfeedCoefficients private constructor(val share: Double, val pole: Double, val delay: Double) {
    /** of what goes to the other side, as re and im. */
    fun response(w: Double, out: DoubleArray) {
        val dr = 1 - pole * cos(w); val di = pole * sin(w)
        val scale = share * (1 - pole) / (dr * dr + di * di)
        val whole = delay.toInt(); val part = delay - whole
        val tr = (1 - part) * cos(w * whole) + part * cos(w * (whole + 1)); val ti = -(1 - part) * sin(w * whole) - part * sin(w * (whole + 1))
        out[0] = scale * (tr * dr + ti * di); out[1] = scale * (ti * dr - tr * di)
    }

    companion object {
        private const val EXTRA_SECONDS = 50e-6
        val NONE = CrossfeedCoefficients(0.0, 0.0, 0.0)

        fun of(model: CrossfeedModel, strength: Double, rate: Int): CrossfeedCoefficients {
            // the cutoff, and how much louder the bass is on its own side
            val (cutoff, levelDb) = when (model) {
                CrossfeedModel.CLASSIC -> return NONE
                CrossfeedModel.NATURAL -> 700.0 to 4.5
                CrossfeedModel.CHU_MOY -> 700.0 to 6.0
                CrossfeedModel.MEIER -> 650.0 to 9.5
            }
            val pole = exp(-2 * PI * cutoff / rate)
            // the filter gets the same delay in the bass at every rate
            val delay = (1 / (2 * PI * cutoff) + EXTRA_SECONDS) * rate - pole / (1 - pole)
            return CrossfeedCoefficients(strength / (1 + 10.0.pow(levelDb / 20)), pole, delay.coerceIn(1.0, DspCoeffBuilder.MAX_CROSSFEED_DELAY - 2.0))
        }
    }
}

/** Moves a part of the difference between left and right over to the other side. What both sides have in common is never touched. */
internal class Crossfeed(rate: Int) {
    private val ring = DoubleArray(DspCoeffBuilder.MAX_CROSSFEED_DELAY)
    private val mask = ring.size - 1
    private val smoothing = exp(-1.0 / (0.005 * rate))
    private var write = 0
    private var low = 0.0
    private var share = 0.0
    private var pole = 0.0
    private var delay = 1.0

    fun start(c: CrossfeedCoefficients) { share = c.share; pole = c.pole; delay = c.delay }

    fun runs(c: CrossfeedCoefficients) = c.share > 0.0 || share > 0.0

    /** one that was off starts with an empty history and in the place where it belongs. */
    fun prepare(c: CrossfeedCoefficients) {
        if (share == 0.0 && c.share > 0.0) { reset(); pole = c.pole; delay = c.delay }
    }

    fun next(difference: Double, c: CrossfeedCoefficients): Double {
        share = c.share + (share - c.share) * smoothing
        if (c.share > 0.0) {
            pole = c.pole + (pole - c.pole) * smoothing
            delay = c.delay + (delay - c.delay) * smoothing
        }
        ring[write] = difference
        val whole = delay.toInt(); val part = delay - whole
        val late = ring[(write - whole) and mask] * (1 - part) + ring[(write - whole - 1) and mask] * part
        write = (write + 1) and mask
        low = late + (low - late) * pole
        return share * low
    }

    fun settle() { low = settled(low); share = settled(share) }
    fun reset() { ring.fill(0.0); write = 0; low = 0.0; share = 0.0 }
    fun copyStateFrom(other: Crossfeed) {
        other.ring.copyInto(ring); write = other.write; low = other.low
        share = other.share; pole = other.pole; delay = other.delay
    }
}
