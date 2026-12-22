package com.aurora.music.data

import com.aurora.music.data.remote.SpotifyClient
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class SpotifyBackendTest {
    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private val server = MockWebServer()
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        chain.proceed(chain.request().newBuilder().url(server.url(url.encodedPath).newBuilder().query(url.query).build()).build())
    }.build()
    private val session = Session(SpotifyClient.API_BASE, "Listener", "r1", "a1", ServerType.SPOTIFY, "me")

    @After fun close() = server.shutdown()

    @Test fun savedAlbumsUseTheLibraryAddress() = runBlocking {
        val asked = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += "${request.method} ${request.path}"
                return json("{}")
            }
        }
        val backend = SpotifyBackend(SpotifyClient(session, { "client" }, http), { 0 }) { it }
        assertTrue(backend.setStarred("x", true, "album"))
        assertTrue(backend.setStarred("x", false, "album"))
        assertEquals(listOf("PUT /v1/me/albums?ids=x", "DELETE /v1/me/albums?ids=x"), asked)
    }

    @Test fun theLibraryReadsEveryPageAndLongPlaylistChangesGoInGroups() = runBlocking {
        val changes = CopyOnWriteArrayList<Int>()
        fun rows(from: Int, total: Int, row: (Int) -> String) = (from until minOf(from + 50, total)).joinToString(",", transform = row)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val offset = url.queryParameter("offset")?.toInt() ?: 0
                fun next(total: Int, from: Int = offset) = if (from + 50 < total) "\"more\"" else "null"
                return when (url.encodedPath) {
                    "/v1/me/albums" -> json("""{"items":[${rows(offset, 120) { """{"album":{"id":"al$it","name":"Album $it"}}""" }}],"total":120,"next":${next(120)}}""")
                    "/v1/me/playlists" -> json("""{"items":[${rows(offset, 51) { """{"id":"pl$it","name":"Playlist $it"}""" }}],"total":51,"next":${next(51)}}""")
                    "/v1/me/following" -> {
                        val from = url.queryParameter("after")?.removePrefix("ar")?.toInt()?.plus(1) ?: 0
                        json("""{"artists":{"items":[${rows(from, 101) { """{"id":"ar$it","name":"Artist $it"}""" }}],"total":101,"next":${next(101, from)}}}""")
                    }
                    "/v1/playlists/p/tracks" -> json("{}").also { changes += Regex("spotify:track:").findAll(request.body.readUtf8()).count() }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val backend = SpotifyBackend(SpotifyClient(session, { "client" }, http), { 0 }) { it }
        assertEquals(List(120) { "al$it" }, backend.allAlbums().map { it.id })
        assertEquals(List(101) { "ar$it" }, backend.allArtists().map { it.id })
        assertEquals(List(51) { "pl$it" }, backend.allPlaylists().map { it.id })
        assertTrue(backend.starredIds().containsAll(listOf("al119", "ar100")))
        assertTrue(backend.addToPlaylist("p", List(230) { "t$it" }))
        assertTrue(backend.removeFromPlaylist("p", List(101) { "t$it" }))
        assertEquals(listOf(100, 100, 30, 100, 1), changes)
    }
}
