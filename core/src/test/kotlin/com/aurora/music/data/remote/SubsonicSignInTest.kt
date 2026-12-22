package com.aurora.music.data.remote

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class SubsonicSignInTest {
    private val versions = CopyOnWriteArrayList<String?>()

    // a server that speaks one version and refuses clients that claim a newer one, or everybody with another error
    private fun serving(version: String, refusal: Int = 30, accepts: (String) -> Boolean, block: suspend (String) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val asked = request.requestUrl!!.queryParameter("v")
                    versions += asked
                    val body = if (accepts(asked.orEmpty())) """"status":"ok"""" else """"status":"failed","error":{"code":$refusal,"message":"No"}"""
                    return MockResponse().setHeader("Content-Type", "application/json").setBody("""{"subsonic-response":{$body,"version":"$version"}}""")
                }
            }
            block(server.url("/").toString())
        }
    }

    @Test fun anOlderServerIsAskedAgainInItsOwnVersion() = serving("1.15.0", accepts = { it == "1.15.0" }) { address ->
        val (session, answer) = SubsonicClient.signIn(address, "listener", "password")
        assertTrue(answer.isOk)
        assertEquals("1.15.0", session.clientVersion)
        val client = SubsonicClient(session)
        assertTrue(client.api.ping().response.isOk)
        assertEquals(listOf("1.16.1", "1.15.0", "1.15.0"), versions)
        listOf(client.streamUrl("1", 0, "raw"), client.coverArtUrl("1")).forEach { assertEquals("1.15.0", it.toHttpUrl().queryParameter("v")) }
    }

    @Test fun aCurrentServerIsAskedOnce() = serving("1.16.1", accepts = { true }) { address ->
        val (session, answer) = SubsonicClient.signIn(address, "listener", "password")
        assertTrue(answer.isOk)
        assertTrue(session.clientVersion.isNullOrEmpty())
        assertEquals(listOf<String?>("1.16.1"), versions)
    }

    @Test fun aServerWithoutTokensAndAWrongPasswordAreNotAskedAgain() {
        serving("1.12.0", accepts = { false }) { assertFalse(SubsonicClient.signIn(it, "listener", "password").second.isOk) }
        serving("1.15.0", refusal = 40, accepts = { false }) { assertFalse(SubsonicClient.signIn(it, "listener", "password").second.isOk) }
        assertEquals(listOf<String?>("1.16.1", "1.16.1"), versions)
    }
}
