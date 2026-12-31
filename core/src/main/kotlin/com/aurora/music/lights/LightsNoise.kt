package com.aurora.music.lights

import kotlin.math.floor
import kotlin.math.sin

// steady random numbers and the soft noise made from them; the same place always gives the same value
internal object LightsNoise {
    private const val SIZE = 1 shl 14
    private val table = FloatArray(SIZE) { random(it.toDouble()).toFloat() }

    private fun random(n: Double): Double = (sin(n * 91.345 + 47.853) * 47453.5453).let { it - floor(it) }

    fun at(n: Int): Float = table[n and SIZE - 1]

    fun noise(x: Double, seed: Int): Float {
        val k = floor(x)
        val f = (x - k).toFloat()
        val i = k.toLong().toInt() + seed * 57
        val a = table[i and SIZE - 1]
        return a + (table[i + 1 and SIZE - 1] - a) * f * f * (3 - 2 * f)
    }
}

internal fun ease(from: Float, to: Float, v: Float): Float = ((v - from) / (to - from)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
