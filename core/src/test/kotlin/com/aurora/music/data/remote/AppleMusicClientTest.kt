package com.aurora.music.data.remote

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CountDownLatch

class AppleMusicClientTest {
    private val asked = Collections.synchronizedList(mutableListOf<String>())
    private val tag = Locale.getDefault().toLanguageTag()
    private fun store(id: String) = """{"data":[{"id":"$id","type":"storefronts","attributes":{"supportedLanguageTags":["xx-XX","$tag"]}}]}"""

    @Test fun aFailedLookAtTheStoreCountsForThatCallOnly() = runBlocking {
        var connected = false
        val client = AppleMusicClient(null, answering { chain ->
            val path = chain.request().url.run { encodedPath + (encodedQuery?.let { "?$it" } ?: "") }
            asked += path
            if (!connected) throw IOException("no connection")
            chain.reply(200, if ("storefronts" in path) store(path.substringAfterLast('/')) else "{}")
        }, savedToken = { "token" }, country = { "NL" }, lookAgainMs = 0)
        suspend fun charts() = client.get("/v1/catalog/${client.storefront()}/charts?limit=1")
        try { charts(); fail("no connection") } catch (_: IOException) { }
        connected = true
        asked.clear()
        charts()
        charts()
        assertEquals(listOf("/v1/storefronts/nl", "/v1/storefronts/nl", "/v1/catalog/nl/charts?limit=1&l=$tag", "/v1/catalog/nl/charts?limit=1&l=$tag"), asked)
    }

    @Test fun aCountryWithoutAStoreUsesTheUsOne() = runBlocking {
        val client = AppleMusicClient(null, answering { chain ->
            val path = chain.request().url.encodedPath
            asked += path
            if (path == "/v1/storefronts/aq") chain.reply(404) else chain.reply(200, store("us"))
        }, savedToken = { "token" }, country = { "AQ" })
        assertEquals("us", client.storefront())
        assertEquals("us", client.storefront())
        assertEquals(listOf("/v1/storefronts/aq"), asked)
    }

    // the waits before apple music is given up as busy
    private fun waits(retryAfter: String?): List<Long> = runBlocking {
        val waits = mutableListOf<Long>()
        val client = AppleMusicClient({ AppleMusicWebSession("login", "nl") }, answering { chain ->
            when {
                "storefronts" in chain.request().url.encodedPath -> chain.reply(200, store("nl"))
                retryAfter == null -> chain.reply(429)
                else -> chain.reply(429, "", "Retry-After" to retryAfter)
            }
        }, savedToken = { "token" }, pause = { waits += it })
        try { client.get("/v1/me/library/songs?limit=100"); fail("answered") } catch (_: AppleMusicBusyException) { }
        waits
    }

    @Test fun aBusyAppleMusicIsLeftAloneAsLongAsItAsks() {
        assertEquals(listOf(2_000L, 4_000L, 6_000L), waits(null))
        assertEquals(listOf(3_000L, 3_000L, 3_000L), waits("3"))
        assertEquals("nobody waits a minute for a page", emptyList<Long>(), waits("60"))
    }

    @Test fun aRequestEndsWithTheWaitForIt() = runBlocking {
        val asked = CountDownLatch(1)
        val client = AppleMusicClient({ AppleMusicWebSession("login", "nl") }, silent(asked), savedToken = { "token" })
        val started = System.nanoTime()
        assertNull(withTimeoutOrNull(300) { client.get("/v1/me/library/songs?limit=100") })
        assertEquals(0, asked.count)
        assertTrue("the time limit has to hold", System.nanoTime() - started < 10_000_000_000L)
    }
}
