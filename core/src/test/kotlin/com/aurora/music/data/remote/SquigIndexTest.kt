package com.aurora.music.data.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class SquigIndexTest {
    private val book = """[{"name":"Moondrop","phones":[{"name":"Aria","file":"Moondrop Aria"},{"name":"Blessing 2","file":["Blessing 2","Blessing 2 Dusk"],"suffix":["","Dusk"]}]}]"""

    private fun serving(test: suspend CoroutineScope.(MockWebServer, SquigClient, String) -> Unit) = MockWebServer().use { server ->
        runBlocking { test(server, SquigClient(), server.url("/").toString().removeSuffix("/")) }
    }

    @Test fun aListThatCouldNotBeLoadedIsNotAMissingHeadphone() = serving { server, client, base ->
        for (answer in listOf(MockResponse().setResponseCode(503), MockResponse().setBody("<html>Checking your browser</html>"))) {
            server.enqueue(answer)
            assertThrows(IOException::class.java) { runBlocking { client.search(base, "aria") } }
        }
        // the failure is not kept
        server.enqueue(MockResponse().setBody(book))
        assertEquals(listOf("Moondrop Aria"), client.search(base, "aria").map { it.name })
        assertTrue(client.search(base, "sundara").isEmpty())
        assertEquals("the list is loaded once", 3, server.requestCount)
    }

    @Test fun typingOnDuringTheFirstDownloadDoesNotStartAnother() = serving { server, client, base ->
        repeat(3) { server.enqueue(MockResponse().setBody(book).setBodyDelay(300, TimeUnit.MILLISECONDS)) }
        val found = listOf("bl", "ble", "blessing").map { typed -> async(Dispatchers.Default) { client.search(base, typed).map { it.name } } }.awaitAll()
        assertEquals(List(3) { listOf("Moondrop Blessing 2", "Moondrop Blessing 2 Dusk") }, found)
        assertEquals(1, server.requestCount)
    }

    @Test fun aSiteThatDoesNotAnswerHoldsUpNoOther() = serving { server, client, base ->
        MockWebServer().use { silent ->
            silent.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val waiting = async(Dispatchers.Default) { runCatching { client.search(silent.url("/").toString().removeSuffix("/"), "aria") } }
            assertTrue(silent.takeRequest(5, TimeUnit.SECONDS) != null)
            server.enqueue(MockResponse().setBody(book))
            withTimeout(5_000) { assertEquals(1, client.search(base, "aria").size) }
            silent.shutdown()
            waiting.await()
        }
    }

    @Test fun aMeasurementThatIsNotThereIsStillJustMissing() = serving { server, client, base ->
        repeat(3) { server.enqueue(MockResponse().setResponseCode(404)) }
        assertNull(client.measurement(base, "Moondrop Aria"))
    }
}
