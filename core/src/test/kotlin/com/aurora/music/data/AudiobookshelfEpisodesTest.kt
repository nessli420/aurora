package com.aurora.music.data

import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test

class AudiobookshelfEpisodesTest {
    // stored in the order the server downloaded them, which is neither oldest nor newest first
    private val show = """{"id":"show1","mediaType":"podcast","media":{"metadata":{"title":"Climbing","author":"Host"},"episodes":[
        {"id":"ep275","title":"EP 275","publishedAt":1750000000000,"addedAt":1700000000300,"audioFile":{"ino":"275","duration":60}},
        {"id":"ep100","title":"EP 100","publishedAt":1550000000000,"addedAt":1700000000100,"audioFile":{"ino":"100","duration":60}},
        {"id":"ep280","title":"EP 280","publishedAt":1760000000000,"addedAt":1700000000200,"audioFile":{"ino":"280","duration":60}},
        {"id":"epnodate","title":"Bonus","publishedAt":null,"addedAt":1500000000000,"audioFile":{"ino":"900","duration":60}}
    ]}}"""
    private val book = """{"id":"book1","mediaType":"book","media":{"metadata":{"title":"River"},"duration":600,
        "tracks":[{"index":1,"startOffset":0,"duration":600,"contentUrl":"/api/items/book1/file/11"}]}}"""

    private fun withServer(progress: String, block: suspend (AudiobookshelfBackend, MutableList<Pair<String, String>>) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            val patches = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath
                    if (request.method == "PATCH") {
                        patches += path to request.body.readUtf8()
                        return MockResponse()
                    }
                    val json = when (path) {
                        "/api/items/show1" -> show
                        "/api/items/book1" -> book
                        "/api/me" -> """{"mediaProgress":$progress}"""
                        else -> return MockResponse().setResponseCode(404)
                    }
                    return MockResponse().setHeader("Content-Type", "application/json").setBody(json)
                }
            }
            server.start()
            block(AudiobookshelfBackend(Session(server.url("/").toString(), "reader", "", "test-key", ServerType.AUDIOBOOKSHELF)), patches)
        }
    }

    @Test fun episodesComeNewestFirstAndCarryTheirReleaseDate() = withServer("[]") { source, _ ->
        val tracks = source.detail("album", "show1")!!.tracks
        assertEquals(listOf("EP 280", "EP 275", "EP 100", "Bonus"), tracks.map { it.title })
        assertEquals(1_760_000_000L, tracks.first().dateAddedSec)
        // an episode without a release date falls back to when the server added it
        assertEquals(1_500_000_000L, tracks.last().dateAddedSec)
        val oldestFirst = TrackSortOrder().pick(TrackSort.RECENTLY_ADDED).pick(TrackSort.RECENTLY_ADDED).apply(tracks)
        assertEquals(listOf("EP 100", "EP 275", "EP 280"), oldestFirst.drop(1).map { it.title })
    }

    @Test fun finishedEpisodesAreMarkedAndStartFromTheBeginning() =
        withServer("""[{"libraryItemId":"show1","episodeId":"ep275","currentTime":59,"isFinished":true,"lastUpdate":5}]""") { source, _ ->
            val tracks = source.detail("album", "show1")!!.tracks.associateBy { it.title }
            assertTrue(tracks.getValue("EP 275").spokenPart!!.finished)
            assertEquals(0L, tracks.getValue("EP 275").spokenPart!!.resumeMs)
            assertFalse(tracks.getValue("EP 280").spokenPart!!.finished)
        }

    @Test fun markingFinishedPatchesTheEpisodeOrBook() = withServer("[]") { source, patches ->
        val episode = source.detail("album", "show1")!!.tracks.first()
        assertTrue(source.setSpokenFinished(episode.id, true))
        val (path, body) = patches.single()
        assertEquals("/api/me/progress/show1/ep280", path)
        assertTrue(JsonParser.parseString(body).asJsonObject["isFinished"].asBoolean)

        val part = source.detail("album", "book1")!!.tracks.single()
        assertTrue(source.setSpokenFinished(part.id, true))
        assertEquals("/api/me/progress/book1", patches.last().first)
        assertFalse(source.setSpokenFinished("abs:someone-else:book1::11", true))
    }

    @Test fun unmarkingOneListenedToTheEndStartsItOver() =
        withServer("""[{"libraryItemId":"book1","episodeId":null,"currentTime":595,"duration":600,"isFinished":true},
            {"libraryItemId":"show1","episodeId":"ep100","currentTime":20,"duration":60,"isFinished":true}]""") { source, patches ->
            val part = source.detail("album", "book1")!!.tracks.single()
            assertTrue(source.setSpokenFinished(part.id, false))
            val book = JsonParser.parseString(patches.last().second).asJsonObject
            assertFalse(book["isFinished"].asBoolean)
            assertEquals(0, book["currentTime"].asInt)

            // marked finished part way through, it keeps its place
            val episode = source.detail("album", "show1")!!.tracks.single { it.title == "EP 100" }
            assertTrue(source.setSpokenFinished(episode.id, false))
            assertFalse(JsonParser.parseString(patches.last().second).asJsonObject.has("currentTime"))
        }
}
