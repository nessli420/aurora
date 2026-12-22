package com.aurora.music.data

import com.aurora.music.data.remote.PresenceThrottle
import com.aurora.music.data.remote.playedOn
import org.junit.Assert.*
import org.junit.Test

class PresenceThrottleTest {
    @Test fun rapidSkipsKeepOnlyNewestSongIncludingPause() {
        val throttle = PresenceThrottle<String>()
        throttle.offer("first"); throttle.sent(1000)
        (1..100).forEach { throttle.offer("song $it") }
        assertEquals("song 100", throttle.latest)
        assertEquals(4000L, throttle.delayMs(1500))
        throttle.offer(null)
        assertNull(throttle.latest)
    }
    @Test fun continuousSkippingNeverStarvesFinalUpdateOrExceedsRate() {
        val throttle = PresenceThrottle<String>()
        val times = mutableListOf<Long>()
        var time = 0L
        repeat(20) {
            throttle.offer("$it")
            time += throttle.delayMs(time)
            times += time
            throttle.sent(time)
        }
        assertTrue(times.all { start -> times.count { it >= start && it < start + 20_000 } <= 5 })
        assertEquals("19", throttle.latest)
    }
    @Test fun aSongAtAnotherSpeedIsWhereItIsExpected() {
        // two hours of a book at one and a half times the speed never look like a jump
        for (second in 0..4800) assertEquals(60f + second * 1.5f, playedOn(60f, second * 1000L, 1.5f), 0.01f)
        assertEquals(60f, playedOn(60f, -5_000, 2f), 0f)
    }
}
