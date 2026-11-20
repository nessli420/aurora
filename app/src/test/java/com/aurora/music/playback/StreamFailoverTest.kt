package com.aurora.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class StreamFailoverTest {
    private class Refused(val url: String) : IOException()
    private val refused = { e: Exception -> e is Refused }

    @Test fun aRefusedStreamFallsThroughAndLaterOpensStickToTheOneThatAnswered() {
        val failover = StreamFailover()
        val url = failover.offer(listOf("a", "b", "c"))
        val tried = mutableListOf<String>()
        assertEquals("b", failover.open(url, refused) { tried += it; if (it == "a") throw Refused(it) else it })
        assertEquals(listOf("a", "b"), tried)
        tried.clear()
        assertEquals("b", failover.open(url, refused) { tried += it; it })
        assertEquals(listOf("b"), tried)
    }

    @Test fun networkErrorsAndUnknownStreamsAreNotFailedOver() {
        val failover = StreamFailover()
        val url = failover.offer(listOf("a", "b"))
        val tried = mutableListOf<String>()
        assertThrows(IOException::class.java) { failover.open(url, refused) { tried += it; throw IOException("timeout") } }
        assertEquals(listOf("a"), tried)
        assertEquals("x", failover.open("x", refused) { it })
    }

    @Test fun whenEveryStreamIsRefusedTheLastRefusalSurfaces() {
        val failover = StreamFailover()
        val url = failover.offer(listOf("a", "b"))
        val error = assertThrows(Refused::class.java) { failover.open(url, refused) { throw Refused(it) } }
        assertEquals("b", error.url)
    }
}
