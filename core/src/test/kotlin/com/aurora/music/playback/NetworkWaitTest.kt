package com.aurora.music.playback

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkWaitTest {
    @Test fun allTriesOfASongTogetherWaitTenMinutes() = runTest {
        val wait = NetworkWait({ false })
        repeat(3) { wait.await() }
        assertEquals(10 * 60_000L, currentTime)
    }

    @Test fun theSongGoesOnSoonAfterTheNetworkIsBack() = runTest {
        var online = false
        val waiting = async { NetworkWait({ online }).await() }
        advanceTimeBy(61_000)
        assertFalse(waiting.isCompleted)
        online = true
        advanceTimeBy(2_000)
        runCurrent()
        assertTrue(waiting.isCompleted)
    }

    private fun OfflineHold.checks(seconds: IntRange, waiting: Boolean = true, online: Boolean = false) =
        seconds.filter { check(it * 1_000L, waiting, online) }

    @Test fun aSongThatNeverStartedIsPassedOverAfterFifteenSecondsWithoutANetwork() {
        assertEquals(listOf(15, 30), OfflineHold().checks(0..40))
    }

    @Test fun aSongThatWasHeardOrStillLoadsWithANetworkKeepsWaiting() {
        val heard = OfflineHold().apply { heard() }
        assertEquals(emptyList<Int>(), heard.checks(0..40))
        heard.songChanged()
        assertEquals("the next one starts from nothing", listOf(56), heard.checks(41..60))
        assertEquals(emptyList<Int>(), OfflineHold().checks(0..40, online = true))
        assertEquals("paused", emptyList<Int>(), OfflineHold().checks(0..40, waiting = false))
        val back = OfflineHold()
        back.checks(0..10)
        assertFalse(back.check(11_000, waiting = true, online = true))
        assertEquals("a network that was there counts from the start again", listOf(27), back.checks(12..30))
    }
}
