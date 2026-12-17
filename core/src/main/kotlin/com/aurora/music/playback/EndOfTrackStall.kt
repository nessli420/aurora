package com.aurora.music.playback

import kotlin.math.abs

/**
 * Spots a player that reports playing while its position sits still at the end of a track, as Android did when the
 * next item's stream never loaded: it stayed there until the listener pressed next.
 */
class EndOfTrackStall(private val holdMs: Long = HOLD_MS, private val endWindowMs: Long = END_WINDOW_MS) {
    private var position = NONE
    private var since = 0L

    /** True once per stall: playing with a next item queued, within [endWindowMs] of the end, unmoved for [holdMs]. */
    fun check(nowMs: Long, playing: Boolean, hasNext: Boolean, positionMs: Long, durationMs: Long): Boolean {
        if (!playing || !hasNext || durationMs <= 0 || positionMs < durationMs - endWindowMs) {
            reset()
            return false
        }
        if (position == NONE || abs(positionMs - position) > MOVED_MS) {
            position = positionMs
            since = nowMs
            return false
        }
        if (nowMs - since < holdMs) return false
        reset()
        return true
    }

    fun reset() {
        position = NONE
        since = 0L
    }

    companion object {
        const val HOLD_MS = 3_000L
        const val END_WINDOW_MS = 2_000L
        const val CHECK_INTERVAL_MS = 1_000L
        private const val MOVED_MS = 100L
        private const val NONE = Long.MIN_VALUE
    }
}
