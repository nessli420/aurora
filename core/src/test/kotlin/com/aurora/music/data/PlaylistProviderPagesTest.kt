package com.aurora.music.data

import com.aurora.music.data.remote.JellyfinClient
import com.aurora.music.data.remote.SpotifyApi
import com.aurora.music.data.remote.SpotifyGraphql
import com.aurora.music.data.remote.testClientInfo
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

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
}
