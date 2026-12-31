package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.aurora.music.data.ReverbPrefs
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

    @Test fun theReverbRingsOutBeforeAnotherFormatButNotBetweenTracksOfTheSameOne() {
        val values = IntArray(9_600) { if (it / 2 % 100 < 50) 4_000_000 else -4_000_000 }
        fun framesBefore(next: Format): Int {
            val output = Output()
            val sink = sink(output, PrecisionBlockProcessor().apply { reverbSettings = ReverbPrefs(enabled = true, mix = .5f, decaySec = 4f) })
            sink.configure(format(2), 0, null)
            feed(sink, values)
            // the direct usb driver hands over every track like this
            sink.handleDiscontinuity()
            sink.configure(next, 0, null)
            feed(sink, values)
            return output.framesBefore.also { sink.reset() }
        }
        assertEquals(4_800, framesBefore(format(2)))
        assertTrue(framesBefore(format(2).buildUpon().setSampleRate(96_000).build()) > 4_800 + 48_000)
        assertTrue(framesBefore(format(1)) > 4_800 + 48_000)
    }

    @Test fun theLimiterLeavesNoGapBetweenTracks() {
        val output = Output()
        val sink = sink(output, limited())
        fun tone(from: Int) = IntArray(5_001 * 2) { (4_000_000 * kotlin.math.sin((from + it / 2) * .02)).toInt() }
        sink.configure(format(2), 0, null)
        feed(sink, tone(0))
        sink.configure(format(2), 0, null)
        feed(sink, tone(5_001))
        val until = System.nanoTime() + 60_000_000_000L
        while (!sink.isEnded) { sink.playToEndOfStream(); assertTrue(System.nanoTime() < until) }
        assertEquals("the first track keeps its length", 5_001, output.framesBefore)
        val second = output.floats()
        assertEquals(5_001 * 2, second.size)
        tone(5_001).forEachIndexed { i, value -> assertEquals("$i", value / 8_388_608f, second[i], 1e-6f) }
        sink.reset()
    }

    private fun limited() = PrecisionBlockProcessor().apply { update(DspParams(limiterEnabled = true, limiterCeilingDb = -1f)); enabled = true }

    private fun sink(output: Output, processor: PrecisionBlockProcessor) = PrecisionAudioSink(output.sink, processor, PcmLevelMeter())

    private fun format(channels: Int) = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(48_000)
        .setChannelCount(channels).setPcmEncoding(C.ENCODING_PCM_24BIT).build()

    private fun play(sink: PrecisionAudioSink, format: Format, values: IntArray) {
        sink.configure(format, 0, null)
        feed(sink, values)
        var calls = 0
        while (!sink.isEnded) { sink.playToEndOfStream(); assertTrue(calls++ < 1_000) }
    }

    private fun feed(sink: PrecisionAudioSink, values: IntArray) {
        val input = ByteBuffer.allocateDirect(values.size * 3).apply {
            values.forEach { put(it.toByte()); put((it shr 8).toByte()); put((it shr 16).toByte()) }
            flip()
        }
        val until = System.nanoTime() + 60_000_000_000L
        while (!sink.handleBuffer(input, 0, 1)) assertTrue(System.nanoTime() < until)
    }

    private class Output {
        var format: Format? = null
        var framesBefore = 0
        private val bytes = ByteArrayOutputStream()
        private var ended = false

        fun floats(): FloatArray = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { b -> FloatArray(b.remaining()).also(b::get) }

        val sink = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            when (method.name) {
                "configure" -> { format = args[0] as Format; framesBefore = bytes.size() / 8; bytes.reset(); ended = false; null }
                "handleBuffer" -> { val buffer = args[0] as ByteBuffer; bytes.write(ByteArray(buffer.remaining()).also(buffer::get)); true }
                "playToEndOfStream" -> { ended = true; null }
                "isEnded" -> ended
                "hasPendingData", "getSkipSilenceEnabled" -> false
                else -> null
            }
        } as AudioSink
    }
}
