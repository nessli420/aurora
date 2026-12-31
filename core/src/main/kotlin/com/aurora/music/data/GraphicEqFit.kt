package com.aurora.music.data

import com.aurora.music.playback.DspCoeffBuilder
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** Turns a drawn curve, a list of frequency and gain, into third octave bells and one level. */
internal object GraphicEqFit {
    class Fit(val offsetDb: Double, val bands: List<ParamBand>, val errorDb: Double)

    private const val ROUNDS = 40
    private const val RATE = 48_000
    private val layout = DspCoeffBuilder.GRAPHIC_LAYOUTS.last()
    private val grid = DoubleArray(121) { 20.0 * 1000.0.pow(it / 120.0) }

    /** several curves add up, as they do in the file. */
    fun fit(curves: List<List<Pair<Double, Double>>>): Fit {
        fun target(hz: Double) = curves.sumOf { at(it, hz) }
        val centers = DoubleArray(layout.freqs.size) { layout.freqs[it].toDouble() }
        val offset = grid.sumOf { target(it) } / grid.size
        val gains = DoubleArray(centers.size)
        fun bells(hz: Double): Double {
            var sum = 0.0
            for (i in gains.indices) if (gains[i] != 0.0) sum += DspCoeffBuilder.bandMagnitudeDb(BandType.PEAK, layout.freqs[i], gains[i].toFloat(), layout.q, hz, RATE)
            return sum
        }
        repeat(ROUNDS) {
            val missing = DoubleArray(centers.size) { target(centers[it]) - offset - bells(centers[it]) }
            for (i in gains.indices) gains[i] = (gains[i] + .7 * missing[i]).coerceIn(-30.0, 30.0)
        }
        for (i in gains.indices) gains[i] = ((gains[i] * 100).roundToInt() / 100.0).takeIf { abs(it) >= .05 } ?: 0.0
        val bands = gains.indices.filter { gains[it] != 0.0 }.map { ParamBand(layout.freqs[it], gains[it].toFloat(), layout.q) }
        return Fit(offset, bands, grid.maxOf { abs(target(it) - offset - bells(it)) })
    }

    // straight lines between the points over log frequency, flat outside, like Equalizer APO
    private fun at(curve: List<Pair<Double, Double>>, hz: Double): Double {
        val next = curve.indexOfFirst { it.first >= hz }
        if (next < 0) return curve.last().second
        if (next == 0) return curve.first().second
        val (f0, g0) = curve[next - 1]; val (f1, g1) = curve[next]
        return if (f1 <= f0) g1 else g0 + (g1 - g0) * ln(hz / f0) / ln(f1 / f0)
    }
}
