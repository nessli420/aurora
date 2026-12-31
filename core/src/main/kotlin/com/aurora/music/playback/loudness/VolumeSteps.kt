package com.aurora.music.playback.loudness

import kotlin.math.pow

/** What a step of the phone's volume really does to the level, which is far less than step / maximum says. */
object VolumeSteps {
    // the headphone curve of android's default tables, for phones that can't be asked
    private val curve = listOf(1.0 to -49.5, 33.0 to -33.5, 66.0 to -17.0, 100.0 to 0.0)

    fun defaultDb(step: Int, maximum: Int): Double = curveDb(100.0 * step / maximum.coerceAtLeast(1))

    private fun curveDb(position: Double): Double {
        val percent = position.coerceIn(1.0, 100.0)
        val next = curve.indexOfFirst { it.first >= percent }.coerceAtLeast(1)
        val (low, from) = curve[next - 1]; val (high, to) = curve[next]
        return from + (percent - low) / (high - low) * (to - from)
    }

    /** An estimate for a receiver that only tells how far its volume is up. */
    fun gain(fraction: Double): Double = if (fraction <= 0) 0.0 else 10.0.pow(curveDb(100 * fraction) / 20)

    /** [db] is what android says about this step, if it says anything. */
    fun gain(step: Int, maximum: Int, db: Float? = null): Double = when {
        step <= 0 -> 0.0
        db != null && db.isFinite() && db in -144f..0f -> 10.0.pow(db / 20.0)
        else -> 10.0.pow(defaultDb(step, maximum) / 20)
    }
}
