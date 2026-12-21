package com.aurora.music.data

import com.aurora.music.data.remote.JellyfinClient
import com.aurora.music.data.remote.SpPaging
import com.aurora.music.data.remote.SpSavedTrack
import com.aurora.music.data.remote.SpTrack
import com.aurora.music.data.remote.SpotifyApi
import com.aurora.music.data.remote.SpotifyGraphql
import com.aurora.music.data.remote.SpotifyGraphqlException
import com.aurora.music.data.remote.testClientInfo
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.lang.reflect.Proxy

class PlaylistProviderPagesTest {
    private fun response(json: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(json)

    @Test fun jellyfinPartialPageReportsItsTotalAndFailedReadIsNotAnEmptyPlaylist() = runBlocking {
        MockWebServer().use { server ->
            val header = """{"Id":"p","Name":"Playlist"}"""
            server.enqueue(response(header))
            server.enqueue(response("""{"Items":[{"Id":"a","Name":"Song"}],"TotalRecordCount":2}"""))
            server.enqueue(response(header))
            server.enqueue(MockResponse().setResponseCode(503))
            val session = Session(server.url("/").toString(), "alice", "", "token", ServerType.JELLYFIN, "alice")
            val backend = JellyfinBackend(JellyfinClient(session, testClientInfo), { 0 }) { it }
            val first = backend.detail("playlist", "p")!!
            assertEquals(2, first.info.songCount)
            assertEquals(listOf("a"), first.tracks.map { it.id })
            assertNull(backend.detail("playlist", "p"))
        }
    }

    @Test fun spotifyApiPagesByRawEntriesAndKeepsRepeatedPlayableTracks() = runBlocking {
        MockWebServer().use { server ->
            val song = """{"item":{"type":"track","id":"a","name":"Song"}}"""
            val first = """{"items":[$song,null,{"item":{"id":"e","type":"episode"}},{"item":{"id":"b","is_playable":false}}],"total":5}"""
            val last = """{"items":[$song],"total":5}"""
            server.enqueue(response(first))
            server.enqueue(response(last))
            val api = Retrofit.Builder().baseUrl(server.url("/")).addConverterFactory(GsonConverterFactory.create())
                .build().create(SpotifyApi::class.java)
            val backend = SpotifyBackend(Session("spotify", "alice", "", "token", ServerType.SPOTIFY), api, { 0 }) { it }
            assertEquals(listOf("a", "a"), backend.collectionTracks("playlist", "p").map { it.id })
            assertEquals("0", server.takeRequest().requestUrl!!.queryParameter("offset"))
            assertEquals("4", server.takeRequest().requestUrl!!.queryParameter("offset"))

            server.enqueue(response("""{"id":"p","name":"Playlist"}"""))
            server.enqueue(response(first))
            server.enqueue(response(last))
            val detail = backend.detail("playlist", "p")!!
            assertEquals(listOf("a"), detail.tracks.map { it.id })
            assertEquals(listOf("a"), backend.detailPage("playlist", "p", detail.tracks.size).map { it.id })
            server.takeRequest()
            server.takeRequest()
            assertEquals("4", server.takeRequest().requestUrl!!.queryParameter("offset"))
        }
    }

    @Test fun spotifyWebCountsUnavailableRowsAndRejectsIncompleteResponses() = runBlocking {
        val offsets = mutableListOf<Int>()
        var incomplete = false
        val gql = object : SpotifyGraphql {
            override suspend fun spclient(path: String, body: JsonObject?): JsonObject = error("unused")
            override suspend fun query(operation: String, variables: JsonObject): JsonObject {
                val offset = variables["offset"].asInt.also(offsets::add)
                val song = """{"itemV2":{"data":{"__typename":"Track","uri":"spotify:track:a","name":"Song"}}}"""
                val unavailable = """{"itemV2":{"data":{"__typename":"Track","uri":"spotify:track:b","name":"Hidden","playability":{"playable":false}}}}"""
                val items = if (offset == 0) "$song,null,$unavailable" else if (incomplete) "" else song
                return JsonParser.parseString("""{"playlistV2":{"content":{"totalCount":4,"items":[$items]}}}""").asJsonObject
            }
        }
        val backend = SpotifyWebBackend(Session("spotify", "alice", "", "token", ServerType.SPOTIFY), gql) { it }
        assertEquals(listOf("a", "a"), backend.collectionTracks("playlist", "p").map { it.id })
        assertEquals(listOf(0, 3), offsets)
        incomplete = true
        try { backend.collectionTracks("playlist", "p"); fail("An incomplete playlist was accepted") }
        catch (_: IllegalStateException) { }
    }

    private val spotify = Session("spotify", "alice", "", "token", ServerType.SPOTIFY)

    // 300 liked songs whose page at offset 100 fails as often as asked
    private class LikedPages(var failures: Int) : SpotifyGraphql {
        val asked = mutableListOf<Int>()
        override suspend fun spclient(path: String, body: JsonObject?): JsonObject = error("unused")
        override suspend fun query(operation: String, variables: JsonObject): JsonObject {
            val offset = variables["offset"].asInt.also(asked::add)
            if (offset == 100 && failures-- > 0) throw SpotifyGraphqlException("$operation timed out")
            val items = (offset until minOf(offset + 100, 300)).joinToString(",") { """{"track":{"_uri":"spotify:track:t$it","data":{"name":"Song $it"}}}""" }
            return JsonParser.parseString("""{"me":{"library":{"tracks":{"totalCount":300,"items":[$items]}}}}""").asJsonObject
        }
    }

    @Test fun spotifyWebAsksAgainForALikedPageAndNeverKeepsAListWithAGap() = runTest {
        val once = SpotifyWebBackend(spotify, LikedPages(failures = 1)) { it }
        assertEquals(List(300) { "t$it" }, once.starredSongs().map { it.id })

        val pages = LikedPages(failures = Int.MAX_VALUE)
        val backend = SpotifyWebBackend(spotify, pages) { it }
        assertEquals(List(300) { "t$it" } - List(100) { "t${100 + it}" }.toSet(), backend.starredSongs().map { it.id })
        pages.failures = 0
        assertEquals(List(300) { "t$it" }, backend.starredSongs().map { it.id })
        // the whole list is kept, so only its first page is looked at from now on
        pages.asked.clear()
        assertEquals(300, backend.starredSongs().size)
        assertEquals(listOf(0), pages.asked)
    }

    @Test fun spotifyWebTellsAFailedPageFromTheEndOfTheList() = runBlocking {
        val backend = SpotifyWebBackend(spotify, LikedPages(failures = 1)) { it }
        try { backend.detailPage("liked", "", 100); fail("A failed page passed for the end") } catch (_: SpotifyGraphqlException) { }
        assertEquals(List(100) { "t${100 + it}" }, backend.detailPage("liked", "", 100).map { it.id })
        assertTrue(backend.detailPage("liked", "", 300).isEmpty())
    }

    private fun spotifyApi(answer: (method: String, args: Array<Any?>) -> Any) = Proxy.newProxyInstance(SpotifyApi::class.java.classLoader,
        arrayOf(SpotifyApi::class.java)) { _, method, args -> answer(method.name, args) } as SpotifyApi

    @Test fun spotifyApiAsksAgainForALikedPageAndNeverKeepsAListWithAGap() = runTest {
        var failures = 1
        val asked = mutableListOf<Int>()
        val backend = SpotifyBackend(spotify, spotifyApi { method, args ->
            assertEquals("savedTracks", method)
            val offset = (args[1] as Int).also(asked::add)
            check(offset != 50 || failures-- <= 0) { "timed out" }
            SpPaging((offset until minOf(offset + 50, 120)).map { SpSavedTrack(SpTrack("t$it", "Song $it")) }, "more".takeIf { offset + 50 < 120 }, 120)
        }, { 0 }) { it }
        failures = 100
        assertEquals(50, backend.starredSongs().size)
        failures = 1
        asked.clear()
        assertEquals(List(120) { "t$it" }, backend.starredSongs().map { it.id })
        assertEquals(listOf(0, 50, 50, 100), asked)
        assertEquals(120, backend.starredSongs().size)
        assertEquals(4, asked.size)
    }

    @Test fun spotifyApiEndsAPlaylistItMayNotReadButReportsOtherFailures() = runBlocking {
        var code = 403
        val backend = SpotifyBackend(spotify, spotifyApi { _, _ -> throw HttpException(Response.error<Any>(code, "".toResponseBody(null))) }, { 0 }) { it }
        assertTrue(backend.detailPage("playlist", "p", 100).isEmpty())
        code = 502
        try { backend.detailPage("playlist", "p", 100); fail("A failed page passed for the end") } catch (_: HttpException) { }
        try { backend.detailPage("liked", "", 50); fail("A failed page passed for the end") } catch (_: HttpException) { }
    }
}
