package com.aurora.music.desktop.audio

import com.aurora.music.desktop.audio.decode.ICY_METAINT
import com.aurora.music.desktop.audio.decode.RawServer
import com.aurora.music.desktop.audio.decode.TestServer
import com.aurora.music.desktop.audio.decode.icyStream
import com.aurora.music.desktop.audio.decode.loopedMp3
import com.aurora.music.desktop.audio.decode.sendStatus
import com.aurora.music.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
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

    private fun station(server: RawServer) = Song("radio:test", "Test FM", "", "", "", 0, streamUrl = "${server.base}/stream.mp3")

    private fun OutputStream.startStation() = write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nConnection: close\r\n\r\n".toByteArray())

    // two seconds of music, then the server hangs up and knows nothing of the stream until it has started again
    @Test fun aStationThatHangsUpIsTunedInAgain() {
        val audio = loopedMp3(10)
        val requests = AtomicInteger()
        RawServer { _, out ->
            if (requests.incrementAndGet() in 2..5) out.sendStatus("404 Not Found")
            else {
                out.startStation()
                out.write(audio)
            }
        }.use { server ->
            val backend = FakeBackend(speed = 4.0)
            val engine = DesktopPlaybackEngine(backend, random = Random(11), networkUp = { true }).also { engines += it }
            EventLog(engine).use { log ->
                engine.setQueue(listOf(station(server)))
                eventually(25_000) { heard(backend).size > 48_000 * 5 }
                assertEquals(emptyList<EngineEvent>(), log.events.filter { it is EngineEvent.Ended || it is EngineEvent.Failed })
                assertEquals(1, log.transitions().size)
            }
        }
    }

    @Test fun aStationIsTunedInAgainAfterALongPauseOnly() {
        val audio = loopedMp3(10)
        val requests = AtomicInteger()
        RawServer { _, out ->
            requests.incrementAndGet()
            out.startStation()
            while (true) out.write(audio)
        }.use { server ->
            val backend = FakeBackend(speed = 1.0)
            val engine = DesktopPlaybackEngine(backend, random = Random(11)).also { engines += it }
            engine.setQueue(listOf(station(server)))
            eventually(5_000) { heard(backend).size > 9_600 }
            engine.pause()
            engine.await { !it.playWhenReady }
            engine.play()
            val before = heard(backend).size
            eventually(5_000) { heard(backend).size > before + 9_600 }
            assertEquals(1, requests.get())
            engine.pause()
            Thread.sleep(5_300)
            engine.play()
            eventually(5_000) { requests.get() == 2 }
            val after = heard(backend).size
            eventually(5_000) { heard(backend).size > after + 9_600 }
        }
    }
}
