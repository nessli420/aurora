package com.aurora.music.playback

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// lets through as many of the screen's frames as the frame rate setting asks for
class FrameGate(fps: Int) {
    private val period = 1_000_000_000L / fps.coerceIn(MIN_FPS, MAX_FPS)
    private var last = 0L
    private var due = 0L
    private var faster = 0

    fun pass(nanos: Long): Boolean {
        val since = nanos - last
        // frames are never exactly on time, and a screen a hair faster than the setting keeps all of its own
        if (nanos < due - period / 4 && since in 0 until period * 9 / 10) {
            faster = LOOK_AGAIN
            return false
        }
        last = nanos
        due = (due + period).coerceIn(nanos, nanos + period + period / 4)
        if (faster > 0) faster--
        return true
    }

    // how long no frame is needed; none on a screen that is no faster than the setting, waking up late there would cost a frame
    fun restMillis(nanos: Long): Long = if (faster == 0) 0L else (due - nanos) / 1_000_000

    companion object {
        const val MIN_FPS = 15
        const val MAX_FPS = 120
        // the window may have moved to a slower screen, so every so many frames the speed is seen afresh
        private const val LOOK_AGAIN = 60
    }
}

// delay() can wake up 15 ms late on windows, which shows as a stutter. a sleeping thread is on time,
// unless it sleeps for a multiple of 10 ms, where the jdk leaves the slow clock in charge
suspend fun sleepOnTime(millis: Long) {
    if (millis > 0) withContext(Dispatchers.IO) { Thread.sleep(if (millis % 10 == 0L) millis + 1 else millis) }
}
