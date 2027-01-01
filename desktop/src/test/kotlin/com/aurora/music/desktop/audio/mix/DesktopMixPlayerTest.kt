package com.aurora.music.desktop.audio.mix

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.desktop.audio.FakeBackend
import com.aurora.music.desktop.audio.OutputBackend
import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.decode.TestServer
import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.desktop.audio.eventually
import com.aurora.music.desktop.natives.AudioDevice
import com.aurora.music.desktop.natives.DeviceEvent
import com.aurora.music.desktop.natives.DeviceKind
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.mix.MixClip
import com.aurora.music.mix.MixController
import com.aurora.music.mix.MixProject
import com.aurora.music.model.Song
import com.aurora.music.playback.chain.DspChainSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class DesktopMixPlayerTest {
    // ffmpeg wants the first three seconds of a wav before it plays any of it
    private companion object { const val STALLS_AT = 1_600_000 }

    @get:Rule val temp = TemporaryFolder()
    private val bus = MixController()
    private val players = mutableListOf<DesktopMixPlayer>()
    private val speakers = AudioDevice("speakers", "Speakers", DeviceKind.SPEAKERS, true)
    private val headphones = AudioDevice("headphones", "Headphones", DeviceKind.HEADPHONES, false)

    @After fun close() = players.forEach { it.close() }

    private fun wav(id: String, seconds: Int, rate: Int = 48_000, sample: (Int) -> Int): Song {
        val file = temp.newFile("$id.wav")
        file.writeBytes(wavBytes(rate, 2, 16, rate * seconds) { frame, _ -> sample(frame) })
        return Song(id, "Track $id", "Aurora", "", "", seconds, streamUrl = desktopFileUri(file.path))
    }

    private fun song(id: String, hz: Double, seconds: Int, rate: Int = 44_100): Song =
        wav(id, seconds, rate) { (sin(2 * PI * hz * it / rate) * 16_000).toInt() }

    /** Second n of the song is n + 1 hundredths of full scale, so what is heard tells where it is from. */
    private fun steps(id: String, seconds: Int) = wav(id, seconds) { (it / 48_000 + 1) * 328 }

    private fun second(sample: Float) = Math.round(sample * 100f) - 1

    private fun level(id: String, seconds: Int, level: Float) = wav(id, seconds) { (level * 32_768).toInt() }

    private fun clip(song: Song, startSec: Float = 0f) = MixClip(song = song, startSec = startSec, fadeOutSec = 0f)

    private fun mix(vararg clips: MixClip, masterDb: Float = 0f) = MixProject(name = "Test", clips = clips.toList(), masterDb = masterDb)

    private fun player(project: MixProject, backend: OutputBackend = FakeBackend(), startSec: Float = 0f, sound: MixSound = MixSound(),
        volume: () -> Double = { 1.0 }, device: () -> String? = { null }, skipped: (Song) -> Unit = {},
        resolve: (Song) -> ResolvedStream = { ResolvedStream(it.streamUrl) }) =
        DesktopMixPlayer(project, bus, resolve, backend, device, startSec, sound, volume, skipped).also { players += it }

    private fun DesktopMixPlayer.playToTheEnd(project: MixProject) {
        play()
        eventually(20_000) { !bus.state.value.playing && (bus.state.value.error != null || bus.state.value.positionSec >= project.durationSec - 0.01f) }
    }

    private fun heard(project: MixProject, sound: MixSound = MixSound(), volume: () -> Double = { 1.0 }): FloatArray {
        val backend = FakeBackend()
        // closed before the next one starts, as the app does: until then it goes on reporting where it is
        player(project, backend, sound = sound, volume = volume).use {
            it.playToTheEnd(project)
            assertNull(bus.state.value.error)
        }
        return backend.last.heardFloats()
    }

    private fun peak(project: MixProject, sound: MixSound = MixSound(), volume: () -> Double = { 1.0 }) = heard(project, sound, volume).maxOf { abs(it) }

    @Test fun playsATimelineOfOverlappingClipsToTheEnd() {
        val a = song("a", 220.0, 6)
        val b = song("b", 330.0, 6, rate = 48_000)
        val project = MixProject(name = "Test", clips = listOf(
            MixClip(song = a, startSec = 0f, fadeOutSec = 2f),
            MixClip(song = b, startSec = 4f, fadeInSec = 2f, fadeOutSec = 0f, speed = 1.1f, pitchSemitones = 2f),
        ))
        val backend = FakeBackend()
        val player = player(project, backend)
        player.playToTheEnd(project)
        val state = bus.state.value
        assertNull(state.error)
        assertEquals("state $state", project.durationSec, state.positionSec, 0.05f)
        val samples = backend.last.heardFloats()
        val frames = samples.size / 2
        assertEquals((project.durationSec * 48_000).toDouble(), frames.toDouble(), 2.0)
        assertTrue(samples.all { it.isFinite() && abs(it) <= 1f })
        val early = samples.copyOfRange(48_000 * 2, 48_000 * 2 + 4800)
        val late = samples.copyOfRange((frames - 48_000) * 2, (frames - 48_000) * 2 + 4800)
        assertTrue("early ${early.maxOf { abs(it) }}", early.maxOf { abs(it) } > 0.2f)
        assertTrue("late ${late.maxOf { abs(it) }}", late.maxOf { abs(it) } > 0.2f)
        player.close()
        assertFalse(bus.state.value.playing)
        assertTrue(backend.last.closed)
    }

    @Test fun thePlayersVolumeAndMuteApply() {
        val project = mix(clip(song("a", 220.0, 2)))
        val full = peak(project)
        assertEquals(16_000 / 32_768f, full, 0.005f)
        // from the first sample on, not after a ramp down from full volume
        assertEquals(full / 8, peak(project) { 0.125 }, 0.001f)
        assertEquals(0f, peak(project) { 0.0 }, 0f)
    }

    @Test fun aVolumeChangeIsHeardWhileTheMixPlays() {
        val backend = FakeBackend(speed = 4.0, ringFrames = 2_048)
        var volume = 1.0
        val player = player(mix(clip(song("a", 220.0, 20))), backend, volume = { volume })
        player.play()
        eventually(20_000) { backend.opened.isNotEmpty() && backend.last.heardFrames() > 10_000 }
        volume = 0.0
        eventually(20_000) { backend.last.heardFloats().takeLast(4_000).all { it == 0f } }
        assertTrue(bus.state.value.playing)
    }

    @Test fun theMastersLevelCountsOnce() {
        assertEquals(16_000 / 32_768f * 0.251f, peak(mix(clip(song("a", 220.0, 2)), masterDb = -12f)), 0.003f)
    }

    @Test fun theListenersSoundSettingsApplyToTheMix() {
        val project = mix(clip(song("a", 220.0, 2)))
        val quieter = MixSound().apply { applyDsp(DspChainSettings(AudioPrefs(dspMode = DspMode.CUSTOM, dspPreampDb = -6f))) }
        assertEquals(16_000 / 32_768f * 0.501f, peak(project, quieter), 0.005f)
        val left = MixSound().apply { applyDsp(DspChainSettings(AudioPrefs(dspMode = DspMode.CUSTOM, dspBalance = -1f))) }
        val samples = heard(project, left)
        assertEquals(0f, samples.filterIndexed { i, _ -> i % 2 == 1 }.maxOf { abs(it) }, 0.0001f)
        assertTrue(samples.filterIndexed { i, _ -> i % 2 == 0 }.maxOf { abs(it) } > 0.4f)
        val tagged = mix(clip(song("b", 220.0, 2).copy(replayGainTrack = -12f)))
        val normalized = MixSound().apply { applyDsp(DspChainSettings(AudioPrefs(dspMode = DspMode.OFF, replayGain = 1))) }
        assertEquals(16_000 / 32_768f * 0.251f, peak(tagged, normalized), 0.003f)
        // two seconds of 5.1 with sound in the left channel only, whose tag leaves no room for the others
        val file = java.io.File(temp.root, "surround.wav").apply { writeBytes(com.aurora.music.desktop.audio.decode.wavBytes(44_100, 6, 16, 88_200) { frame, channel -> if (channel == 0) 8_192 * kotlin.math.sin(2 * kotlin.math.PI * 220 * frame / 44_100) else 0 }) }
        val surround = mix(clip(song("c", 220.0, 2).copy(streamUrl = file.toPath().toUri().toString(), replayGainTrack = 5f, replayGainTrackPeak = .5f)))
        assertEquals(.25f * .7071f * 1.1716f, peak(surround, normalized), 0.003f)
    }

    @Test fun aMixWaitsForItsSoundSettings() {
        val backend = FakeBackend()
        val sound = MixSound(awaited = true)
        val project = mix(clip(song("a", 220.0, 2)))
        val player = player(project, backend, sound = sound)
        player.play()
        Thread.sleep(300)
        assertTrue(backend.opened.isEmpty())
        assertTrue(bus.state.value.buffering)
        sound.applyDsp(DspChainSettings(AudioPrefs(dspMode = DspMode.CUSTOM, dspPreampDb = -6f)))
        sound.setLegacyImpulse(null, 0f)
        sound.setRackImpulses(emptyMap())
        sound.setReverb(com.aurora.music.data.ReverbPrefs())
        eventually(20_000) { !bus.state.value.playing }
        assertEquals(16_000 / 32_768f * 0.501f, backend.last.heardFloats().maxOf { abs(it) }, 0.005f)
    }

    // the first opening can't be stopped, as when ffmpeg is still connecting, and finishes after the one that replaced it
    @Test fun aSeekWhileATrackOpensPlaysFromTheLastPosition() {
        val project = mix(clip(steps("a", 12)))
        val first = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val calls = AtomicInteger()
        val backend = FakeBackend(speed = 2.0)
        val player = player(project, backend) {
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                while (first.count > 0) try { first.await() } catch (_: InterruptedException) { }
            }
            ResolvedStream(it.streamUrl)
        }
        player.play()
        entered.await()
        player.seek(2f)
        player.seek(4f)
        eventually(20_000) { backend.opened.isNotEmpty() && backend.last.heardFrames() > 24_000 }
        first.countDown()
        eventually(20_000) { backend.last.heardFrames() > 96_000 }
        val seconds = backend.last.heardFloats().map(::second).distinct()
        assertEquals("heard $seconds", listOf(4, 5), seconds.take(2))
        assertEquals("heard $seconds", seconds.sorted(), seconds)
        assertNull(bus.state.value.error)
        assertTrue(bus.state.value.playing)
    }

    @Test fun anOpeningThatASeekCutShortIsNoError() {
        val project = mix(clip(steps("a", 6)))
        val entered = CountDownLatch(1)
        val calls = AtomicInteger()
        val backend = FakeBackend()
        val missed = CopyOnWriteArrayList<Song>()
        val player = player(project, backend, skipped = { missed += it }) {
            if (calls.incrementAndGet() == 1) { entered.countDown(); CountDownLatch(1).await() }
            ResolvedStream(it.streamUrl)
        }
        player.play()
        entered.await()
        player.seek(3f)
        eventually(20_000) { !bus.state.value.playing }
        assertNull(bus.state.value.error)
        assertTrue(missed.isEmpty())
        assertEquals(listOf(3, 4, 5), backend.last.heardFloats().map(::second).distinct())
    }

    @Test fun editsReopenOnlyTheTracksTheyMove() {
        val a = clip(level("a", 8, 0.1f))
        val b = clip(level("b", 8, 0.3f), startSec = 8f)
        val project = mix(a, b)
        val opened = CopyOnWriteArrayList<String>()
        val backend = FakeBackend(speed = 2.0)
        val player = player(project, backend) { opened += it.id; ResolvedStream(it.streamUrl) }
        player.play()
        eventually(20_000) { opened.size == 2 && backend.opened.isNotEmpty() && backend.last.heardFrames() > 10_000 }
        player.update(project.copy(clips = listOf(a.copy(gainDb = -6f), b.copy(gainDb = -6f))))
        eventually(20_000) { backend.last.heardFloats().last() < 0.06f }
        assertEquals(listOf("a", "b"), opened.sorted())
        // moved while it waits for its turn, which now comes two seconds earlier
        player.update(project.copy(clips = listOf(a.copy(cueOutSec = 6f), b.copy(startSec = 6f))))
        eventually(20_000) { opened.size == 3 }
        assertEquals("b", opened.last())
        eventually(20_000) { !bus.state.value.playing }
        assertNull(bus.state.value.error)
        val heard = backend.last.heardFloats()
        assertEquals(14 * 48_000.0, heard.size / 2.0, 2.0)
        assertEquals(6 * 48_000.0, heard.indexOfFirst { it > 0.2f } / 2.0, 1.0)
    }

    // the last of it was read already, and what a stretcher or resampler has finished can't go on
    @Test fun aClipMadeLongerAtItsVeryEndGoesOn() {
        for ((name, rate, speed) in listOf(Triple("faster", 48_000, 1.25f), Triple("resampled", 44_100, 1f))) {
            val song = wav(name, 8, rate) { 9_830 }
            val before = clip(song).copy(cueOutSec = 2f, speed = speed)
            val project = mix(before)
            val backend = FakeBackend(speed = 8.0, ringFrames = 1_024).apply { stuck = true }
            player(project, backend, startSec = before.endSec - 0.05f).use { player ->
                player.play()
                // the device stands still with the second block, so the mix does as well
                eventually(20_000) { backend.opened.isNotEmpty() && backend.last.status().framesBuffered == 1_024L }
                Thread.sleep(100)
                val longer = mix(before.copy(cueOutSec = 4f)).copy(id = project.id)
                player.update(longer)
                backend.last.stuck = false
                eventually(20_000) { !bus.state.value.playing }
                assertNull(bus.state.value.error)
            }
            val left = backend.last.heardFloats().filterIndexed { i, _ -> i % 2 == 0 }
            assertEquals(name, (0.05 + 2 / speed) * 48_000, left.count { it > 0.2f }.toDouble(), 600.0)
        }
    }

    @Test fun aTrackThatCannotPlayLeavesTheOthersPlaying() {
        val a = clip(steps("a", 6))
        val broken = clip(steps("b", 6), startSec = 5f)
        val c = clip(steps("c", 3), startSec = 10f)
        val tries = AtomicInteger()
        val missed = CopyOnWriteArrayList<String>()
        val backend = FakeBackend()
        val project = mix(a, broken, c)
        player(project, backend, skipped = { missed += it.id }) {
            if (it.id == "b") { tries.incrementAndGet(); throw IOException("gone") }
            ResolvedStream(it.streamUrl)
        }.playToTheEnd(project)
        assertNull(bus.state.value.error)
        assertEquals(listOf("b"), missed.toList())
        assertEquals(1, tries.get())
        // the first track to its end, then straight on with the third
        val heard = backend.last.heardFloats()
        assertEquals(9 * 48_000.0, heard.size / 2.0, 2.0)
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 0, 1, 2), heard.map(::second).fold(mutableListOf<Int>()) { all, now -> if (all.lastOrNull() != now) all += now; all })
    }

    @Test fun aMixWithNothingToPlayStopsAndWaitsForTheListener() {
        val project = mix(clip(steps("a", 4)), clip(steps("b", 4), startSec = 4f))
        val tries = AtomicInteger()
        var online = false
        val backend = FakeBackend()
        val player = player(project, backend) { tries.incrementAndGet(); if (!online) throw IOException("offline"); ResolvedStream(it.streamUrl) }
        player.play()
        eventually(20_000) { bus.state.value.error != null }
        assertFalse(bus.state.value.playing)
        val after = tries.get()
        Thread.sleep(800)
        assertEquals("a stopped mix asks for nothing", after, tries.get())
        online = true
        player.playToTheEnd(project)
        assertNull(bus.state.value.error)
        assertTrue(backend.last.heardFrames() > 3 * 48_000)
    }

    @Test fun aLongMixKeepsTime() {
        val clock = MixClock(1_000.0, 48_000)
        repeat(9_375) { clock.advance(1_024) }
        assertEquals(1_200.0, clock.seconds, 0.001)
        clock.set(7_200.0)
        repeat(4 * 3_600 * 48_000 / 1_024) { clock.advance(1_024) }
        assertEquals(7_200.0 + 4 * 3_600, clock.seconds, 0.001)
    }

    @Test fun aTrackDeepInAMixStartsOnItsFrame() {
        val project = mix(clip(level("a", 4, 0.1f), startSec = 2_158f), clip(level("b", 4, 0.3f), startSec = 2_161.3f))
        val backend = FakeBackend()
        player(project, backend, startSec = 2_100f).playToTheEnd(project)
        val heard = backend.last.heardFloats()
        assertEquals(58 * 48_000.0, heard.indexOfFirst { it != 0f } / 2.0, 1.0)
        // half a float's precision this far into a mix is six frames
        assertEquals(61.3 * 48_000, heard.indexOfFirst { it > 0.15f } / 2.0, 7.0)
    }

    @Test fun stoppingAStalledStreamIsQuick() {
        val file = wavBytes(48_000, 2, 16, 48_000 * 30) { _, _ -> 8_000 }
        val done = CountDownLatch(1)
        TestServer { exchange ->
            exchange.sendResponseHeaders(200, file.size.toLong())
            exchange.responseBody.write(file, 0, STALLS_AT)
            exchange.responseBody.flush()
            done.await()
        }.use { server ->
            try {
                val project = mix(clip(Song("a", "Stream", "", "", "", 30)))
                val backend = FakeBackend()
                val player = player(project, backend) { ResolvedStream("${server.base}/a.wav") }
                player.play()
                eventually(20_000) { backend.opened.isNotEmpty() && backend.last.heardFrames() > 48_000 }
                // the rest of what arrived has played and the mix waits inside the read
                var frames = -1L
                eventually(20_000) { val last = frames; frames = backend.last.heardFrames(); Thread.sleep(100); frames == last }
                val from = System.nanoTime()
                player.close()
                assertTrue("took ${(System.nanoTime() - from) / 1_000_000} ms", System.nanoTime() - from < 1_900_000_000L)
                // the thread that read is gone long before the connection times out, and it was the one to close
                eventually(8_000) { Thread.getAllStackTraces().keys.none { it.name == "aurora-mix" } }
                assertTrue(backend.last.closed)
            } finally { done.countDown() }
        }
    }

    @Test fun aSeekDoesNotWaitForAStalledStream() {
        val file = wavBytes(48_000, 2, 16, 48_000 * 30) { _, _ -> 8_000 }
        val done = CountDownLatch(1)
        TestServer { exchange ->
            exchange.sendResponseHeaders(200, file.size.toLong())
            exchange.responseBody.write(file, 0, STALLS_AT)
            exchange.responseBody.flush()
            done.await()
        }.use { server ->
            try {
                val stream = clip(Song("a", "Stream", "", "", "", 30))
                val local = clip(steps("b", 5), startSec = 30f)
                val backend = FakeBackend()
                val player = player(mix(stream, local), backend) { ResolvedStream(if (it.id == "a") "${server.base}/a.wav" else it.streamUrl) }
                player.play()
                eventually(20_000) { backend.opened.isNotEmpty() && backend.last.heardFrames() > 48_000 }
                Thread.sleep(300)
                player.seek(32f)
                // the connection would only time out after fifteen seconds
                eventually(8_000) { backend.last.heardFloats().lastOrNull()?.let(::second) in 2..4 }
                assertNull(bus.state.value.error)
            } finally { done.countDown() }
        }
    }

    @Test fun aPlayingMixFollowsTheSystemsDefaultDevice() {
        val backend = FakeBackend(devices = listOf(speakers, headphones), speed = 1.0)
        val player = player(mix(clip(steps("a", 60))), backend)
        player.play()
        eventually(20_000) { backend.opened.isNotEmpty() && backend.last.heardFrames() > 4_800 }
        assertEquals("speakers", backend.last.deviceId)
        backend.devices = listOf(speakers.copy(isDefault = false), headphones.copy(isDefault = true))
        backend.fire(DeviceEvent.DefaultChanged("headphones"))
        eventually(20_000) { backend.last.deviceId == "headphones" && backend.last.heardFrames() > 4_800 }
        assertTrue(backend.opened.first().closed)
        val before = bus.state.value.positionSec
        eventually(20_000) { bus.state.value.positionSec > before }
        assertTrue(before < 10f)
        assertTrue(bus.state.value.playing)
        assertNull(bus.state.value.error)
    }

    @Test fun aMixOnTheChosenDeviceIgnoresAnotherDefault() {
        val backend = FakeBackend(devices = listOf(speakers, headphones), speed = 1.0)
        player(mix(clip(steps("a", 60))), backend, device = { "headphones" }).play()
        eventually(20_000) { backend.opened.isNotEmpty() && backend.last.heardFrames() > 4_800 }
        assertEquals("headphones", backend.last.deviceId)
        backend.fire(DeviceEvent.DefaultChanged("speakers"))
        Thread.sleep(300)
        assertEquals(1, backend.opened.size)
        assertFalse(backend.last.closed)
    }

    @Test fun pulledOutHeadphonesPauseTheMixInsteadOfSendingItToTheSpeakers() {
        val backend = FakeBackend(devices = listOf(speakers, headphones), speed = 1.0)
        val player = player(mix(clip(steps("a", 60))), backend, device = { "headphones" })
        player.play()
        eventually(20_000) { backend.opened.isNotEmpty() && backend.last.heardFrames() > 4_800 }
        backend.devices = listOf(speakers)
        backend.last.invalidated = true
        backend.fire(DeviceEvent.Removed("headphones"))
        eventually(20_000) { !bus.state.value.playing }
        assertNull(bus.state.value.error)
        Thread.sleep(200)
        assertFalse(bus.state.value.playing)
        player.play()
        eventually(20_000) { backend.last.deviceId == "speakers" && backend.last.heardFrames() > 4_800 }
        // back in, and the mix is on them again
        backend.devices = listOf(speakers, headphones)
        backend.fire(DeviceEvent.Added("headphones"))
        eventually(20_000) { backend.last.deviceId == "headphones" && backend.last.heardFrames() > 4_800 }
        assertTrue(bus.state.value.playing)
    }

    @Test fun aLostStreamIsOpenedAgainAtTheRateTheDeviceHasNow() {
        val fake = FakeBackend(speed = 1.0)
        var rate = 48_000
        val backend = object : OutputBackend by fake { override fun mixRate(deviceId: String?) = rate }
        val player = player(mix(clip(steps("a", 60))), backend)
        player.play()
        eventually(20_000) { fake.opened.isNotEmpty() && fake.last.heardFrames() > 4_800 }
        rate = 44_100
        fake.last.invalidated = true
        eventually(20_000) { fake.opened.size == 2 && fake.last.heardFrames() > 4_800 }
        assertEquals(44_100, fake.last.sampleRate)
        assertTrue(bus.state.value.playing)
        assertNull(bus.state.value.error)
    }

    @Test fun aMixKeepsTheComputerAwakeWhileItPlays() {
        val backend = FakeBackend(speed = 1.0)
        val player = player(mix(clip(steps("a", 60))), backend)
        assertTrue(backend.awake.isEmpty())
        player.play()
        eventually(20_000) { backend.awake.toList() == listOf(true) }
        player.pause()
        eventually(20_000) { backend.awake.toList() == listOf(true, false) }
        player.play()
        eventually(20_000) { backend.awake.toList() == listOf(true, false, true) }
        player.close()
        eventually(20_000) { backend.awake.toList() == listOf(true, false, true, false) }
    }

    @Test fun theSleepTimerFadesTheMixOutAndPausesIt() {
        val backend = FakeBackend(speed = 1.0)
        val player = player(mix(clip(level("a", 60, 0.25f))), backend)
        // a fade that starts before the mix does is not kept for later
        player.sleepFade(200)
        player.play()
        eventually(20_000) { backend.opened.isNotEmpty() && backend.last.heardFrames() > 24_000 }
        assertTrue(bus.state.value.playing)
        player.sleepFade(400)
        eventually(20_000) { !bus.state.value.playing }
        assertNull(bus.state.value.error)
        val faded = backend.last.heardFloats()
        // what the device still had in its buffer is gone, so the end is a little above silence
        assertTrue("ended at ${faded.last()}", faded.last() < 0.15f)
        player.play()
        eventually(20_000) { backend.last.heardFrames() > faded.size / 2 + 9_600 }
        assertEquals(0.25f, backend.last.heardFloats().last(), 0.001f)
    }

    @Test fun lettingGoOfTheDeviceClosesItBeforeTheCallReturns() {
        val backend = FakeBackend(speed = 1.0)
        val player = player(mix(clip(steps("a", 60))), backend)
        player.play()
        eventually(20_000) { backend.opened.isNotEmpty() && backend.last.heardFrames() > 4_800 }
        player.release()
        assertTrue(backend.last.closed)
        assertFalse(bus.state.value.playing)
        player.play()
        eventually(20_000) { backend.opened.size == 2 && backend.last.heardFrames() > 4_800 }
    }

    @Test fun aHiResFileCanBeStretched() {
        val song = song("dxd", 220.0, 3, rate = 352_800)
        MixDeck.open(MixClip(song = song, speed = 1.1f), ResolvedStream(song.streamUrl), 48_000, 0.0).use { deck ->
            val out = DoubleArray(1_024 * 2)
            var peak = 0.0
            var crossings = 0
            var last = 0.0
            repeat(47) {
                deck.render(out, 1_024)
                for (i in 0 until 1_024) {
                    if (last < 0 && out[i * 2] >= 0) crossings++
                    last = out[i * 2]
                    peak = maxOf(peak, abs(last))
                }
            }
            assertEquals(16_000 / 32_768.0, peak, 0.03)
            // faster, at the same pitch
            assertEquals(220.0, crossings * 48_000.0 / (47 * 1_024), 6.0)
        }
    }
}
