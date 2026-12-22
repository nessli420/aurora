package com.aurora.music.playback

// tells music that has stopped from a rest in the music
class SilenceWatch {
    private var heardAt: Long? = null

    fun silent(level: Float, nowMillis: Long): Boolean {
        if (level > 0.001f) heardAt = nowMillis
        return heardAt?.let { nowMillis - it >= HOLD_MS } ?: true
    }

    private companion object {
        const val HOLD_MS = 1_000L
    }
}
