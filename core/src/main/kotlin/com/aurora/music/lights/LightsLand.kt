package com.aurora.music.lights

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// what lies below the lights, and the stars; filled once per size and kept
class LightsLand {
    // the outline of the mountains and of the snow or the shore, on the same x; both are filled down to the bottom
    var count = 0; private set
    var x = NONE; private set
    var mountains = NONE; private set
    var snow = NONE; private set
    // thin bright lines on the water, wider the nearer they are
    var glints = 0; private set
    var glintX = NONE; private set
    var glintY = NONE; private set
    var glintWidth = NONE; private set
    var glintLight = NONE; private set
    var stars = 0; private set
    var starX = NONE; private set
    var starY = NONE; private set
    var starRadius = NONE; private set
    var starLight = NONE; private set

    // horizon: where the ground begins, bottom: the end of the picture, peak: the highest mountain in dp
    fun shape(width: Float, horizon: Float, bottom: Float, unit: Float, seed: Int, landscape: Int, peak: Float = 28f) {
        count = 0; glints = 0
        if (landscape == LightsLandscape.NONE || !(width >= 1f && unit > 0f) || !(width + abs(horizon) + abs(bottom) + peak).isFinite() || !unit.isFinite()) return
        val w = width / unit
        val sea = landscape == LightsLandscape.SEA
        val n = (w / 2).roundToInt().coerceIn(1, 2000)
        if (x.size < n + 1) { x = FloatArray(n + 1); mountains = FloatArray(n + 1); snow = FloatArray(n + 1) }
        for (i in 0..n) {
            val at = w * i / n
            x[i] = at * unit
            mountains[i] = horizon + (2 - peak * (if (sea) .45f else 1f) * rough(at / 412.0, seed)) * unit
            snow[i] = horizon + if (sea) 0f else (9 - 9 * soft(at / 412.0, seed)) * unit
        }
        count = n + 1
        if (sea) water(w, horizon, bottom, unit, seed)
    }

    private fun water(w: Float, horizon: Float, bottom: Float, unit: Float, seed: Int) {
        val deep = (bottom - horizon) / unit
        if (deep < 4) return
        val n = (w * min(deep, 160f) / 900).roundToInt().coerceIn(4, 240)
        if (glintX.size < n) { glintX = FloatArray(n); glintY = FloatArray(n); glintWidth = FloatArray(n); glintLight = FloatArray(n) }
        for (i in 0 until n) {
            val near = LightsNoise.at(i * 5 + seed * 13 + 1).let { it * it }
            glintX[i] = LightsNoise.at(i * 5 + seed * 13) * w * unit
            glintY[i] = horizon + (2 + near * (deep - 3)) * unit
            glintWidth[i] = (5 + 34 * near + 10 * LightsNoise.at(i * 5 + seed * 13 + 2)) * unit
            glintLight[i] = (.06f + .16f * LightsNoise.at(i * 5 + seed * 13 + 3)) * (1 - .6f * near)
        }
        glints = n
    }

    // between top and bottom of the free sky; about one star in a square of 95 dp
    fun stars(width: Float, top: Float, bottom: Float, unit: Float, seed: Int) {
        stars = 0
        if (!(width >= 1f && bottom - top >= 1f && unit > 0f) || !(width + abs(top) + abs(bottom)).isFinite() || !unit.isFinite()) return
        val n = max(1, (width / unit * ((bottom - top) / unit) / 5400).roundToInt()).coerceAtMost(240)
        if (starX.size < n) { starX = FloatArray(n); starY = FloatArray(n); starRadius = FloatArray(n); starLight = FloatArray(n) }
        for (i in 0 until n) {
            val r = LightsNoise.at(i + seed * 9)
            starX[i] = LightsNoise.at(i * 3 + seed) * width
            starY[i] = top + LightsNoise.at(i * 7 + seed) * (bottom - top)
            starRadius[i] = (.5f + r * .6f) * unit
            starLight[i] = .25f + .5f * r
        }
        stars = n
    }

    companion object {
        private val NONE = FloatArray(0)

        private fun rough(x: Double, seed: Int): Float = .93f * abs(LightsNoise.noise(x * 5, seed) - LightsNoise.noise(x * 5 + 40, seed)) + .3f * LightsNoise.noise(x * 17, seed + 1) + .1f * LightsNoise.noise(x * 46, seed + 2)

        private fun soft(x: Double, seed: Int): Float = .5f + .5f * (sin(x * 4.4 + seed) * cos(x * 2.1 + seed * 2)).toFloat()

        // the soft upper edge of a panel that lies like snow, 0..1 of its height at a place in dp
        fun edge(x: Float, seed: Int): Float = soft(x / 412.0, seed)
    }
}
