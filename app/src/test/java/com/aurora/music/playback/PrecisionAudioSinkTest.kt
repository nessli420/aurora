package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class PrecisionAudioSinkTest {
    @Test fun highResolutionMonoIsProcessedAndPlaysOnBothChannels() {
        val output = Output()
        val sink = sink(output, PrecisionBlockProcessor().apply { enabled = true; update(DspParams(preampDb = -6f, limiterEnabled = false)) })
        // more than one block, and not a multiple of it
        val values = IntArray(1_003) { it * 7_919 % 4_000_000 - 2_000_000 }
        play(sink, format(1), values)
        assertTrue(sink.precisionActive); assertNull(sink.fallbackReason)
        assertEquals(2, output.format?.channelCount)
        assertEquals(C.ENCODING_PCM_FLOAT, output.format?.pcmEncoding)
        val played = output.floats()
        assertEquals(values.size * 2, played.size)
        val gain = 10.0.pow(-6.0 / 20)
        for (i in values.indices) for (channel in 0..1) assertEquals(values[i] / 8_388_608.0 * gain, played[i * 2 + channel].toDouble(), 1e-6)
        sink.reset()
    }

    @Test fun stereoStaysAsItIsAndSurroundKeepsTheOldPath() {
        val output = Output()
        val sink = sink(output, PrecisionBlockProcessor())
        val values = IntArray(514) { if (it % 2 == 0) 1_000 * it else -500 * it }
        play(sink, format(2), values)
        assertTrue(sink.precisionActive)
        output.floats().forEachIndexed { i, sample -> assertEquals((values[i] / 8_388_608.0).toFloat(), sample, 0f) }
        sink.reset()
        play(sink, format(6), IntArray(600) { it * 256 })
        assertFalse(sink.precisionActive); assertNotNull(sink.fallbackReason)
        assertEquals(6, output.format?.channelCount)
        assertEquals(C.ENCODING_PCM_16BIT, output.format?.pcmEncoding)
        sink.reset()
    }

    private fun sink(output: Output, processor: PrecisionBlockProcessor) = PrecisionAudioSink(output.sink, processor, PcmLevelMeter())

    private fun format(channels: Int) = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(48_000)
        .setChannelCount(channels).setPcmEncoding(C.ENCODING_PCM_24BIT).build()

    private fun play(sink: PrecisionAudioSink, format: Format, values: IntArray) {
        sink.configure(format, 0, null)
        val input = ByteBuffer.allocateDirect(values.size * 3).apply {
            values.forEach { put(it.toByte()); put((it shr 8).toByte()); put((it shr 16).toByte()) }
            flip()
        }
        var calls = 0
        while (!sink.handleBuffer(input, 0, 1)) assertTrue(calls++ < 1_000)
        while (!sink.isEnded) { sink.playToEndOfStream(); assertTrue(calls++ < 1_000) }
    }

    private class Output {
        var format: Format? = null
        private val bytes = ByteArrayOutputStream()
        private var ended = false

        fun floats(): FloatArray = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { b -> FloatArray(b.remaining()).also(b::get) }

        val sink = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            when (method.name) {
                "configure" -> { format = args[0] as Format; bytes.reset(); ended = false; null }
                "handleBuffer" -> { val buffer = args[0] as ByteBuffer; bytes.write(ByteArray(buffer.remaining()).also(buffer::get)); true }
                "playToEndOfStream" -> { ended = true; null }
                "isEnded" -> ended
                "hasPendingData", "getSkipSilenceEnabled" -> false
                else -> null
            }
        } as AudioSink
    }
}
