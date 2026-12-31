package com.aurora.music.playback.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** Normalized denominator: y = b0*x + z1; z1 = b1*x - a1*y + z2; z2 = b2*x - a2*y. */
data class BiquadCoefficients(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
    init {
        require(b0.isFinite() && b1.isFinite() && b2.isFinite() && a1.isFinite() && a2.isFinite())
        require(abs(a2) < 1.0 && 1.0 + a1 + a2 > 0.0 && 1.0 - a1 + a2 > 0.0) { "Unstable biquad" }
    }

    companion object {
        val IDENTITY = BiquadCoefficients(1.0, 0.0, 0.0, 0.0, 0.0)

        /** RBJ peaking EQ; coefficients, state, and sample calculations remain binary64. */
        fun peaking(sampleRate: Int, frequencyHz: Double, gainDb: Double, q: Double): BiquadCoefficients {
            require(sampleRate in 8_000..768_000)
            require(frequencyHz > 0.0 && frequencyHz < sampleRate / 2.0 && frequencyHz.isFinite())
            require(gainDb.isFinite() && gainDb in -120.0..60.0)
            require(q.isFinite() && q in 0.001..1000.0)
            val a = 10.0.pow(gainDb / 40.0)
            val omega = 2.0 * PI * frequencyHz / sampleRate
            val alpha = sin(omega) / (2.0 * q)
            val a0 = 1.0 + alpha / a
            val c = cos(omega)
            return BiquadCoefficients((1 + alpha * a) / a0, -2 * c / a0, (1 - alpha * a) / a0,
                -2 * c / a0, (1 - alpha / a) / a0)
        }
    }
}
