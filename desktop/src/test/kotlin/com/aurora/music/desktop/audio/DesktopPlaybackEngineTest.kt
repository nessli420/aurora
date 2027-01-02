package com.aurora.music.desktop.audio

import com.aurora.music.R
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.Preservation
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackEqPhase
import com.aurora.music.data.RackNodeKind
import com.aurora.music.desktop.audio.decode.RawServer
import com.aurora.music.desktop.audio.decode.loudThenQuiet
import com.aurora.music.desktop.audio.decode.sendFile
import com.aurora.music.desktop.natives.AudioDevice
import com.aurora.music.desktop.natives.DeviceEvent
import com.aurora.music.desktop.natives.DeviceKind
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.desktop.natives.WasapiException
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import com.aurora.music.playback.VisualizerController
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.engine.BandlimitedResampler
import com.aurora.music.playback.engine.DitherChoice
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.ProductionRackProcessor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import com.aurora.music.playback.loudness.GainPolicy
import com.aurora.music.playback.loudness.GainTags
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class DesktopPlaybackEngineTest {
    private val tracks = Tracks()
    private val engines = mutableListOf<PlaybackEngine>()
    private val hiRes = setOf(44_100 to OutputEncoding.S16, 44_100 to OutputEncoding.S24_IN_32,
        48_000 to OutputEncoding.S16, 48_000 to OutputEncoding.S24_IN_32)

    @After fun tearDown() {
        engines.forEach { it.close() }
        tracks.close()
    }

    @Test fun consecutiveTracksAreGaplessAndSampleExact() {
        val (a, left) = tone("a", 48_000, 16, 3_001) { frame, channel -> (frame * 7 + channel * 11) % 20_000 - 10_000 }
        val (b, right) = tone("b", 48_000, 16, 2_503) { frame, channel -> 12_000 - (frame * 13 + channel * 5) % 24_000 }
        val backend = FakeBackend()
        val engine = engine(backend)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(a), tracks.song(b)))
            log.await { EngineEvent.Ended in it }
            assertArrayEquals(floats(left + right, 16), backend.last.heardFloats(), 0f)
            assertEquals(listOf(TransitionReason.QUEUE_CHANGED, TransitionReason.AUTO), log.transitions().map { it.reason })
            assertEquals("b", log.transitions().last().to?.song?.id)
        }
        val state = engine.await { it.phase == EnginePhase.ENDED }
        assertEquals(1, state.index)
        assertEquals(OutputEncoding.F32, state.output?.encoding)
        assertFalse(state.output!!.exclusive)
        assertFalse(state.processing.bitPerfect)
        assertEquals(1, backend.opened.size)
    }

    // after a youtube match changes, the playing song starts over from a fresh lookup instead of its open stream,
    // and reads as the same song carrying on rather than a new track
    @Test fun reloadLooksTheCurrentSongUpAgainInPlace() {
        val (a, _) = tone("long", 48_000, 16, 48_000 * 20) { frame, channel -> (frame * 3 + channel) % 8_000 - 4_000 }
        val (b, _) = tone("next", 48_000, 16, 4_800) { frame, _ -> frame % 100 }
        val lookups = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val engine = DesktopPlaybackEngine(FakeBackend(), { song -> lookups.merge(song.id, 1, Int::plus); StreamResolver.Default.resolve(song) },
            random = Random(11), times = ABRUPT).also { engines += it }
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(a), tracks.song(b)))
            engine.await { it.phase == EnginePhase.READY && it.index == 0 }
            assertEquals(1, lookups["long"])
            engine.reload(0)
            val deadline = System.currentTimeMillis() + 10_000
            while (lookups["long"] != 2 && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertEquals(2, lookups["long"])
            val state = engine.await { it.phase == EnginePhase.READY }
            assertEquals(0, state.index)
            assertEquals("long", state.current?.song?.id)
            assertEquals(listOf(TransitionReason.QUEUE_CHANGED), log.transitions().map { it.reason })
        }
    }

    @Test fun gaplessOffPutsOneSecondOfSilenceBetweenTracks() {
        val (a, left) = tone("a", 48_000, 16, 3_001) { frame, channel -> (frame * 7 + channel * 11) % 20_000 - 10_000 }
        val (b, right) = tone("b", 48_000, 16, 2_503) { frame, channel -> 12_000 - (frame * 13 + channel * 5) % 24_000 }
        val backend = FakeBackend()
        val engine = engine(backend, EngineConfig(gapless = false))
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(a), tracks.song(b)))
            log.await { EngineEvent.Ended in it }
        }
        assertArrayEquals(floats(left + IntArray(48_000 * 2) + right, 16), backend.last.heardFloats(), 0f)
    }

    @Test fun gaplessSkipsTheCrossfadeInsideAnAlbum() {
        val (a, _) = tone("one", 48_000, 16, 96_000) { _, _ -> 16_384 }
        val (b, _) = tone("two", 48_000, 16, 96_000) { _, _ -> 8_192 }
        val backend = FakeBackend(speed = 8.0)
        val engine = engine(backend, EngineConfig(crossfadeMs = 1_000))
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(a).copy(albumId = "album"), tracks.song(b).copy(albumId = "album")))
            log.await(20_000) { EngineEvent.Ended in it }
        }
        val heard = backend.last.heardFloats()
        assertEquals(192_000 * 2, heard.size)
        assertTrue(heard.all { it == 0.5f || it == 0.25f })
    }

    @Test fun twentyFourBitSourceIsBitPerfectIntoExclusiveTwentyFourInThirtyTwo() {
        val (file, samples) = hiResTone()
        val backend = FakeBackend(exclusive = hiRes)
        val engine = engine(backend, EngineConfig(outputRatePolicy = OutputRatePolicy(dither = DitherChoice.TPDF)))
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)))
            log.await { EngineEvent.Ended in it }
        }
        val output = backend.last
        assertTrue(output.exclusive)
        assertEquals(44_100, output.sampleRate)
        assertEquals(OutputEncoding.S24_IN_32, output.encoding)
        assertArrayEquals(samples.map { it shl 8 }.toIntArray(), output.heardInts())
        val state = engine.await { it.phase == EnginePhase.ENDED }
        assertTrue(state.processing.bitPerfect)
        assertNull(state.processing.ditherLabel)
        assertFalse(state.processing.dspActive)
    }

    // 24 bits, the decoder hands 32-bit files over as floats
    @Test fun theHighestRatesReachAnExclusiveDeviceBitPerfect() {
        for (rate in listOf(705_600, 768_000)) {
            val (file, samples) = tone("high$rate", rate, 24, rate / 50) { frame, channel -> ((frame * 2_654_435_761L + channel * 97) % 16_777_216 - 8_388_608).toInt() }
            val backend = FakeBackend(exclusive = setOf(48_000 to OutputEncoding.S16, rate to OutputEncoding.S32))
            val engine = engine(backend)
            engine.setOutput(null, exclusive = true)
            EventLog(engine).use { log ->
                engine.setQueue(listOf(tracks.song(file)))
                log.await { EngineEvent.Ended in it }
            }
            assertEquals(rate, backend.last.sampleRate)
            assertArrayEquals(samples.map { it shl 8 }.toIntArray(), backend.last.heardInts())
            assertTrue(engine.await { it.phase == EnginePhase.ENDED }.processing.bitPerfect)
        }
    }

    @Test fun aDeviceThatOpensInAnotherFormatThanAskedForGetsItsOwnBytes() {
        val (file, samples) = tone("odd", 44_100, 16, 4_000) { frame, channel -> (frame * 7 + channel * 11) % 60_000 - 30_000 }
        for (own in OutputEncoding.entries - OutputEncoding.F32) {
            val fake = FakeBackend(exclusive = hiRes)
            val stubborn = object : OutputBackend by fake {
                override fun open(deviceId: String?, exclusive: Boolean, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int) =
                    fake.open(deviceId, exclusive, sampleRate, if (exclusive) own else encoding, bufferMs)
            }
            val engine = engine(stubborn)
            engine.setOutput(null, exclusive = true)
            EventLog(engine).use { log ->
                engine.setQueue(listOf(tracks.song(file)))
                log.await { EngineEvent.Ended in it }
            }
            val size = own.bytesPerSample
            // little endian, with the sample at the top
            val expected = ByteArray(samples.size * size) { i -> (samples[i / size] shl 16 ushr (4 - size + i % size) * 8).toByte() }
            assertArrayEquals(own.name, expected, fake.last.heardBytes())
            val state = engine.await { it.phase == EnginePhase.ENDED }
            assertEquals(own, state.output?.encoding)
            assertTrue(state.processing.bitPerfect)
        }
    }

    @Test fun exclusiveVolumeMovesTheDacAndKeepsTheSamplesBitPerfect() {
        val (file, samples) = hiResTone()
        val dac = FakeDac(db = 0.0)
        val backend = FakeBackend(exclusive = hiRes).apply { hardware = dac }
        val engine = engine(backend)
        engine.setVolume(0.125f)
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)))
            log.await { EngineEvent.Ended in it }
        }
        assertArrayEquals(samples.map { it shl 8 }.toIntArray(), backend.last.heardInts())
        assertEquals(20 * log10(0.125), dac.db, 1e-6)
        val state = engine.await { it.phase == EnginePhase.ENDED && it.output?.hardwareVolumeDb != null }
        assertTrue(state.processing.bitPerfect)
        assertEquals(0.125f, state.volume, 0f)
        assertEquals(dac.db, state.output!!.hardwareVolumeDb!!, 1e-6)
        assertTrue(state.signalPath(null, null, null, emptyList()).device.detail.contains("DAC hardware volume -18.1 dB"))
    }

    @Test fun theDacKnobFollowsIntoTheVolumeAndSharedModeHandsTheDacBack() {
        val (file, _) = tone("knob", 44_100, 16, 441_000) { frame, channel -> (frame + channel) % 2_000 - 1_000 }
        val dac = FakeDac(db = -6.0)
        val backend = FakeBackend(exclusive = hiRes, speed = 1.0).apply { hardware = dac }
        val engine = engine(backend)
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)))
            engine.await { it.output?.hardwareVolumeDb != null }
            assertEquals(10.0.pow(-6.0 / 20), log.all<EngineEvent.HardwareVolumeChanged>().single().gain.toDouble(), 1e-6)
            dac.db = -20.0
            log.await { events -> events.filterIsInstance<EngineEvent.HardwareVolumeChanged>().size == 2 }
            assertEquals(0.1f, engine.await { abs(it.volume - 0.1f) < 1e-6f }.volume, 1e-6f)
            engine.setOutput(null, exclusive = false)
            val shared = engine.await { it.output?.exclusive == false }
            assertNull(shared.output!!.hardwareVolumeDb)
            eventually { dac.db == -6.0 }
            assertFalse(shared.processing.bitPerfect)
        }
    }

    @Test fun aSurroundFileMixedDownToStereoIsNotBitPerfect() {
        val file = tracks.wav("surround", 48_000, 16, 4_000, channels = 6) { frame, channel -> (frame * 7 + channel * 11) % 8_000 - 4_000 }
        val engine = engine(FakeBackend(exclusive = hiRes))
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)))
            log.await { EngineEvent.Ended in it }
        }
        val state = engine.await { it.phase == EnginePhase.ENDED }
        assertTrue(state.output!!.exclusive)
        assertFalse(state.processing.bitPerfect)
        assertEquals(Preservation.MODIFIED, state.signalPath(null, null, null, emptyList()).preservation)
    }

    @Test fun aTaggedGainLeavesRoomForTheChannelsOfASurroundFile() {
        val file = tracks.wav("surround", 48_000, 16, 9_600, channels = 6) { _, channel -> if (channel == 0) 8_192 else 0 }
        val backend = FakeBackend()
        val engine = engine(backend, EngineConfig(replayGain = GainPolicy(GainPolicy.TRACK)))
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file, rgTrack = 5f).copy(replayGainTrackPeak = .5f)))
            log.await { EngineEvent.Ended in it }
        }
        // +5 dB would take channels in step from .854 to 1.52
        val level = engine.await { it.phase == EnginePhase.ENDED }.processing.level!!
        assertEquals(1.37, level.db, .01)
        assertEquals(.25 * kotlin.math.sqrt(.5) * level.linear, backend.last.heardFloats()[9_600].toDouble(), 1e-4)
    }

    // what dsd256 decodes to
    @Test fun aRateAboveWhatTheChainTakesPlaysDecimated() {
        val file = tracks.wav("fast", 1_411_200, 16, 282_240) { frame, _ -> (sin(2 * Math.PI * 1_000 * frame / 1_411_200) * 8_000).roundToInt() }
        val backend = FakeBackend(exclusive = setOf(352_800 to OutputEncoding.S24_IN_32))
        val engine = engine(backend)
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)))
            log.await { EngineEvent.Ended in it || it.any { event -> event is EngineEvent.Failed } }
            assertEquals(emptyList<EngineEvent>(), log.all<EngineEvent.Failed>())
        }
        val state = engine.await { it.phase == EnginePhase.ENDED }
        assertEquals(352_800, state.source!!.sampleRate)
        assertEquals(1_411_200, state.source!!.decimatedFrom)
        assertEquals(352_800, backend.last.sampleRate)
        assertEquals(70_560.0, backend.last.heardFrames().toDouble(), 16.0)
        assertFalse(state.processing.bitPerfect)
    }

    @Test fun theSpectrumIsOnlyTakenWhileSomebodyLooks() {
        val (file, _) = tone("spectrum", 48_000, 16, 960_000) { frame, _ -> (sin(2 * Math.PI * 1_000 * frame / 48_000) * 8_000).roundToInt() }
        val engine = engine(FakeBackend(speed = 1.0, ringFrames = 4_800))
        engine.setQueue(listOf(tracks.song(file)))
        engine.await { it.isPlaying && it.positionMs > 200 }
        assertNotNull(engine.signalPath().measurements!!.before)
        assertNull(engine.signalPath().measurements!!.spectrum)
        assertTrue(engine.beforeMeter.spectrum.windows().isEmpty())
        engine.takeSpectrum(true)
        eventually { engine.signalPath().measurements!!.spectrum?.afterDb != null }
        engine.takeSpectrum(false)
        assertNull(engine.signalPath().measurements!!.spectrum)
    }

    @Test fun activeDspChangesSamplesAndDithersTheIntegerOutput() {
        val (file, samples) = hiResTone()
        val backend = FakeBackend(exclusive = hiRes)
        val engine = engine(backend, EngineConfig(outputRatePolicy = OutputRatePolicy(dither = DitherChoice.TPDF)))
        engine.applyDsp(DspChainSettings(AudioPrefs(dspMode = DspMode.CUSTOM, dspPreampDb = -6f, dspLimiterEnabled = false)))
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)))
            log.await { EngineEvent.Ended in it }
        }
        val heard = backend.last.heardInts()
        assertEquals(samples.size, heard.size)
        assertTrue(heard.all { (it and 0xff) == 0 })
        val gain = 10.0.pow(-6.0 / 20.0)
        for (i in 6_000 until samples.size) assertEquals(samples[i] * gain, (heard[i] shr 8).toDouble(), 3.0)
        val state = engine.await { it.phase == EnginePhase.ENDED }
        assertTrue(state.processing.dspActive)
        assertFalse(state.processing.bitPerfect)
        assertEquals("TPDF dither", state.processing.ditherLabel)
    }

    @Test fun aSongThatWaitsForItsEffectsIsShownAsBuffering() {
        val (file, _) = tone("effects", 48_000, 16, 48_000) { frame, _ -> frame % 600 }
        val ready = CountDownLatch(1)
        val preparation = ProductionRackProcessor::class.java.getDeclaredField("PREPARATION").apply { isAccessible = true }.get(null) as ExecutorService
        val engine = engine(FakeBackend(speed = 1.0))
        EventLog(engine).use { log ->
            try {
                preparation.execute { ready.await() }
                engine.applyDsp(DspChainSettings(AudioPrefs(dspMode = DspMode.CUSTOM, dspLimiterEnabled = true)))
                engine.setQueue(listOf(tracks.song(file)))
                val waiting = engine.await { it.phase == EnginePhase.BUFFERING && it.source != null }
                assertEquals(0L, waiting.positionMs)
                Thread.sleep(300)
                assertEquals(EnginePhase.BUFFERING, engine.state.value.phase)
            } finally { ready.countDown() }
            engine.await { it.isPlaying }
            log.await { EngineEvent.Ended in it }
        }
    }

    @Test fun sixteenBitOutputIsDitheredByItselfOnlyWhenSamplesChange() {
        val (file, samples) = tone("cd", 48_000, 16, 9_600) { frame, channel -> (frame * 31 + channel) % 30_000 - 15_000 }
        for (gain in listOf(0f, -6f)) {
            val backend = FakeBackend(exclusive = setOf(48_000 to OutputEncoding.S16))
            val engine = engine(backend, EngineConfig(replayGain = GainPolicy(GainPolicy.TRACK)))
            engine.setOutput(null, exclusive = true)
            EventLog(engine).use { log ->
                engine.setQueue(listOf(tracks.song(file, "cd", rgTrack = gain)))
                log.await { EngineEvent.Ended in it }
            }
            val state = engine.await { it.phase == EnginePhase.ENDED }
            assertEquals(if (gain == 0f) null else "TPDF dither", state.processing.ditherLabel)
            assertEquals(gain == 0f, state.processing.bitPerfect)
            assertEquals(gain != 0f, state.processing.quantized)
            assertEquals(samples.size, backend.last.heardFrames().toInt() * 2)
        }
    }

    @Test fun replayGainAttenuatesPerTrackAtTheExactBoundary() {
        val (file, samples) = tone("rg", 48_000, 16, 2_000) { frame, channel -> (frame * 31 + channel) % 30_000 - 15_000 }
        val backend = FakeBackend()
        val engine = engine(backend, EngineConfig())
        // set later, as the app does
        engine.configure(EngineConfig(replayGain = GainPolicy(GainPolicy.TRACK)))
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file, "quiet", rgTrack = -6f), tracks.song(file, "loud", rgTrack = 3f)))
            log.await { EngineEvent.Ended in it }
        }
        val gain = GainPolicy(GainPolicy.TRACK).level(GainTags(-6f)).linear
        val expected = FloatArray(samples.size * 2) { i ->
            val value = samples[i % samples.size] / 32_768.0
            (if (i < samples.size) value * gain else value).toFloat()
        }
        assertArrayEquals(expected, backend.last.heardFloats(), 0f)
    }

    @Test fun crossfadeOverlapsTheTracksWithTheConfiguredEnvelope() {
        val (a, _) = tone("loud", 48_000, 16, 96_000) { _, _ -> 16_384 }
        val (b, _) = tone("soft", 48_000, 16, 96_000) { _, _ -> 8_192 }
        val backend = FakeBackend(speed = 8.0)
        val engine = engine(backend, EngineConfig(crossfadeMs = 1_000, crossfadeCurve = "LINEAR", crossfadeHeadroom = false))
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(a), tracks.song(b)))
            engine.await { it.crossfading }
            log.await(20_000) { EngineEvent.Ended in it }
            assertEquals(TransitionReason.AUTO, log.transitions().last().reason)
        }
        val heard = backend.last.heardFloats()
        val left = FloatArray(heard.size / 2) { heard[it * 2] }
        val start = left.indexOfFirst { it < 0.5f } - 1
        val end = left.indexOfFirst { it <= 0.25f }
        val fade = end - start
        assertTrue("fade $fade", fade in 46_000..48_000)
        assertEquals(start + 96_000, left.size)
        for (k in 0..fade step 101) assertEquals(0.5f - 0.25f * k / fade, left[start + k], 1e-4f)
        assertTrue(left.copyOfRange(0, start + 1).all { it == 0.5f })
        assertTrue(left.copyOfRange(end, left.size).all { it == 0.25f })
    }

    @Test fun aGuessedLengthNeverCutsASongShortWithACrossfade() {
        val bare = loudThenQuiet(File.createTempFile("aurora-bare", ".aac"), 12)
        val (next, _) = tone("next", 48_000, 16, 96_000) { _, _ -> 8_192 }
        try {
            RawServer { request, out -> out.sendFile(request, bare.readBytes()) }.use { server ->
                // the server knows the real length, of a file here nobody does
                val streamed = tracks.song(bare).copy(streamUrl = "${server.base}/bare.aac", durationSec = 12)
                for (song in listOf(streamed, tracks.song(bare))) {
                    val engine = engine(FakeBackend(speed = 8.0), EngineConfig(crossfadeMs = 1_000))
                    EventLog(engine).use { log ->
                        engine.setQueue(listOf(song, tracks.song(next)))
                        log.await(20_000) { EngineEvent.Ended in it }
                        val left = log.transitions().last { it.reason == TransitionReason.AUTO }.endPositionMs!!
                        assertTrue("${song.streamUrl} was left at $left", left in 10_900..11_100)
                    }
                }
                // feeds count without the ads or with others, so there it stays with the guess
                val engine = engine(FakeBackend())
                engine.setQueue(listOf(streamed.copy(id = "podcast:1")), play = false)
                // until the file's own length is there, the feed's shows for a moment
                assertTrue(engine.await { it.phase == EnginePhase.READY && it.source != null }.durationMs < 9_000)
            }
        } finally { bare.delete() }
    }

    @Test fun aSongToFallAsleepToIsHeardToItsEnd() {
        val (a, _) = tone("first", 48_000, 16, 96_000) { _, _ -> 16_384 }
        val (b, _) = tone("second", 48_000, 16, 96_000) { _, _ -> 8_192 }
        val backend = FakeBackend(speed = 8.0)
        val engine = engine(backend, EngineConfig(crossfadeMs = 1_000))
        engine.playWhole(true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(a), tracks.song(b)))
            log.await(20_000) { EngineEvent.Ended in it }
            assertEquals(2_000L, log.transitions().last().endPositionMs)
        }
        val heard = backend.last.heardFloats()
        assertEquals(192_000 * 2, heard.size)
        assertTrue(heard.all { it == 0.5f || it == 0.25f })
    }

    @Test fun speechPlaysWholeWithoutACrossfade() {
        val (first, _) = tone("line1", 48_000, 16, 96_000) { _, _ -> 16_384 }
        val (song, _) = tone("song", 48_000, 16, 96_000) { _, _ -> 8_192 }
        val (second, _) = tone("line2", 48_000, 16, 96_000) { _, _ -> 16_384 }
        val backend = FakeBackend(speed = 8.0)
        val engine = engine(backend, EngineConfig(crossfadeMs = 1_000))
        EventLog(engine).use { log ->
            val chapter = tracks.song(second, "chapter").copy(spokenPart = com.aurora.music.model.SpokenPart("book", 0, 2_000))
            engine.setQueue(listOf(tracks.song(first, "${com.aurora.music.ai.DJ_SPEECH_PREFIX}1"), tracks.song(song), chapter))
            log.await(20_000) { EngineEvent.Ended in it }
        }
        val heard = backend.last.heardFloats()
        assertEquals(288_000 * 2, heard.size)
        assertTrue(heard.all { it == 0.5f || it == 0.25f })
    }

    @Test fun seeksLandOnTheExactFrameAndReportTheirPosition() {
        val (file, _) = tone("ramp", 48_000, 24, 144_000) { frame, channel -> if (channel == 0) frame else -frame }
        val backend = FakeBackend()
        val engine = engine(backend)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)), startPositionMs = 1_500, play = false)
            assertEquals(1_500L, engine.await { it.phase == EnginePhase.READY }.positionMs)
            engine.seekTo(2_000)
            engine.await { it.phase == EnginePhase.READY && it.positionMs == 2_000L }
            engine.play()
            log.await { EngineEvent.Ended in it }
            assertEquals(listOf(EngineEvent.Discontinuity(log.transitions().single().to!!, 1_500, 2_000)), log.all<EngineEvent.Discontinuity>())
        }
        val heard = backend.last.heardFloats()
        assertEquals(48_000 * 2, heard.size)
        assertEquals(pcm24(96_000), heard[0])
        assertEquals(pcm24(-96_000), heard[1])
        assertEquals(pcm24(143_999), heard[heard.size - 2])
        assertEquals(3_000L, engine.state.value.positionMs)
    }

    @Test fun positionFollowsTheHeardFrames() {
        val (file, _) = tone("long", 48_000, 16, 240_000) { frame, _ -> frame % 1_000 }
        val backend = FakeBackend(speed = 1.0, ringFrames = 12_000)
        val engine = engine(backend)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val visualizer = VisualizerController(scope).apply { start() }
        engine.visualizer = visualizer
        engine.setQueue(listOf(tracks.song(file)))
        engine.await { it.positionMs >= 400 }
        Thread.sleep(150)
        val heardMs = backend.last.heardFrames() * 1_000 / 48_000
        val reported = engine.state.value.positionMs
        assertTrue("reported $reported heard $heardMs", abs(reported - heardMs) <= 120)
        assertTrue(backend.awake.contains(true))
        eventually { visualizer.frame.level > 0f }
        assertEquals(48_000, engine.beforeMeter.snapshot()?.sampleRate)
        assertTrue(engine.afterMeter.snapshot()!!.leftPeak > 0.0)
        visualizer.stop()
        scope.cancel()
        engine.pause()
        engine.await { !it.playWhenReady }
        val paused = engine.state.value.positionMs
        Thread.sleep(200)
        assertTrue(abs(engine.state.value.positionMs - paused) <= 30)
    }

    @Test fun aLinearPhaseEqualizerTakesThePositionAndTheCrossfadeAlong() {
        // every frame says at which millisecond it belongs
        val (a, _) = tone("marks", 48_000, 16, 48 * 8_000) { frame, _ -> frame / 48 }
        val (b, _) = tone("silent", 48_000, 16, 96_000) { _, _ -> 0 }
        val backend = FakeBackend(speed = 1.0, ringFrames = 4_800)
        val engine = engine(backend, EngineConfig(crossfadeMs = 1_000, crossfadeCurve = "LINEAR", crossfadeHeadroom = false))
        val equalizer = ProcessingRackNode(UUID(0, 1).toString(), "EQ", RackNodeKind.EQ, eqPhase = RackEqPhase.LINEAR)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(a), tracks.song(b)))
            engine.await { it.positionMs >= 500 }
            engine.applyDsp(DspChainSettings(AudioPrefs(dspMode = DspMode.CUSTOM), rack = ProcessingRack(enabled = true, nodes = listOf(equalizer))))
            var last = 0L
            var enough = Long.MAX_VALUE
            eventually {
                val now = engine.state.value.positionMs
                assertTrue("went back from $last to $now", now >= last)
                last = now
                if (enough == Long.MAX_VALUE && engine.dspReport()!!.latencyFrames >= 8_192) enough = now + 800
                now >= enough
            }
            engine.pause()
            val shown = engine.await { !it.playWhenReady }.positionMs
            val heard = backend.last.heardFloats().let { it[it.size - 2] * 32_768.0 }
            assertEquals(heard, shown.toDouble(), 60.0)
            engine.play()
            log.await { EngineEvent.Ended in it }
        }
        // the next song is silent, so the loudest frame is the one the crossfade starts at
        assertEquals(7_000.0, backend.last.heardFloats().max() * 32_768.0, 60.0)
    }

    @Test fun repeatOneLoopsOnAutoAdvanceAndNextLeavesTheLoop() {
        val (a, _) = tone("one", 48_000, 16, 1_000) { frame, _ -> frame }
        val (b, _) = tone("two", 48_000, 16, 1_000) { frame, _ -> -frame }
        val engine = engine(FakeBackend(speed = 4.0))
        EventLog(engine).use { log ->
            engine.setRepeat(RepeatMode.ONE)
            engine.setQueue(listOf(tracks.song(a), tracks.song(b)))
            log.await { events -> events.count { it is EngineEvent.Transition && it.reason == TransitionReason.REPEAT } >= 2 }
            assertTrue(log.transitions().filter { it.reason == TransitionReason.REPEAT }.all { it.from?.song?.id == "one" && it.to?.song?.id == "one" })
            engine.next()
            log.await { events -> events.any { it is EngineEvent.Transition && it.reason == TransitionReason.SEEK && it.to?.song?.id == "two" } }
            engine.pause()
        }
    }

    @Test fun repeatAllWrapsToTheFirstTrack() {
        val (a, _) = tone("first", 48_000, 16, 800) { frame, _ -> frame }
        val (b, _) = tone("second", 48_000, 16, 800) { frame, _ -> -frame }
        val engine = engine(FakeBackend(speed = 4.0))
        EventLog(engine).use { log ->
            engine.setRepeat(RepeatMode.ALL)
            engine.setQueue(listOf(tracks.song(a), tracks.song(b)))
            log.await { it.filterIsInstance<EngineEvent.Transition>().size >= 3 }
            engine.pause()
            val auto = log.transitions().drop(1).take(2)
            assertEquals(listOf("first" to "second", "second" to "first"), auto.map { it.from?.song?.id to it.to?.song?.id })
            assertTrue(auto.all { it.reason == TransitionReason.AUTO })
        }
    }

    @Test fun shuffleReordersPhysicallyAndRestores() {
        val songs = (1..5).map { tracks.song(tone("s$it", 48_000, 16, 500) { frame, _ -> frame }.first) }
        val engine = engine(FakeBackend())
        engine.setQueue(songs, startIndex = 2, play = false)
        engine.await { it.phase == EnginePhase.READY }
        engine.setShuffle(ShuffleTarget.ON)
        val shuffled = engine.await { it.shuffle }
        assertEquals(0, shuffled.index)
        assertEquals("s3", shuffled.current?.song?.id)
        assertEquals(songs.map { it.id }, shuffled.shuffleRestoreIds)
        assertEquals(songs.map { it.id }.toSet(), shuffled.entries.map { it.song.id }.toSet())
        engine.setShuffle(ShuffleTarget.OFF)
        val restored = engine.await { !it.shuffle }
        assertEquals(songs.map { it.id }, restored.entries.map { it.song.id })
        assertEquals(2, restored.index)
    }

    @Test fun endOfQueueEndsAndPlayRestartsTheLastTrack() {
        val (file, samples) = tone("end", 48_000, 16, 1_200) { frame, channel -> frame * (1 - 2 * channel) }
        val backend = FakeBackend()
        val engine = engine(backend)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)))
            log.await { EngineEvent.Ended in it }
            assertEquals(EnginePhase.ENDED, engine.await { it.phase == EnginePhase.ENDED }.phase)
            assertTrue(engine.state.value.playWhenReady)
            engine.play()
            log.await { events -> events.count { it == EngineEvent.Ended } == 2 }
            assertEquals(1, log.all<EngineEvent.Discontinuity>().size)
        }
        assertArrayEquals(floats(samples + samples, 16), backend.last.heardFloats(), 0f)
        eventually { backend.awake.lastOrNull() == false }
    }

    @Test fun failingItemsAreSkippedAndConsecutiveFailuresStop() {
        val (a, first) = tone("ok1", 48_000, 16, 900) { frame, _ -> frame }
        val (c, last) = tone("ok2", 48_000, 16, 700) { frame, _ -> -frame }
        val broken = Song("yt", "Video", "Artist", "Album", "", 30, streamUrl = "aurora-yt://video/abcdefghijk")
        val backend = FakeBackend()
        val engine = engine(backend)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(a), broken, tracks.song(c)))
            log.await { EngineEvent.Ended in it }
            val failure = log.all<EngineEvent.Failed>().single()
            assertEquals("yt", failure.entry?.song?.id)
            assertEquals(PlaybackFailure.Kind.UNSUPPORTED_SOURCE, failure.failure.kind)
            assertEquals("ok1" to "ok2", log.transitions().last().let { it.from?.song?.id to it.to?.song?.id })
        }
        assertArrayEquals(floats(first + last, 16), backend.last.heardFloats(), 0f)
        EventLog(engine).use { log ->
            engine.setQueue((1..7).map { broken.copy(id = "yt$it") } + tracks.song(a))
            val stopped = engine.await { it.error != null }
            assertEquals(EnginePhase.IDLE, stopped.phase)
            assertFalse(stopped.playWhenReady)
            log.await { events -> events.count { it is EngineEvent.Failed } >= 5 }
            assertEquals(5, log.all<EngineEvent.Failed>().size)
        }
    }

    // the song before goes on being heard for minutes, which must not bring the broken one back again and again
    @Test fun aBrokenSongAfterALongOneIsSkippedOnce() {
        val (a, _) = tone("ok1", 48_000, 16, 96_000) { frame, _ -> frame % 1_000 }
        val (c, _) = tone("ok2", 48_000, 16, 2_400) { frame, _ -> -frame }
        val broken = Song("yt", "Video", "Artist", "Album", "", 30, streamUrl = "aurora-yt://video/abcdefghijk")
        val engine = engine(FakeBackend(speed = 8.0))
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(a), broken, tracks.song(c)))
            log.await { EngineEvent.Ended in it }
            assertEquals("yt", log.all<EngineEvent.Failed>().single().entry?.song?.id)
            assertEquals("ok1" to "ok2", log.transitions().last().let { it.from?.song?.id to it.to?.song?.id })
        }
    }

    @Test fun repeatOneEndsWithASongThatBreaksInTheMiddle() {
        val (file, _) = tone("damaged", 48_000, 16, 240_000) { frame, _ -> frame % 1_000 }
        val part = file.readBytes().copyOf(48_000 * 4 * 2)
        // a chunk size no server would send, so the read fails at once and at the same place every time
        RawServer { _, out ->
            out.write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n${part.size.toString(16)}\r\n".toByteArray())
            out.write(part)
            out.write("\r\nffffffffffffffff\r\n".toByteArray())
        }.use { server ->
            val engine = engine(FakeBackend(speed = 8.0))
            EventLog(engine).use { log ->
                engine.setRepeat(RepeatMode.ONE)
                engine.setQueue(listOf(Song("cut", "Cut", "Artist", "Album", "", 5, streamUrl = "${server.base}/cut.wav")))
                log.await { EngineEvent.Ended in it }
                assertEquals("cut", log.all<EngineEvent.Failed>().single().entry?.song?.id)
            }
        }
    }

    @Test fun onlyAStationMaySignItsOwnCertificate() {
        val (file, _) = tone("own", 48_000, 16, 192_000) { frame, _ -> frame % 1_000 }
        MockWebServer().use { server ->
            val own = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
            server.useHttps(HandshakeCertificates.Builder().heldCertificate(own).build().sslSocketFactory(), false)
            server.enqueue(MockResponse().setBody(Buffer().write(file.readBytes())))
            server.start()
            val engine = engine(FakeBackend(speed = 1.0))
            engine.setQueue(listOf(Song("far", "Far", "Artist", "Album", "", 5, streamUrl = "https://localhost:${server.port}/far.wav")))
            assertEquals(appString(R.string.server_certificate_untrusted), engine.await { it.error != null }.error?.message)
            engine.setQueue(listOf(Song("radio:own", "Own FM", "", "", "", 0, streamUrl = "https://localhost:${server.port}/live")))
            assertEquals(null, engine.await { it.isPlaying && it.current?.song?.id == "radio:own" }.error)
        }
    }

    @Test fun loadFailuresWhilePausedStayOnTheItemAtItsPosition() {
        val (file, samples) = tone("after", 48_000, 16, 600) { frame, _ -> frame }
        val broken = Song("yt", "Video", "Artist", "Album", "", 30, streamUrl = "aurora-yt://video/abcdefghijk")
        val backend = FakeBackend()
        val engine = engine(backend)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(broken, tracks.song(file)), 0, 5_000, play = false)
            val stopped = engine.await { it.error != null }
            log.await { events -> events.any { it is EngineEvent.Failed } }
            assertEquals(0, stopped.index)
            assertEquals(5_000L, stopped.positionMs)
            assertEquals(EnginePhase.IDLE, stopped.phase)
            assertFalse(stopped.playWhenReady)
            assertEquals(1, log.all<EngineEvent.Failed>().size)
            engine.play()
            log.await { EngineEvent.Ended in it }
            assertEquals(2, log.all<EngineEvent.Failed>().size)
            assertEquals("yt" to "after", log.transitions().last().let { it.from?.song?.id to it.to?.song?.id })
        }
        assertArrayEquals(floats(samples, 16), backend.last.heardFloats(), 0f)
    }

    @Test fun aSongOnRepeatAndAFileOfABookAreNotReplacedByTheNext() {
        val (file, _) = tone("after", 48_000, 16, 600) { frame, _ -> frame }
        fun part(startMs: Long) = SpokenPart("book", startMs, 60_000, totalDurationMs = 120_000)
        val broken = Song("yt", "Video", "Artist", "Album", "", 30, streamUrl = "aurora-yt://video/abcdefghijk")
        for (book in listOf(false, true)) {
            val engine = engine(FakeBackend())
            EventLog(engine).use { log ->
                if (!book) engine.setRepeat(RepeatMode.ONE)
                engine.setQueue(if (book) listOf(broken.copy(spokenPart = part(0)), tracks.song(file).copy(spokenPart = part(60_000)))
                    else listOf(broken, tracks.song(file)), 0, 5_000)
                val stopped = engine.await { it.error != null }
                assertEquals("book: $book", 0, stopped.index)
                assertEquals(5_000L, stopped.positionMs)
                assertEquals(1, log.all<EngineEvent.Failed>().size)
            }
        }
    }

    @Test fun ratesTheChainCannotPlayAreSkippedAsUnsupported() {
        val (low, _) = tone("phone", 4_000, 16, 400) { frame, _ -> frame }
        val (a, _) = tone("ok1", 48_000, 16, 45_000) { frame, _ -> frame % 1_000 }
        val (c, _) = tone("ok2", 48_000, 16, 2_400) { frame, _ -> -frame }
        val backend = FakeBackend(speed = 8.0)
        val engine = engine(backend, EngineConfig(crossfadeMs = 1_000))
        engine.setSpeed(0.5f)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(low), tracks.song(a), tracks.song(low, "phone2"), tracks.song(c)))
            log.await { EngineEvent.Ended in it }
            val failures = log.all<EngineEvent.Failed>()
            assertEquals(listOf("phone", "phone2"), failures.map { it.entry?.song?.id })
            assertTrue(failures.all { it.failure.kind == PlaybackFailure.Kind.UNSUPPORTED_SOURCE })
            assertEquals(listOf(TransitionReason.QUEUE_CHANGED, TransitionReason.SEEK, TransitionReason.AUTO), log.transitions().map { it.reason })
            assertEquals("ok1" to "ok2", log.transitions().last().let { it.from?.song?.id to it.to?.song?.id })
        }
        assertNull(engine.await { it.phase == EnginePhase.ENDED }.error)
    }

    @Test fun lowRateFilesPlayAtHalfSpeedToo() {
        val (voice, _) = tone("voice", 8_000, 16, 800) { frame, _ -> frame }
        val backend = FakeBackend()
        val engine = engine(backend)
        engine.setSpeed(0.5f)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(voice)))
            log.await { EngineEvent.Ended in it }
            assertEquals(emptyList<EngineEvent.Failed>(), log.all<EngineEvent.Failed>())
        }
        assertEquals(9_600 * 2, backend.last.heardFloats().size)
    }

    @Test fun sampleRateChangesAreResampledInSharedMode() {
        val (a, low) = tone("cd", 44_100, 16, 4_410) { frame, channel -> (sin(frame * 0.05 + channel) * 12_000).roundToInt() }
        val (b, high) = tone("dat", 48_000, 16, 4_800) { frame, channel -> (frame * 3 + channel) % 9_000 - 4_500 }
        val backend = FakeBackend()
        val engine = engine(backend)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(a), tracks.song(b)))
            log.await { EngineEvent.Ended in it }
            assertEquals(TransitionReason.AUTO, log.transitions().last().reason)
        }
        val heard = backend.last.heardFloats()
        assertEquals((4_800 + 4_800) * 2, heard.size)
        val resampled = BandlimitedResampler.resample(DoubleArray(4_410) { low[it * 2] / 32_768.0 }, 44_100, 48_000)
        for (i in 0 until 4_800) assertEquals(resampled[i].toFloat(), heard[i * 2])
        assertArrayEquals(floats(high, 16), heard.copyOfRange(9_600, heard.size), 0f)
        assertEquals(1, backend.opened.size)
    }

    @Test fun exclusiveOutputReopensAtRateChanges() {
        val (a, low) = tone("x44", 44_100, 16, 2_205) { frame, channel -> frame - channel }
        val (b, high) = tone("x48", 48_000, 16, 2_400) { frame, channel -> channel - frame }
        val backend = FakeBackend(exclusive = setOf(44_100 to OutputEncoding.S16, 48_000 to OutputEncoding.S16))
        val engine = engine(backend)
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(a), tracks.song(b)))
            log.await { EngineEvent.Ended in it }
            assertEquals(TransitionReason.AUTO, log.transitions().last().reason)
        }
        assertEquals(listOf(44_100, 48_000), backend.opened.map { it.sampleRate })
        assertTrue(backend.opened.first().closed)
        assertArrayEquals(shorts(low), backend.opened[0].heardBytes())
        assertArrayEquals(shorts(high), backend.opened[1].heardBytes())
    }

    @Test fun pausedExclusiveStreamsResumeWithAFreshStartAtTheHeardFrame() {
        val frames = 96_000
        val (file, samples) = tone("held", 48_000, 16, frames) { frame, channel -> frame % 30_000 - channel }
        val backend = FakeBackend(exclusive = setOf(48_000 to OutputEncoding.S16), speed = 1.0, ringFrames = 9_600)
        val engine = engine(backend)
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)))
            engine.await { it.isPlaying && it.positionMs >= 300 }
            val output = backend.last
            val flushes = output.flushes
            engine.pause()
            val paused = engine.await { !it.playWhenReady && it.phase == EnginePhase.READY }
            assertTrue(output.flushes > flushes)
            val heardAtPause = output.heardFrames()
            assertTrue(abs(paused.positionMs - heardAtPause * 1_000 / 48_000) <= 2)
            engine.play()
            log.await { EngineEvent.Ended in it }
            assertEquals(listOf(output), backend.opened.toList())
        }
        val heard = backend.last.heardBytes()
        val expected = shorts(samples)
        assertTrue(abs(heard.size / 4 - frames) <= 48)
        assertArrayEquals(expected.copyOfRange(expected.size - 4_000, expected.size), heard.copyOfRange(heard.size - 4_000, heard.size))
    }

    @Test fun exclusiveFailureFallsBackToSharedWithAReason() {
        val (file, _) = tone("fallback", 48_000, 16, 96_000) { frame, _ -> frame % 600 }
        val backend = FakeBackend(exclusive = setOf(48_000 to OutputEncoding.S16), refuseExclusive = true, speed = 1.0)
        val engine = engine(backend)
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)))
            val state = engine.await { it.phase == EnginePhase.READY && it.output != null }
            assertFalse(state.output!!.exclusive)
            assertTrue(state.output!!.fallbackReason!!.startsWith("Exclusive mode is unavailable"))
            log.await { events -> events.any { it is EngineEvent.OutputFallback } }
        }
    }

    @Test fun bufferChangesApplyWhenAStoppedOutputIsReused() {
        val (file, _) = tone("buffer", 48_000, 16, 2_400) { frame, _ -> frame }
        val backend = FakeBackend()
        val engine = engine(backend)
        engine.setQueue(listOf(tracks.song(file)), play = false)
        engine.await { it.phase == EnginePhase.READY }
        engine.stop()
        engine.await { it.phase == EnginePhase.IDLE }
        engine.configure(EngineConfig(bufferMs = 1_000))
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)))
            log.await { EngineEvent.Ended in it }
        }
        assertEquals(listOf(250, 1_000), backend.opened.map { it.bufferMs })
        assertTrue(backend.opened.first().closed)
    }

    @Test fun invalidatedStreamsReopenAtTheHeardPosition() {
        val (file, _) = tone("device", 48_000, 16, 240_000) { frame, _ -> frame % 2_000 }
        val backend = FakeBackend(speed = 1.0, ringFrames = 9_600)
        val engine = engine(backend)
        engine.setQueue(listOf(tracks.song(file)))
        engine.await { it.positionMs >= 300 }
        val first = backend.last
        backend.fire(DeviceEvent.StreamInvalidated(first.id, first.deviceId))
        val resumed = engine.await { backend.opened.size == 2 && it.isPlaying && it.positionMs >= 350 }
        assertTrue(first.closed)
        assertTrue(resumed.positionMs < 1_500)
    }

    @Test fun streamsInvalidatedWhilePausedReopenWhenPlayResumes() {
        val (file, _) = tone("asleep", 48_000, 16, 240_000) { frame, _ -> frame % 2_000 }
        val backend = FakeBackend(speed = 1.0, ringFrames = 9_600)
        val engine = engine(backend)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)))
            engine.await { it.isPlaying && it.positionMs >= 300 }
            engine.pause()
            val paused = engine.await { !it.playWhenReady }
            val first = backend.last
            first.resumeFailure = WasapiException.DEVICE_INVALIDATED
            engine.play()
            val resumed = engine.await { backend.opened.size == 2 && it.isPlaying && it.positionMs >= paused.positionMs + 50 }
            assertTrue(first.closed)
            assertNull(resumed.error)
            assertTrue(resumed.positionMs < paused.positionMs + 1_500)
            assertTrue(log.all<EngineEvent.Failed>().isEmpty())
        }
    }

    // some drivers stop asking for data or fail without saying that the device is gone
    @Test fun anOutputThatStopsPlayingIsOpenedAgainAtTheHeardPosition() {
        // every sample tells its own place in the song
        val (file, _) = tone("frozen", 48_000, 16, 960_000) { frame, _ -> frame / 32 }
        fun placeMs(sample: Float) = (sample * 32_768).roundToInt() * 32L / 48
        val backend = FakeBackend(speed = 4.0, ringFrames = 9_600)
        val engine = engine(backend, EngineConfig(silentOutputMs = 200))
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)))
            engine.await { it.isPlaying }
            repeat(5) { round ->
                val frozen = backend.last
                eventually { frozen.heardFrames() >= 48_000 }
                frozen.stuck = true
                eventually { backend.opened.size == round + 2 && backend.last.heardFrames() > 0 }
                assertTrue(frozen.closed)
                val gap = placeMs(backend.last.heardFloats().first()) - placeMs(frozen.heardFloats().last())
                assertTrue("round $round: $gap ms", gap in -1..250)
            }
            assertTrue(log.all<EngineEvent.Failed>().isEmpty())
            assertEquals(1, log.transitions().size)
        }
    }

    @Test fun aDeadOutputEndsInAnErrorAfterAFewTriesAndPlayTriesAgain() {
        val (file, _) = tone("dead", 48_000, 16, 240_000) { frame, _ -> frame % 2_000 }
        val backend = FakeBackend(speed = 1.0, ringFrames = 9_600).apply { stuck = true }
        val engine = engine(backend, EngineConfig(silentOutputMs = 200))
        engine.setQueue(listOf(tracks.song(file)))
        val failed = engine.await { it.error != null }
        assertEquals(PlaybackFailure.Kind.OUTPUT, failed.error!!.kind)
        assertTrue(failed.error!!.message.isNotBlank())
        assertFalse(failed.playWhenReady)
        assertEquals(3, backend.opened.size)
        assertTrue(backend.opened.all { it.closed })
        backend.stuck = false
        engine.play()
        val playing = engine.await { it.isPlaying && it.positionMs > 0 }
        assertNull(playing.error)
        assertEquals(4, backend.opened.size)
    }

    @Test fun removingTheSelectedDevicePausesOnTheDefaultUntilItReturns() {
        val (file, _) = tone("usb", 48_000, 16, 240_000) { frame, _ -> frame % 3_000 }
        val backend = FakeBackend(speed = 1.0, devices = listOf(
            AudioDevice("speakers", "Speakers", DeviceKind.SPEAKERS, true),
            AudioDevice("dac", "USB DAC", DeviceKind.SPEAKERS, false),
        ))
        val engine = engine(backend)
        EventLog(engine).use { log ->
            engine.setOutput("dac", exclusive = false)
            engine.setQueue(listOf(tracks.song(file)))
            engine.await { it.isPlaying && it.output?.deviceId == "dac" }
            backend.fire(DeviceEvent.Removed("dac"))
            val state = engine.await { !it.playWhenReady && it.phase == EnginePhase.READY && it.output?.deviceId == "speakers" }
            assertNotNull(state.output?.fallbackReason)
            log.await { events -> events.any { it is EngineEvent.OutputFallback } }
            eventually { backend.awake.lastOrNull() == false }
            backend.fire(DeviceEvent.Added("dac"))
            val back = engine.await { it.phase == EnginePhase.READY && it.output?.deviceId == "dac" }
            assertNull(back.output?.fallbackReason)
            assertFalse(back.playWhenReady)
            assertEquals(state.positionMs, back.positionMs)
        }
    }

    @Test fun anUnpluggedDeviceStaysReplacedWhenSomethingElseSharedTheOutput() {
        val (file, _) = tone("shared", 48_000, 16, 480_000) { frame, _ -> frame % 3_000 }
        val backend = FakeBackend(speed = 1.0, devices = listOf(
            AudioDevice("speakers", "Speakers", DeviceKind.SPEAKERS, true),
            AudioDevice("dac", "USB DAC", DeviceKind.SPEAKERS, false),
        ))
        val engine = engine(backend)
        engine.setOutput("dac", exclusive = true)
        engine.setQueue(listOf(tracks.song(file)))
        engine.await { it.isPlaying && it.output?.deviceId == "dac" }
        backend.fire(DeviceEvent.Removed("dac"))
        engine.await { !it.playWhenReady && it.phase == EnginePhase.READY && it.output?.deviceId == "speakers" }
        engine.setOutput("dac", exclusive = false)
        engine.setOutput("dac", exclusive = true)
        engine.play()
        assertEquals("speakers", engine.await { it.isPlaying && it.output != null }.output?.deviceId)
        backend.fire(DeviceEvent.Added("dac"))
        engine.await { it.phase == EnginePhase.READY && it.output?.deviceId == "dac" }
    }

    @Test fun unrelatedDeviceEventsKeepExclusiveProbesOffTheGaplessBoundary() {
        val (a, _) = tone("album-a", 48_000, 16, 144_000) { frame, _ -> frame % 2_000 }
        val (b, _) = tone("album-b", 48_000, 16, 4_800) { frame, _ -> frame % 1_000 }
        val backend = FakeBackend(exclusive = hiRes, speed = 2.0)
        val engine = engine(backend)
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(a), tracks.song(b)))
            engine.await { it.isPlaying && it.output?.exclusive == true }
            val probed = backend.probes.get()
            val listed = backend.listings.get()
            backend.fire(DeviceEvent.Added("hdmi"))
            backend.fire(DeviceEvent.StateChanged("hdmi", 0))
            backend.fire(DeviceEvent.Removed("hdmi"))
            backend.fire(DeviceEvent.DefaultChanged("speakers"))
            eventually { backend.listings.get() >= listed + 4 }
            assertEquals(1, log.transitions().size)
            log.await { EngineEvent.Ended in it }
            assertEquals(TransitionReason.AUTO, log.transitions().last().reason)
            assertEquals(probed, backend.probes.get())
            assertEquals(1, backend.opened.size)
            backend.fire(DeviceEvent.StateChanged("speakers", 1))
            eventually { backend.listings.get() >= listed + 5 }
            engine.setQueue(listOf(tracks.song(b)))
            eventually { backend.probes.get() > probed }
        }
    }

    @Test fun sleepFadeRampsToSilenceThenPausesAndPlayRestoresTheLevel() {
        val (file, _) = tone("sleep", 48_000, 16, 480_000) { _, _ -> 16_384 }
        val backend = FakeBackend(speed = 4.0)
        val engine = engine(backend)
        engine.setQueue(listOf(tracks.song(file)))
        engine.await { it.isPlaying && it.positionMs >= 300 }
        engine.sleepFade(400)
        val paused = engine.await { !it.playWhenReady && it.phase == EnginePhase.READY }
        assertEquals(1f, paused.volume)
        val faded = backend.last.heardFloats().filterIndexed { i, _ -> i % 2 == 0 }
        val start = faded.indexOfFirst { it < 0.5f }
        val quiet = faded.indexOfFirst { it < 0.001f }
        assertTrue("fade $start..$quiet", start > 0 && quiet - start in 19_000..19_500)
        for (i in start + 1..quiet) assertTrue(faded[i] <= faded[i - 1])
        val heardBefore = backend.last.heardFrames()
        engine.play()
        engine.await { it.isPlaying }
        eventually { backend.last.heardFrames() > heardBefore + 4_800 }
        val resumed = backend.last.heardFloats()
        assertEquals(0.5f, resumed[resumed.size - 2])
        engine.pause()
    }

    @Test fun sleepFadeWhilePausedIsDroppedAndPausingCancelsARunningFade() {
        val (file, _) = tone("drowsy", 48_000, 16, 480_000) { _, _ -> 16_384 }
        val backend = FakeBackend(speed = 4.0)
        val engine = engine(backend)
        engine.setQueue(listOf(tracks.song(file)))
        engine.await { it.isPlaying && it.positionMs >= 300 }
        engine.pause()
        engine.await { !it.playWhenReady }
        engine.sleepFade(400)
        engine.play()
        engine.await { it.isPlaying }
        val resumedAt = backend.last.heardFrames()
        eventually { backend.last.heardFrames() > resumedAt + 48_000 }
        assertTrue(engine.state.value.playWhenReady)
        assertTrue(backend.last.heardFloats().all { it == 0.5f })
        engine.sleepFade(2_000)
        val fadingAt = backend.last.heardFrames()
        eventually { backend.last.heardFrames() > fadingAt + 24_000 }
        engine.pause()
        engine.await { !it.playWhenReady }
        assertTrue(backend.last.heardFloats().any { it < 0.5f })
        engine.play()
        engine.await { it.isPlaying }
        val playingAt = backend.last.heardFrames()
        eventually { backend.last.heardFrames() > playingAt + 120_000 }
        assertTrue(engine.state.value.playWhenReady)
        val heard = backend.last.heardFloats()
        assertEquals(0.5f, heard[heard.size - 2])
        engine.pause()
    }

    private fun engine(backend: OutputBackend, config: EngineConfig = EngineConfig()) =
        DesktopPlaybackEngine(backend, config = config, random = Random(11), times = ABRUPT).also { engines += it }

    private fun tone(name: String, rate: Int, bits: Int, frames: Int, sample: (Int, Int) -> Int): Pair<File, IntArray> {
        val samples = IntArray(frames * 2) { sample(it / 2, it % 2) }
        return tracks.wav(name, rate, bits, frames) { frame, channel -> samples[frame * 2 + channel] } to samples
    }

    private fun hiResTone() = tone("hires", 44_100, 24, 8_000) { frame, channel ->
        when (frame) {
            0 -> -8_388_608
            1 -> 8_388_607
            else -> ((frame * 2_654_435_761L + channel * 97) % 16_777_216 - 8_388_608).toInt()
        }
    }

    private fun floats(samples: IntArray, bits: Int) = FloatArray(samples.size) { (samples[it] / 2.0.pow(bits - 1)).toFloat() }

    private fun shorts(samples: IntArray) = ByteArray(samples.size * 2) { (samples[it / 2] shr (8 * (it % 2))).toByte() }
}
