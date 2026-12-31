package com.aurora.music.lights

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// the shape of one song's seek curtain: its folds stay where they are, so a place in the song always looks the same
class LightsSong(val seed: Int, loudness: FloatArray? = null) {
    private val shape = (seed * 1.7 + .6)
    private val loud = FloatArray(STEPS + 1).also { out ->
        for (k in 0..STEPS) {
            var v = 0f
            for (j in -4..4) ((k + j * 1.4f) / STEPS).coerceIn(0f, 1f).let { v += if (loudness == null || loudness.isEmpty()) made(it) else read(loudness, it) }
            out[k] = v / 9
        }
    }

    // 0..1, how loud the song is there
    fun loudness(u: Float): Float {
        val k = u.coerceIn(0f, 1f) * STEPS
        val n = min(STEPS - 1, k.toInt())
        return loud[n] + (loud[n + 1] - loud[n]) * (k - n)
    }

    // where a place in the song sits on the line, 0..1 of its width
    fun x(u: Float): Float = u + ease(0f, .06f, u) * ease(0f, .06f, 1 - u) * (.0085f * sin(TURN * 7.3 * u + shape).toFloat() + .0165f * sin(TURN * 3.1 * u + shape * 2).toFloat())

    // how far the hem hangs there, about -.6..0.6
    fun dip(u: Float): Float = .62f * (loudness(u) - .45f) + .16f * cos(TURN * 7.3 * u + shape + .4).toFloat() + .12f * cos(TURN * 3.1 * u + shape * 2).toFloat()

    // the place in the song under a point of the line, the other way round from x
    fun find(x: Float): Float {
        var a = 0f
        var b = 1f
        repeat(18) { val m = (a + b) / 2; if (x(m) < x) a = m else b = m }
        return (a + b) / 2
    }

    private fun made(p: Float): Float {
        val x = p * 64
        val k = floor(x)
        val f = x - k
        val v = hash(k.toInt() + seed * 97).let { it + (hash(k.toInt() + 1 + seed * 97) - it) * f * f * (3 - 2 * f) }
        return max(.08f, min(1f, (.25f + .75f * v) * (.55f + .45f * sin(PI * min(1.0, p * 1.15 + .05)).toFloat())))
    }

    private fun hash(n: Int): Float = (sin(n * 127.1 + 311.7) * 43758.5453).let { it - floor(it) }.toFloat()

    private fun read(from: FloatArray, p: Float): Float = from[(p * (from.size - 1) + .5f).toInt()].let { if (it.isFinite()) it.coerceIn(.08f, 1f) else .08f }

    companion object {
        private const val STEPS = 400
        private const val TURN = PI * 2
        // a small steady number for a song, album or playlist
        fun seed(id: String): Int = Math.floorMod(id.hashCode() * 31 + 7, 997)
    }
}
