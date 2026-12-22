package com.aurora.music.desktop.audio

import com.aurora.music.desktop.natives.OutputStatus

/** Notices an output that has sound waiting but stopped playing it, which not every driver reports. */
internal class OutputWatch(private val limitNanos: Long) {
    private var played = -1L
    private var checkedAt = 0L
    private var silentNanos = 0L

    fun stopped(status: OutputStatus, now: Long): Boolean {
        val step = now - checkedAt
        checkedAt = now
        if (!status.playing || status.framesBuffered <= 0 || status.framesPlayed != played) {
            played = status.framesPlayed
            silentNanos = 0
        } else if (step < ASLEEP_NANOS) {
            silentNanos += step
        }
        if (silentNanos < limitNanos) return false
        silentNanos = 0
        return true
    }

    private companion object {
        // checks come every few milliseconds, after a longer gap the computer itself was asleep
        const val ASLEEP_NANOS = 1_000_000_000L
    }
}
