package com.aurora.music.playback.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** turns two songs that overlap down only where they really add up to more than full scale, and before it happens. */
class OverlapGuard(rate: Int, maxFrames: Int) {
    private val rise = STEP / (rate * RELEASE_SEC)
    private val allowed = DoubleArray((maxFrames + STEP - 1) / STEP + 1)
    private var gain = 1.0
    val idle: Boolean get() = gain == 1.0

    /** [samples] are known up to [known] frames, and the first [frames] of them are done. */
    fun process(samples: DoubleArray, known: Int, frames: Int) {
        val steps = (known + STEP - 1) / STEP
        for (step in 0..steps) allowed[step] = 1.0
        for (step in 0 until steps) {
            var peak = 1.0
            for (i in step * STEP * 2 until min(known, (step + 1) * STEP) * 2) peak = max(peak, abs(samples[i]))
            val most = 1 / peak
            allowed[step] = min(allowed[step], most)
            allowed[step + 1] = most
        }
        for (step in steps - 1 downTo 1) allowed[step] = min(allowed[step], allowed[step + 1] + FALL)
        var from = gain
        var at = 0
        var step = 0
        while (at < frames) {
            val to = min(allowed[step + 1], from + rise)
            val end = min(frames, at + STEP)
            if (from != 1.0 || to != 1.0) for (i in 0 until end - at) {
                val value = from + (to - from) * i / STEP
                samples[(at + i) * 2] *= value
                samples[(at + i) * 2 + 1] *= value
            }
            from = if (end - at == STEP) to else from + (to - from) * (end - at) / STEP
            at = end
            step++
        }
        gain = from
    }

    companion object {
        /** the gain bends only this often. */
        const val STEP = 64
        /** so many frames ahead are enough to be down in time. */
        const val AHEAD = 512
        private const val FALL = 0.5 * STEP / AHEAD
        private const val RELEASE_SEC = 0.2
    }
}
