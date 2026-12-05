package com.aurora.music.data

import com.aurora.music.data.remote.SubsonicClient
import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.coroutines.EmptyCoroutineContext

class SubsonicAutoplayTest {
    @get:Rule val directory = TemporaryFolder()

    private val seed = Song("last", "Last Song", "Same Artist", "", "", 180)
    private val earlier = Song("earlier", "Earlier Song", "Same Artist", "", "", 180)
    private val next = Song("next", "New Song", "New Artist", "", "", 180)

    private fun MockWebServer.songs(field: String, vararg songs: Song) {
        val tracks = songs.joinToString { """{"id":"${it.id}","title":"${it.title}","artist":"${it.artist}"}""" }
        enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"subsonic-response":{"status":"ok","$field":{"song":[$tracks]}}}"""))
    }

    private fun backend(server: MockWebServer): SubsonicBackend {
        val client = SubsonicClient(Session(server.url("/").toString().trimEnd('/'), "fixture", "salt", "token"))
        return SubsonicBackend(client, { 0 }, { it })
    }

    private fun repository(server: MockWebServer) = repository(backend(server))

    private fun repository(source: MediaBackend) = MusicRepository({ source },
        DownloadManager(directory.root, { "file://$it" }, { null }), mapping = EmptyCoroutineContext)

    @Test fun aStationThatOnlyReturnsQueuedRecordingsStillContinuesFromTheServer() = runBlocking {
        MockWebServer().use { server ->
            server.songs("similarSongs2", seed, earlier.copy(id = "other-edition"))
            server.songs("randomSongs", earlier, next)
            server.start()
            val repository = repository(server)
            val queue = listOf(earlier, seed)
            val result = Autoplay.next(listOf(seed), queue, radio = { repository.radio(it.id) },
                libraryFallback = repository::autoplayAlternatives)
            assertEquals(listOf(next.id), result.map { it.id })
            assertEquals("/rest/getSimilarSongs2.view", server.takeRequest().requestUrl!!.encodedPath)
            assertEquals("/rest/getRandomSongs.view", server.takeRequest().requestUrl!!.encodedPath)
        }
    }

    @Test fun oneFreshSimilarSongDoesNotRequestAnotherServerSample() = runBlocking {
        MockWebServer().use { server ->
            server.songs("similarSongs2", seed, next)
            server.songs("randomSongs")
            server.start()
            val repository = repository(server)
            val result = Autoplay.next(listOf(seed), listOf(seed), radio = { repository.radio(it.id) },
                libraryFallback = repository::autoplayAlternatives)
            assertEquals(listOf(next.id), result.map { it.id })
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun anUnsupportedSimilarEndpointStillUsesTheNormalRandomStation() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404))
            server.songs("randomSongs", seed, next)
            server.songs("randomSongs")
            server.start()
            val repository = repository(server)
            val result = Autoplay.next(listOf(seed), listOf(seed), radio = { repository.radio(it.id) },
                libraryFallback = repository::autoplayAlternatives)
            assertEquals(listOf(next.id), result.map { it.id })
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun aServerWithoutEitherStationEndpointCanStillContinueFromItsLibrary() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(501))
            server.enqueue(MockResponse().setResponseCode(501))
            server.songs("searchResult3", earlier, next)
            server.start()
            val repository = repository(server)
            val queue = listOf(earlier, seed)
            val result = Autoplay.next(listOf(seed), queue, radio = { repository.radio(it.id) },
                libraryFallback = repository::autoplayAlternatives)
            assertEquals(listOf(next.id), result.map { it.id })
            assertEquals(4, server.requestCount)
            server.takeRequest()
            server.takeRequest()
            server.takeRequest()
            assertEquals("/rest/search3.view", server.takeRequest().requestUrl!!.encodedPath)
        }
    }

    @Test fun cataloguePagingCanFindAnUnplayedTrackBeyondTheFirstPage() = runBlocking {
        MockWebServer().use { server ->
            server.songs("similarSongs2", earlier)
            server.songs("randomSongs", seed)
            server.songs("searchResult3", earlier, seed)
            server.songs("searchResult3", next)
            server.start()
            val repository = repository(server)
            val queue = listOf(earlier, seed)
            val result = Autoplay.next(listOf(seed), queue, radio = { repository.radio(it.id) },
                libraryFallback = repository::autoplayAlternatives)
            assertEquals(listOf(next.id), result.map { it.id })
            server.takeRequest()
            server.takeRequest()
            assertEquals("0", server.takeRequest().requestUrl!!.queryParameter("songOffset"))
            assertEquals("2", server.takeRequest().requestUrl!!.queryParameter("songOffset"))
        }
    }

    @Test fun aServerThatRepeatsAPageStopsWithoutReplayingTheQueue() = runBlocking {
        MockWebServer().use { server ->
            server.songs("similarSongs2", seed)
            server.songs("randomSongs", seed)
            server.songs("searchResult3", seed)
            server.songs("searchResult3", seed)
            server.start()
            val repository = repository(server)
            val result = Autoplay.next(listOf(seed), listOf(seed), radio = { repository.radio(it.id) },
                libraryFallback = repository::autoplayAlternatives)
            assertEquals(emptyList<String>(), result.map { it.id })
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun aServerWithoutAnyDiscoveryOrCatalogueEndpointStopsAfterOneCatalogueRequest() = runBlocking {
        MockWebServer().use { server ->
            repeat(4) { server.enqueue(MockResponse().setResponseCode(404)) }
            server.start()
            val repository = repository(server)
            val queue = listOf(earlier, seed)
            val result = Autoplay.next(listOf(seed), queue, radio = { repository.radio(it.id) },
                libraryFallback = repository::autoplayAlternatives)
            assertEquals(emptyList<Song>(), result)
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun fallbackVisitsEachOwningAccountOnceAndReturnsItsNamespacedTracks() = runBlocking {
        MockWebServer().use { first ->
            MockWebServer().use { second ->
                repeat(2) { first.songs("similarSongs2", seed) }
                first.songs("randomSongs", seed)
                repeat(2) { first.songs("searchResult3", seed, earlier) }
                second.songs("similarSongs2", seed)
                second.songs("randomSongs", next)
                first.start()
                second.start()
                val a = backend(first)
                val b = backend(second)
                val aPrefix = mergeNamespace(a.session) + MERGE_NAMESPACE_SEP
                val bPrefix = mergeNamespace(b.session) + MERGE_NAMESPACE_SEP
                val repository = repository(MergedBackend(listOf(a, b), a.session))
                val seeds = listOf(seed.copy(id = aPrefix + seed.id), earlier.copy(id = aPrefix + earlier.id),
                    seed.copy(id = bPrefix + seed.id))
                val result = Autoplay.next(seeds, seeds, radio = { repository.radio(it.id) },
                    libraryFallback = repository::autoplayAlternatives)
                assertEquals(listOf(bPrefix + next.id), result.map { it.id })
                assertEquals(5, first.requestCount)
                assertEquals(2, second.requestCount)
            }
        }
    }

    @Test fun aSingleServerDoesNotSupplyFallbackTracksForAnotherAccountsSeed() = runBlocking {
        MockWebServer().use { server ->
            server.songs("searchResult3", next)
            server.start()
            val repository = repository(server)
            val other = Session("https://other.example", "other", "salt", "token")
            val foreign = seed.copy(id = mergeNamespace(other) + MERGE_NAMESPACE_SEP + seed.id)
            assertEquals(emptyList<Song>(), repository.autoplayAlternatives(listOf(foreign)) { true })
            assertEquals(0, server.requestCount)
        }
    }
}
