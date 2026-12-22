package com.aurora.music.data.remote

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class LossWatchTest {
    private var failure: IOException? = null
    private val losses = LossWatch()
    private val http = OkHttpClient.Builder().addInterceptor(losses).addInterceptor { chain ->
        failure?.let { throw it }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("").body("found".toResponseBody()).build()
    }.build()

    // like the resolvers, which answer null when a call fails
    private fun look(): String? = runCatching {
        http.newCall(Request.Builder().url("https://music.example/").build()).execute().use { it.body!!.string() }
    }.getOrNull()

    @Test fun aLostConnectionIsNotMistakenForASongWithoutAStream() {
        assertEquals("found", losses.orThrow { look() })
        assertNull(losses.orThrow { look(); null })
        failure = UnknownHostException("music.example")
        assertThrows(UnknownHostException::class.java) { losses.orThrow { look() } }
        // another client found it after all
        assertEquals("spare", losses.orThrow { look() ?: "spare" })
        assertNull("an earlier loss doesn't count", losses.orThrow { null })
        failure = SSLHandshakeException("untrusted")
        assertNull(losses.orThrow { look() })
    }
}
