package com.aurora.music.playback.engine

import kotlin.math.log10
import kotlin.math.max

/** folds [channels] channels in android's order into stereo by ITU-R BS.775, turned down so full scale on all of them still fits. */
class StereoDownmix(val channels: Int, order: IntArray? = null) {
    private val left = DoubleArray(channels)
    private val right = DoubleArray(channels)
    /** what the front channels lose so nothing can clip, zero or below. */
    val gainDb: Double

    init {
        require(channels > 0 && (order == null || order.isNotEmpty() && order.all { it in 0 until channels }))
        // order names the input channel that belongs to each place
        val places = order ?: IntArray(channels) { it }
        for (i in places.indices) {
            val role = role(places.size, i)
            left[places[i]] += role.left
            right[places[i]] += role.right
        }
        val scale = 1 / max(1.0, max(left.sum(), right.sum()))
        for (i in 0 until channels) { left[i] *= scale; right[i] *= scale }
        gainDb = 20 * log10(scale)
    }

    fun process(input: DoubleArray, firstFrame: Int, frames: Int, output: DoubleArray) {
        var at = firstFrame * channels
        for (i in 0 until frames) {
            var l = 0.0
            var r = 0.0
            for (c in 0 until channels) { val v = input[at++]; l += v * left[c]; r += v * right[c] }
            output[i * 2] = l
            output[i * 2 + 1] = r
        }
    }

    private class Role(val left: Double, val right: Double)

    private companion object {
        const val HALF_POWER = 0.7071067811865476
        val LEFT = Role(1.0, 0.0)
        val RIGHT = Role(0.0, 1.0)
        val CENTRE = Role(HALF_POWER, HALF_POWER)
        val BASS = Role(0.0, 0.0)
        val SIDE_LEFT = Role(HALF_POWER, 0.0)
        val SIDE_RIGHT = Role(0.0, HALF_POWER)
        val BACK = Role(0.5, 0.5)
        val LAYOUTS = mapOf(
            1 to listOf(Role(1.0, 1.0)),
            2 to listOf(LEFT, RIGHT),
            3 to listOf(LEFT, RIGHT, CENTRE),
            4 to listOf(LEFT, RIGHT, SIDE_LEFT, SIDE_RIGHT),
            5 to listOf(LEFT, RIGHT, CENTRE, SIDE_LEFT, SIDE_RIGHT),
            6 to listOf(LEFT, RIGHT, CENTRE, BASS, SIDE_LEFT, SIDE_RIGHT),
            7 to listOf(LEFT, RIGHT, CENTRE, BASS, BACK, SIDE_LEFT, SIDE_RIGHT),
            8 to listOf(LEFT, RIGHT, CENTRE, BASS, SIDE_LEFT, SIDE_RIGHT, SIDE_LEFT, SIDE_RIGHT),
        )

        // a layout nobody named alternates between left and right
        fun role(count: Int, place: Int): Role = LAYOUTS[count]?.get(place) ?: if (place % 2 == 0) SIDE_LEFT else SIDE_RIGHT
    }
}
