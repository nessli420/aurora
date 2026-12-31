package com.aurora.music.data

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

// ready curves as (hz, db) points, under 6 db because neighbouring sliders add up
enum class EqShape(internal vararg val points: Pair<Float, Float>) {
    FLAT(1_000f to 0f),
    MORE_BASS(31f to 4f, 62f to 3.5f, 125f to 2.5f, 250f to .5f, 500f to 0f),
    LESS_BASS(31f to -4f, 62f to -3.5f, 125f to -2.5f, 250f to -.5f, 500f to 0f),
    MORE_TREBLE(1_000f to 0f, 2_000f to .5f, 4_000f to 2f, 8_000f to 3.5f, 16_000f to 4f),
    LESS_TREBLE(1_000f to 0f, 2_000f to -.5f, 4_000f to -2f, 8_000f to -3.5f, 16_000f to -4.5f),
    VOCALS(31f to -3f, 62f to -2f, 125f to -1f, 250f to 0f, 500f to 1f, 1_000f to 2.5f, 2_000f to 3f, 4_000f to 2f, 8_000f to 0f, 16_000f to -1f),
    WARM(31f to 1f, 62f to 2f, 125f to 2.5f, 250f to 2f, 500f to .5f, 1_000f to 0f, 2_000f to -.5f, 4_000f to -1.5f, 8_000f to -2f, 16_000f to -2.5f),
    BRIGHT(125f to -.5f, 250f to -1f, 500f to -.5f, 1_000f to 0f, 2_000f to 1.5f, 4_000f to 3f, 16_000f to 3f),
    // less bass through the walls, voices still clear at a low volume
    LATE_NIGHT(31f to -4f, 62f to -3f, 125f to -1.5f, 250f to 0f, 500f to 1f, 1_000f to 1.5f, 2_000f to 1.5f, 4_000f to 1f, 8_000f to -1f, 16_000f to -2f),
    // takes out what a small driver can't play and lifts the bass it can
    SMALL_SPEAKERS(31f to -4f, 62f to -2f, 125f to 2f, 250f to 2.5f, 500f to .5f, 1_000f to 0f, 2_000f to 1f, 4_000f to 1.5f, 8_000f to 1f, 16_000f to 0f),
}

object EqShapes {
    private const val SAME_DB = .05f

    // reads the curve at each slider, straight between its points over log frequency and level past the ends
    fun gains(curve: EqShape, freqs: FloatArray): List<Float> = freqs.map { hz ->
        // adding 0 turns -0 into 0
        (at(curve.points, hz) * 10).roundToInt() / 10f + 0f
    }

    // the curve these sliders hold, or null when they were set by hand
    fun matching(freqs: FloatArray, gains: List<Float>): EqShape? = EqShape.entries.firstOrNull { curve ->
        gains(curve, freqs).withIndex().all { (i, db) -> abs(gains.getOrElse(i) { 0f } - db) <= SAME_DB + 1e-4f }
    }

    private fun at(points: Array<out Pair<Float, Float>>, hz: Float): Float {
        val next = points.indexOfFirst { it.first >= hz }
        if (next < 0) return points.last().second
        if (next == 0) return points.first().second
        val (lowHz, lowDb) = points[next - 1]
        val (highHz, highDb) = points[next]
        return lowDb + (highDb - lowDb) * ln(hz / lowHz) / ln(highHz / lowHz)
    }
}
