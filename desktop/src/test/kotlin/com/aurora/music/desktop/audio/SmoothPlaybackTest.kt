package com.aurora.music.desktop.audio

import com.aurora.music.desktop.natives.OutputEncoding
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** The engine as it plays by default, with its short silences and fades. */
class SmoothPlaybackTest {
    private val tracks = Tracks()
    private val engines = mutableListOf<PlaybackEngine>()

    @After fun tearDown() {
        engines.forEach { it.close() }
        tracks.close()
    }

    private fun engine(backend: OutputBackend, config: EngineConfig = EngineConfig()) =
        DesktopPlaybackEngine(backend, config = config, random = Random(11)).also { engines += it }

    private fun play(engine: PlaybackEngine, vararg songs: java.io.File) = EventLog(engine).use { log ->
        engine.setQueue(songs.map { tracks.song(it) })
        log.await { EngineEvent.Ended in it }
    }

    private fun left(output: FakeOutput) = output.heardFloats().let { all -> FloatArray(all.size / 2) { all[it * 2] } }

    @Test fun aDacThatWasJustOpenedGetsSilenceBeforeTheFirstSample() {
        val file = tracks.wav("first", 48_000, 16, 4_800) { frame, _ -> 10_000 + frame }
        val backend = FakeBackend(exclusive = setOf(48_000 to OutputEncoding.S16))
        val engine = engine(backend)
        engine.setOutput(null, exclusive = true)
        play(engine, file)
        val expected = ByteArray((7_200 + 4_800) * 4) { i ->
            val frame = i / 4 - 7_200
            if (frame < 0) 0 else ((10_000 + frame) shr (8 * (i % 2))).toByte()
        }
        assertArrayEquals(expected, backend.last.heardBytes())
        val ended = engine.await { it.phase == EnginePhase.ENDED }
        assertEquals("the silence is no part of the song", 100L, ended.positionMs)
        assertTrue(ended.processing.bitPerfect)
        // the stream is open now
        val before = backend.last.heardFrames()
        play(engine, file)
        assertEquals(before + 4_800, backend.last.heardFrames())
        assertEquals(1, backend.opened.size)
    }

    @Test fun aSeekDuringTheFirstSilenceDoesNotCutItShort() {
        val file = tracks.wav("skipped", 48_000, 16, 96_000) { _, _ -> 10_000 }
        val backend = FakeBackend(exclusive = setOf(48_000 to OutputEncoding.S16), speed = 0.2, ringFrames = 4_800)
        val engine = engine(backend)
        engine.setOutput(null, exclusive = true)
        engine.setQueue(listOf(tracks.song(file)))
        eventually { backend.opened.isNotEmpty() && backend.last.heardFrames() > 0 }
        engine.seekTo(1_000)
        eventually { backend.last.heardBytes().any { it != 0.toByte() } }
        val silence = backend.last.heardBytes().indexOfFirst { it != 0.toByte() } / 4
        assertEquals(1, backend.opened.size)
        assertTrue("$silence", silence > 7_200)
    }

    @Test fun onlyASongThatStartsInItsMiddleFadesIn() {
        val file = tracks.wav("steady", 48_000, 16, 96_000) { _, _ -> 16_384 }
        val whole = FakeBackend()
        play(engine(whole), file)
        assertTrue(left(whole.last).all { it == 0.5f })
        val sought = FakeBackend()
        val engine = engine(sought)
        engine.setQueue(listOf(tracks.song(file)), startPositionMs = 1_000, play = false)
        engine.await { it.phase == EnginePhase.READY }
        EventLog(engine).use { log ->
            engine.play()
            log.await { EngineEvent.Ended in it }
        }
        val heard = left(sought.last)
        assertEquals(48_000, heard.size)
        assertEquals(0f, heard[0], 0f)
        for (i in 1 until heard.size) assertTrue("at $i", heard[i] >= heard[i - 1] && heard[i] - heard[i - 1] < 0.003f)
        assertTrue("8 ms", heard[383] < 0.5f && heard.drop(384).all { it == 0.5f })
        val all = sought.last.heardFloats()
        for (i in heard.indices) assertEquals(all[i * 2], all[i * 2 + 1], 0f)
    }

    @Test fun thirtyTwoBitFilesReachADeviceThatTakesThemWhole() {
        val random = Random(5)
        val samples = IntArray(8_000) { random.nextInt() }
        val file = tracks.wav("deep", 48_000, 32, 4_000) { frame, channel -> samples[frame * 2 + channel] }
        val backend = FakeBackend(exclusive = setOf(48_000 to OutputEncoding.S24_IN_32, 48_000 to OutputEncoding.S32))
        val engine = engine(backend)
        engine.setOutput(null, exclusive = true)
        play(engine, file)
        assertEquals(OutputEncoding.S32, backend.last.encoding)
        assertArrayEquals(samples, backend.last.heardInts().let { it.copyOfRange(it.size - samples.size, it.size) })
        assertTrue(engine.await { it.phase == EnginePhase.ENDED }.processing.bitPerfect)
    }

    @Test fun differentSongsKeepTheirLoudnessInACrossfade() {
        fun noise(name: String, seed: Int): java.io.File {
            val random = Random(seed)
            return tracks.wav(name, 48_000, 16, 192_000) { _, _ -> random.nextInt(-12_000, 12_000) }
        }
        val backend = FakeBackend(speed = 8.0)
        play(engine(backend, EngineConfig(crossfadeMs = 2_000)), noise("one", 1), noise("two", 2))
        val heard = left(backend.last)
        assertEquals(288_000.0, heard.size.toDouble(), 1_100.0)
        val levels = (0 until heard.size / 9_600).map { window ->
            var sum = 0.0
            for (i in window * 9_600 until (window + 1) * 9_600) sum += heard[i].toDouble() * heard[i]
            10 * log10(sum / 9_600)
        }
        assertTrue("$levels", levels.max() - levels.min() < 0.6)
    }

    @Test fun loudSongsStayBelowFullScaleWithoutADip() {
        fun loud(name: String) = tracks.wav(name, 48_000, 16, 144_000) { _, _ -> 29_491 }
        val backend = FakeBackend(speed = 8.0)
        play(engine(backend, EngineConfig(crossfadeMs = 1_000)), loud("one"), loud("two"))
        val heard = left(backend.last)
        assertTrue("${heard.max()}", heard.max() <= 1.000001f)
        assertTrue("${heard.min()}", heard.min() > 0.85f)
        assertTrue(abs(heard.last() - 0.9f) < 1e-3f)
    }

    @Test fun aFasterSongKeepsItsPitchWhenAsked() {
        val file = tracks.wav("tone", 48_000, 16, 192_000) { frame, _ -> (sin(2 * PI * 440 * frame / 48_000) * 12_000).roundToInt() }
        for ((keep, hertz) in listOf(true to 440.0, false to 880.0)) {
            val backend = FakeBackend()
            val engine = engine(backend)
            engine.setKeepPitch(keep)
            engine.setSpeed(2f)
            play(engine, file)
            val heard = left(backend.last)
            assertEquals(96_000.0, heard.size.toDouble(), 64.0)
            val middle = heard.copyOfRange(24_000, 72_000)
            val rises = (1 until middle.size).count { middle[it - 1] < 0 && middle[it] >= 0 }
            assertEquals("keep $keep", hertz, rises.toDouble(), 4.0)
            assertEquals(12_000 / 32_768.0 / sqrt(2.0), sqrt(middle.sumOf { it.toDouble() * it } / middle.size), 0.01)
            val ended = engine.await { it.phase == EnginePhase.ENDED }
            assertEquals(4_000.0, ended.positionMs.toDouble(), 3.0)
            assertEquals(keep, ended.keepPitch)
        }
    }
}
