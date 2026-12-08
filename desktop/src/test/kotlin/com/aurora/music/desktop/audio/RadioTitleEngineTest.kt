package com.aurora.music.desktop.audio

import com.aurora.music.desktop.audio.decode.ICY_METAINT
import com.aurora.music.desktop.audio.decode.TestServer
import com.aurora.music.desktop.audio.decode.icyStream
import com.aurora.music.desktop.audio.decode.loopedMp3
import com.aurora.music.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class RadioTitleEngineTest {
    private val engines = mutableListOf<PlaybackEngine>()

    @After fun tearDown() = engines.forEach { it.close() }

    // the station names one song, then the next, while the same stream keeps playing
    @Test fun theEngineReportsWhatAStationIsPlayingAsItChanges() {
        val audio = loopedMp3(60)
        val half = audio.size / ICY_METAINT / 2
        var requests = 0
        TestServer { exchange ->
            requests++
            exchange.responseHeaders.add("icy-metaint", ICY_METAINT.toString())
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.write(icyStream(audio) { if (it < half) "StreamTitle='One - First';" else "StreamTitle='Two - Second';" })
        }.use { server ->
            val engine = DesktopPlaybackEngine(FakeBackend(speed = 1.0, ringFrames = 12_000), random = Random(11)).also { engines += it }
            engine.setQueue(listOf(Song("radio:test", "Test FM", "", "", "", 0, streamUrl = "${server.base}/stream.mp3")))
            assertEquals("One - First", engine.await { it.streamTitle == "One - First" }.streamTitle)
            val changed = engine.await(timeoutMs = 20_000) { it.streamTitle == "Two - Second" }
            assertEquals(0, changed.index)
            assertEquals(1, requests)
        }
    }
}
