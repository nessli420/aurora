package com.aurora.music.desktop.audio.compare

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.ProcessingPlaybackPrefs
import com.aurora.music.data.ProcessingPreset
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackNodeKind
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.audio.AudioOutput
import com.aurora.music.desktop.audio.FakeBackend
import com.aurora.music.desktop.audio.OutputBackend
import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.desktop.audio.eventually
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.desktop.player.PlayerController
import com.aurora.music.desktop.player.PlayerUiState
import com.aurora.music.desktop.player.song
import com.aurora.music.ui.settings.general.FakePlayer
import com.aurora.music.ui.testing.edt
import com.aurora.music.viewmodel.ComparisonViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    private fun preset(name: String) = ProcessingPreset(UUID.randomUUID().toString(), name, createdAtMs = 1, audio = AudioPrefs(),
        playback = ProcessingPlaybackPrefs(), rack = ProcessingRack(enabled = true,
            nodes = listOf(ProcessingRackNode(UUID.randomUUID().toString(), name, RackNodeKind.GAIN, audio = AudioPrefs()))))

    @Test fun aComparisonBorrowsTheDeviceAndGivesItBackBeforeTheMusicGoesOn() {
        val file = temp.newFile("selection.wav")
        file.writeBytes(wavBytes(48_000, 2, 16, 48_000 * 5) { frame, _ -> if (frame / 100 % 2 == 0) 12_000 else -12_000 })
        val model = edt { ComparisonViewModel(container, player) { backend } }
        edt { model.start(ResolvedStream(desktopFileUri(file.path)), 0, preset("one"), preset("two"), blind = false) }
        eventually(20_000) { model.state.value.active || model.state.value.error != null }
        assertNull(model.state.value.error)
        assertEquals(listOf("toggle", "share true, 0 open"), asked.toList())
        eventually(20_000) { fake.last.heardFrames() > 4_800 }
        edt { model.stop() }
        eventually(20_000) { asked.size == 4 }
        assertEquals(listOf("share false, 0 open", "toggle"), asked.takeLast(2))
        edt { model.stop() }
        assertEquals(4, asked.size)
    }
}
