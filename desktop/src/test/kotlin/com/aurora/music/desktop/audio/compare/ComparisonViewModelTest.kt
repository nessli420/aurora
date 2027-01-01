package com.aurora.music.desktop.audio.compare

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.ParamBand
import com.aurora.music.data.ProcessingPlaybackPrefs
import com.aurora.music.data.ProcessingPreset
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackNodeKind
import com.aurora.music.data.SignalPath
import com.aurora.music.data.SignalStage
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.audio.AudioOutput
import com.aurora.music.desktop.audio.FakeBackend
import com.aurora.music.desktop.audio.OutputBackend
import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.decode.dsdTone
import com.aurora.music.desktop.audio.decode.dsf
import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.desktop.audio.eventually
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.desktop.player.PlayerController
import com.aurora.music.desktop.player.PlayerUiState
import com.aurora.music.desktop.player.song
import com.aurora.music.playback.compare.ComparisonChoice
import com.aurora.music.playback.compare.ComparisonChoice.Saved
import com.aurora.music.playback.compare.ComparisonProblem
import com.aurora.music.ui.settings.general.FakePlayer
import com.aurora.music.ui.testing.edt
import com.aurora.music.viewmodel.ComparisonViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class ComparisonViewModelTest {
    @get:Rule val temp = TemporaryFolder()
    private val container by lazy { DesktopContainer(DesktopPaths(File(temp.root, "Roaming"), File(temp.root, "Local"))) }
    private val asked = CopyOnWriteArrayList<String>()
    private val fake = FakeBackend(speed = 1.0)
    // the player holds its device for itself, also while it is paused
    @Volatile private var held = true
    private val backend = object : OutputBackend by fake {
        override fun open(deviceId: String?, exclusive: Boolean, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput {
            if (held) throw IOException("in use")
            return fake.open(deviceId, exclusive, sampleRate, encoding, bufferMs)
        }
    }
    private val player = object : PlayerController by FakePlayer(emptyList()) {
        override val state = MutableStateFlow(PlayerUiState(current = song("playing"), isPlaying = true))
        override val signalPath = MutableStateFlow(SignalPath())
        override fun togglePlay() {
            asked += "toggle"
            state.update { it.copy(isPlaying = !it.isPlaying) }
        }
        override fun shareOutput(share: Boolean) {
            asked += "share $share, ${fake.opened.count { !it.closed }} open"
            thread { Thread.sleep(200); held = !share }
        }
    }

    @After fun close() = container.closeAndJoin()

    private fun preset(name: String, kind: RackNodeKind = RackNodeKind.GAIN) = ProcessingPreset(UUID.randomUUID().toString(), name, createdAtMs = 1, audio = AudioPrefs(),
        playback = ProcessingPlaybackPrefs(), rack = ProcessingRack(enabled = true,
            nodes = listOf(ProcessingRackNode(UUID.randomUUID().toString(), name, kind, audio = AudioPrefs()))))

    private fun selection() = temp.newFile("${UUID.randomUUID()}.wav").let { file ->
        file.writeBytes(wavBytes(48_000, 2, 16, 48_000 * 5) { frame, _ -> if (frame / 100 % 2 == 0) 12_000 else -12_000 })
        ResolvedStream(desktopFileUri(file.path))
    }
    private fun ComparisonViewModel.ends() = eventually(30_000) { state.value.active || state.value.problem != null }
    private fun bass() = runBlocking {
        container.settingsStore.setDspMode(DspMode.CUSTOM)
        container.settingsStore.setDspParametric(listOf(ParamBand(100f, 6f, 1f)))
    }

    @Test fun aComparisonBorrowsTheDeviceAndGivesItBackBeforeTheMusicGoesOn() {
        val model = edt { ComparisonViewModel(container, player) { backend } }
        val source = selection()
        edt { model.start(source, "song", 0, Saved(preset("one")), Saved(preset("two")), blind = false) }
        model.ends()
        assertNull(model.state.value.problem)
        assertTrue("only their names differ", model.state.value.same)
        assertEquals(listOf("toggle", "share true, 0 open"), asked.toList())
        eventually(20_000) { fake.last.heardFrames() > 4_800 }
        edt { model.stop() }
        eventually(20_000) { asked.size == 4 }
        assertEquals(listOf("share false, 0 open", "toggle"), asked.takeLast(2))
        edt { model.stop() }
        assertEquals(4, asked.size)
    }

    @Test fun theOriginalAgainstTheSoundOfNowNeedsNoPresetAndCountsItsTests() {
        bass()
        for (run in 1..2) {
            // the page was left in between, and the song has another address
            val model = edt { ComparisonViewModel(container, player) { backend } }
            val source = selection()
            val (a, b) = if (run == 1) ComparisonChoice.Original to ComparisonChoice.Now else ComparisonChoice.Now to ComparisonChoice.Original
            edt { model.start(source, "song", 0, a, b, blind = true) }
            model.ends()
            assertNull(model.state.value.problem)
            assertTrue(model.state.value.active && !model.state.value.same)
            assertNull("the levels would tell what X is", model.state.value.levels)
            edt { repeat(16) { model.guess(true) } }
            val state = model.state.value
            assertEquals(16, state.result!!.answered); assertEquals(run, state.runs); assertEquals(a, state.a); assertNotNull(state.levels)
            eventually(20_000) { asked.size == run * 4 }
        }
    }

    @Test fun nobodyIsAskedToTellTheSameSoundsApart() {
        val model = edt { ComparisonViewModel(container, player) { backend } }
        val source = selection()
        edt { model.start(source, "song", 0, ComparisonChoice.Original, Saved(preset("one")), blind = true) }
        model.ends()
        assertEquals(ComparisonProblem.SAME, model.state.value.problem)
        assertNull(model.state.value.result)
        eventually(20_000) { asked.lastOrNull() == "toggle" && asked.size == 4 }
        assertTrue("the music goes on", player.state.value.isPlaying)
        assertFalse(container.settingsStore.presetRuleContext.current.frozen)
    }

    @Test fun theVolumeOnlyEndsAComparisonWithAStageThatGoesByIt() {
        val source = selection()
        for (follows in listOf(false, true)) {
            val model = edt { ComparisonViewModel(container, player) { backend } }
            edt { player.setVolume(1f); model.start(source, "song", 0, ComparisonChoice.Original, Saved(preset("one", if (follows) RackNodeKind.LOUDNESS else RackNodeKind.GAIN)), blind = false) }
            model.ends()
            assertTrue(model.state.value.active)
            edt { player.setVolume(.5f) }
            if (follows) eventually(20_000) { !model.state.value.active } else { Thread.sleep(1_000); assertTrue(model.state.value.active) }
            assertEquals(ComparisonProblem.VOLUME_CHANGED.takeIf { follows }, model.state.value.problem)
            edt { model.stop() }
            eventually(20_000) { !container.settingsStore.presetRuleContext.current.frozen }
        }
    }

    @Test fun onlyADsdSongIsWithoutTheSettingsWhileDsdGoesOutAsItIs() {
        bass()
        val dsd = temp.newFile("dsd.dsf").let { file ->
            val tone = dsdTone(2_822_400, 2_822_400 / 8 * 3)
            file.writeBytes(dsf(2_822_400, tone, tone)); ResolvedStream(desktopFileUri(file.path))
        }
        player.signalPath.value = SignalPath(active = true, processing = SignalStage("Processing", "Bypassed"))
        val model = edt { ComparisonViewModel(container, player) { backend } }
        edt { model.start(dsd, "dsd", 0, ComparisonChoice.Original, ComparisonChoice.Now, blind = false) }
        model.ends()
        assertEquals(ComparisonProblem.BYPASSED, model.state.value.problem)
        assertTrue("it never stopped", player.state.value.isPlaying && asked.none { it == "toggle" })
        val source = selection()
        edt { model.start(source, "song", 0, ComparisonChoice.Original, ComparisonChoice.Now, blind = false) }
        model.ends()
        assertNull(model.state.value.problem)
        assertTrue(model.state.value.active && !model.state.value.bypassed)
        edt { model.stop() }
        eventually(20_000) { !container.settingsStore.presetRuleContext.current.frozen }
    }

    @Test fun theMusicGoesOnWhenThereIsNothingToCompare() {
        runBlocking { container.settingsStore.setDspMode(DspMode.CUSTOM); container.settingsStore.setDspConvIr("gone.wav", "Gone"); container.settingsStore.setDspConvEnabled(true) }
        val model = edt { ComparisonViewModel(container, player) { backend } }
        val source = selection()
        edt { model.start(source, "song", 0, ComparisonChoice.Original, ComparisonChoice.Now, blind = false) }
        model.ends()
        assertEquals(ComparisonProblem.IMPULSE, model.state.value.problem)
        assertTrue("it never stopped", player.state.value.isPlaying && asked.none { it == "toggle" })
        assertFalse(container.settingsStore.presetRuleContext.current.frozen)
    }
}
