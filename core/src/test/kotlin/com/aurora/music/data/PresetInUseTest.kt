package com.aurora.music.data

import com.aurora.music.playback.engine.SamplePrecision
import com.aurora.music.data.ir.ImpulseLibraryEntry
import com.aurora.music.data.ir.ImpulseMetadata
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class PresetInUseTest {
    private fun id(name: String) = UUID.nameUUIDFromBytes(name.toByteArray()).toString()
    private val audio = AudioPrefs(dspMode = DspMode.CUSTOM, dspPreampDb = -3f, replayGain = 1)
    private val playback = PlaybackPrefs(crossfadeSec = 4)
    private val preset = ProcessingPreset(id = id("a"), name = "Evening", createdAtMs = 1, audio = audio, playback = ProcessingPlaybackPrefs.from(playback), rack = ProcessingRack())
    private fun find(presets: List<ProcessingPreset>, audio: AudioPrefs = this.audio, playback: PlaybackPrefs = this.playback, rack: ProcessingRack = ProcessingRack(),
        impulses: List<ImpulseLibraryEntry> = emptyList()) = PresetInUse.find(presets, audio, playback, rack, impulses).map { it.name }
    private fun response(name: String) = ImpulseLibraryEntry(id(name), "Hall", "Hall.wav", "/$name.wav", "ab".repeat(32), ImpulseMetadata(48_000, 2, 64, SamplePrecision.PCM_SIGNED_16, 16, 0.5), 1)

    @Test fun everyPresetWithTheSoundOfNowIsFound() = assertEquals(listOf("Evening", "Copy"), find(listOf(preset, preset.copy(id = id("b"), name = "Copy"), preset.copy(id = id("c"), name = "Other", audio = AudioPrefs()))))

    @Test fun oneChangeIsAnotherSound() {
        assertEquals(emptyList<String>(), find(listOf(preset), audio.copy(dspPreampDb = -2f)))
        assertEquals(emptyList<String>(), find(listOf(preset), playback = playback.copy(crossfadeSec = 0)))
        assertEquals(emptyList<String>(), find(listOf(preset), rack = ProcessingRack(enabled = true)))
    }

    @Test fun aRackThatIsOffChangesNothing() = assertEquals(listOf("Evening"), find(listOf(preset), rack = ProcessingRack(name = "Desk", nodes = listOf(ProcessingRackNode(id("s"), "Gain", RackNodeKind.GAIN)))))

    @Test fun copiesOfOneResponseAreTheSameSound() {
        val stage = ProcessingRackNode(id("s"), "Room", RackNodeKind.CONVOLUTION, impulseId = id("saved"))
        val rack = ProcessingRack(enabled = true, name = "Desk", nodes = listOf(stage))
        val saved = preset.copy(rack = rack, rackImpulseAssets = listOf(response("saved")))
        assertEquals(listOf("Evening"), find(listOf(saved), rack = rack.copy(name = "Later", nodes = listOf(stage.copy(impulseId = id("active")))), impulses = listOf(response("active"))))
        assertEquals(emptyList<String>(), find(listOf(saved), rack = rack.copy(nodes = listOf(stage.copy(wet = 0.4f))), impulses = listOf(response("active"))))
    }
}
