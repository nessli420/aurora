package com.aurora.music.ui.settings.audio

import com.aurora.music.R
import com.aurora.music.data.SignalPath
import com.aurora.music.data.SignalStage
import com.aurora.music.localization.appString
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.measure.LeftOut
import com.aurora.music.playback.measure.Measured
import com.aurora.music.playback.measure.SoundChange
import com.aurora.music.playback.measure.SoundExact
import com.aurora.music.playback.measure.SoundGain
import com.aurora.music.playback.measure.SoundNoise
import com.aurora.music.playback.measure.SoundPeak
import com.aurora.music.playback.measure.SoundResponse
import com.aurora.music.playback.measure.SoundTestResult
import com.aurora.music.playback.measure.SoundTestSetup
import com.aurora.music.playback.measure.SoundTone
import com.aurora.music.ui.diagnostics.SoundTestMood
import com.aurora.music.ui.diagnostics.asText
import com.aurora.music.ui.diagnostics.remark
import com.aurora.music.ui.diagnostics.rows
import com.aurora.music.ui.diagnostics.verdicts
import com.aurora.music.ui.screens.settings.testVolume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class SoundTestTextTest {
    private fun result(off: Double = 0.0, peak: Double = -.1, full: Double? = peak, level: Double = -1.0, residue: Double = -150.0, distortion: Double? = residue, noise: SoundNoise = SoundNoise(-180.0, -180.0), exact: SoundExact = SoundExact(true, emptyList()),
        missing: LeftOut? = null, load: Double = .02): SoundTestResult {
        fun <T> number(value: T): Measured<T> = missing?.let { Measured.Missing(it) } ?: Measured.Value(value)
        val curve = doubleArrayOf(off, 0.0, 0.0)
        return SoundTestResult(SoundTestSetup(DspChainSettings(), 44_100), number(SoundResponse(doubleArrayOf(20.0, 1_000.0, 20_000.0), curve, curve)), number(SoundGain(0.0, 0.0)),
            number(SoundTone(level, residue, distortion)), number(SoundTone(-20.0, residue, distortion)), Measured.Value(noise), Measured.Value(SoundPeak(peak, full)), Measured.Missing(LeftOut.SAME_RATE),
            Measured.Value(exact), 0.0, load, 1.0)
    }
    private fun SoundTestResult.says(id: Int, vararg args: Any) = verdicts().any { it.text == appString(id, *args) }
    private fun db(value: Double) = String.format(Locale.getDefault(), "%.1f dB", value)

    @Test fun aClaimIsNeverBetterThanItsNumber() {
        assertTrue(result().says(R.string.sound_test_flat, db(.1)))
        assertTrue(result(off = .11).says(R.string.sound_test_flat, db(.2)))
        assertTrue(result(off = -1.2).says(R.string.sound_test_shaped, db(-1.2), db(0.0)))
        assertTrue(result(peak = .02).says(R.string.sound_test_peak_over, db(.1)))
        assertFalse(result(peak = .02).says(R.string.sound_test_peak_fits)); assertTrue(result(peak = 0.0).says(R.string.sound_test_peak_fits))
        assertTrue(result(residue = -109.9).says(R.string.sound_test_tone_low, db(-109.9))); assertTrue(result(residue = -69.9).says(R.string.sound_test_tone_heard, db(-69.9)))
        assertTrue(result(noise = SoundNoise(-96.8, -97.0)).says(R.string.sound_test_noise_heard, db(-96.8)))
        assertTrue(result().says(R.string.sound_test_noise_none))
        val changed = result(exact = SoundExact(false, listOf(SoundChange.VOLUME)))
        assertFalse(changed.says(R.string.sound_test_exact_yes))
        assertEquals(listOf(appString(R.string.sound_test_change_volume)), changed.verdicts().first().details)
    }

    @Test fun theSentenceAboutClippingNamesTheVolumeItIsTrueFor() {
        assertTrue(result(peak = -3.1, full = 2.9).says(R.string.sound_test_peak_full, db(2.9)))
        assertTrue(result(peak = -3.1, full = null).says(R.string.sound_test_peak_now))
        assertTrue(result(peak = .5, full = null).says(R.string.sound_test_peak_over, db(.5)))
        assertTrue(result(peak = -6.1, full = -.1).says(R.string.sound_test_peak_fits))
    }

    @Test fun distortionIsNeitherNoiseNorHiddenByFloats() {
        assertTrue(result(residue = -32.8, distortion = null).says(R.string.sound_test_tone_none))
        assertTrue(result(residue = -60.0, distortion = -90.0).says(R.string.sound_test_tone_low, db(-90.0)))
        // the next stage clips what is above full scale, so a clean float is no good news
        val hot = result(level = 5.0, residue = -153.0, peak = 5.9)
        assertFalse(hot.says(R.string.sound_test_tone_far, db(-153.0)))
        assertEquals(1, hot.verdicts().count { it.mood == SoundTestMood.BAD })
        assertTrue(result(level = 1.0, residue = -20.0).says(R.string.sound_test_tone_heard, db(-20.0)))
    }

    @Test fun aFormatNobodyKnowsIsNotCalledSilence() {
        val setup = result().setup
        assertEquals(null, setup.remark())
        assertEquals(appString(R.string.sound_test_assumed), setup.copy(assumed = true).remark())
        assertEquals(appString(R.string.sound_test_unknown), setup.copy(unknown = true).remark())
        assertEquals(appString(R.string.sound_test_bypassed), setup.copy(bypassed = true, assumed = true).remark())
    }

    @Test fun onlyAnExclusiveOutputIsCalibrated() {
        val exclusive = SignalPath(active = true, output = "WASAPI exclusive")
        val (software, listening) = testVolume(exclusive, .1, 115.0)
        assertEquals(.1, software, 0.0); assertEquals(.1, listening.gain, 0.0); assertEquals(95.0, listening.fullScaleDb, 1e-9)
        assertTrue(testVolume(exclusive.copy(output = "WASAPI shared"), .1, 115.0).second.fullScaleDb.isNaN())
        assertTrue(testVolume(exclusive, .1, null).second.fullScaleDb.isNaN() && testVolume(exclusive, 0.0, 115.0).second.fullScaleDb.isNaN())
        // the dac turns itself down, so the engine hands on the level of full samples
        val (samples, dac) = testVolume(exclusive.copy(device = SignalStage("Device", "Selected output · DAC hardware volume -20.0 dB")), .1, 115.0)
        assertEquals(1.0, samples, 0.0); assertEquals(115.0, dac.fullScaleDb, 1e-9); assertEquals(.1, dac.gain, 0.0)
    }

    @Test fun whatIsMissingClaimsNothingAndSaysWhyOnce() {
        val result = result(missing = LeftOut.FOLLOWS_LEVEL)
        assertFalse(result.says(R.string.sound_test_flat, db(.1)))
        val rows = result.rows()
        val why = rows.single { it.reason == appString(R.string.sound_test_why_level) }
        assertEquals(listOf(appString(R.string.text_response_6e617e), appString(R.string.sound_test_gain), appString(R.string.sound_test_tone, db(-1.0)), appString(R.string.sound_test_tone, db(-20.0))), why.labels)
        assertTrue(rows.filter { it !== why }.all { it.value != null || it.reason == appString(R.string.sound_test_why_same_rate) })
        val text = result.asText()
        assertTrue(appString(R.string.sound_test_why_level) in text && appString(R.string.sound_test_scope) in text)
    }
}
