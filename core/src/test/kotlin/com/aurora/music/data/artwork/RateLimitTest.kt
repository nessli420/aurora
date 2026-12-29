package com.aurora.music.data.artwork

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RateLimitTest {
    // musicbrainz blocks whoever asks more than once a second
    @Test fun requestsAreAtLeastASecondApartHoweverTheyCome() = runTest {
        // the computer has been on for a while
        val limit = RateLimit { 5_000_000 + currentTime }
        val sent = mutableListOf<Long>()
        // all at once, one in the middle of a wait, and one after a pause
        for ((at, urgent) in listOf(0 to false, 0 to false, 0 to true, 1_600 to true, 1_600 to false, 9_000 to false, 9_100 to true)) {
            launch { delay(at.toLong()); limit.awaitTurn(urgent); sent += currentTime }
        }
        testScheduler.advanceUntilIdle()
        assertEquals(7, sent.size)
        assertEquals("nobody waits for the first one", 0L, sent.first())
        val gaps = sent.zipWithNext { one, next -> next - one }
        assertTrue("$sent", gaps.all { it >= 1_000 })
    }
}
