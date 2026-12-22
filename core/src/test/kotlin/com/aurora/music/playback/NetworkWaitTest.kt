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
}
