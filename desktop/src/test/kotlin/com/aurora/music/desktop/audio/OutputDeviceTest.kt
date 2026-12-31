package com.aurora.music.desktop.audio

import com.aurora.music.R
import com.aurora.music.desktop.natives.AudioDevice
import com.aurora.music.desktop.natives.DeviceEvent
import com.aurora.music.desktop.natives.DeviceKind
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.desktop.natives.WasapiException
import com.aurora.music.localization.appString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.log10
import kotlin.random.Random

class OutputDeviceTest {
    private val tracks = Tracks()
    private val engines = mutableListOf<PlaybackEngine>()
    private val dac = setOf(48_000 to OutputEncoding.S16)

    @After fun tearDown() {
        engines.forEach { it.close() }
        tracks.close()
    }

    private fun engine(backend: OutputBackend, times: OutputTimes = OutputTimes()) =
        DesktopPlaybackEngine(backend, StreamResolver.Default, random = Random(11), times = times.copy(rampMs = 0, settleMs = 0)).also { engines += it }

    private fun marked(name: String, ms: Int) = tracks.song(tracks.wav(name, 48_000, 16, ms * 48) { frame, _ -> frame / 48 + 1 })

    private fun marks(output: FakeOutput): List<Int> {
        val samples = ByteBuffer.wrap(output.heardBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return List(samples.remaining() / 2) { samples.get(it * 2).toInt() }
    }

    /** A system whose default device is gone for a moment. */
    private class Unplugged(val fake: FakeBackend) : OutputBackend by fake {
        @Volatile var gone = false
        val refusals = AtomicInteger()

        override fun open(deviceId: String?, exclusive: Boolean, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput {
            if (gone) throw WasapiException(WasapiException.DEVICE_INVALIDATED).also { refusals.incrementAndGet() }
            return fake.open(deviceId, exclusive, sampleRate, encoding, bufferMs)
        }
    }

    /** Java's own sound output, which doesn't say which device it plays on. */
    private class Nameless(val fake: FakeBackend) : OutputBackend by fake {
        override fun reportedId(deviceId: String?, exclusive: Boolean, devices: List<AudioDevice>): String? = null
        override fun open(deviceId: String?, exclusive: Boolean, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput =
            object : AudioOutput by fake.open(deviceId, exclusive, sampleRate, encoding, bufferMs) {
                override val deviceId: String? = null
            }
    }

    // on linux and macos 4.1.0 bound presets, headphone profiles and rules to such an output by the name "System output"
    @Test fun anOutputThatDoesNotNameItsDeviceStaysTheSystemOutput() {
        for (chosen in listOf(null, "speakers")) {
            val engine = engine(Nameless(FakeBackend(speed = 2.0, ringFrames = 4_800)))
            engine.setOutput(chosen, exclusive = false)
            engine.setQueue(listOf(marked("song $chosen", 3_000)))
            val output = engine.await { it.isPlaying && it.output != null }.output!!
            assertNull(output.deviceId)
            assertNull(output.deviceName)
            assertNull(engine.reportedDevice(chosen, exclusive = false))
        }
    }

    @Test fun anOutputThatCouldNotBeOpenedYetIsNamelessToo() {
        val nameless = Nameless(FakeBackend())
        val backend = object : OutputBackend by nameless {
            override fun open(deviceId: String?, exclusive: Boolean, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput =
                throw WasapiException(WasapiException.DEVICE_INVALIDATED)
        }
        val engine = engine(backend)
        eventually { engine.outputs.value.isNotEmpty() }
        engine.setQueue(listOf(marked("missing", 1_000)), play = false)
        assertNull(engine.await { it.phase == EnginePhase.READY && it.output != null }.output!!.deviceId)
    }

    @Test fun theOutputThatComesNextIsKnownByTheIdItWillReport() {
        for (chosen in listOf(null, "speakers", "unplugged")) {
            val engine = engine(FakeBackend(speed = 2.0, ringFrames = 4_800))
            eventually { engine.outputs.value.isNotEmpty() }
            val expected = engine.reportedDevice(chosen, exclusive = false)
            assertEquals("speakers", expected)
            engine.setOutput(chosen.takeIf { it != "unplugged" }, exclusive = false)
            engine.setQueue(listOf(marked("next $chosen", 3_000)))
            assertEquals(expected, engine.await { it.isPlaying && it.output != null }.output!!.deviceId)
        }
    }

    // a device plays on for a moment before it is silent, and a restart used to play that piece again
    @Test fun aRestartGoesOnBehindWhatTheDeviceStillPlayed() {
        val backend = FakeBackend(speed = 1.0, ringFrames = 9_600, tailFrames = 4_800)
        val engine = engine(backend)
        engine.setSpeed(2f)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(marked("restarts", 6_000)))
            engine.await { it.isPlaying && it.positionMs > 500 }
            engine.setSpeed(1f)
            engine.await { it.isPlaying && it.positionMs > 1_500 }
            engine.configure(engine.config.copy(bufferMs = engine.config.bufferMs + 50))
            engine.await { it.isPlaying && it.positionMs > 2_500 }
            engine.setOutput("speakers", exclusive = false)
            log.await { EngineEvent.Ended in it }
            assertEquals(1, log.transitions().size)
        }
        assertEquals(3, backend.opened.size)
        val heard = heardMs(backend)
        assertEquals(6_000, heard.last())
        assertEquals(emptyList<Pair<Int, Int>>(), jumps(heard))
    }

    @Test fun aSongThatBeginsWhileTheDeviceFallsSilentIsTheOneThatGoesOn() {
        val backend = FakeBackend(exclusive = dac, speed = 1.0, ringFrames = 9_600, tailFrames = 9_600)
        val engine = engine(backend)
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(marked("one", 1_000), marked("two", 1_000)))
            engine.await { it.isPlaying && it.index == 0 && it.positionMs > 850 }
            engine.pause()
            val paused = engine.await { !it.playWhenReady && it.phase == EnginePhase.READY }
            assertEquals(1, paused.index)
            assertTrue("${paused.positionMs}", paused.positionMs in 1..200)
            engine.play()
            log.await { EngineEvent.Ended in it }
            assertEquals(2, log.transitions().size)
        }
        assertEquals(listOf(1_000 to 1), jumps(marks(backend.last)))
    }

    @Test fun anExclusiveDeviceIsOnlyTakenToPlayAndSoonGivenBack() {
        val backend = FakeBackend(exclusive = dac, speed = 2.0, ringFrames = 4_800)
        val engine = engine(backend, OutputTimes(releaseMs = 300))
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(marked("song", 5_000)), startPositionMs = 1_000, play = false)
            val loaded = engine.await { it.phase == EnginePhase.READY && it.output?.deviceId != null }
            assertTrue(loaded.output!!.exclusive)
            assertEquals("speakers", loaded.output!!.deviceId)
            Thread.sleep(100)
            assertTrue(backend.opened.isEmpty())
            engine.play()
            engine.await { it.isPlaying && it.positionMs > 2_500 }
            assertEquals(1, backend.opened.size)
            engine.pause()
            val paused = engine.await { !it.playWhenReady && it.phase == EnginePhase.READY }
            assertFalse(backend.last.closed)
            eventually { backend.last.closed }
            val released = engine.state.value
            // rules and presets for this device stay on
            assertEquals(paused.output, released.output)
            assertEquals(paused.positionMs, released.positionMs)
            engine.play()
            log.await { EngineEvent.Ended in it }
            assertEquals(2, backend.opened.size)
            eventually { backend.last.closed }
            assertEquals(emptyList<EngineEvent>(), log.all<EngineEvent.Failed>() + log.all<EngineEvent.OutputFallback>())
            engine.play()
            engine.await { it.isPlaying }
            assertFalse(backend.last.closed)
        }
        val heard = backend.opened.take(2).flatMap(::marks)
        assertEquals(1_001 to 5_000, heard.first() to heard.last())
        assertEquals(emptyList<Pair<Int, Int>>(), jumps(heard))
    }

    @Test fun stoppingOrClearingTheQueueGivesAnExclusiveDeviceBack() {
        for (end in listOf(PlaybackEngine::stop, PlaybackEngine::clear)) {
            val backend = FakeBackend(exclusive = dac, speed = 1.0)
            val engine = engine(backend, OutputTimes(releaseMs = 100))
            engine.setOutput(null, exclusive = true)
            engine.setQueue(listOf(marked(end.name, 5_000)))
            engine.await { it.isPlaying && it.positionMs > 300 }
            assertFalse(backend.last.closed)
            end(engine)
            eventually { backend.last.closed }
            assertEquals(1, backend.opened.size)
        }
    }

    @Test fun aDacPlaysOtherAppsAtItsOwnLevelDuringAPause() {
        val knob = FakeDac(db = -3.0)
        val backend = FakeBackend(exclusive = dac, speed = 1.0).apply { hardware = knob }
        val engine = engine(backend, OutputTimes(releaseMs = 100))
        eventually { engine.outputs.value.isNotEmpty() }
        engine.setVolume(0.1f)
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(marked("song", 10_000)))
            engine.await { it.isPlaying && it.output?.hardwareVolumeDb != null }
            assertEquals(-20.0, knob.db, 1e-3)
            engine.setVolume(1f)
            eventually { knob.db == 0.0 }
            val before = engine.await { it.output?.hardwareVolumeDb == 0.0 }.output
            engine.pause()
            eventually { knob.db == -3.0 }
            assertTrue(backend.last.closed)
            // listening levels and rules would take any difference for another output
            assertEquals(before, engine.state.value.output)
            engine.play()
            eventually { knob.db == 0.0 }
            assertEquals(1f, engine.await { it.isPlaying }.volume)
            assertEquals(before, engine.state.value.output)
            assertTrue(log.all<EngineEvent.HardwareVolumeChanged>().isEmpty())
        }
    }

    // the dac stayed at the music's level, so the next system sound could be as loud as the device goes
    @Test fun aDacGetsItsLevelBackHoweverItsStreamWasClosed() {
        val ways = mapOf<String, (PlaybackEngine, FakeBackend) -> Unit>(
            "paused, a next song with another rate" to { engine, _ -> engine.pause(); engine.next() },
            "paused, another buffer" to { engine, _ -> engine.pause(); engine.configure(engine.config.copy(bufferMs = engine.config.bufferMs + 50)) },
            "stopped, the device chosen again" to { engine, _ -> engine.stop(); engine.setOutput("speakers", exclusive = true) },
            "a device that no longer starts" to { engine, backend ->
                engine.pause()
                engine.await { !it.playWhenReady }
                backend.last.resumeFailure = 1
                engine.play()
            },
        )
        for ((way, close) in ways) {
            val knob = FakeDac(db = -30.0)
            val backend = FakeBackend(exclusive = dac + (96_000 to OutputEncoding.S16), speed = 1.0).apply { hardware = knob }
            // long enough for a pause that hands the device back by itself to be no help
            val engine = engine(backend, OutputTimes(releaseMs = 60_000))
            engine.setOutput(null, exclusive = true)
            engine.setQueue(listOf(marked("$way 1", 10_000), tracks.song(tracks.wav("$way 2", 96_000, 16, 960_000) { _, _ -> 1 })))
            engine.await { it.isPlaying && it.output?.hardwareVolumeDb != null }
            engine.setVolume(1f)
            eventually { knob.db == 0.0 }
            close(engine, backend)
            eventually { knob.db == -30.0 }
            assertTrue(way, backend.opened.all { it.closed })
        }
    }

    @Test fun aDacGetsItsLevelBackWhileASongWaitsForItsServer() {
        val away = AtomicBoolean()
        val knob = FakeDac(db = -30.0)
        val backend = FakeBackend(exclusive = dac, speed = 1.0).apply { hardware = knob }
        val engine = DesktopPlaybackEngine(backend, { song ->
            while (away.get()) Thread.sleep(10)
            StreamResolver.Default.resolve(song)
        }, random = Random(11)).also { engines += it }
        engine.setOutput(null, exclusive = true)
        engine.setQueue(listOf(marked("song", 20_000)))
        engine.await { it.isPlaying && it.output?.hardwareVolumeDb != null }
        engine.setVolume(1f)
        eventually { knob.db == 0.0 }
        away.set(true)
        engine.reload(0)
        engine.await { it.phase == EnginePhase.BUFFERING }
        backend.last.invalidated = true
        eventually { knob.db == -30.0 }
        assertTrue(engine.state.value.playWhenReady)
        away.set(false)
        engine.await { it.isPlaying }
        assertEquals(0.0, knob.db, 0.0)
        assertEquals(1f, engine.state.value.volume)
    }

    // it dropped to the dac's own level with every preview, mix and comparison
    @Test fun theVolumeStaysWhenSomethingElseSharedTheDac() {
        val knob = FakeDac(db = -30.0)
        val backend = FakeBackend(exclusive = dac, speed = 1.0).apply { hardware = knob }
        val engine = engine(backend)
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(marked("song", 20_000)))
            engine.await { it.isPlaying && it.output?.hardwareVolumeDb != null }
            engine.setVolume(0.1f)
            eventually { abs(knob.db + 20) < 1e-3 }
            val followed = log.all<EngineEvent.HardwareVolumeChanged>().size
            for (paused in listOf(false, true)) {
                if (paused) engine.pause()
                engine.setOutput(null, exclusive = false, briefly = true)
                engine.await { it.output?.exclusive == false }
                assertEquals(-30.0, knob.db, 0.0)
                engine.setOutput(null, exclusive = true)
                engine.play()
                engine.await { it.isPlaying && it.output?.hardwareVolumeDb != null }
                assertEquals(-20.0, knob.db, 1e-3)
            }
            assertEquals(0.1f, engine.state.value.volume)
            assertEquals(followed, log.all<EngineEvent.HardwareVolumeChanged>().size)
            // switched off by hand, exclusive mode starts from the quieter of the two again
            engine.setOutput(null, exclusive = false)
            engine.await { it.isPlaying && it.output?.exclusive == false }
            engine.setOutput(null, exclusive = true)
            engine.await { it.isPlaying && it.output?.hardwareVolumeDb != null }
            assertEquals(-30.0, knob.db, 0.0)
            // turned up in a pause to hear something at the dac's own level, the volume goes back as soon as that is over
            engine.pause()
            engine.setOutput(null, exclusive = false, briefly = true)
            engine.await { it.output?.exclusive == false }
            engine.setVolume(1f)
            engine.await { it.volume == 1f }
            engine.setOutput(null, exclusive = true)
            engine.await { abs(it.volume - 0.0316f) < 1e-3 }
            engine.setVolume(0.2f)
            engine.play()
            engine.await { it.isPlaying && it.output?.hardwareVolumeDb != null }
            assertEquals(20 * log10(0.2), knob.db, 1e-3)
        }
    }

    @Test fun aDacPulledOutDuringASongGetsItsLevelBackOnceItIsThereAgain() {
        val knob = FakeDac(db = -30.0)
        val backend = Unplugged(FakeBackend(exclusive = dac, speed = 1.0).apply { hardware = knob })
        val engine = engine(backend, OutputTimes(defaultMs = 300))
        engine.setOutput(null, exclusive = true)
        engine.setQueue(listOf(marked("song", 20_000)))
        engine.await { it.isPlaying && it.output?.hardwareVolumeDb != null }
        engine.setVolume(1f)
        eventually { knob.db == 0.0 }
        knob.gone = true
        backend.gone = true
        backend.fake.last.invalidated = true
        engine.await { !it.playWhenReady }
        knob.gone = false
        backend.gone = false
        assertEquals(0.0, knob.db, 0.0)
        backend.fake.fire(DeviceEvent.StateChanged("speakers", 1))
        eventually { knob.db == -30.0 }
        assertFalse(engine.state.value.playWhenReady)
        backend.fake.fire(DeviceEvent.DefaultChanged("speakers"))
        engine.play()
        engine.await { it.isPlaying && it.output?.hardwareVolumeDb != null }
        assertEquals(0.0, knob.db, 0.0)
    }

    // the speakers were turned up in the meantime, and the headphones have their own level back, which is the loudest they can do
    @Test fun headphonesPulledOutStartAgainAsLoudAsTheyWere() {
        val levels = mapOf("headset" to FakeDac(db = 0.0), "speakers" to FakeDac(db = 0.0))
        val headset = levels.getValue("headset")
        val fake = FakeBackend(exclusive = dac, speed = 1.0)
        val backend = object : OutputBackend by fake {
            override fun hardwareVolume(deviceId: String) = levels[deviceId]
        }
        val engine = engine(backend, OutputTimes(releaseMs = 100))
        fun plug(on: Boolean, default: String = if (on) "headset" else "speakers") {
            headset.gone = !on
            fake.devices = listOf(AudioDevice("speakers", "Speakers", DeviceKind.SPEAKERS, default == "speakers"),
                AudioDevice("headset", "Headset", DeviceKind.HEADSET, default == "headset"))
            fake.fire(DeviceEvent.StateChanged("headset", if (on) 1 else 8))
            fake.fire(DeviceEvent.DefaultChanged(default))
            // what is set next is meant for that one
            eventually { engine.outputs.value.any { it.id == default && it.isDefault } }
        }
        fun plays(device: String, db: Double) {
            engine.await { it.isPlaying && it.output?.deviceId == device && it.output.hardwareVolumeDb != null }
            eventually { abs(levels.getValue(device).db - db) < 1e-3 }
        }
        plug(true)
        engine.setOutput(null, exclusive = true)
        engine.setVolume(0.1f)
        engine.setQueue(listOf(marked("song", 60_000)))
        plays("headset", -20.0)
        plug(false)
        plays("speakers", -20.0)
        assertEquals(-20.0, headset.db, 1e-3)
        engine.setVolume(0.5f)
        plays("speakers", -6.0206)
        plug(true)
        plays("headset", -20.0)
        assertEquals(0.1f, engine.state.value.volume)
        assertEquals(0.0, levels.getValue("speakers").db, 0.0)
        // the output of a pause, by itself or by hand, and turned up before anything plays, they start as loud as that
        for ((byHand, volume) in listOf(false to 0.3f, true to 0.4f)) {
            plug(false)
            engine.setVolume(0.5f)
            plays("speakers", -6.0206)
            engine.pause()
            eventually { fake.last.closed }
            plug(true, if (byHand) "speakers" else "headset")
            if (byHand) engine.setOutput("headset", exclusive = true)
            engine.await { it.output?.deviceId == "headset" }
            eventually { headset.db == 0.0 }
            engine.setVolume(volume)
            engine.play()
            plays("headset", 20 * log10(volume.toDouble()))
            assertEquals(volume, engine.state.value.volume)
        }
        // muted on the speakers and unmuted while something else is shared, it is no louder than it last was either
        plug(true)
        engine.setOutput(null, exclusive = true)
        engine.setVolume(0.1f)
        plays("headset", -20.0)
        plug(false)
        engine.setVolume(0.5f)
        plays("speakers", -6.0206)
        engine.setVolume(0f)
        plug(true)
        engine.await { it.output?.deviceId == "headset" && it.output.hardwareVolumeDb != null }
        engine.setOutput(null, exclusive = false, briefly = true)
        engine.await { it.output?.deviceId == "headset" && it.output.exclusive.not() }
        engine.setVolume(0.5f, unmute = true)
        engine.await { it.volume == 0.1f }
        assertEquals(0.1f, engine.volume)
        // neither when something else goes along to them, nor when that is the first on them
        for (first in listOf(false, true)) {
            engine.setOutput(null, exclusive = true)
            engine.play()
            plays("headset", -20.0)
            plug(false)
            engine.setVolume(0.5f)
            plays("speakers", -6.0206)
            engine.pause()
            if (!first) {
                engine.setOutput(null, exclusive = false, briefly = true)
                engine.await { it.output?.exclusive == false }
            }
            plug(true)
            engine.await { it.output?.deviceId == "headset" }
            if (first) {
                assertEquals(0.5f, engine.state.value.volume)
                engine.setOutput(null, exclusive = false, briefly = true)
            }
            engine.await { it.volume == 0.1f }
            // turned up on them since then, the music goes on like that
            engine.setVolume(0.3f)
            engine.setOutput(null, exclusive = true)
            engine.play()
            plays("headset", 20 * log10(0.3))
            assertEquals(0.3f, engine.state.value.volume)
            engine.setVolume(0.1f)
        }
    }

    // what is set for "this device" in a pause would otherwise be kept for the one before
    @Test fun aNewDefaultDeviceShowsWhileExclusiveModeIsPaused() {
        val backend = FakeBackend(exclusive = dac, speed = 1.0)
        val engine = engine(backend, OutputTimes(releaseMs = 100))
        engine.setOutput(null, exclusive = true)
        engine.setQueue(listOf(marked("song", 10_000)))
        engine.await { it.isPlaying && it.output?.deviceId == "speakers" }
        engine.pause()
        eventually { backend.last.closed }
        backend.devices = listOf(AudioDevice("speakers", "Speakers", DeviceKind.SPEAKERS, false), AudioDevice("headset", "Headset", DeviceKind.HEADSET, true))
        backend.fire(DeviceEvent.DefaultChanged("headset"))
        assertEquals("Headset", engine.await { it.output?.deviceId == "headset" }.output?.deviceName)
        assertEquals(1, backend.opened.size)
    }

    @Test fun musicWaitsForTheNextDefaultDeviceWhenTheOldOneIsPulledOut() {
        val backend = Unplugged(FakeBackend(speed = 4.0, ringFrames = 4_800))
        val engine = engine(backend)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(marked("song", 8_000)))
            engine.await { it.isPlaying && it.positionMs > 1_000 }
            backend.gone = true
            backend.fake.last.invalidated = true
            eventually { backend.refusals.get() >= 2 }
            assertTrue(engine.state.value.playWhenReady)
            backend.gone = false
            backend.fake.fire(DeviceEvent.DefaultChanged("headset"))
            log.await { EngineEvent.Ended in it }
            assertEquals(emptyList<EngineEvent>(), log.all<EngineEvent.Failed>())
            assertEquals(1, log.transitions().size)
        }
        val heard = heardMs(backend.fake)
        assertEquals(1 to 8_000, heard.first() to heard.last())
        // a moment may be heard twice, but nothing is left out
        assertTrue("${jumps(heard)}", jumps(heard).all { (a, b) -> b < a && a - b < 400 })
    }

    @Test fun aDefaultDeviceThatStaysAwayStopsTheMusicWithAReason() {
        val backend = Unplugged(FakeBackend()).apply { gone = true }
        val engine = engine(backend, OutputTimes(defaultMs = 600))
        val song = marked("song", 1_000)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(song))
            engine.await { it.phase == EnginePhase.BUFFERING && it.playWhenReady }
            engine.pause()
            // nobody misses it during a pause
            assertNull(engine.await { !it.playWhenReady && it.phase == EnginePhase.READY }.error)
            Thread.sleep(700)
            assertTrue(log.all<EngineEvent.Failed>().isEmpty())
            engine.play()
            log.await { events -> events.any { it is EngineEvent.Failed } }
            assertNotNull(engine.await { it.phase == EnginePhase.IDLE && !it.playWhenReady }.error)
            assertTrue("${backend.refusals}", backend.refusals.get() in 3..12)
            backend.gone = false
            engine.play()
            log.await { EngineEvent.Ended in it }
            assertEquals(1, log.all<EngineEvent.Failed>().size)
        }
        assertEquals(1 to 1_000, heardMs(backend.fake).let { it.first() to it.last() })
    }

    @Test fun exclusiveModeIsTriedAgainWhenTheListenerStartsSomethingLater() {
        val backend = FakeBackend(exclusive = dac, refuseExclusive = true, speed = 1.0)
        val engine = engine(backend, OutputTimes(refusedMs = 500))
        val songs = listOf(marked("a", 10_000), marked("b", 10_000), marked("c", 10_000))
        engine.setOutput(null, exclusive = true)
        EventLog(engine).use { log ->
            engine.setQueue(songs)
            engine.await { it.isPlaying && it.output?.exclusive == false }
            backend.refuseExclusive = false
            // too soon, and later a skip is not worth the gap either
            engine.seekTo(1, 0)
            engine.await { it.isPlaying && it.index == 1 }
            Thread.sleep(600)
            engine.next()
            engine.await { it.isPlaying && it.index == 2 }
            assertEquals(1, backend.refusals.get())
            assertEquals(1, backend.opened.size)
            engine.pause()
            engine.await { !it.playWhenReady }
            engine.play()
            val state = engine.await { it.isPlaying && it.output?.exclusive == true }
            assertNull(state.output!!.fallbackReason)
            assertTrue(backend.last.exclusive)
            assertEquals(1, log.all<EngineEvent.OutputFallback>().size)
        }
    }

    @Test fun aVolumeSetDuringAPauseCountsFromTheFirstSample() {
        val file = tracks.wav("loud", 48_000, 16, 96_000) { _, _ -> 16_384 }
        val backend = FakeBackend(speed = 1.0, ringFrames = 19_200)
        val engine = engine(backend)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(file)))
            engine.await { it.isPlaying && it.positionMs >= 300 }
            engine.pause()
            engine.await { !it.playWhenReady }
            // up to where it was heard is only known with the next look
            val looks = backend.last.looks
            eventually { backend.last.looks > looks }
            val loud = backend.last.heardFrames().toInt()
            engine.setVolume(0.1f)
            engine.play()
            log.await { EngineEvent.Ended in it }
            val heard = backend.last.heardFloats()
            assertEquals(96_000.0, heard.size / 2.0, 100.0)
            assertTrue(heard.take(loud * 2).all { it == 0.5f })
            assertTrue(heard.drop(loud * 2).all { it in 0.0499f..0.0501f })
        }
    }

    @Test fun aDeviceWhoseRateChangedIsAskedAgainWhenOnlyItsStreamSaysSo() {
        val backend = FakeBackend(speed = 1.0, ringFrames = 4_800)
        val engine = engine(backend)
        engine.setQueue(listOf(marked("song", 20_000)))
        engine.await { it.isPlaying && it.output?.sampleRate == 48_000 }
        backend.mixRate = 96_000
        backend.last.invalidated = true
        engine.await { it.isPlaying && it.output?.sampleRate == 96_000 }
        assertEquals(96_000, backend.last.sampleRate)
    }

    @Test fun anExclusiveDeviceThatVanishesPausesInsteadOfPlayingOnTheSpeakers() {
        val speakers = AudioDevice("speakers", "Speakers", DeviceKind.SPEAKERS, true)
        // the system may still list it when its stream breaks off, and only refuse to open it again
        for (listed in listOf(false, true)) {
            val fake = FakeBackend(listOf(speakers, AudioDevice("dac", "DAC", DeviceKind.UNKNOWN, false)), exclusive = dac, speed = 1.0, ringFrames = 4_800)
            val gone = AtomicBoolean()
            val looks = AtomicInteger()
            val backend = object : OutputBackend by fake {
                override fun isGone(deviceId: String) =
                    if (listed) gone.get() && looks.incrementAndGet() > 2 else fake.isGone(deviceId)

                override fun open(deviceId: String?, exclusive: Boolean, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput {
                    if (gone.get() && deviceId == "dac") throw WasapiException(WasapiException.DEVICE_INVALIDATED)
                    return fake.open(deviceId, exclusive, sampleRate, encoding, bufferMs)
                }
            }
            val engine = engine(backend)
            EventLog(engine).use { log ->
                engine.setOutput("dac", exclusive = true)
                engine.setQueue(listOf(marked("song $listed", 20_000)))
                engine.await { it.isPlaying && it.output?.deviceId == "dac" && it.positionMs > 200 }
                val before = fake.opened.size
                if (!listed) fake.devices = listOf(speakers)
                gone.set(true)
                fake.last.invalidated = true
                val reason = appString(R.string.text_the_selected_output_device_was_disconnected_00e44e)
                log.await { EngineEvent.OutputFallback(reason) in it }
                val paused = engine.await { !it.playWhenReady && it.phase == EnginePhase.READY }
                assertNull(paused.error)
                assertTrue("${paused.positionMs}", paused.positionMs > 0)
                assertTrue(fake.opened.drop(before).all { it.heardFrames() == 0L })
            }
        }
    }

    @Test fun dropoutsAreCountedOverAllStreamsButNotTheEndOfTheMusic() {
        val backend = FakeBackend(speed = 0.5, ringFrames = 48_000)
        val engine = engine(backend)
        engine.setQueue(listOf(marked("long", 20_000)))
        engine.await { it.isPlaying && it.dropouts == 0L }
        // before it is heard the stream does not run yet, and nothing counts
        eventually { backend.last.heardFrames() > 0 }
        backend.last.underruns = 2
        engine.await { it.dropouts == 2L }
        backend.mixRate = 96_000
        backend.last.invalidated = true
        eventually { backend.last.sampleRate == 96_000 && backend.last.heardFrames() > 0 }
        backend.last.underruns = 1
        engine.await { it.dropouts == 3L }
        backend.last.countsTheEnd = true
        EventLog(engine).use { log ->
            engine.setQueue(listOf(marked("short", 300)))
            log.await { EngineEvent.Ended in it }
        }
        assertEquals(3L, engine.await { it.phase == EnginePhase.ENDED }.dropouts)
    }
}
