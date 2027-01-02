package com.aurora.music.playback.engine

import kotlin.math.PI
import kotlin.math.exp

// what a lopsided curve adds below 5 hz has no sound, only a click at both ends and less room
internal class DcBlocker(sampleRate: Int) {
    private val pole = exp(-2 * PI * 5.0 / sampleRate)
    private var input = 0.0
    private var output = 0.0
    fun next(value: Double): Double {
        output = settled((1 + pole) * .5 * (value - input) + pole * output)
        input = value
        return output
    }
    fun reset() { input = 0.0; output = 0.0 }
    fun copyStateFrom(previous: DcBlocker) { input = previous.input; output = previous.output }
}
