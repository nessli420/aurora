package com.aurora.music.playback.engine

import kotlin.math.min

/** holds what a [StereoDownmix] lifts above full scale, with every frame still in its place. */
class FoldLimiter(rate: Int) {
    private val limiter = LookaheadLimiter(rate, 0.0)
    // what the limiter holds back is left out at the start and follows at the end
    val delayFrames: Int = limiter.latencyFrames
    private var held = 0
    /** sound is still to come out. */
    val holding: Boolean get() = held > 0
    /** where the sound of the last block begins. */
    var offset = 0; private set

    /** limits [frames] frames in place and returns by how many frames their sound, from [offset] on, lies before the block. */
    fun process(samples: DoubleArray, frames: Int): Int {
        limiter.process(samples, frames)
        val before = held
        held = min(delayFrames, before + frames)
        offset = held - before
        return before
    }

    /** the last of the sound, as a block of [delayFrames] frames. sound that goes on without a break is given to [process] instead. */
    fun end(samples: DoubleArray): Int {
        samples.fill(0.0, 0, delayFrames * 2)
        return process(samples, delayFrames).also { held = 0 }
    }

    fun reset() { limiter.reset(); held = 0; offset = 0 }
}
