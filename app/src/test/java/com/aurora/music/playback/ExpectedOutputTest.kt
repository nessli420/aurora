package com.aurora.music.playback

import android.media.AudioDeviceInfo
import com.aurora.music.playback.engine.OutputRateDecision
import com.aurora.music.playback.engine.OutputRateMode
import com.aurora.music.playback.engine.OutputRateNegotiator
import com.aurora.music.playback.engine.OutputRatePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpectedOutputTest {
    @Test fun headphonesComeBeforeTheSpeaker() {
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        assertEquals(AudioDeviceInfo.TYPE_USB_DEVICE, ExpectedOutput.likely(listOf(speaker, AudioDeviceInfo.TYPE_TELEPHONY, AudioDeviceInfo.TYPE_USB_DEVICE)))
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, ExpectedOutput.likely(listOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, speaker)))
        assertEquals(speaker, ExpectedOutput.likely(listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, speaker)))
        assertNull(ExpectedOutput.likely(listOf(AudioDeviceInfo.TYPE_TELEPHONY)))
    }

    @Test fun aRateNoTrackTakesBecomesTheHighestOfItsFamily() {
        fun rate(source: Int) = ExpectedOutput.trackRate(OutputRateDecision(source))
        assertEquals(listOf(192_000, 192_000, 176_400, 176_400), listOf(384_000, 768_000, 352_800, 705_600).map { rate(it).sampleRate })
        assertTrue(listOf(384_000, 705_600).all { rate(it).fallbackReason != null })
        for (source in listOf(44_100, 176_400, 192_000)) assertEquals(OutputRateDecision(source), rate(source))
    }

    @Test fun anEmptyListTakesAnyRateATrackCanHave() {
        val fixed = OutputRatePolicy(mode = OutputRateMode.FIXED, fixedRate = 96_000)
        assertEquals(96_000, OutputRateNegotiator.choose(44_100, fixed, ExpectedOutput.rates(intArrayOf())).sampleRate)
        assertEquals(44_100, OutputRateNegotiator.choose(44_100, fixed, ExpectedOutput.rates(null)).sampleRate)
        assertTrue(ExpectedOutput.rates(intArrayOf()).all { it <= ExpectedOutput.MAX_TRACK_RATE })
        assertEquals(listOf(48_000, 192_000), ExpectedOutput.rates(intArrayOf(48_000, 192_000, 384_000)).toList())
    }
}
