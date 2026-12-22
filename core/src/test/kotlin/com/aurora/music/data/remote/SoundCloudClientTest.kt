package com.aurora.music.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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
    private val site = AtomicInteger()

    // a site that gives this id, and an api that takes nothing but an id it likes. all of the first calls arrive before any is refused
    private fun http(gives: String, takes: String, together: Int): OkHttpClient {
        val arrived = CountDownLatch(together)
        return answering { chain ->
            val url = chain.request().url
            when {
                url.host == "soundcloud.com" -> { site.incrementAndGet(); chain.reply(200, """<script src="https://a-v2.sndcdn.com/assets/app.js">""") }
                url.host == "a-v2.sndcdn.com" -> chain.reply(200, """client_id:"$gives"""")
                url.queryParameter("client_id") == takes -> chain.reply(200, """{"ok":true}""")
                else -> { arrived.countDown(); arrived.await(5, TimeUnit.SECONDS); chain.reply(401) }
            }
        }
    }

    @Test fun callsRefusedTogetherLookTheClientIdUpOnce() = runBlocking {
        val fresh = "f".repeat(32)
        val client = SoundCloudClient(null, http = http(gives = fresh, takes = fresh, together = 3), savedClientId = { old })
        val answers = List(3) { async(Dispatchers.IO) { client.get("/tracks/$it") } }.awaitAll()
        assertTrue(answers.all { it.asJsonObject.get("ok").asBoolean })
        assertEquals(1, site.get())
    }

    @Test fun theSameIdAgainIsNotLookedUpByEveryCall() = runBlocking {
        val client = SoundCloudClient(null, http = http(gives = old, takes = "none", together = 3), savedClientId = { old })
        val answers = List(3) { async(Dispatchers.IO) { runCatching { client.get("/tracks/$it") } } }.awaitAll()
        assertTrue(answers.all { it.exceptionOrNull() is IOException })
        assertEquals(1, site.get())
    }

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

    @Test fun aRefusalAfterTheLoginWasRenewedIsNoExpiredLogin() = runBlocking {
        fun login(name: String) = "h." + Base64.getUrlEncoder().withoutPadding().encodeToString("""{"exp":4102444800,"name":"$name"}""".toByteArray()) + ".s"
        val http = answering { chain ->
            when {
                chain.request().url.encodedPath == "/n/api/refresh-token" -> chain.reply(200, "", "Set-Cookie" to "oauth_token=${login("new")}; Path=/")
                chain.request().url.host == "soundcloud.com" -> chain.reply(200, """<script src="https://a-v2.sndcdn.com/assets/app.js">""")
                chain.request().url.host == "a-v2.sndcdn.com" -> chain.reply(200, """client_id:"$old"""")
                else -> chain.reply(if (chain.request().header("Authorization") == "OAuth ${login("new")}") 403 else 401)
            }
        }
        val client = SoundCloudClient({ SoundCloudWebSession("oauth_token=${login("old")}; oauth_refresh_token=r1") }, http = http, savedClientId = { old })
        try { client.get("/tracks/1"); fail("allowed") }
        catch (e: IOException) { assertEquals(SoundCloudRefusedException::class.java, e.javaClass) }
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
