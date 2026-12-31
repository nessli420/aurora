package com.aurora.music.playback

import android.media.AudioDeviceInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import com.aurora.music.data.SignalFormat
import com.aurora.music.data.UsbFallbackPolicy
import com.aurora.music.playback.engine.DitherChoice
import com.aurora.music.playback.engine.OutputRatePolicy
import com.google.common.collect.ImmutableList
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAudioOutputTest {
    @Test fun pcmFormatNamesIntegerAndFloatPcm() {
        assertEquals(SignalFormat(rateHz = 44_100, bitDepth = 16, channels = 2, encoding = "integer PCM"),
            PlaybackAudioOutput.pcmFormat(44_100, C.ENCODING_PCM_16BIT, 2))
        assertEquals(SignalFormat(rateHz = 96_000, bitDepth = 32, channels = 2, encoding = "float PCM"),
            PlaybackAudioOutput.pcmFormat(96_000, C.ENCODING_PCM_FLOAT, 2))
        assertEquals(SignalFormat(rateHz = null, bitDepth = 24, channels = null, encoding = "integer PCM"),
            PlaybackAudioOutput.pcmFormat(0, C.ENCODING_PCM_24BIT, 0))
        assertEquals(SignalFormat(rateHz = 48_000, bitDepth = null, channels = 2, encoding = null),
            PlaybackAudioOutput.pcmFormat(48_000, C.ENCODING_AC3, 2))
    }

    @Test fun onlyDitherThatIsAddedIsNamed() {
        fun raw(encoding: Int, channels: Int = 2) = Format.Builder().setSampleRate(48_000).setChannelCount(channels).setPcmEncoding(encoding).build()
        val policy = OutputRatePolicy()
        for (encoding in listOf(C.ENCODING_PCM_8BIT, C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN)) {
            assertNull(PlaybackAudioOutput.pcm16Dither(policy, raw(encoding), changed = false))
            assertEquals("TPDF dither", PlaybackAudioOutput.pcm16Dither(policy, raw(encoding), changed = true))
        }
        assertEquals("TPDF dither", PlaybackAudioOutput.pcm16Dither(policy, raw(C.ENCODING_PCM_24BIT), changed = false))
        val shaped = OutputRatePolicy(dither = DitherChoice.NOISE_SHAPED)
        assertEquals("9th-order noise-shaped dither (hearing-weighted)", PlaybackAudioOutput.pcm16Dither(shaped, raw(C.ENCODING_PCM_24BIT), changed = false))
        assertEquals("TPDF dither", PlaybackAudioOutput.pcm16Dither(shaped, raw(C.ENCODING_PCM_24BIT, channels = 6), changed = false))
    }

    @Test fun monoFilesGoThroughTheChainLikeStereoOnes() {
        for (channels in 1..2) {
            val chain = PrecisionRackAudioProcessor().apply {
                engine.enabled = true
                engine.update(DspParams(preampDb = -6f, limiterEnabled = false))
            }
            val pipeline = AudioProcessingPipeline(ImmutableList.copyOf(PlaybackAudioOutput.processors(chain, LevelMeterAudioProcessor(PcmLevelMeter()))))
            assertEquals(AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT), pipeline.configure(AudioFormat(48_000, channels, C.ENCODING_PCM_16BIT)))
            pipeline.flush()
            val input = ByteBuffer.allocateDirect(1_000 * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
            repeat(1_000 * channels) { input.putShort(10_000) }
            input.flip()
            val played = ArrayList<Short>()
            fun drain() { while (true) { val output = pipeline.output; if (!output.hasRemaining()) return; output.order(ByteOrder.LITTLE_ENDIAN); while (output.hasRemaining()) played += output.short } }
            while (input.hasRemaining()) { pipeline.queueInput(input); drain() }
            pipeline.queueEndOfStream()
            repeat(100) { if (!pipeline.isEnded) drain() }
            assertTrue(pipeline.isEnded)
            assertEquals(2_000, played.size)
            // 6 dB down
            assertTrue(played.all { it.toInt() in 5_011..5_013 })
        }
    }

    @Test fun routeCategoryKeepsTheExistingLabels() {
        assertEquals("Bluetooth output (codec unknown)", PlaybackAudioOutput.routeCategory(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertEquals("Bluetooth output (codec unknown)", PlaybackAudioOutput.routeCategory(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertEquals("wired output", PlaybackAudioOutput.routeCategory(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertEquals("speaker", PlaybackAudioOutput.routeCategory(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals("USB audio device", PlaybackAudioOutput.routeCategory(AudioDeviceInfo.TYPE_USB_DEVICE))
        assertEquals("selected Android output", PlaybackAudioOutput.routeCategory(AudioDeviceInfo.TYPE_HDMI))
    }

    @Test fun exclusiveUsbReachesThePhoneOnlyWithItsFallbackAndNoDac() {
        fun plays(exclusive: Boolean, fallback: UsbFallbackPolicy, dac: Boolean) = PlaybackAudioOutput.playsThroughAndroid(exclusive, fallback) { dac }
        assertTrue(plays(exclusive = false, UsbFallbackPolicy.PAUSE, dac = true))
        assertTrue(plays(exclusive = true, UsbFallbackPolicy.ANDROID, dac = false))
        // an amplifier that is switched off wakes nobody
        assertFalse(plays(exclusive = true, UsbFallbackPolicy.ANDROID, dac = true))
        assertFalse(plays(exclusive = true, UsbFallbackPolicy.PAUSE, dac = false))
        assertFalse(plays(exclusive = true, UsbFallbackPolicy.PAUSE, dac = true))
    }

    @Test fun dsdGoesOutRawOnlyWhereADacTakesIt() {
        assertTrue(PlaybackAudioOutput.sendsRawDsd(fallsBack = true, dac = 7, failedOn = null))
        assertFalse("nothing plugged in", PlaybackAudioOutput.sendsRawDsd(fallsBack = true, dac = null, failedOn = null))
        assertFalse("refused by this one", PlaybackAudioOutput.sendsRawDsd(fallsBack = true, dac = 7, failedOn = 7))
        assertTrue("another one gets its chance", PlaybackAudioOutput.sendsRawDsd(fallsBack = true, dac = 8, failedOn = 7))
        assertTrue("strict stays strict", PlaybackAudioOutput.sendsRawDsd(fallsBack = false, dac = null, failedOn = 7))
    }

    @Test fun onlyUsbDeviceTypesCountAsUsb() {
        assertTrue(PlaybackAudioOutput.isUsb(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertTrue(PlaybackAudioOutput.isUsb(AudioDeviceInfo.TYPE_USB_DEVICE))
        assertTrue(PlaybackAudioOutput.isUsb(AudioDeviceInfo.TYPE_USB_ACCESSORY))
        assertFalse(PlaybackAudioOutput.isUsb(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertFalse(PlaybackAudioOutput.isUsb(AudioDeviceInfo.TYPE_WIRED_HEADSET))
    }
}
