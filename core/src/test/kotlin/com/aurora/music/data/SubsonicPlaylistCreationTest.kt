package com.aurora.music.data

import com.aurora.music.data.remote.SubsonicClient
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubsonicPlaylistCreationTest {
    private fun backend(server: MockWebServer): SubsonicBackend = SubsonicBackend(
        SubsonicClient(Session(server.url("/").toString().trimEnd('/'), "fixture", "salt", "token")),
        { 0 }, { it },
    )

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    @Test fun rejectedCreationCannotReturnAnExistingSameNamePlaylist() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json("""{"subsonic-response":{"status":"failed","error":{"code":50,"message":"Not authorized"}}}"""))
            server.enqueue(json("""{"subsonic-response":{"status":"ok","playlists":{"playlist":[{"id":"existing","name":"Music"}]}}}"""))
            server.start()
            assertNull(backend(server).createPlaylistWithId("Music"))
            assertEquals(1, server.requestCount)
            assertEquals("/rest/createPlaylist.view", server.takeRequest().requestUrl!!.encodedPath)
        }
    }

    @Test fun successfulOlderServerCreationCanStillLookUpThePlaylistId() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json("""{"subsonic-response":{"status":"ok"}}"""))
            server.enqueue(json("""{"subsonic-response":{"status":"ok","playlists":{"playlist":[{"id":"created","name":"Music"}]}}}"""))
            server.start()
            assertEquals("created", backend(server).createPlaylistWithId("Music"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun anOlderServersLookUpNeverPicksThePlaylistThatWasThereBefore() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json("""{"subsonic-response":{"status":"ok"}}"""))
            server.enqueue(json("""{"subsonic-response":{"status":"ok","playlists":{"playlist":[{"id":"created","name":"Music","songCount":0},{"id":"existing","name":"Music","songCount":40}]}}}"""))
            server.start()
            assertEquals("created", backend(server).createPlaylistWithId("Music"))
        }
    }

    private val queue = (1..250).map { "song-$it" }

    // the ids travel in the address, which only holds so many
    @Test fun aLongQueueIsSavedAHundredSongsAtATimeInItsOrder() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json("""{"subsonic-response":{"status":"ok","playlist":{"id":"created","name":"Queue"}}}"""))
            repeat(3) { server.enqueue(json("""{"subsonic-response":{"status":"ok"}}""")) }
            server.start()
            assertEquals("created", backend(server).createPlaylistWithId("Queue", queue))
            assertEquals(4, server.requestCount)
            server.takeRequest()
            val batches = List(3) { server.takeRequest().requestUrl!!.queryParameterValues("songIdToAdd") }
            assertEquals(listOf(100, 100, 50), batches.map { it.size })
            assertEquals(queue, batches.flatten())
        }
    }

    @Test fun aPlaylistThatCouldNotBeFilledIsTakenBack() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json("""{"subsonic-response":{"status":"ok","playlist":{"id":"created","name":"Queue"}}}"""))
            server.enqueue(json("""{"subsonic-response":{"status":"ok"}}"""))
            server.enqueue(MockResponse().setResponseCode(414))
            server.enqueue(holding(queue.take(100)))
            server.enqueue(json("""{"subsonic-response":{"status":"ok"}}"""))
            server.start()
            assertNull(backend(server).createPlaylistWithId("Queue", queue))
            assertEquals(5, server.requestCount)
            repeat(4) { server.takeRequest() }
            val last = server.takeRequest().requestUrl!!
            assertEquals("/rest/deletePlaylist.view" to "created", last.encodedPath to last.queryParameter("id"))
        }
    }

    // ampache answers with the one it already has
    @Test fun aPlaylistOfThatNameFromBeforeIsNeverDeleted() = runBlocking {
        for (answer in listOf(holding(queue.takeLast(40)), MockResponse().setResponseCode(503))) MockWebServer().use { server ->
            server.enqueue(json("""{"subsonic-response":{"status":"ok","playlist":{"id":"created","name":"Queue","songCount":40}}}"""))
            server.enqueue(MockResponse().setResponseCode(414))
            server.enqueue(answer)
            server.start()
            assertNull(backend(server).createPlaylistWithId("Queue", queue))
            assertEquals(3, server.requestCount)
        }
    }

    private fun holding(songs: List<String>) = json("""{"subsonic-response":{"status":"ok","playlist":{"id":"created","name":"Queue","songCount":${songs.size},
        "entry":[${songs.joinToString(",") { """{"id":"$it","title":"$it"}""" }}]}}}""")

    @Test fun successfulCreationWithAnIdDoesNotNeedAFallbackLookup() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json("""{"subsonic-response":{"status":"ok","playlist":{"id":"created","name":"Music"}}}"""))
            server.start()
            assertEquals("created", backend(server).createPlaylistWithId("Music"))
            assertEquals(1, server.requestCount)
        }
    }
}
