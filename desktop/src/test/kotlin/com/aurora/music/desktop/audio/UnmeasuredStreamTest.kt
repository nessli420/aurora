package com.aurora.music.desktop.audio

import com.aurora.music.desktop.audio.decode.FfmpegDecoder
import com.aurora.music.desktop.audio.decode.RawServer
import com.aurora.music.desktop.audio.decode.markedWav
import com.aurora.music.desktop.audio.decode.sendTranscode
import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.desktop.audio.mix.MixDeck
import com.aurora.music.mix.MixClip
import com.aurora.music.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlin.random.Random

// with a quality limit set, the server transcodes: the stream has no length and can't be asked for a later part
class UnmeasuredStreamTest {
    private val engines = mutableListOf<PlaybackEngine>()
    private val requests = AtomicInteger()

    @After fun tearDown() = engines.forEach { it.close() }

    private fun engine(backend: FakeBackend) = DesktopPlaybackEngine(backend, random = Random(11), times = ABRUPT).also { engines += it }

    private fun song(server: RawServer, seconds: Int) = Song("t", "Transcoded", "Artist", "Album", "", seconds, streamUrl = "${server.base}/stream.wav")

    @Test fun itStartsAndSeeksWhereItIsAskedTo() {
        val body = markedWav(20_000)
        RawServer { _, out ->
            requests.incrementAndGet()
            out.sendTranscode(body)
        }.use { server ->
            val backend = FakeBackend(speed = 2.0)
            val engine = engine(backend)
            engine.setQueue(listOf(song(server, 20)), 0, 3_000, play = false)
            assertEquals(3_000L, engine.await { it.phase == EnginePhase.READY }.positionMs)
            engine.play()
            eventually { heardMs(backend).size > 24_000 }
            engine.seekTo(12_000)
            eventually(5_000) { (heardMs(backend).last()) > 12_500 }
            assertEquals("the open stream was read on", 1, requests.get())
            engine.seekTo(1_000)
            eventually(5_000) { heardMs(backend).last() in 1_500..5_000 }
            assertEquals(2, requests.get())
            val heard = heardMs(backend)
            assertEquals(3_001, heard.first())
            assertEquals(listOf(12_001, 1_001), jumps(heard).map { it.second })
        }
    }

    // ffmpeg reads the first megabyte of a wav before it plays
    @Test fun aVolumeChangeLeavesAReadThatWaitsForTheNetworkAlone() {
        val body = markedWav(16_000)
        val held = CountDownLatch(1)
        val back = CountDownLatch(1)
        RawServer { _, out ->
            requests.incrementAndGet()
            out.sendTranscode(body, body.size / 2) { held.countDown(); back.await(20, TimeUnit.SECONDS) }
        }.use { server ->
            val backend = FakeBackend(speed = 8.0)
            val engine = engine(backend)
            EventLog(engine).use { log ->
                engine.setQueue(listOf(song(server, 16)))
                assertTrue(held.await(10, TimeUnit.SECONDS))
                eventually(10_000) { (heardMs(backend).lastOrNull() ?: 0) > 7_000 }
                Thread.sleep(800)
                engine.setVolume(0.5f)
                engine.setVolume(1f)
                Thread.sleep(200)
                back.countDown()
                log.await { EngineEvent.Ended in it }
            }
            assertEquals(1, requests.get())
        }
    }

    @Test fun itKeepsItsPlaceWhenACommandCutsAStalledReadOff() {
        val body = markedWav(16_000)
        val back = CountDownLatch(1)
        RawServer { _, out ->
            if (requests.incrementAndGet() == 1) out.sendTranscode(body, body.size / 2) { back.await(20, TimeUnit.SECONDS) }
            else out.sendTranscode(body)
        }.use { server ->
            val backend = FakeBackend(speed = 8.0)
            val engine = engine(backend)
            EventLog(engine).use { log ->
                engine.setQueue(listOf(song(server, 16)))
                eventually(10_000) { (heardMs(backend).lastOrNull() ?: 0) > 7_000 }
                Thread.sleep(800)
                engine.setRepeat(RepeatMode.OFF)
                log.await { EngineEvent.Ended in it }
                back.countDown()
            }
            assertEquals(2, requests.get())
            val heard = heardMs(backend)
            assertEquals(1 to 16_000, heard.first() to heard.last())
            assertEquals(emptyList<Pair<Int, Int>>(), jumps(heard))
        }
    }

    // what dsd256 becomes
    @Test fun theHighestRatesAlsoGoOnWithTheOpenStream() {
        val rate = 1_411_200
        RawServer { _, out -> out.sendTranscode(wavBytes(rate, 2, 16, rate / 10) { _, _ -> 1 }) }.use { server ->
            val song = song(server, 1)
            FfmpegDecoder.open(song.streamUrl).use { decoder ->
                val track = OpenTrack(QueueEntry(1, song), decoder, AtomicBoolean())
                assertTrue(track.position { 14_112 })
                assertTrue(track.position(slackMs = 2_000) { 0 })
            }
        }
    }

    @Test fun aMixClipStartsAtItsCue() {
        val body = markedWav(4_000)
        RawServer { _, out -> out.sendTranscode(body) }.use { server ->
            val clip = MixClip(song = song(server, 4), cueInSec = 2f, cueOutSec = 3f)
            MixDeck.open(clip, ResolvedStream("${server.base}/stream.wav"), 48_000, 0.0).use { deck ->
                val out = DoubleArray(1_024 * 2)
                deck.render(out, 1_024)
                assertEquals(2_001, (out[0] * 32_768).roundToInt())
            }
        }
    }
}
