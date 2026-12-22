package com.aurora.music.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.aurora.music.data.remote.RadioBrowserClient
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WebAddressTest {
    @get:Rule val temp = TemporaryFolder()

    // java makes a network share or a file of each of these
    private val unsafe = listOf(
        "file://evil.example/s/a.png", "file:////198.51.100.7/s/a.png", "file:///%5C%5Cevil.example%5Cs%5Ca.png", " FILE://evil.example/s/a.png",
        "\\\\evil.example\\s\\a.mp3", "//evil.example/s/a.mp3", "jar:file:////evil.example/s/a.jar!/a.png", "file:///dev/zero", "C:\\Windows\\win.ini",
    )

    @Test fun onlyAddressesOnTheWebAreKept() {
        for (address in unsafe + listOf("", " ", "rtsp://radio.example/live", "radio.example/live")) assertEquals(address, "", webAddress(address))
        assertEquals("", webAddress(null))
        for (address in listOf("https://radio.example/a.png?x=1&y=ü", "http://198.51.100.7:8000/;stream.mp3", "HTTPS://Radio.example/Live")) {
            assertEquals(address, webAddress(address))
        }
        assertEquals("https://radio.example/a.png", webAddress("\n https://radio.example/a.png "))
    }

    private fun directory(vararg stations: Map<String, String>) = RadioBrowserClient(OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(Gson().toJson(stations).toResponseBody()).build()
    }.build())

    @Test fun aListedStationOnlyPlaysAndShowsWhatIsOnTheWeb() = runBlocking {
        for (address in unsafe) {
            val found = directory(
                mapOf("stationuuid" to "resolved", "url" to "https://radio.example/live", "url_resolved" to address, "favicon" to address),
                mapOf("stationuuid" to "neither", "url" to address, "url_resolved" to address),
                mapOf("stationuuid" to "fine", "url_resolved" to "http://radio.example/stream", "favicon" to "https://radio.example/icon.png"),
            ).topStations()!!
            assertEquals(address, listOf("resolved", "fine"), found.map { it.uuid })
            assertEquals(address, listOf("https://radio.example/live" to "", "http://radio.example/stream" to "https://radio.example/icon.png"),
                found.map { it.streamUrl to it.faviconUrl })
        }
    }

    @Test fun favouritesFromBeforeTheCheckStayWithoutSuchAddresses() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "a.preferences_pb") }, temp.root, temp.root)
        val typed = RadioStation(uuid = "custom:1", name = "My NAS", streamUrl = "file://nas/music/live.mp3", custom = true)
        val fine = RadioStation(uuid = "fine", name = "Fine", streamUrl = "https://radio.example/live", faviconUrl = "https://radio.example/icon.png")
        store.saveRadioStation(RadioStation(uuid = "old", name = "Old", streamUrl = unsafe[0], faviconUrl = unsafe[1]))
        store.saveRadioStation(typed)
        store.saveRadioStation(fine)
        store.savePodcast(Podcast(feedUrl = "https://show.example/feed", title = "Show", imageUrl = unsafe[2]))
        store.savePodcast(Podcast(feedUrl = "https://other.example/feed", imageUrl = "https://other.example/a.jpg"))

        assertEquals(listOf(RadioStation(uuid = "old", name = "Old"), typed, fine), store.radioFavorites.first())
        assertEquals(listOf("", "https://other.example/a.jpg"), store.podcastSubs.first().map { it.imageUrl })
        scope.cancel()
    }
}
