package com.aurora.music.mix

data class MixAnalysis(val peaks: List<Float>, val seconds: Float, val bpm: Float, val confidence: Float, val rmsDb: Float,
    val sonic: List<Float> = emptyList(), val energy: List<Float> = emptyList(), val beatOffset: Float = 0f,
    val audibleStart: Float = 0f, val audibleEnd: Float = seconds, val lastBeat: Float = beatOffset) {
    /** From an earlier version, which didn't tell the last beat and took many songs for half as fast as they are. */
    val rough: Boolean get() = lastBeat <= beatOffset
}
