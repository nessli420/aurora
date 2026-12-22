package com.aurora.music.data.remote

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch

internal fun Interceptor.Chain.reply(code: Int, body: String = "", vararg headers: Pair<String, String>): Response =
    Response.Builder().request(request()).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
        .apply { headers.forEach { (name, value) -> header(name, value) } }.body(body.toResponseBody()).build()

internal fun answering(answer: (Interceptor.Chain) -> Response) = OkHttpClient.Builder().addInterceptor(answer).build()

// a server that never answers; the request only ends when it is cut
internal fun silent(asked: CountDownLatch) = answering { chain ->
    asked.countDown()
    while (!chain.call().isCanceled()) Thread.sleep(5)
    throw IOException("cut")
}

class SoundCloudClientTest {
    private val old = "o".repeat(32)

    @Test fun whatSoundCloudRefusesIsToldApartFromAFailure() = runBlocking {
        suspend fun failure(code: Int): Exception {
            val client = SoundCloudClient(null, http = answering { it.reply(code) }, savedClientId = { old })
            return try { client.get("/tracks/1"); error("answered $code") } catch (e: IOException) { e }
        }
        assertEquals(listOf(true, true, false, false), listOf(404, 410, 400, 422).map { (failure(it) as SoundCloudRefusedException).gone })
        assertEquals(IOException::class.java, failure(500).javaClass)
        assertTrue(failure(429) is SoundCloudRateLimitException)

        // a 403 counts once a client id read from the site is turned down as well
        val site = answering { chain ->
            when (chain.request().url.host) {
                "soundcloud.com" -> chain.reply(200, """<script src="https://a-v2.sndcdn.com/assets/app.js">""")
                "a-v2.sndcdn.com" -> chain.reply(200, """client_id:"$old"""")
                else -> chain.reply(403)
            }
        }
        try { SoundCloudClient(null, http = site, savedClientId = { old }).get("/tracks/1"); fail("allowed") }
        catch (e: SoundCloudRefusedException) { assertEquals(false, e.gone) }
    }

    @Test fun aRequestEndsWithTheWaitForIt() = runBlocking {
        val asked = CountDownLatch(1)
        val client = SoundCloudClient(null, http = silent(asked), savedClientId = { old })
        val started = System.nanoTime()
        assertNull(withTimeoutOrNull(300) { client.get("/tracks/1") })
        assertEquals(0, asked.count)
        assertTrue("the time limit has to hold", System.nanoTime() - started < 10_000_000_000L)
    }
}
