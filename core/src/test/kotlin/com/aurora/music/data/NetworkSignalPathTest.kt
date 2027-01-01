package com.aurora.music.data

import com.aurora.music.playback.network.SharedAudio
import org.junit.Assert.*
import org.junit.Test

class NetworkSignalPathTest {
    private fun path(audio: SharedAudio?, changed: Boolean = false, sourceRate: Int = 0, kind: String = "DLNA", next: Boolean = false) =
        networkSignalPath(NetworkPathFacts(kind, "Living room", active = true, audio = audio, changed = changed, sourceRate = sourceRate, takesNext = next))

    @Test fun anOriginalFileIsCalledOneWithItsOwnFormat() {
        val path = path(SharedAudio("audio/flac", 96_000, 24, 2, original = true))
        assertEquals("The original FLAC file is sent without any change.", path.note)
        assertEquals(SignalFormat(96_000, 24, 2, "FLAC"), path.outputStage.format)
        assertEquals("what the speaker makes of it isn't known", Preservation.UNKNOWN, path.preservation)
        assertEquals("Bypassed on sender", path.resampling.detail)
        val lossy = path(SharedAudio("audio/mpeg", 44_100, 0, 2, original = true))
        assertNull(lossy.outputStage.format!!.bitDepth)
    }

    @Test fun samplesMadeHereNameTheirRealRateAndDepth() {
        val processed = path(SharedAudio("audio/wav", 44_100, 24, 2), changed = true, sourceRate = 44_100)
        assertEquals(Preservation.MODIFIED, processed.preservation)
        assertEquals(SignalFormat(44_100, 24, 2, "PCM"), processed.outputStage.format)
        assertEquals("WAV · 44100 Hz · 24-bit · stereo", processed.outputStage.detail)
        assertFalse("nothing is converted", "conversion" in processed.resampling.detail)
        val slower = path(SharedAudio("audio/L16", 48_000, 16, 2), changed = true, sourceRate = 96_000)
        assertEquals("Bandlimited conversion from 96000 Hz to 48000 Hz", slower.resampling.detail)
        assertEquals("LPCM · 48000 Hz · 16-bit · stereo", slower.outputStage.detail)
        val same = path(SharedAudio("audio/wav", 44_100, 16, 2), sourceRate = 44_100)
        assertEquals(Preservation.UNKNOWN, same.preservation)
        assertTrue(same.note, "unchanged" in same.note)
    }

    @Test fun nothingIsClaimedBeforeTheSongIsReadyOrAboutGapsThatMayCome() {
        val waiting = path(null)
        assertEquals("The song is still being prepared.", waiting.note)
        assertNull(waiting.outputStage.format)
        assertTrue("gap between them is likely" in waiting.latency.detail)
        assertTrue("ahead of time" in path(null, next = true).latency.detail)
        val aurora = path(SharedAudio("audio/flac", 44_100, 16, 2, original = true), kind = "Aurora")
        assertEquals("Receiver owns DSP and audio output.", aurora.note)
        assertEquals("before it has a file of its own to tell of", "Original audio file; receiver output unmeasured", path(null, kind = "Aurora").outputStage.detail)
        val part = path(SharedAudio("audio/wav", 48_000, 16, 2), kind = "Aurora")
        assertEquals("WAV · 48000 Hz · 16-bit · stereo", part.outputStage.detail)
        assertEquals("Private source decoded on this device", part.source.detail)
    }
}
