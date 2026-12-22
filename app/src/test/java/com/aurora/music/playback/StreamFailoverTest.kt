package com.aurora.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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

    @Test fun aPlayerThatReadsFewerFormatsGetsThoseFirstAndTheOthersAfterThem() {
        val failover = StreamFailover()
        val url = failover.offer(listOf("opus160", "aac128", "opus70", "aac48"))
        val aac = failover.reordered(url) { it.startsWith("aac") }
        assertEquals("aac128", aac)
        assertEquals(listOf("aac128", "aac48", "opus160", "opus70"), failover.urls(aac))
        assertEquals("opus160", failover.open(aac, refused) { if (it.startsWith("aac")) throw Refused(it) else it })
        assertEquals("this phone's own player keeps its order", listOf("opus160", "aac128", "opus70", "aac48"), failover.urls(url))
        assertEquals("opus160", failover.open(url, refused) { it })
    }

    @Test fun freshLinksOfAReorderedSongComeInTheSameOrder() {
        val failover = StreamFailover()
        val url = failover.offer(listOf("opus1", "aac1")) { listOf("opus2", "aac2") }
        val tried = mutableListOf<String>()
        val opened = failover.open(failover.reordered(url) { it.startsWith("aac") }, refused) { tried += it; if (it.endsWith("1")) throw Refused(it) else it }
        assertEquals("aac2", opened)
        assertEquals(listOf("aac1", "opus1", "aac2"), tried)
    }

    @Test fun aSongWithoutThePreferredFormatOrWithoutAnEntryStaysAsItIs() {
        val failover = StreamFailover()
        val url = failover.offer(listOf("opus160", "opus70"))
        assertEquals(url, failover.reordered(url) { it.startsWith("aac") })
        assertEquals(listOf("opus160", "opus70"), failover.urls(url))
        assertEquals("https://server/song.mp3", failover.reordered("https://server/song.mp3") { true })
    }

    @Test fun aServerThatDoesNotAnswerIsTriedOnceAndTheSongIsLookedUpAgain() {
        val failover = StreamFailover()
        var refreshes = 0
        val url = failover.offer(listOf("https://dead/a", "https://dead/b", "https://dead/c")) { refreshes++; listOf("https://alive/a") }
        val tried = mutableListOf<String>()
        val open = { failover.open(url, refused, silent = { it is java.net.SocketTimeoutException }) { tried += it; if ("dead" in it) throw java.net.SocketTimeoutException() else it } }
        assertEquals("https://alive/a", open())
        assertEquals(listOf("https://dead/a", "https://alive/a"), tried)
        tried.clear()
        assertEquals("https://alive/a", open())
        assertEquals("the dead link is gone for good", listOf("https://alive/a"), tried)
        assertEquals(1, refreshes)
    }

    @Test fun aLookUpThatFailedOnADeadNetworkDoesNotBlockTheNextOne() {
        val failover = StreamFailover()
        var online = false
        val url = failover.offer(listOf("https://one/a")) { if (online) listOf("https://two/a") else null }
        val silent = { e: Exception -> e is java.net.SocketTimeoutException }
        assertThrows(IOException::class.java) { failover.open(url, refused, silent = silent) { throw java.net.SocketTimeoutException() } }
        online = true
        assertEquals("https://two/a", failover.open(url, refused, silent = silent) { if ("one" in it) throw Refused(it) else it })
    }

    @Test fun aServerThatStopsAnsweringMidSongIsLeftForAFreshLinkOfTheSameFile() {
        val failover = StreamFailover { a, b -> a.last() == b.last() }
        val url = failover.offer(listOf("https://one/a", "https://one/b")) { listOf("https://two/b", "https://two/a") }
        assertEquals("https://one/a", failover.open(url, refused) { it })
        val opened = failover.open(url, refused, resumed = true, silent = { it is java.net.SocketTimeoutException }) { if ("one" in it) throw java.net.SocketTimeoutException() else it }
        assertEquals("https://two/a", opened)
    }

    @Test fun whenEveryStreamIsRefusedTheLastRefusalSurfaces() {
        val failover = StreamFailover()
        val url = failover.offer(listOf("a", "b"))
        val error = assertThrows(Refused::class.java) { failover.open(url, refused) { throw Refused(it) } }
        assertEquals("b", error.url)
    }

    @Test fun whenEveryStreamIsRefusedTheyAreFetchedAgainOnce() {
        val failover = StreamFailover()
        var refreshes = 0
        val url = failover.offer(listOf("a", "b")) { refreshes++; listOf("c", "d") }
        val tried = mutableListOf<String>()
        assertEquals("d", failover.open(url, refused) { tried += it; if (it != "d") throw Refused(it) else it })
        assertEquals(listOf("a", "b", "c", "d"), tried)
        assertEquals(1, refreshes)
        assertThrows(Refused::class.java) { failover.open(url, refused) { throw Refused(it) } }
        assertEquals(1, refreshes)
    }

    @Test fun aResumedReadOnlyContinuesTheSameFileFromAFreshLink() {
        val failover = StreamFailover { a, b -> a.first() == b.first() }
        val url = failover.offer(listOf("a1", "b1")) { listOf("b2", "a2") }
        val tried = mutableListOf<String>()
        assertEquals("a2", failover.open(url, refused, resumed = true) { tried += it; if (it.endsWith("1")) throw Refused(it) else it })
        assertEquals(listOf("a1", "a2"), tried)
    }

    @Test fun aResumedReadThatIsTriedAgainStaysInItsFile() {
        val failover = StreamFailover { a, b -> a.first() == b.first() }
        val url = failover.offer(listOf("a1", "b1"))
        assertEquals("b1", failover.open(url, refused) { if (it == "a1") throw Refused(it) else it })
        repeat(2) {
            val error = assertThrows(Refused::class.java) { failover.open(url, refused, resumed = true) { if (it == "b1") throw Refused(it) else it } }
            assertEquals("b1", error.url)
        }
    }

    @Test fun aCachedPartGoesOnInTheStreamItCameFrom() {
        val failover = StreamFailover()
        val url = failover.offer(listOf("a", "b"))
        assertTrue(failover.prefer(url) { it == "b" })
        assertEquals("b", failover.open(url, refused, resumed = true) { it })
        assertFalse(failover.prefer(url) { it == "c" })
        assertTrue("a song with one stream isn't registered", failover.prefer("x") { it == "x" })
    }

    @Test fun aChosenStreamThatStopsAnsweringFallsThroughAgain() {
        val failover = StreamFailover()
        val url = failover.offer(listOf("a", "b"))
        assertEquals("a", failover.open(url, refused) { it })
        assertEquals("b", failover.open(url, refused) { if (it == "a") throw Refused(it) else it })
    }
}
