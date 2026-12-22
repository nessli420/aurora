package com.aurora.music.desktop.audio

import com.aurora.music.desktop.natives.OutputStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OutputWatchTest {
    private val watch = OutputWatch(1_000 * MS)
    private var now = 50_000 * MS

    private fun status(played: Long, buffered: Long = 9_600, playing: Boolean = true) =
        OutputStatus(played, buffered, 0, playing, false, true, 0, 0, now, 480, 9_600)

    /** Checks every 20 ms for [ms] and returns after how many of them the output counted as stopped. */
    private fun run(ms: Int, status: (Int) -> OutputStatus): List<Int> = (20..ms step 20).filter {
        now += 20 * MS
        watch.stopped(status(it), now)
    }

    @Test fun soundThatIsPlayedOrPausedOrMissingIsNoProblem() {
        assertEquals(emptyList<Int>(), run(10_000) { status(played = it * 48L) })
        assertEquals(emptyList<Int>(), run(10_000) { status(played = 480_000, playing = false) })
        assertEquals(emptyList<Int>(), run(10_000) { status(played = 480_000, buffered = 0) })
        // slow, but it moves
        assertEquals(emptyList<Int>(), run(10_000) { status(played = 480_000 + it / 900L) })
    }

    @Test fun aFrozenOutputCountsAsStoppedOncePerLimit() {
        assertEquals(emptyList<Int>(), run(500) { status(played = it * 48L) })
        assertEquals(listOf(1_000, 2_000), run(2_500) { status(played = 24_000) })
        // it moved again
        assertEquals(emptyList<Int>(), run(900) { status(played = 24_000 + it * 48L) })
        assertEquals(listOf(1_020), run(1_500) { status(played = 90_000) })
    }

    @Test fun theTimeAComputerSleepsDoesNotCount() {
        assertEquals(emptyList<Int>(), run(500) { status(played = 24_000) })
        now += 8 * 3_600_000 * MS
        assertFalse(watch.stopped(status(played = 24_000), now))
        assertEquals(listOf(520), run(600) { status(played = 24_000) })
    }

    private companion object {
        const val MS = 1_000_000L
    }
}
