package com.aurora.music.playback.engine

// a filter that fades out ends in numbers so small that a processor needs a hundred times as long for them
internal const val TINY = 1e-30

internal fun settled(value: Double): Double = if (value < TINY && value > -TINY) 0.0 else value

internal fun settle(state: DoubleArray) { for (i in state.indices) state[i] = settled(state[i]) }
