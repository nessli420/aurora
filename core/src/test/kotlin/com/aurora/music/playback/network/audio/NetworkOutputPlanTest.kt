package com.aurora.music.playback.network.audio

import com.aurora.music.playback.engine.DitherChoice
import com.aurora.music.playback.engine.OutputDitherMode
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.network.PcmForm
import org.junit.Assert.*
import org.junit.Test

class NetworkOutputPlanTest {
    private val cd = PcmForm(44_100, 16, "audio/wav")
    private val deep = PcmForm(44_100, 24, "audio/wav")
    private fun plan(form: PcmForm, bits: Int, processed: Boolean = false, rate: Int = 44_100, channels: Int = 2, choice: DitherChoice = DitherChoice.AUTOMATIC) =
        NetworkOutputPlan(rate, bits, channels, processed, form, OutputRatePolicy(dither = choice))

    @Test fun samplesThatFitGoOutAsTheyAre() {
        for (plan in listOf(plan(cd, 16), plan(cd, 8), plan(deep, 24), plan(deep, 16), plan(cd, 16, choice = DitherChoice.NOISE_SHAPED))) {
            assertEquals(OutputDitherMode.OFF, plan.dither)
            assertFalse(plan.changed)
            assertEquals("", plan.summary)
        }
        assertTrue("mono becomes stereo", plan(cd, 16, channels = 1).changed)
    }

    @Test fun whateverIsRoundedTo16BitsGetsTheChosenDither() {
        for (rounded in listOf(plan(cd, 24), plan(cd, 0), plan(cd, 16, processed = true), plan(cd, 16, rate = 48_000))) {
            assertEquals(OutputDitherMode.TPDF, rounded.dither)
            assertTrue(rounded.changed)
            assertTrue(rounded.summary, rounded.summary.endsWith(" → TPDF dither"))
        }
        assertEquals("automatic leaves 24 bits alone", OutputDitherMode.OFF, plan(deep, 0, processed = true).dither)
        assertEquals(OutputDitherMode.TPDF, plan(deep, 0, choice = DitherChoice.TPDF).dither)
        assertEquals(OutputDitherMode.NOISE_SHAPED, plan(cd, 24, choice = DitherChoice.NOISE_SHAPED).dither)
        assertEquals(OutputDitherMode.OFF, plan(cd, 24, choice = DitherChoice.OFF).dither)
        assertTrue(plan(cd, 24, rate = 96_000).summary.startsWith(" → 96000 to 44100 Hz ("))
    }

    @Test fun onlyAnUntouchedFileOf16BitsIsWorthNoMore() {
        assertEquals(16, NetworkOutputPlan.bits(16, processed = false))
        assertEquals(16, NetworkOutputPlan.bits(8, processed = false))
        for (bits in listOf(0, 24, 32)) assertEquals(24, NetworkOutputPlan.bits(bits, processed = false))
        assertEquals(24, NetworkOutputPlan.bits(16, processed = true))
    }
}
