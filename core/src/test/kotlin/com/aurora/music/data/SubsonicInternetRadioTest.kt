package com.aurora.music.data

import com.aurora.music.data.remote.RadioBrowserClient
import com.aurora.music.data.remote.SubsonicClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class SubsonicInternetRadioTest {
    @get:Rule val directory = TemporaryFolder()

    private fun backend(server: MockWebServer): SubsonicBackend {
        val session = Session(server.url("/music").toString(), "listener", "salt", "test-token")
        return SubsonicBackend(SubsonicClient(session), { 0 }, { it })
    }

    private fun repository(source: MediaBackend, offline: Boolean = false) =
        MusicRepository({ source }, DownloadManager(directory.root, { it }, { null }), offlineProvider = { offline })

    private fun MockWebServer.stations(name: String = "Night Train") {
        enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""
            {"subsonic-response":{"status":"ok","internetRadioStations":{"internetRadioStation":[
                {"id":"1","name":"$name","streamUrl":"https://radio.example/live","homePageUrl":"https://radio.example","coverArt":"ir-1"},
                {"id":"2","name":"Blank URL","streamUrl":""},
                {"id":"3","name":"Local Path","streamUrl":"file:///music/non-radio.flac"}
            ]}}}
        """.trimIndent()))
    }

    @Test fun configuredStationPlaysAsLiveAudioAndDoesNotReportClicksToThePublicDirectory() = runBlocking {
        MockWebServer().use { server ->
            server.stations()
            val station = repository(backend(server)).internetRadioStations().single()
            val request = server.takeRequest().requestUrl!!
            assertEquals("/music/rest/getInternetRadioStations.view", request.encodedPath)
            assertEquals("listener", request.queryParameter("u"))
            assertEquals("test-token", request.queryParameter("t"))
            assertEquals("Night Train", station.displayName)
            assertEquals("https://radio.example", station.homepage)
            assertTrue(station.faviconUrl.orEmpty().contains("/music/rest/getCoverArt.view?id=ir-1&"))
            val song = station.toSong()
            assertTrue(song.isRadio())
            assertEquals(0, song.durationSec)
            assertEquals("https://radio.example/live", song.streamUrl)
            val requests = AtomicInteger()
            val browser = RadioBrowserClient(OkHttpClient.Builder().addInterceptor {
                requests.incrementAndGet()
                throw IOException("fixture")
            }.build())
            browser.registerClick(song.toStation().uuid)
            assertEquals(0, requests.get())
        }
    }

    @Test fun mergedServersKeepDistinctStableStationIdsAndSurviveAnUnsupportedServer() = runBlocking {
        MockWebServer().use { first -> MockWebServer().use { second ->
            val a = backend(first)
            val b = backend(second)
            first.stations("First")
            val single = repository(a).internetRadioStations().single()
            first.stations("First")
            second.stations("Second")
            val merged = repository(MergedBackend(listOf(a, b), a.session))
            val stations = merged.internetRadioStations()
            assertEquals(listOf("First", "Second"), stations.map { it.name })
            assertEquals(single.uuid, stations.first().uuid)
            assertNotEquals(single.uuid, stations.last().uuid)
            first.enqueue(MockResponse().setResponseCode(404))
            second.stations("Second")
            assertEquals(listOf(stations.last()), merged.internetRadioStations())
        } }
    }

    @Test fun offlineDoesNotContactTheServer() = runBlocking {
        MockWebServer().use { server ->
            assertTrue(repository(backend(server), offline = true).internetRadioStations().isEmpty())
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun switchingAccountsAndGoingOfflineReplaceTheVisibleStations() = runBlocking {
        MockWebServer().use { first -> MockWebServer().use { second ->
            var source = backend(first)
            val offline = MutableStateFlow(false)
            val epoch = MutableStateFlow(0)
            val repository = MusicRepository({ source }, DownloadManager(directory.root, { it }, { null }), { offline.value })
            first.stations("First")
            second.stations("Second")
            val updates = repository.observeInternetRadioStations(MutableStateFlow(true), epoch, MutableStateFlow(0), offline)
                .produceIn(this)
            try {
                withTimeout(5_000) {
                    assertTrue(updates.receive().isEmpty())
                    assertEquals("First", updates.receive().single().name)
                    source = backend(second)
                    epoch.value++
                    assertTrue(updates.receive().isEmpty())
                    assertEquals("Second", updates.receive().single().name)
                    offline.value = true
                    assertTrue(updates.receive().isEmpty())
                }
                assertEquals(1, second.requestCount)
            } finally {
                updates.cancel()
            }
        } }
    }
}
