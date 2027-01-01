package com.aurora.music.desktop.audio

import com.aurora.music.data.SacdLink
import com.aurora.music.desktop.audio.decode.DiscTrack
import com.aurora.music.desktop.audio.decode.dff
import com.aurora.music.desktop.audio.decode.discFrames
import com.aurora.music.desktop.audio.decode.dsf
import com.aurora.music.desktop.audio.decode.randomDsd
import com.aurora.music.desktop.audio.decode.sacdImage
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.model.Song
import com.aurora.music.playback.loudness.GainPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.random.Random

class DopPlaybackTest {
    private val folder = Files.createTempDirectory("aurora-dop").toFile()
    private val tracks = Tracks()
    private val engines = mutableListOf<PlaybackEngine>()
    private val rates = mapOf(176_400 to OutputEncoding.S24_IN_32, 352_800 to OutputEncoding.S24, 705_600 to OutputEncoding.S32)
    private val pcm = setOf(176_400 to OutputEncoding.S24_IN_32, 48_000 to OutputEncoding.S24_IN_32)
    private val idle = 0x69696969

    @After fun tearDown() {
        engines.forEach { it.close() }
        tracks.close()
        folder.deleteRecursively()
    }

    private fun backend(speed: Double = Double.POSITIVE_INFINITY) = FakeBackend(exclusive = pcm, speed = speed, dop = rates)

    private fun engine(backend: OutputBackend, config: EngineConfig = EngineConfig(dop = true), exclusive: Boolean = true,
        resolver: StreamResolver = StreamResolver.Default, times: OutputTimes = ABRUPT) =
        DesktopPlaybackEngine(backend, resolver, config, Random(11), times = times).also {
            engines += it
            it.setOutput(null, exclusive)
        }

    private fun song(name: String, bytes: ByteArray) = tracks.song(File(folder, name).apply { writeBytes(bytes) })

    /** The bits of both channels, 16 of each to a word; none of them is dsd silence. */
    private class Bits(bytes: Int, seed: Int) {
        val left = randomDsd(bytes, seed).also { for (i in it.indices) if (it[i] == 0x69.toByte()) it[i] = 0x68 }
        val right = randomDsd(bytes, seed + 1)
        val words = List(bytes / 2) { i -> fun byte(channel: ByteArray, at: Int) = channel[at].toInt() and 255
            (byte(left, i * 2) shl 24) or (byte(left, i * 2 + 1) shl 16) or (byte(right, i * 2) shl 8) or byte(right, i * 2 + 1) }
    }

    /** What a dac makes of it: a wrong marker anywhere and it would play noise. */
    private fun unpack(bytes: ByteArray, encoding: OutputEncoding): List<Int> {
        val size = encoding.bytesPerSample
        var expected = -1
        return List(bytes.size / (size * 2)) { frame ->
            val samples = List(2) { channel ->
                var value = 0
                for (i in 0 until size) value = value or ((bytes[frame * size * 2 + channel * size + i].toInt() and 255) shl (8 * (4 - size + i)))
                value
            }
            val marker = samples[0] ushr 24
            assertTrue("frame $frame has the marker $marker", marker == 0x05 || marker == 0xfa)
            assertTrue("the marker changes at $frame", expected < 0 || marker == expected)
            assertEquals("both sides at $frame", marker, samples[1] ushr 24)
            assertEquals("nothing below 24 bits at $frame", 0, (samples[0] or samples[1]) and 255)
            expected = marker xor 0xff
            (samples[0] shr 8 and 0xffff shl 16) or (samples[1] shr 8 and 0xffff)
        }
    }

    private fun FakeOutput.words(): List<Int> {
        unpack(writtenBytes(), encoding)
        return unpack(heardBytes(), encoding).filter { it != idle }
    }

    @Test fun songsFollowEachOtherBitByBit() {
        val a = Bits(40_002, 1)
        val b = Bits(30_000, 3)
        val c = Bits(4704 * 3, 5)
        val disc = File(folder, "disc.iso").apply { writeBytes(sacdImage(discFrames(c.left, c.right), listOf(DiscTrack(0, 1, "One"), DiscTrack(1, 2, "Two")))) }
        fun track(number: Int) = tracks.song(disc, "disc$number").copy(streamUrl = SacdLink(disc.toPath().toUri().toString(), number).url)
        val backend = backend()
        // neither may change a bit
        val engine = engine(backend, EngineConfig(dop = true, crossfadeMs = 100, replayGain = GainPolicy(GainPolicy.TRACK)))
        EventLog(engine).use { log ->
            engine.setQueue(listOf(song("a.dsf", dsf(2_822_400, a.left, a.right)), song("b.dff", dff(2_822_400, b.left, b.right)).copy(replayGainTrack = -6f), track(1), track(2)))
            log.await { EngineEvent.Ended in it }
            assertEquals(listOf("a", "b", "disc1", "disc2"), log.transitions().map { it.to?.song?.id })
        }
        val output = backend.opened.single()
        assertTrue(output.dop && output.exclusive)
        assertEquals(176_400, output.sampleRate)
        assertEquals(a.words + b.words + c.words, output.words())
        // and nothing between them either
        assertEquals(a.words + b.words + c.words, unpack(output.writtenBytes(), output.encoding))
        val state = engine.state.value
        assertTrue(state.output!!.dop && state.processing.bitPerfect && !state.processing.dspActive)
        assertNull(engine.dspReport())
    }

    @Test fun aGapBetweenSongsIsDsdSilence() {
        val a = Bits(4_002, 23)
        val b = Bits(4_000, 25)
        val backend = backend()
        val engine = engine(backend, EngineConfig(dop = true, gapless = false))
        EventLog(engine).use { log ->
            engine.setQueue(listOf(song("a.dsf", dsf(2_822_400, a.left, a.right)), song("b.dsf", dsf(2_822_400, b.left, b.right))))
            log.await { EngineEvent.Ended in it }
        }
        assertEquals(a.words + List(176_400) { idle } + b.words, unpack(backend.last.writtenBytes(), OutputEncoding.S24_IN_32))
    }

    @Test fun everyRateHasItsStream() {
        for ((bitRate, rate) in listOf(2_822_400 to 176_400, 5_644_800 to 352_800, 11_289_600 to 705_600)) {
            val bits = Bits(60_000, rate)
            val backend = backend()
            val engine = engine(backend)
            EventLog(engine).use { log ->
                engine.setQueue(listOf(song("$rate.dsf", dsf(bitRate, bits.left, bits.right))))
                log.await { EngineEvent.Ended in it }
            }
            assertEquals(listOf(rate to rates[rate]), backend.opened.map { it.sampleRate to it.encoding })
            assertEquals(bits.words, backend.last.words())
        }
    }

    @Test fun pausesAndJumpsKeepTheMarkers() {
        val bits = Bits(705_600, 7)
        val backend = backend(speed = 1.0)
        val engine = engine(backend)
        engine.setQueue(listOf(song("long.dsf", dsf(2_822_400, bits.left, bits.right))))
        engine.await { it.phase == EnginePhase.READY }
        val output = backend.last
        eventually { output.heardFrames() > 20_000 }
        engine.pause()
        eventually { !output.status().playing }
        val paused = output.words().size
        Thread.sleep(60)
        assertEquals("a pause is silence", paused, output.words().size)
        engine.play()
        eventually { output.words().size > paused + 10_000 }
        engine.seekTo(1_500)
        engine.await { it.phase == EnginePhase.READY && it.positionMs > 1_540 }
        engine.seekTo(500)
        engine.await { it.phase == EnginePhase.READY && it.positionMs in 541..1_400 }
        engine.pause()
        eventually { !output.status().playing }
        val heard = output.words()
        val second = heard.indexOf(bits.words[264_600])
        val third = heard.indexOf(bits.words[88_200])
        // the third part may pass a place the first one had already, so it is looked for behind the second
        val again = second + heard.drop(second).indexOf(bits.words[88_200])
        assertTrue("$second $third $again", second > paused && again > second)
        assertEquals(bits.words.take(paused), heard.take(paused))
        // positions are whole milliseconds, so a pause plays up to one of them again and never skips anything
        val back = bits.words.indexOf(heard[paused])
        assertTrue("$back after $paused", back in paused - 177..paused)
        assertEquals(bits.words.subList(back, back + second - paused), heard.subList(paused, second))
        assertEquals(bits.words.drop(264_600).take(again - second), heard.subList(second, again))
        assertEquals(bits.words.drop(88_200).take(heard.size - again), heard.drop(again))
        assertEquals(1, backend.opened.size)
    }

    @Test fun otherSongsGetTheirOwnStream() {
        val bits = Bits(20_000, 9)
        val wav = tracks.wav("pcm", 176_400, 24, 5_000) { frame, channel -> frame * 100 + channel + 1 }
        val backend = backend()
        val engine = engine(backend)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(tracks.song(wav, "first"), song("a.dsf", dsf(2_822_400, bits.left, bits.right)), tracks.song(wav, "last")))
            log.await { EngineEvent.Ended in it }
        }
        assertEquals(listOf(false, true, false), backend.opened.map { it.dop })
        assertEquals(bits.words, backend.opened[1].words())
        val expected = List(10_000) { (it / 2 * 100 + it % 2 + 1) shl 8 }
        for (i in listOf(0, 2)) assertEquals(expected, backend.opened[i].heardInts().toList())
    }

    @Test fun whateverStandsInTheWayMeansPcm() {
        val bits = Bits(20_000, 11)
        val file = song("a.dsf", dsf(2_822_400, bits.left, bits.right))
        fun outputs(backend: FakeBackend = backend(), config: EngineConfig = EngineConfig(dop = true), exclusive: Boolean = true, song: Song = file, set: (PlaybackEngine) -> Unit = {}): List<FakeOutput> {
            val engine = engine(backend, config, exclusive)
            set(engine)
            EventLog(engine).use { log ->
                engine.setQueue(listOf(song))
                log.await { EngineEvent.Ended in it }
                assertTrue(log.all<EngineEvent.Failed>().isEmpty())
            }
            assertFalse(engine.state.value.output!!.dop)
            return backend.opened.filter { it.heardFrames() > 0 }.also { opened -> assertTrue(opened.isNotEmpty() && opened.none { it.dop }) }
        }
        assertEquals(176_400, outputs(config = EngineConfig()).single().sampleRate)
        assertFalse(outputs(exclusive = false).single().exclusive)
        outputs(set = { it.setVolume(.5f, false) })
        outputs(set = { it.setSpeed(1.5f) })
        outputs(set = { it.setKeepPitch(true); it.setSpeed(1f, 2) })
        outputs(FakeBackend(exclusive = pcm))
        outputs(backend().apply { refuseDop = true })
        val fast = Bits(80_000, 13)
        outputs(song = song("dsd512.dsf", dsf(22_579_200, fast.left, fast.right)))
    }

    @Test fun turningTheVolumeDownGoesOnAsPcmFromTheSamePlace() {
        val bits = Bits(1_058_400, 15)
        val backend = backend(speed = 1.0)
        val engine = engine(backend)
        engine.setQueue(listOf(song("long.dsf", dsf(2_822_400, bits.left, bits.right))))
        eventually { backend.opened.isNotEmpty() && backend.last.status().framesPlayed > 30_000 }
        val first = backend.last
        engine.setVolume(.25f, false)
        engine.await { it.phase == EnginePhase.READY && it.output?.dop == false }
        eventually { backend.last !== first && backend.last.heardFrames() > 10_000 }
        assertTrue(first.closed)
        val heard = first.words()
        assertEquals(bits.words.take(heard.size), heard)
        assertTrue(engine.state.value.positionMs in heard.size / 176 - 60L..heard.size / 176 + 2_000L)
        assertFalse(backend.last.dop)
        // a quarter of the volume leaves the top two bits alike
        assertTrue(backend.last.heardInts().all { it shr 29 == it shr 31 })
        assertFalse(engine.state.value.processing.bitPerfect)
    }

    @Test fun aPitchGoesOnAsPcmAndWithoutItTheBitsAreBack() {
        val bits = Bits(1_058_400, 29)
        val backend = backend(speed = 1.0)
        val engine = engine(backend)
        // one that is left over while the pitch follows the speed changes nothing
        engine.setSpeed(1f, 3)
        engine.setQueue(listOf(song("long.dsf", dsf(2_822_400, bits.left, bits.right))))
        engine.await { it.isPlaying && it.output?.dop == true && it.processing.bitPerfect }
        engine.setKeepPitch(true)
        val shifted = engine.await { it.isPlaying && it.output?.dop == false }
        assertFalse(shifted.processing.bitPerfect)
        assertNotNull(shifted.processing.stage)
        engine.setSpeed(1f, 0)
        engine.await { it.isPlaying && it.output?.dop == true && it.processing.bitPerfect && it.processing.stage == null }
        eventually { backend.last.dop && backend.last.words().size > 5_000 }
        val heard = backend.last.words()
        val from = bits.words.indexOf(heard.first())
        assertEquals(bits.words.subList(from, from + heard.size), heard)
    }

    @Test fun theChoiceCountsAtOnce() {
        val bits = Bits(1_058_400, 17)
        val backend = backend(speed = 1.0)
        val engine = engine(backend, EngineConfig())
        engine.setQueue(listOf(song("long.dsf", dsf(2_822_400, bits.left, bits.right))))
        engine.await { it.phase == EnginePhase.READY && it.output?.dop == false }
        engine.configure(engine.config.copy(dop = true))
        engine.await { it.phase == EnginePhase.READY && it.output?.dop == true }
        eventually { backend.last.dop && backend.last.words().size > 5_000 }
        val heard = backend.last.words()
        val from = bits.words.indexOf(heard.first())
        assertEquals(bits.words.subList(from, from + heard.size), heard)
        engine.configure(engine.config.copy(dop = false))
        engine.await { it.phase == EnginePhase.READY && it.output?.dop == false }
        assertTrue(backend.opened[1].closed && !backend.last.dop)
    }

    @Test fun theChoiceCountsForASongThatIsStillBeingOpened() {
        val bits = Bits(1_058_400, 27)
        val backend = backend(speed = 1.0)
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val engine = engine(backend, EngineConfig(), resolver = StreamResolver { song ->
            asked.countDown()
            answer.await()
            StreamResolver.Default.resolve(song)
        })
        engine.setQueue(listOf(song("long.dsf", dsf(2_822_400, bits.left, bits.right))))
        asked.await()
        engine.configure(engine.config.copy(dop = true))
        Thread.sleep(50)
        answer.countDown()
        engine.await { it.phase == EnginePhase.READY && it.output?.dop == true }
        assertTrue(backend.opened.single().dop)
    }

    // in use by another program, which the card says only when it is opened
    private class Busy(val fake: FakeBackend) : OutputBackend by fake {
        override fun busyMs(error: Exception) = 400L
        fun take(on: Boolean) { fake.refuseExclusive = on; fake.refuseDop = on }
    }

    @Test fun aBusyDeviceIsWaitedForOnceAndAskedAgainLater() {
        val bits = Bits(1_058_400, 29)
        val busy = Busy(backend(speed = 1.0)).apply { take(true) }
        val engine = engine(busy, times = ABRUPT.copy(refusedMs = 100))
        val file = song("long.dsf", dsf(2_822_400, bits.left, bits.right))
        engine.setQueue(listOf(file))
        val shared = engine.await { it.isPlaying && it.output?.exclusive == false }
        assertNotNull(shared.output!!.fallbackReason)
        assertEquals("it was not waited for again as pcm", 0, busy.fake.refusals.get())
        busy.take(false)
        Thread.sleep(150)
        engine.pause()
        engine.play()
        assertNull(engine.await { it.isPlaying && it.output?.dop == true }.output!!.fallbackReason)
    }

    @Test fun whatWasRefusedWhileTheDeviceWasTakenIsAskedAgain() {
        val bits = Bits(1_058_400, 31)
        val backend = backend(speed = 1.0).apply { refuseExclusive = true; refuseDop = true }
        val engine = engine(backend, times = ABRUPT.copy(refusedMs = 100))
        engine.setQueue(listOf(song("long.dsf", dsf(2_822_400, bits.left, bits.right))))
        engine.await { it.isPlaying && it.output?.exclusive == false }
        backend.refuseExclusive = false
        backend.refuseDop = false
        Thread.sleep(150)
        engine.seekTo(0, 0)
        engine.await { it.isPlaying && it.output?.dop == true }
    }

    @Test fun aDacThatIsSlowToTellItsVolumeGetsDsdWithTheNextSong() {
        val knob = object : HardwareVolume {
            @Volatile var level: HardwareLevel? = null
            // longer than the music waits
            override fun read() = level ?: HardwareLevel(-60.0, 0.0, 0.0, false).also { Thread.sleep(1_300); level = it }
            override fun write(db: Double, mute: Boolean): Boolean { level = level!!.copy(db = db, muted = mute); return true }
        }
        val bits = Bits(1_058_400, 33)
        val file = song("long.dsf", dsf(2_822_400, bits.left, bits.right))
        val backend = backend(speed = 1.0).apply { hardware = knob }
        val engine = engine(backend)
        engine.setVolume(.5f, false)
        engine.setQueue(listOf(file, file.copy(id = "second")))
        engine.await { it.isPlaying && it.output?.dop == false && it.output?.hardwareVolumeDb != null }
        engine.next()
        engine.await { it.isPlaying && it.index == 1 && it.output?.dop == true }
        eventually { backend.last.words().size > 5_000 }
        val heard = backend.last.words()
        assertEquals(bits.words.take(heard.size), heard)
    }

    @Test fun aFadeToSleepIsHeardAsPcm() {
        val bits = Bits(1_058_400, 19)
        val backend = backend(speed = 1.0)
        val engine = engine(backend)
        engine.setQueue(listOf(song("long.dsf", dsf(2_822_400, bits.left, bits.right))))
        engine.await { it.phase == EnginePhase.READY && it.output?.dop == true }
        engine.sleepFade(300)
        engine.await { !it.playWhenReady }
        assertTrue(backend.opened.size >= 2 && !backend.last.dop)
    }

    @Test fun theVolumeOfTheDacLeavesTheBitsAlone() {
        val knob = object : HardwareVolume {
            @Volatile var level = HardwareLevel(-60.0, 0.0, 0.0, false)
            override fun read() = level
            override fun write(db: Double, mute: Boolean): Boolean { level = level.copy(db = db, muted = mute); return true }
        }
        val bits = Bits(20_000, 21)
        val backend = backend().apply { hardware = knob }
        val engine = engine(backend)
        engine.setVolume(.5f, false)
        EventLog(engine).use { log ->
            engine.setQueue(listOf(song("a.dsf", dsf(2_822_400, bits.left, bits.right))))
            log.await { EngineEvent.Ended in it }
        }
        assertEquals(bits.words, backend.opened.single().words())
        assertEquals(-6.02, knob.level.db, .01)
    }
}
