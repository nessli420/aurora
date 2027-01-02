package com.aurora.music.desktop.audio

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.desktop.audio.decode.SampleKind
import com.aurora.music.desktop.audio.decode.SourceSampleFormat
import com.aurora.music.desktop.audio.decode.StreamInfo
import com.aurora.music.desktop.audio.decode.dsf
import com.aurora.music.desktop.audio.decode.encodedTone
import com.aurora.music.desktop.audio.decode.randomDsd
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.loudness.GainPolicy
import com.aurora.music.playback.loudness.LoudnessWatch
import com.aurora.music.playback.proof.ProofPlan
import com.aurora.music.playback.proof.ProofPoint
import com.aurora.music.playback.proof.ProofReason
import com.aurora.music.playback.proof.ProofReport
import com.aurora.music.playback.proof.ProofSession
import com.aurora.music.playback.proof.ProofSong
import com.aurora.music.playback.proof.ProofState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

class EngineProofTest {
    private val folder = Files.createTempDirectory("aurora-proof").toFile()
    private val tracks = Tracks()
    private val engines = mutableListOf<PlaybackEngine>()
    private val looks = mutableListOf<Look>()

    @After fun tearDown() {
        looks.forEach { it.close() }
        engines.forEach { it.close() }
        tracks.close()
        folder.deleteRecursively()
    }

    /** what the card would show, from the moment it opens. */
    private inner class Look(engine: PlaybackEngine, limit: Long = ProofPlan.DESKTOP_LIMIT) {
        private val scope = CoroutineScope(Dispatchers.Default)
        private val watch = LoudnessWatch()
        private val session = ProofSession(watch, engine.proof, limit)
        val seen = CopyOnWriteArrayList<ProofReport>()
        private val look: Job

        init {
            looks += this
            scope.launch { session.run() }
            scope.launch(Dispatchers.Unconfined) { session.report.collect { if (it != null) seen += it } }
            look = scope.launch { watch.look() }
        }

        val now: ProofReport? get() = session.report.value
        val states: List<ProofState> get() = seen.map { it.state }

        fun leave() = look.cancel()
        fun close() = scope.cancel()

        fun await(what: String, condition: (ProofReport) -> Boolean): ProofReport {
            val deadline = System.currentTimeMillis() + 30_000
            while (true) {
                now?.takeIf(condition)?.let { return it }
                check(System.currentTimeMillis() < deadline) { "$what: $now" }
                Thread.sleep(5)
            }
        }

        fun awaitReason(reason: ProofReason) = assertEquals(ProofState.UNAVAILABLE, await("$reason") { it.reason == reason }.state)
    }

    private fun backend(rate: Int = 48_000, encoding: OutputEncoding = OutputEncoding.S24_IN_32, speed: Double = 4.0, ringFrames: Int = 24_000, point: ProofPoint? = ProofPoint.WASAPI) =
        FakeBackend(exclusive = setOf(rate to encoding), speed = speed, ringFrames = ringFrames, proofPoint = point)

    private fun engine(backend: FakeBackend, config: EngineConfig = EngineConfig(), exclusive: Boolean = true, times: OutputTimes = ABRUPT) =
        DesktopPlaybackEngine(backend, StreamResolver.Default, config, Random(3), times = times).also {
            engines += it
            it.setOutput(null, exclusive)
        }

    // as good as noise, so a sample is never like its neighbours
    private fun noise(seed: Int, bits: Int, level: Double): (Int, Int) -> Number {
        val top = (1L shl (bits - 1)) - 1
        return { frame, channel ->
            var x = (frame * 2L + channel + seed * 1_000_003L) * -0x61c8864680b583ebL
            x = (x xor (x ushr 29)) * -0x40a7b892e31b1a47L
            ((x xor (x ushr 32)).toInt() / 2_147_483_648.0 * top * level).toLong()
        }
    }

    private fun song(name: String, bits: Int = 24, frames: Int = 96_000, rate: Int = 48_000, channels: Int = 2, gain: Float = 0f, level: Double = 0.9) =
        tracks.song(tracks.wav(name, rate, bits, frames, channels = channels, sample = noise(name.hashCode(), bits, level)), rgTrack = gain)

    private fun playWatched(engine: PlaybackEngine, backend: FakeBackend, vararg songs: com.aurora.music.model.Song): Look {
        backend.stuck = true
        engine.setQueue(songs.toList())
        val look = Look(engine)
        eventually { backend.opened.isNotEmpty() && backend.last.watched }
        // the check came late for what was decoded so far, so nothing of it is heard
        val output = backend.last
        backend.stuck = false
        val flushes = output.flushes
        engine.seekTo(0)
        eventually { output.flushes > flushes }
        output.stuck = false
        return look
    }

    private fun Look.assertNothingWrong() {
        val wrong = seen.filter { it.reason != ProofReason.NOTHING_PLAYING && it.state !in setOf(ProofState.WAITING, ProofState.SAME) || it.unseenFrames > 0 || it.lostFrames > 0 }
        assertTrue("$wrong", wrong.isEmpty())
    }

    @Test fun everySongOfAGaplessAlbumIsTheSame() {
        val backend = backend()
        val engine = engine(backend)
        val look = playWatched(engine, backend, song("one"), song("two", bits = 16), song("three"))
        engine.await { it.phase == EnginePhase.ENDED }
        look.await("the last song") { it.comparedFrames == 96_000L }
        look.assertNothingWrong()
        val same = look.seen.filter { it.state == ProofState.SAME }
        // a song is told by its bits
        assertEquals(listOf(24, 16, 24), same.map { it.fileBits }.fold(listOf<Int?>()) { all, bits -> if (all.lastOrNull() == bits) all else all + bits })
        assertTrue(same.all { it.comparedFrames >= 48_000 && it.bits == 24 && it.bitsUsed == it.fileBits && it.point == ProofPoint.WASAPI && it.rate == 48_000 })
        assertEquals(1, backend.opened.size)
    }

    @Test fun aSeekLeavesOnlyItsFadeOut() {
        for ((encoding, bits) in listOf(OutputEncoding.S16 to 16, OutputEncoding.S24 to 24)) {
            val backend = backend(encoding = encoding)
            val engine = engine(backend, times = OutputTimes())
            val look = playWatched(engine, backend, song("seek$bits", bits, 240_000))
            look.await("before") { it.comparedFrames > 24_000 }
            engine.seekTo(3_000)
            engine.await { it.phase == EnginePhase.ENDED }
            val report = look.await("after") { it.state == ProofState.SAME && it.comparedFrames > 110_000 }
            look.assertNothingWrong()
            assertTrue("$report", report.leftOutFrames in 300..4_000 && report.bits == bits)
        }
    }

    @Test fun aPauseChangesNothing() {
        val backend = backend()
        val engine = engine(backend, times = OutputTimes())
        val look = playWatched(engine, backend, song("paused", frames = 192_000))
        look.await("before") { it.comparedFrames > 24_000 }
        engine.pause()
        Thread.sleep(400)
        val waiting = look.now!!
        Thread.sleep(700)
        assertTrue("${look.now}", look.now!!.comparedFrames <= waiting.comparedFrames + 48_000 && look.now!!.reason == null)
        engine.play()
        engine.await { it.phase == EnginePhase.ENDED }
        look.await("after") { it.state == ProofState.SAME && it.comparedFrames > 180_000 }
        look.assertNothingWrong()
    }

    @Test fun aCrossfadeIsLeftOutUntilItsGuardLetsGo() {
        val rate = 96_000
        val backend = backend(rate, speed = 3.0)
        val engine = engine(backend, EngineConfig(crossfadeMs = 220))
        val look = playWatched(engine, backend, song("out", 16, rate * 3, rate, level = 1.0), song("into", 24, rate * 3, rate, level = 1.0))
        engine.await { it.phase == EnginePhase.ENDED }
        val report = look.await("the second song") { it.fileBits == 24 && it.comparedFrames + it.leftOutFrames == rate * 3L }
        look.assertNothingWrong()
        assertEquals(ProofState.SAME, report.state)
        // so short a fade is over before the guard is
        assertTrue("$report", report.leftOutFrames in rate * 220 / 1000 + 1..rate / 2)
        assertTrue(look.seen.any { it.fileBits == 16 && it.state == ProofState.SAME && it.comparedFrames >= rate })
    }

    @Test fun whateverChangesSamplesIsSeen() {
        fun different(name: String, encoding: OutputEncoding = OutputEncoding.S24_IN_32, config: EngineConfig = EngineConfig(), gain: Float = 0f, change: (PlaybackEngine) -> Unit = {}) {
            val backend = backend(encoding = encoding)
            val engine = engine(backend, config)
            change(engine)
            val look = playWatched(engine, backend, song(name, gain = gain))
            val report = look.await(name) { it.state == ProofState.DIFFERENT }
            assertNotNull(name, report.first)
            assertTrue(name, look.states.none { it == ProofState.SAME })
        }
        different("volume") { it.setVolume(0.5f) }
        different("equalizer") { it.applyDsp(DspChainSettings(AudioPrefs(dspMode = DspMode.CUSTOM, dspPreampDb = -6f, dspLimiterEnabled = false))) }
        different("replaygain", config = EngineConfig(replayGain = GainPolicy(GainPolicy.TRACK)), gain = -4f)
        different("dither", OutputEncoding.S16)
    }

    @Test fun aSingleBitIsFound() {
        val backend = backend()
        val engine = engine(backend)
        backend.damage = { at, bytes ->
            val place = ((70_000 - at) * 8).toInt()
            // the lowest of 24 bits on the right
            if (place in bytes.indices) bytes[place + 5] = (bytes[place + 5].toInt() xor 1).toByte()
            bytes
        }
        val look = playWatched(engine, backend, song("bit"))
        engine.await { it.phase == EnginePhase.ENDED }
        val report = look.await("the bit") { it.comparedFrames == 96_000L }
        assertEquals(ProofState.DIFFERENT, report.state)
        assertEquals(1L, report.differentSamples)
        assertEquals(256L, report.largest)
        assertEquals(backend.last.flushedAt + 70_000L to 1, report.first!!.frame to report.first!!.channel)
        assertEquals(70_000L, report.first!!.after)
        assertTrue(ProofState.SAME in look.states)
    }

    @Test fun aFrameThatGoesMissingIsFound() {
        val backend = backend()
        val engine = engine(backend)
        backend.damage = { at, bytes ->
            val place = ((60_000 - at) * 8).toInt()
            if (place in bytes.indices) bytes.copyOfRange(0, place) + bytes.copyOfRange(place + 8, bytes.size) else bytes
        }
        val look = playWatched(engine, backend, song("frame"))
        val report = look.await("the frame") { it.state == ProofState.DIFFERENT }
        assertEquals(backend.last.flushedAt + 60_000L, report.first!!.frame)
    }

    @Test fun theHighestRatesAreCompared() {
        for (rate in listOf(705_600, 768_000)) {
            val backend = backend(rate, OutputEncoding.S32, speed = 1.0, ringFrames = rate / 4)
            val engine = engine(backend)
            val look = playWatched(engine, backend, song("high$rate", bits = 32, frames = rate * 3 / 2, rate = rate))
            engine.await { it.phase == EnginePhase.ENDED }
            val report = look.await("$rate") { it.state == ProofState.SAME && it.comparedFrames == rate * 3L / 2 }
            look.assertNothingWrong()
            assertEquals(listOf(rate, 32, 32, 32), listOf(report.rate, report.bits, report.bitsUsed, report.fileBits))
            assertTrue(report.allBits)
        }
    }

    @Test fun anotherOutputGoesOnWithTheNextSong() {
        val backend = FakeBackend(exclusive = setOf(48_000 to OutputEncoding.S24_IN_32, 96_000 to OutputEncoding.S24), speed = 4.0, ringFrames = 24_000)
        val engine = engine(backend, times = OutputTimes())
        val look = playWatched(engine, backend, song("slow"), song("fast", frames = 288_000, rate = 96_000))
        engine.await { it.phase == EnginePhase.ENDED }
        look.await("the second song") { it.rate == 96_000 && it.state == ProofState.SAME && it.comparedFrames > 150_000 }
        look.assertNothingWrong()
        assertTrue(look.seen.any { it.rate == 48_000 && it.state == ProofState.SAME })
        assertEquals(2, backend.opened.size)
        assertTrue(backend.opened[1].watched)
    }

    @Test fun aLookInTheMiddleOfASongStartsThere() {
        val backend = backend()
        val engine = engine(backend)
        engine.setQueue(listOf(song("middle", frames = 480_000)))
        engine.await { it.positionMs > 2_000 }
        assertFalse(backend.last.watched)
        val look = Look(engine)
        val report = look.await("the rest") { it.state == ProofState.SAME && it.comparedFrames > 96_000 }
        look.assertNothingWrong()
        assertTrue("$report", report.leftOutFrames == 0L && report.comparedFrames < 400_000)
        look.leave()
        eventually { !backend.last.watched && look.now == null }
        // and a second time
        val again = Look(engine)
        again.await("the end") { it.comparedFrames > 48_000 || engine.state.value.phase == EnginePhase.ENDED }
        again.assertNothingWrong()
    }

    @Test fun aDelayInTheMiddleOfASongIsFollowed() {
        for (rate in listOf(192_000, 96_000, 48_000)) {
            val backend = backend(rate)
            val engine = engine(backend)
            val frames = rate * 8
            val look = playWatched(engine, backend, song("delayed$rate", bits = 16, frames = frames, rate = rate, level = 0.1))
            look.await("before") { it.state == ProofState.SAME }
            // far below what the limiter touches
            engine.applyDsp(DspChainSettings(AudioPrefs(dspMode = DspMode.CUSTOM, dspLimiterEnabled = true)))
            engine.await { it.positionMs > 5_000 }
            engine.applyDsp(DspChainSettings(AudioPrefs(dspMode = DspMode.CUSTOM, dspLimiterEnabled = false)))
            engine.await { it.phase == EnginePhase.ENDED }
            val report = look.await("after") { it.comparedFrames + it.leftOutFrames + it.unseenFrames > frames }
            assertEquals("$report", ProofState.SAME, report.state)
            // the chain goes from one graph to the other for 20 ms
            assertTrue("$report", report.leftOutFrames in rate / 50..rate / 50 + 5_000 && report.unseenFrames < 2_000)
        }
    }

    @Test fun theSilenceBetweenSongsBelongsToTheOneBefore() {
        val backend = backend(speed = 2.0)
        val engine = engine(backend, EngineConfig(gapless = false))
        val look = playWatched(engine, backend, song("gap one"), song("gap two", bits = 16), song("gap three"))
        awaitGap(engine)
        engine.pause()
        Thread.sleep(300)
        engine.play()
        engine.await { it.phase == EnginePhase.ENDED }
        look.await("the last song") { it.fileBits == 24 && it.state == ProofState.SAME && it.comparedFrames == 96_000L }
        look.assertNothingWrong()
        assertTrue(look.seen.any { it.fileBits == 16 && it.state == ProofState.SAME })
    }

    @Test fun aSeekBackFromTheGapGoesOnWithTheSameSong() {
        for (broken in listOf(false, true)) {
            val backend = backend(speed = 1.0)
            val engine = engine(backend, EngineConfig(gapless = false))
            var left = if (broken) 1 else 0
            backend.damage = { at, bytes ->
                val place = ((30_000 - at) * 8).toInt()
                if (left > 0 && engine.state.value.phase == EnginePhase.READY && place in bytes.indices && backend.last.flushedAt > 0) {
                    left--
                    bytes[place + 5] = (bytes[place + 5].toInt() xor 1).toByte()
                }
                bytes
            }
            val lossy = tracks.song(encodedTone(File(folder, "after$broken.aac"), "adts", "aac", seconds = 2))
            val look = playWatched(engine, backend, song("back$broken"), lossy)
            awaitGap(engine)
            Thread.sleep(300)
            engine.seekTo(0)
            val report = look.await("again") { it.fileBits == 24 && it.comparedFrames > 168_000 }
            assertEquals(if (broken) ProofState.DIFFERENT else ProofState.SAME, report.state)
            assertEquals(if (broken) 1L else 0L, report.differentSamples)
            assertEquals(0, engine.state.value.index)
            assertTrue(look.seen.none { it.reason == ProofReason.FRACTIONS })
            look.awaitReason(ProofReason.FRACTIONS)
        }
    }

    // the song is over and the next one has not begun
    private fun awaitGap(engine: PlaybackEngine) = assertEquals(0, engine.await { it.positionMs == 2_000L }.index)

    @Test fun aSongThatComesAgainCountsAgain() {
        val backend = backend(speed = 2.0, ringFrames = 48_000)
        val engine = engine(backend)
        engine.setRepeat(RepeatMode.ALL)
        // the second is so short that the first one is decoded again while it still plays
        val look = playWatched(engine, backend, song("long"), song("short", bits = 16, frames = 19_200))
        look.await("the short one") { it.fileBits == 16 }
        val report = look.await("the long one") { it.fileBits == 24 && it.state == ProofState.SAME }
        assertTrue("$report", report.comparedFrames <= 96_000)
        look.assertNothingWrong()
    }

    @Test fun whatWasInTheWayIsGoneWithItsSettings() {
        val backend = backend()
        val engine = engine(backend, exclusive = false)
        val look = Look(engine)
        engine.setQueue(listOf(song("settings", frames = 480_000)))
        look.awaitReason(ProofReason.SHARED)
        engine.pause()
        engine.await { !it.playWhenReady }
        engine.setOutput(null, true)
        look.awaitReason(ProofReason.NOTHING_PLAYING)
        assertEquals(true, engine.state.value.output?.exclusive)
        engine.play()
        look.await("exclusive") { it.state == ProofState.SAME }
    }

    @Test fun aPauseKeepsTheResultUntilTheSettingsChange() {
        for (released in listOf(false, true)) {
            val long = EngineConfig(bufferMs = 5_000)
            val backend = backend()
            val engine = engine(backend, long, times = ABRUPT.copy(releaseMs = if (released) 100 else 5_000))
            val look = Look(engine, limit = 3L shl 20)
            engine.setQueue(listOf(song("buffer$released", frames = 480_000)))
            look.awaitReason(ProofReason.BUFFER_TOO_LONG)
            engine.pause()
            if (released) eventually { backend.last.closed }
            Thread.sleep(200)
            assertEquals(ProofReason.BUFFER_TOO_LONG, look.now?.reason)
            engine.configure(long.copy(bufferMs = 250))
            look.awaitReason(ProofReason.NOTHING_PLAYING)
            engine.play()
            look.await("a short buffer") { it.state == ProofState.SAME }
            engine.pause()
            if (released) eventually { backend.last.closed }
            Thread.sleep(200)
            assertEquals(ProofState.SAME, look.now?.state)
        }
    }

    @Test fun whatCantBeComparedSaysWhy() {
        fun reason(wanted: ProofReason, backend: FakeBackend = backend(), config: EngineConfig = EngineConfig(), exclusive: Boolean = true,
            song: com.aurora.music.model.Song = song("plain"), change: (PlaybackEngine) -> Unit = {}) {
            val engine = engine(backend, config, exclusive)
            val look = Look(engine)
            look.awaitReason(ProofReason.NOTHING_PLAYING)
            change(engine)
            engine.setQueue(listOf(song))
            look.awaitReason(wanted)
            assertTrue("$wanted", backend.opened.none { it.watched })
            assertTrue("$wanted", look.states.none { it == ProofState.SAME || it == ProofState.DIFFERENT })
            look.close()
            engine.close()
        }
        reason(ProofReason.SHARED, exclusive = false)
        reason(ProofReason.NO_OUTPUT, backend(point = null))
        reason(ProofReason.RATE, backend(rate = 96_000))
        reason(ProofReason.SPEED) { it.setSpeed(1.25f) }
        reason(ProofReason.SURROUND, song = song("six", channels = 6))
        val dsd = tracks.song(File(folder, "a.dsf").apply { writeBytes(dsf(2_822_400, randomDsd(400_000, 1), randomDsd(400_000, 2))) })
        reason(ProofReason.DSD, FakeBackend(exclusive = setOf(176_400 to OutputEncoding.S24_IN_32), speed = 1.0), song = dsd)
        reason(ProofReason.DSD, FakeBackend(speed = 1.0, dop = mapOf(176_400 to OutputEncoding.S24_IN_32), exclusive = setOf(176_400 to OutputEncoding.S24_IN_32)),
            EngineConfig(dop = true), song = dsd)
    }

    @Test fun aLossySongHasValuesBetweenTheSteps() {
        val backend = backend()
        val engine = engine(backend)
        val look = playWatched(engine, backend, tracks.song(encodedTone(File(folder, "lossy.aac"), "adts", "aac", seconds = 3)))
        look.awaitReason(ProofReason.FRACTIONS)
        engine.await { it.phase == EnginePhase.ENDED }
        assertTrue(look.states.none { it == ProofState.SAME || it == ProofState.DIFFERENT })
    }

    @Test fun aBufferThatIsTooLongIsNotKept() {
        val backend = backend()
        val engine = engine(backend)
        engine.setQueue(listOf(song("long")))
        Look(engine, limit = 1L shl 20).awaitReason(ProofReason.BUFFER_TOO_LONG)
        assertFalse(backend.last.watched)
    }

    @Test fun onlyALosslessFileHasBits() {
        fun info(kind: SampleKind, bits: Int) = StreamInfo("x", "x", 44_100, 2, SourceSampleFormat(kind, bits), 0, 0, true)
        assertEquals(ProofSong(16), info(SampleKind.INTEGER, 16).proofSong(floats = false))
        assertEquals(ProofSong(24), info(SampleKind.INTEGER, 24).proofSong(floats = true))
        assertEquals(ProofSong(32, allBits = false), info(SampleKind.INTEGER, 32).proofSong(floats = true))
        assertEquals(ProofSong(32), info(SampleKind.INTEGER, 32).proofSong(floats = false))
        assertEquals(ProofSong(), info(SampleKind.LOSSY, 0).proofSong(floats = true))
        assertEquals(ProofSong(), info(SampleKind.FLOAT, 32).proofSong(floats = true))
    }
}
