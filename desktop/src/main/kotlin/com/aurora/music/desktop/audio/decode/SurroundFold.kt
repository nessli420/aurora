package com.aurora.music.desktop.audio.decode

import com.aurora.music.playback.engine.LookaheadLimiter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** folds surround to stereo by ITU-R BS.775, lowered by what unrelated channels add up to; a limiter holds the rare peaks above full scale. */
internal class SurroundFold(rate: Int) {
    private val limiter = LookaheadLimiter(rate, 0.0)
    // what the limiter holds back is left out at the start and follows at the end
    val delayFrames: Int = limiter.latencyFrames
    private var leftOut = 0
    /** where the sound of the last block begins. */
    var offset = 0; private set
    var ended = false; private set

    /** limits [frames] frames in place and returns by how many frames their sound, from [offset] on, lies before the block. */
    fun process(samples: DoubleArray, frames: Int): Int {
        limiter.process(samples, frames)
        val before = leftOut
        leftOut = min(delayFrames, before + frames)
        offset = leftOut - before
        return before
    }

    fun end(samples: DoubleArray): Int {
        ended = true
        samples.fill(0.0, 0, delayFrames * 2)
        return process(samples, delayFrames)
    }

    companion object {
        private const val HALF_POWER = 0.7071067811865476

        /** what each channel of [mask] gives to the left and then to the right, or null for places without a known side. */
        fun matrix(mask: Long): DoubleArray? {
            val places = (0 until 64).filter { mask ushr it and 1L != 0L }
            val sides = places.map { SIDES[it] ?: return null }
            val gain = 1 / max(1.0, sqrt(max(sides.sumOf { it.first * it.first }, sides.sumOf { it.second * it.second })))
            return DoubleArray(places.size * 2) { (if (it < places.size) sides[it].first else sides[it - places.size].second) * gain }
        }

        // the bits of ffmpeg's channel masks
        private val SIDES: Map<Int, Pair<Double, Double>> = buildMap {
            val left = HALF_POWER to 0.0
            val right = 0.0 to HALF_POWER
            val middle = HALF_POWER to HALF_POWER
            val behind = 0.5 to 0.5
            val nothing = 0.0 to 0.0
            put(0, 1.0 to 0.0)
            put(1, 0.0 to 1.0)
            put(2, middle)
            for (bass in listOf(3, 35)) put(bass, nothing)
            for (place in listOf(4, 6, 9, 12, 15, 31, 33, 36)) put(place, left)
            for (place in listOf(5, 7, 10, 14, 17, 32, 34, 37)) put(place, right)
            for (place in listOf(8, 11, 13, 16)) put(place, behind)
        }
    }
}
