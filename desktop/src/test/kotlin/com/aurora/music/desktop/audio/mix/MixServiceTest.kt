package com.aurora.music.desktop.audio.mix

import com.aurora.music.data.DspMode
import com.aurora.music.data.SettingsStore
import com.aurora.music.desktop.audio.AudioOutput
import com.aurora.music.desktop.audio.FakeBackend
import com.aurora.music.desktop.audio.OutputBackend
import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.desktop.audio.eventually
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.desktop.platform.preferencesStore
import com.aurora.music.desktop.player.PlayerController
import com.aurora.music.desktop.player.PlayerUiState
import com.aurora.music.mix.MixClip
import com.aurora.music.mix.MixCommand
import com.aurora.music.mix.MixController
import com.aurora.music.mix.MixProject
import com.aurora.music.model.Song
import com.aurora.music.playback.engine.ResamplerQuality
import com.aurora.music.ui.settings.general.FakePlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.math.abs

class MixServiceTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val bus = MixController()
    private val asked = CopyOnWriteArrayList<String>()
    private val skipped = CopyOnWriteArrayList<String>()
    private val fake = FakeBackend(speed = 1.0)
    // held by the player for itself, as in exclusive mode
    @Volatile private var held = false
    private val backend = object : OutputBackend by fake {
        override fun open(deviceId: String?, exclusive: Boolean, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput {
            if (held) throw IOException("in use")
            return fake.open(deviceId, exclusive, sampleRate, encoding, bufferMs)
        }
    }
    private val controls = FakePlayer(emptyList())
    private val player = object : PlayerController by controls {
        override val state = MutableStateFlow(PlayerUiState(isPlaying = true))
        override fun togglePlay() {
            asked += "toggle"
            state.update { it.copy(isPlaying = !it.isPlaying) }
        }
        // the engine lets go of the device on a thread of its own, a moment later
        override fun shareOutput(share: Boolean) {
            asked += "share $share, mix ${if (fake.opened.any { !it.closed }) "open" else "closed"}"
            thread { Thread.sleep(150); held = !share }
        }
    }
    private val store by lazy {
        SettingsStore(preferencesStore(File(temp.root, "aurora_settings.preferences_pb"), scope), temp.root, temp.root)
    }
    private val service by lazy {
        MixService(bus, store, { if (it.id == "gone") throw IOException("gone") else ResolvedStream(it.streamUrl) }, scope, { skipped += it }) { backend }
            .also { it.attach(player, scope) }
    }

    @After fun close() {
        service.close()
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
    }

    private fun song(id: String, seconds: Int = 30): Song {
        val file = temp.newFile("$id.wav")
        file.writeBytes(wavBytes(48_000, 2, 16, 48_000 * seconds) { _, _ -> 16_384 })
        return Song(id, "Track $id", "Aurora", "", "", seconds, streamUrl = desktopFileUri(file.path))
    }

    private fun mix(vararg songs: Song) = MixProject(name = "Test", masterDb = 0f,
        clips = songs.mapIndexed { i, song -> MixClip(song = song, startSec = i * 30f, fadeOutSec = 0f) })

    private fun heard(openings: Int = 1) = eventually(20_000) { fake.opened.size == openings && fake.last.heardFrames() > 4_800 }

    private fun level() = abs(fake.last.heardFloats().last())

    @Test fun aMixPlaysOnADeviceThePlayerHeldForItself() {
        held = true
        service.start(mix(song("a")), 0f)
        heard()
        assertTrue(bus.state.value.playing)
        assertNull(bus.state.value.error)
        assertFalse(player.state.value.isPlaying)
        assertEquals(listOf("toggle", "share true, mix closed"), asked.toList())
        // from one mix to the next the player doesn't take the device back
        service.start(mix(song("b")), 0f)
        heard(2)
        assertEquals(2, asked.size)
        // the device is free before the player is told to claim it
        service.stop()
        assertEquals("share false, mix closed", asked.last())
        assertFalse(bus.state.value.playing)
        service.stop()
        assertEquals(3, asked.size)
    }

    @Test fun whicheverOfThemStartsLastPlaysAlone() {
        service.start(mix(song("a")), 0f)
        heard()
        player.togglePlay()
        eventually(20_000) { !bus.state.value.playing && asked.last() == "share false, mix closed" }
        bus.commands.tryEmit(MixCommand.Toggle)
        eventually(20_000) { bus.state.value.playing }
        assertEquals(listOf("toggle", "share true, mix closed"), asked.takeLast(2))
        heard(2)
        assertTrue("it goes on where it was", bus.state.value.positionSec < 5f)
        // while it only plays on, the player is left alone
        val before = asked.size
        bus.commands.tryEmit(MixCommand.Toggle)
        eventually(20_000) { !bus.state.value.playing }
        bus.commands.tryEmit(MixCommand.Toggle)
        eventually(20_000) { bus.state.value.playing }
        assertEquals(before, asked.size)
    }

    @Test fun volumeAndSoundSettingsReachTheMix() {
        runBlocking { store.setDspMode(DspMode.CUSTOM); store.setDspPreamp(-6f) }
        controls.volume.value = 0.5f
        service.start(mix(song("a")), 0f)
        heard()
        assertEquals(0.5f * 0.501f * 0.125f, level(), 0.001f)
        assertEquals(level(), fake.last.heardFloats().first { it != 0f }, 0.002f)
        controls.volume.value = 1f
        eventually(20_000) { abs(level() - 0.5f * 0.501f) < 0.002f }
        runBlocking { store.setDspPreamp(0f) }
        eventually(20_000) { abs(level() - 0.5f) < 0.002f }
        controls.volume.value = 0f
        eventually(20_000) { level() == 0f }
    }

    @Test fun theChosenConverterIsUsedInAMix() {
        runBlocking { store.updateOutputRatePolicy { it.copy(resampler = ResamplerQuality.MINIMUM_PHASE) }.getOrThrow() }
        val file = temp.newFile("click.wav")
        file.writeBytes(wavBytes(44_100, 2, 16, 44_100 * 5) { frame, _ -> if (frame == 22_050) 16_384 else 0 })
        service.start(mix(Song("click", "Click", "Aurora", "", "", 5, streamUrl = desktopFileUri(file.path))), 0f)
        eventually(20_000) { fake.opened.isNotEmpty() && fake.last.heardFrames() > 30_000 }
        val left = fake.last.heardFloats().let { all -> FloatArray(all.size / 2) { abs(all[it * 2]) } }
        val click = left.indices.maxBy { left[it] }
        assertTrue("click ${left[click]}", left[click] > 0.1f)
        // a linear-phase filter rings here already
        val ahead = (click - 120..click - 60).maxOf { left[it] }
        assertTrue("$ahead ahead of the click", ahead < 1e-5f)
    }

    @Test fun theSleepTimerEndsAMix() {
        service.start(mix(song("a")), 0f)
        heard()
        service.sleepFade(300)
        eventually(20_000) { !bus.state.value.playing }
        assertNull(bus.state.value.error)
    }

    @Test fun theListenerIsToldWhichTrackWasSkipped() {
        service.start(mix(song("gone"), song("b")), 0f)
        heard()
        assertNull(bus.state.value.error)
        assertEquals(1, skipped.size)
        assertTrue(skipped.single(), "Track gone" in skipped.single())
        assertTrue(bus.state.value.positionSec >= 30f)
    }

    @Test fun aChosenDeviceIsUsedAtOnce() {
        service.start(mix(song("a")), 0f)
        heard()
        assertEquals("speakers", fake.last.deviceId)
        fake.devices = fake.devices + fake.devices[0].copy(id = "dac", isDefault = false)
        controls.preferredOutput.value = "dac"
        heard(2)
        assertEquals("dac", fake.last.deviceId)
        assertTrue(bus.state.value.playing)
    }
}
