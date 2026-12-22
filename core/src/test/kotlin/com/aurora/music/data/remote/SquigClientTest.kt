package com.aurora.music.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class SquigClientTest {
    private val server = MockWebServer()
    private val client = SquigClient()
    private val base get() = server.url("/").toString().trimEnd('/')
    private val phones = """[{"name":"Moondrop","phones":[{"name":"Aria","file":"Moondrop Aria"},{"name":"Blessing 2","file":["B2","B2 Dusk"]}]}]"""

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun assertFails(why: String) = runBlocking {
        try {
            client.search(base, "aria")
            fail("$why must not look like a search without results")
        } catch (_: IOException) {
        }
    }

    @Test fun aSiteThatCannotBeReachedIsNotAnEmptyAnswer() {
        server.enqueue(MockResponse().setResponseCode(503))
        assertFails("an error of the site")
        server.enqueue(MockResponse().setBody("<html>Sign in to the hotel network</html>"))
        assertFails("another page")
        server.enqueue(MockResponse().setBody(phones))
        assertEquals("the next search asks again", listOf("Moondrop Aria"), runBlocking { client.search(base, "aria") }.map { it.name })
        assertTrue(runBlocking { client.search(base, "hd 600") }.isEmpty())
        assertEquals(3, server.requestCount)
    }

    @Test fun searchesMadeWhileTypingShareOneDownload() {
        server.enqueue(MockResponse().setBody(phones).setBodyDelay(400, TimeUnit.MILLISECONDS))
        val found = runBlocking(Dispatchers.Default) {
            listOf("mo", "moo", "moon", "moond").map { async { client.search(base, it).size } }.awaitAll()
        }
        assertEquals(listOf(3, 3, 3, 3), found)
        assertEquals(1, server.requestCount)
    }
}
