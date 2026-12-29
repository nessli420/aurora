package com.aurora.music.ui.rating

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

// stands in for the whole internet: musicbrainz, metabrainz and listenbrainz answer, nobody else is there
internal class FakeBrainz : AutoCloseable {
    @Volatile var online = true
    // the only one listenbrainz takes
    @Volatile var listenerToken: String? = "token"
    // off while musicbrainz.org turns away what metabrainz.org still renews
    @Volatile var takesRatings = true
    // runs before sent stars are answered
    @Volatile var rating: () -> Unit = {}
    // runs before stars that were read are answered
    @Volatile var reading: () -> Unit = {}
    // runs before a renewed login is answered
    @Volatile var renewing: () -> Unit = {}
    // what arrived, such as "GET musicbrainz.org/ws/2/recording/<id>"
    val asked = CopyOnWriteArrayList<String>()
    // stars by id, as musicbrainz has them now
    val stars = ConcurrentHashMap<String, Int>()
    // love and hate by id
    val feelings = ConcurrentHashMap<String, Int>()
    // titles of the listens it took
    val listens = CopyOnWriteArrayList<String>()
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request)
        }
        start()
    }

    val web: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        if (!online) throw IOException("offline")
        val request = chain.request()
        val here = request.url.newBuilder().scheme("http").host("127.0.0.1").port(server.port).build()
        chain.proceed(request.newBuilder().url(here).header("X-Site", request.url.host).build())
    }.build()

    fun ratings() = asked.filter { "brainz.org" in it }

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun answer(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        val path = url.encodedPath
        val body = request.body.readUtf8()
        asked += "${request.method} ${request.getHeader("X-Site")}$path"
        val signedIn = request.getHeader("Authorization") != null
        return when (request.getHeader("X-Site")) {
            "metabrainz.org" -> when (path) {
                "/oauth2/userinfo" -> json("""{"username":"alice"}""")
                "/oauth2/token" -> {
                    if ("grant_type=refresh_token" in body) renewing()
                    json("""{"access_token":"new-access","refresh_token":"new-refresh","expires_in":3600}""")
                }
                else -> MockResponse()
            }
            "api.listenbrainz.org" -> {
                val known = request.getHeader("Authorization") == "Token $listenerToken"
                when {
                    path == "/1/validate-token" -> json("""{"valid":$known,"user_name":"alice"}""")
                    // anybody can read these
                    request.method == "GET" -> url.queryParameter("recording_mbids").let { json("""{"feedback":[{"recording_mbid":"$it","score":${feelings[it] ?: 0}}]}""") }
                    !known -> json("""{"code":401,"error":"Invalid authorization token."}""", 401)
                    else -> {
                        FELT.find(body)?.let { feelings[it.groupValues[1]] = it.groupValues[2].toInt() }
                        LISTENED.find(body)?.let { listens += it.groupValues[1] }
                        json("""{"status":"ok"}""")
                    }
                }
            }
            "musicbrainz.org" -> when {
                path == "/ws/2/rating" -> {
                    if (!signedIn || !takesRatings) return MockResponse().setResponseCode(401)
                    rating()
                    RATED.findAll(body).forEach { stars[it.groupValues[1]] = it.groupValues[2].toInt() / 20 }
                    MockResponse().setHeader("Content-Type", "application/xml").setBody("<metadata><message><text>OK</text></message></metadata>")
                }
                "ratings" in url.queryParameter("inc").orEmpty() -> {
                    val id = url.pathSegments.last()
                    json("""{"id":"$id","rating":{"value":3.9,"votes-count":16},"user-rating":{"value":${stars[id]}}}""").also { reading() }
                }
                path == "/ws/2/recording/$TIDEWATER" -> json(TIDEWATER_FOUND)
                path in INTERLUDES.map { "/ws/2/recording/$it" } -> json("""{"id":"${url.pathSegments.last()}","title":"Interlude","length":10000,$BY}""")
                path == "/ws/2/recording" -> json("""{"recordings":[${if ("Tidewater" in url.queryParameter("query").orEmpty()) TIDEWATER_FOUND else ""}]}""")
                path == "/ws/2/release-group" -> json("""{"release-groups":[${if ("Harbour Nights" in url.queryParameter("query").orEmpty()) SOUNDTRACK_FOUND else ALBUM_FOUND}]}""")
                else -> MockResponse().setResponseCode(404)
            }
            else -> MockResponse().setResponseCode(404)
        }
    }

    override fun close() = server.shutdown()

    companion object {
        const val TIDEWATER = "11111111-1111-4111-8111-111111111111"
        const val ALBUM = "22222222-2222-4222-8222-222222222222"
        const val SOUNDTRACK = "55555555-5555-4555-8555-555555555555"
        val INTERLUDES = listOf("33333333-3333-4333-8333-333333333333", "44444444-4444-4444-8444-444444444444")
        private val RATED = Regex("""id="([^"]+)"><user-rating>(\d+)</user-rating>""")
        private val FELT = Regex(""""recording_mbid":"([^"]+)","score":(-?\d+)""")
        private val LISTENED = Regex(""""track_name":"([^"]+)"""")
        private const val BY = """"artist-credit":[{"name":"Mara Quinn","artist":{"id":"a","name":"Mara Quinn"}}]"""
        private const val ALBUM_FOUND = """{"id":"$ALBUM","title":"Low Winter Sun","primary-type":"Album","first-release-date":"2014-03-01",$BY,"releases":[{"id":"r1","title":"Low Winter Sun","status":"Official"}]}"""
        private const val SOUNDTRACK_FOUND = """{"id":"$SOUNDTRACK","title":"Harbour Nights","primary-type":"Album","secondary-types":["Soundtrack"],"first-release-date":"2016-03-01","artist-credit":[{"name":"Various Artists"}],"releases":[{"id":"r2","title":"Harbour Nights","status":"Official"}]}"""
        private const val TIDEWATER_FOUND = """{"id":"$TIDEWATER","title":"Tidewater","length":10000,"first-release-date":"2014-03-01",$BY,"releases":[{"id":"r1","title":"Low Winter Sun","status":"Official","date":"2014-03-01","release-group":{"id":"$ALBUM","title":"Low Winter Sun","primary-type":"Album"}}]}"""

        // the address the browser goes to after somebody agreed on [page]
        fun agreed(page: String): String = page.toHttpUrl().let { asked ->
            asked.queryParameter("redirect_uri")!!.toHttpUrl().newBuilder().addQueryParameter("code", "good").addQueryParameter("state", asked.queryParameter("state")).build().toString()
        }
    }
}
