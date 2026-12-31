package com.aurora.music.playback

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.playback.chain.applyDsp
import com.aurora.music.playback.chain.dspParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import com.aurora.music.playback.loudness.GainPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PlaybackProcessingTest {
    private val calls = mutableListOf<String>()
    private val processing = PlaybackProcessing(CoroutineScope(Dispatchers.Unconfined), { calls += "pushMix" }, { calls += "refresh" })

    @Test fun applyConfiguresEveryChainLikeTheSharedDspMapping() {
        val precision = PrecisionBlockProcessor().also { processing.addPrecision(it) }
        val compatibility = PrecisionBlockProcessor().also { processing.addCompatibility(it) }
        val cases = listOf(AudioPrefs(dspMode = DspMode.CUSTOM, dspConvEnabled = true) to false,
            AudioPrefs(dspMode = DspMode.OFF) to false, AudioPrefs(dspMode = DspMode.OFF) to true)
        for ((prefs, mono) in cases) {
            processing.lastAudioPrefs = prefs
            processing.monoAudioPref = mono
            processing.apply()
            val reference = PrecisionBlockProcessor().apply {
                applyDsp(prefs.dspParams(mono), prefs.dspMode, mono, prefs.dspConvEnabled, prefs.dspConvMakeupDb)
            }
            for (chain in listOf(precision, compatibility)) {
                assertEquals("mode ${prefs.dspMode} mono $mono", reference.enabled, chain.enabled)
                assertEquals("mode ${prefs.dspMode} mono $mono", reference.convolutionEnabled, chain.convolutionEnabled)
            }
        }
    }

    @Test fun applyPushesTheMixBeforeRefreshingAndNeedsSettings() {
        processing.apply()
        assertEquals(emptyList<String>(), calls)
        processing.lastAudioPrefs = AudioPrefs(dspMode = DspMode.OFF)
        processing.apply()
        assertEquals(listOf("pushMix", "refresh"), calls)
    }

    @Test fun everyChainHearsBothScalesOfTheVolume() {
        val chains = listOf(PrecisionBlockProcessor().also { processing.addPrecision(it) }, PrecisionBlockProcessor().also { processing.addCompatibility(it) })
        processing.setRelativeVolume(.056, .5)
        for (chain in chains) { assertEquals(.056, chain.relativeVolume, 0.0); assertEquals(.5, chain.volumeFraction, 0.0) }
    }

    @Test fun aMixHearsTheReverbAndEveryChangeToIt() {
        val hall = ReverbPrefs(enabled = true, mix = 0.4f)
        processing.setReverb(hall)
        assertEquals(listOf("pushMix"), calls)
        assertEquals(hall, processing.mixAudioConfig(1.0, GainPolicy(), 0).reverb)
    }

    @Test fun mixConfigPassesValuesThroughAndOnlyCarriesAnEnabledCustomRack() {
        val prefs = AudioPrefs(dspMode = DspMode.CUSTOM)
        val rack = ProcessingRack.legacy(prefs).copy(enabled = true)
        processing.lastAudioPrefs = prefs
        processing.lastRack = rack
        val config = processing.mixAudioConfig(0.25, replayGain = GainPolicy(2), audioSessionId = 7, volumeFraction = 0.7, fullScaleDb = 90.0)
        assertEquals(0.25, config.relativeVolume, 0.0)
        assertEquals(0.7, config.volumeFraction, 0.0)
        assertEquals(90.0, config.fullScaleDb, 0.0)
        assertEquals(GainPolicy(2), config.replayGain)
        assertEquals(7, config.audioSessionId)
        assertSame(rack, config.rack)
        processing.lastAudioPrefs = prefs.copy(dspMode = DspMode.OFF)
        assertNull(processing.mixAudioConfig(1.0, GainPolicy(), 0).rack)
        processing.lastAudioPrefs = prefs
        processing.lastRack = rack.copy(enabled = false)
        assertNull(processing.mixAudioConfig(1.0, GainPolicy(), 0).rack)
    }
}
