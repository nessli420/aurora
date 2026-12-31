package com.aurora.music.desktop.audio

import com.aurora.music.data.cache.AudioCachePrefs
import com.aurora.music.desktop.audio.decode.PiecePlaylist
import com.aurora.music.desktop.audio.decode.RawServer
import com.aurora.music.desktop.audio.decode.markedWav
import com.aurora.music.desktop.audio.decode.sendFile
import com.aurora.music.desktop.audio.decode.sendStatus
import com.aurora.music.desktop.audio.decode.sendTranscode
import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.random.Random

class LostStreamTest {
    private val tracks = Tracks()
    private val engines = mutableListOf<PlaybackEngine>()

    private val caches = mutableListOf<AudioCache>()

    @After fun tearDown() {
        engines.forEach { it.close() }
        caches.forEach { it.close() }
        tracks.close()
    }

    private fun engine(backend: OutputBackend, resolver: StreamResolver) =
        DesktopPlaybackEngine(backend, resolver, random = Random(11), networkUp = { true }, times = ABRUPT).also { engines += it }

    private fun song(id: String, seconds: Int = 0) = Song(id, id, "Artist", "Album", "", seconds, streamUrl = "https://music.example/$id")

    // nobody could reach the server, as a resolver reports it
    private fun gone(): Nothing = throw IOException("Could not look the song up", UnknownHostException("music.example"))

    @Test fun aStreamThatBreaksOffGoesOnWhereItStopped() {
        val body = markedWav(8_000)
        val lookups = AtomicInteger()
        RawServer { request, out ->
            when {
                "/3.wav" in request -> out.sendFile(request, body)
                rangeStart(request) < body.size / 2 -> out.sendFile(request, body, until = body.size / 2)
                // the old link is no longer any good
                else -> out.sendStatus("403 Forbidden")
            }
        }.use { server ->
            val backend = FakeBackend(speed = 8.0)
            val engine = engine(backend) {
                val lookup = lookups.incrementAndGet()
                if (lookup == 2) gone() else ResolvedStream("${server.base}/$lookup.wav")
            }
            EventLog(engine).use { log ->
                engine.setQueue(listOf(song("a", 8)))
                log.await(30_000) { EngineEvent.Ended in it }
                assertEquals(emptyList<EngineEvent>(), log.all<EngineEvent.Failed>())
                assertEquals("a", log.all<EngineEvent.ConnectionLost>().single().entry.song.id)
                assertEquals(1, log.transitions().size)
            }
            val heard = heardMs(backend)
            assertEquals(1 to 8_000, heard.first() to heard.last())
            assertEquals(emptyList<Pair<Int, Int>>(), jumps(heard))
            assertEquals(3, lookups.get())
        }
    }

    private fun cache() = AudioCache(java.nio.file.Files.createTempDirectory("aurora-lost").toFile(), OkHttpClient(), null).also {
        runBlocking { it.configure(AudioCachePrefs(enabled = true)) }
        caches += it
    }

    // converted for a quality limit, so the stream has no length and a broken one looks like one that is over
    @Test fun aConvertedStreamThatBreaksOffGoesOnWhereItStopped() {
        val body = markedWav(12_000)
        for (cache in listOf(null, cache())) {
            val whole = AtomicBoolean()
            RawServer { request, out ->
                // the cache asks with an end to see whether it can keep the song
                if ("bytes=0-4" in request || whole.getAndSet(true)) out.sendTranscode(body)
                else out.sendTranscode(body, body.size / 2) { throw IOException("the cable came out") }
            }.use { server ->
                val next = tracks.song(tracks.wav("next", 48_000, 16, 4_800) { _, _ -> 0 })
                val backend = FakeBackend(speed = 8.0)
                val engine = engine(backend) { song ->
                    if (song.id == "next") return@engine StreamResolver.Default.resolve(song)
                    val stream = ResolvedStream("${server.base}/a.wav")
                    cache?.resolve(song) { stream } ?: stream
                }
                EventLog(engine).use { log ->
                    engine.setQueue(listOf(song("a", 12), next))
                    log.await(20_000) { EngineEvent.Ended in it }
                    assertEquals(emptyList<EngineEvent>(), log.all<EngineEvent.Failed>())
                    assertEquals(listOf("a", "next"), log.transitions().map { it.to?.song?.id })
                }
                val heard = heardMs(backend)
                assertEquals(1 to 12_000, heard.first() to heard.last())
                assertEquals(emptyList<Pair<Int, Int>>(), jumps(heard))
            }
        }
    }

    // ffmpeg opens a wav with two requests, and takes a refused second one for the end of the song
    @Test fun aStreamThatIsRefusedRightAfterItWasOpenedIsLookedUpAgain() {
        val body = markedWav(8_000)
        // ffmpeg looks at the first 65,536 bytes of the song; with a pause just before that it has read past them when it is refused
        for (pauseAt in listOf(0, 65_000)) {
            val lookups = AtomicInteger()
            RawServer { request, out ->
                if ("/1.wav" in request && rangeStart(request) > 0) out.sendStatus("403 Forbidden")
                else out.sendFile(request, body, pauseAt = pauseAt) { Thread.sleep(200) }
            }.use { server ->
                val backend = FakeBackend(speed = 8.0)
                val engine = engine(backend) { ResolvedStream("${server.base}/${lookups.incrementAndGet()}.wav") }
                EventLog(engine).use { log ->
                    engine.setQueue(listOf(song("a", 8)))
                    log.await(20_000) { EngineEvent.Ended in it }
                    assertEquals(emptyList<EngineEvent>(), log.all<EngineEvent.Failed>())
                }
                assertEquals((1..8_000).toList(), heardMs(backend).distinct())
                assertEquals(2, lookups.get())
            }
        }
    }

    @Test fun aServerThatHangsUpAtFirstIsAskedAgain() {
        val body = markedWav(1_000)
        for (cache in listOf(null, cache())) {
            val hangups = AtomicInteger(3)
            RawServer { request, out -> if (hangups.getAndDecrement() <= 0) out.sendFile(request, body) }.use { server ->
                val backend = FakeBackend()
                val engine = engine(backend) { song -> ResolvedStream("${server.base}/a.wav").let { stream -> cache?.resolve(song) { stream } ?: stream } }
                EventLog(engine).use { log ->
                    engine.setQueue(listOf(song("a", 1)))
                    log.await(10_000) { EngineEvent.Ended in it }
                    assertEquals(emptyList<EngineEvent>(), log.all<EngineEvent.Failed>())
                }
                assertEquals(1_000, heardMs(backend).last())
            }
        }
    }

    @Test fun theNextSongWaitsForTheConnectionInsteadOfBeingSkipped() {
        val a = tracks.song(tracks.wav("a", 48_000, 16, 24_000) { frame, _ -> frame % 100 })
        val b = tracks.song(tracks.wav("b", 48_000, 16, 24_000) { frame, _ -> frame % 100 })
        val asked = AtomicInteger()
        val engine = engine(FakeBackend(speed = 8.0)) { if (it.id == "b" && asked.incrementAndGet() <= 2) gone() else StreamResolver.Default.resolve(it) }
        EventLog(engine).use { log ->
            engine.setQueue(listOf(a, b))
            log.await(20_000) { EngineEvent.Ended in it }
            assertEquals(emptyList<EngineEvent>(), log.all<EngineEvent.Failed>())
            assertEquals(listOf(TransitionReason.QUEUE_CHANGED, TransitionReason.AUTO), log.transitions().map { it.reason })
            assertEquals("b", log.transitions().last().to?.song?.id)
            assertEquals(3, asked.get())
        }
    }

    // the next song is asked for early, so one failed try leaves time for another before the current song is over
    @Test fun aNextSongThatCouldNotBeOpenedAtFirstStillFollowsWithoutAGap() {
        val left = IntArray(48_000 * 5 * 2) { it / 2 % 9_000 + 1 }
        val right = IntArray(4_800 * 2) { -(it / 2 % 900) - 1 }
        val a = tracks.song(tracks.wav("a", 48_000, 16, left.size / 2) { frame, _ -> left[frame * 2] })
        val b = tracks.song(tracks.wav("b", 48_000, 16, right.size / 2) { frame, _ -> right[frame * 2] })
        val asked = AtomicInteger()
        val backend = FakeBackend(speed = 1.0)
        val engine = engine(backend) { if (it.id == "b" && asked.incrementAndGet() == 1) throw IOException("busy") else StreamResolver.Default.resolve(it) }
        EventLog(engine).use { log ->
            engine.setQueue(listOf(a, b))
            log.await(20_000) { EngineEvent.Ended in it }
            assertEquals(emptyList<EngineEvent>(), log.all<EngineEvent.Failed>())
        }
        assertArrayEquals((left + right).map { it / 32_768f }.toFloatArray(), backend.opened.single().heardFloats(), 0f)
    }

    // every song of the queue lives on the same server, so only the first one waits for it
    @Test fun aServerThatStaysBusyHoldsTheQueueUpOnlyOnce() {
        val requests = AtomicInteger()
        RawServer { _, out ->
            requests.incrementAndGet()
            out.sendStatus("503 Service Unavailable")
        }.use { server ->
            val engine = engine(FakeBackend()) { ResolvedStream("${server.base}/${it.id}.wav") }
            EventLog(engine).use { log ->
                engine.setQueue(List(8) { song("s$it") })
                val state = engine.await(20_000) { it.error != null }
                assertEquals(EnginePhase.IDLE, state.phase)
                assertEquals(List(5) { "s$it" }, log.all<EngineEvent.Failed>().map { it.entry?.song?.id })
                assertEquals(4 + 4, requests.get())
            }
        }
    }

    @Test fun aSongTheServerDoesNotHaveIsSkippedAtOnce() {
        val good = tracks.song(tracks.wav("good", 48_000, 16, 4_800) { frame, _ -> frame % 100 })
        val requests = AtomicInteger()
        RawServer { _, out ->
            requests.incrementAndGet()
            out.sendStatus("404 Not Found")
        }.use { server ->
            val engine = engine(FakeBackend()) { if (it.id == "good") StreamResolver.Default.resolve(it) else ResolvedStream("${server.base}/${it.id}.wav") }
            EventLog(engine).use { log ->
                engine.setQueue(listOf(song("missing"), good))
                log.await(5_000) { EngineEvent.Ended in it }
                assertEquals("missing", log.all<EngineEvent.Failed>().single().entry?.song?.id)
                assertEquals(1, requests.get())
            }
        }
    }

    // soundcloud: the pieces of a song sit behind links that run out
    @Test fun aPlaylistWhoseLinksRanOutIsLookedUpAgainAndGoesOn() {
        val playlist = PiecePlaylist(4)
        val lookups = AtomicInteger()
        RawServer { request, out ->
            val path = request.substringAfter(' ').substringBefore(' ')
            if (path.startsWith("/1/") && playlist.piece(path) > 0) out.sendStatus("403 Forbidden") else out.sendFile(request, playlist.answer(path))
        }.use { server ->
            val backend = FakeBackend(speed = 8.0)
            val engine = engine(backend) { ResolvedStream("${server.base}/${lookups.incrementAndGet()}/list.m3u8") }
            EventLog(engine).use { log ->
                engine.setQueue(listOf(song("a", 16)))
                log.await(30_000) { EngineEvent.Ended in it }
                assertEquals(emptyList<EngineEvent>(), log.all<EngineEvent.Failed>())
            }
            assertEquals(2, lookups.get())
            // quiet, loud, quiet, loud
            val heard = heard(backend)
            assertEquals(16.0, heard.size / 48_000.0, 0.3)
            for (second in listOf(2, 6, 10, 14)) assertEquals("second $second", second % 8 > 4, loud(heard, second))
        }
    }

    @Test fun aPlaylistThatPromisesMoreThanItHasJustEnds() {
        val playlist = PiecePlaylist(2, declaredSeconds = 20.0)
        RawServer { request, out -> out.sendFile(request, playlist.answer(request.substringAfter(' ').substringBefore(' '))) }.use { server ->
            val next = tracks.song(tracks.wav("next", 48_000, 16, 4_800) { frame, _ -> frame % 100 })
            val engine = engine(FakeBackend(speed = 8.0)) { if (it.id == "next") StreamResolver.Default.resolve(it) else ResolvedStream("${server.base}/list.m3u8") }
            EventLog(engine).use { log ->
                engine.setQueue(listOf(song("a", 40), next))
                log.await(20_000) { EngineEvent.Ended in it }
                assertEquals(emptyList<EngineEvent>(), log.all<EngineEvent.Failed>() + log.all<EngineEvent.ConnectionLost>())
                assertEquals(TransitionReason.AUTO, log.transitions().last().reason)
            }
        }
    }

    private fun rangeStart(request: String) = Regex("(?i)range: bytes=(\\d+)-").find(request)?.groupValues?.get(1)?.toInt() ?: 0

    private fun loud(heard: List<Float>, second: Int) = heard.subList(second * 48_000 - 9_600, second * 48_000 + 9_600).any { abs(it) > 0.01f }
}
