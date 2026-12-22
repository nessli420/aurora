package com.aurora.music.data

import com.aurora.music.data.remote.SoundCloudRateLimitException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class PagedListingTest {
    private val pages = listOf(listOf("a", "b"), listOf("b", "c"), listOf("d"))
    private var asked = 0
    private var read = 0
    private var fail: (Int) -> Exception? = { null }
    private fun listing() = PagedListing<String>({ it }) {
        asked++
        fail(asked)?.let { throw it }
        val page = pages[read]
        PagedListing.Page(page, last = ++read == pages.size)
    }

    @Test fun onlyAsManyPagesAreReadAsSomebodyNeeds() = runTest {
        val listing = listing()
        val first = listing.upTo(1)
        assertEquals(listOf("a"), first)
        assertEquals(listOf("a", "b"), listing.upTo(2))
        assertEquals(1, asked)
        assertFalse(listing.isWhole(first))
        val all = listing.upTo(100)
        assertEquals("an entry two pages share counts once", listOf("a", "b", "c", "d"), all)
        assertTrue(listing.isWhole(all))
        assertFalse(listing.isWhole(first))
        listing.upTo(100)
        assertEquals(3, asked)
    }

    @Test fun aPageThatFailsOnceIsAskedForAgain() = runTest {
        fail = { if (it == 2) IOException("no connection") else null }
        assertEquals(listOf("a", "b", "c", "d"), listing().upTo(100))
        assertEquals(4, asked)
    }

    @Test fun whatWasReadStaysWhenAPageKeepsFailing() = runTest {
        fail = { if (it in 2..3) IOException("no connection") else null }
        val listing = listing()
        try { listing.upTo(100); fail("a list with a missing page passed for a whole one") } catch (_: IOException) { }
        assertEquals(listOf("a", "b", "c", "d"), listing.upTo(100))
        assertEquals("the first page isn't read twice", 5, asked)
    }

    @Test fun aRefusalIsNotAskedAgain() = runTest {
        fail = { SoundCloudRateLimitException() }
        try { listing().upTo(100); fail("refused") } catch (_: SoundCloudRateLimitException) { }
        assertEquals(1, asked)
    }

    @Test fun aListingIsSharedUntilAChangeAndGoesAfterItsTime() = runBlocking {
        val kept = ListingCache()
        val first = kept.get("songs") { listing() }
        assertSame(first, kept.get("songs") { listing() })
        assertNotSame("one that is out of date is read anew", first, kept.get("songs", { false }) { listing() })
        kept.clear()
        assertEquals(0, kept.size)

        val short = ListingCache(keepMs = 30)
        short.get("songs") { listing() }.upTo(100)
        withTimeout(5_000) { while (short.size > 0) delay(10) }
    }
}
