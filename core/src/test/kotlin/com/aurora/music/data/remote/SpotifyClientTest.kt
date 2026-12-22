package com.aurora.music.data.remote

import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.HttpException
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SpotifyClientTest {
    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    // like spotify, each renewal hands out a new refresh token and retires the one it was made with
    private inner class Accounts : Dispatcher() {
        val renewedWith = CopyOnWriteArrayList<String>()
        @Volatile var access = "a1"
        @Volatile var refresh = "r1"
        @Volatile var refusedTogether = CountDownLatch(0)

        override fun dispatch(request: RecordedRequest): MockResponse {
            if (request.requestUrl!!.encodedPath == "/api/token") return synchronized(this) {
                val sent = request.body.readUtf8().split('&').first { it.startsWith("refresh_token=") }.substringAfter('=').let { URLDecoder.decode(it, "UTF-8") }
                renewedWith += sent
                if (sent != refresh) return@synchronized MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}""")
                val next = renewedWith.size + 1
                access = "a$next"
                refresh = "r$next"
                json("""{"access_token":"$access","refresh_token":"$refresh","expires_in":3600}""")
            }
            if (request.getHeader("Authorization") == "Bearer $access") return json("""{"id":"me"}""")
            refusedTogether.countDown()
            refusedTogether.await(5, TimeUnit.SECONDS)
            return MockResponse().setResponseCode(401)
        }
    }

    private val accounts = Accounts()
    private val server = MockWebServer().apply { dispatcher = accounts }
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        chain.proceed(chain.request().newBuilder().url(server.url(url.encodedPath).newBuilder().query(url.query).build()).build())
    }.build()
    private val session = Session(SpotifyClient.API_BASE, "Listener", "r1", "a1", ServerType.SPOTIFY, "me")

    @After fun close() = server.shutdown()

    @Test fun requestsRefusedTogetherRenewOnceAndTheNextHourUsesTheNewRefreshToken() = runBlocking {
        val saved = CopyOnWriteArrayList<Pair<String, String>>()
        val client = SpotifyClient(session, { "client" }, http) { token, refresh -> saved += token to refresh }
        suspend fun fourAtOnce() = withTimeout(20_000) { List(4) { async(Dispatchers.IO) { client.api.me().id } }.awaitAll() }

        accounts.access = "expired"
        accounts.refusedTogether = CountDownLatch(4)
        assertEquals(List(4) { "me" }, fourAtOnce())
        assertEquals(listOf("r1"), accounts.renewedWith)
        assertEquals(listOf("a2" to "r2"), saved)

        accounts.access = "expired"
        accounts.refusedTogether = CountDownLatch(4)
        assertEquals(List(4) { "me" }, fourAtOnce())
        assertEquals(listOf("r1", "r2"), accounts.renewedWith)
        assertEquals(listOf("a2" to "r2", "a3" to "r3"), saved)
    }

    @Test fun aLoginThatCannotBeRenewedStillAnswersWithTheRefusal() = runBlocking {
        accounts.access = "expired"
        accounts.refresh = "another"
        val client = SpotifyClient(session, { "client" }, http) { _, _ -> error("Nothing to save") }
        val refused = runCatching { client.api.me() }.exceptionOrNull()
        assertEquals(401, (refused as HttpException).code())
    }

    @Test fun aClientIdThatIsKnownOnlyLaterStillRenewsTheLogin() = runBlocking {
        accounts.access = "expired"
        var id = ""
        val client = SpotifyClient(session, { id }, http)
        assertEquals(401, (runCatching { client.api.me() }.exceptionOrNull() as HttpException).code())
        assertEquals(emptyList<String>(), accounts.renewedWith)
        id = "client"
        assertEquals("me", client.api.me().id)
    }

    @Test fun anAnswerThatCannotBeSavedStillServesTheRequest() = runBlocking {
        accounts.access = "expired"
        val client = SpotifyClient(session, { "client" }, http) { _, _ -> throw java.io.IOException("disk full") }
        assertEquals("me", client.api.me().id)
    }
}
