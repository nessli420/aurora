package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackNodeKind
import com.aurora.music.data.RackUtility
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.AudioStreamFormat
import com.aurora.music.playback.engine.ChannelLayout
import com.aurora.music.playback.engine.OutputRateMode
import com.aurora.music.playback.engine.OutputRatePolicy
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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

    @Test fun aDelayThatComesInDuringASongHoldsThePositionUntilTheSoundIsThere() {
        val late = ProcessingRack(enabled = true, nodes = listOf(ProcessingRackNode(java.util.UUID(0, 1).toString(), "Delay",
            RackNodeKind.ALIGNMENT_DELAY, utility = RackUtility(delayMs = 100.0))))
        for (floats in listOf(true, false)) {
            val output = Output()
            val precise = PrecisionBlockProcessor(); val compatible = PrecisionBlockProcessor()
            val sink = PrecisionAudioSink(output.sink, precise, PcmLevelMeter(), floatOutput = floats, compatibility = compatible)
            sink.configure(format(2), 0, null)
            // the delegate runs this one itself
            if (!floats) compatible.configure(48_000)
            fun play() {
                feed(sink, IntArray(9_600))
                val block = AudioBlock(AudioStreamFormat(48_000, ChannelLayout.STEREO), 256).apply { begin(256) }
                if (!floats) repeat(20) { while (!compatible.queueInput(block)) compatible.getOutput(); while (compatible.getOutput() != null) Unit }
            }
            fun at(us: Long): Long { output.positionUs = us; return sink.getCurrentPositionUs(false) }
            assertEquals(AudioSink.CURRENT_POSITION_NOT_SET, at(AudioSink.CURRENT_POSITION_NOT_SET))
            play()
            assertEquals(1_000_000L, at(1_000_000))
            val engine = if (floats) precise else compatible
            engine.updateRack(late)
            val until = System.nanoTime() + 10_000_000_000L
            while (engine.preparationState == ConvolutionPreparationState.PREPARING) { check(System.nanoTime() < until); Thread.sleep(1) }
            play()
            assertEquals(4_800, engine.outputDelayFrames)
            assertEquals(1_000_000L, at(1_000_000))
            assertEquals(1_000_000L, at(1_060_000))
            assertEquals(1_000_000L, at(1_100_000))
            assertEquals(1_050_000L, at(1_150_000))
            sink.flush()
            // the delegate flushes its own engine
            compatible.flush()
            assertEquals("a graph that starts with the song adds nothing", 2_000_000L, at(2_000_000))
            sink.reset(); compatible.reset()
        }
    }

    @Test fun theChosen16BitPathIsDitheredWhereSamplesAreShortened() {
        val output = Output()
        val policy = OutputRatePolicy()
        val sink = PrecisionAudioSink(output.sink, PrecisionBlockProcessor(), PcmLevelMeter(), { policy }, floatOutput = false)
        // half way between two steps of 16 bits
        play(sink, format(2), IntArray(8_000) { 1_000 * 256 + 128 })
        assertFalse(sink.precisionActive); assertNull(sink.fallbackReason)
        assertEquals(C.ENCODING_PCM_16BIT, output.format?.pcmEncoding)
        val played = output.shorts()
        assertEquals(8_000, played.size)
        assertTrue(played.toSet().size > 1)
        assertEquals(1_000.5, played.average(), .05)
        // 16 bits that only travel in more stay as they are
        val exact = IntArray(2_000) { (it - 1_000) * 256 }
        play(sink, format(2), exact)
        assertEquals(exact.map { it / 256 }, output.shorts().map { it.toInt() })
        sink.reset()
    }

    @Test fun aRefusedFloatTrackIsReplacedWithoutLosingASample() {
        val output = Output().apply { refuseFloat = true }
        val sink = sink(output, PrecisionBlockProcessor())
        val values = IntArray(5_000) { (it - 2_500) * 256 }
        play(sink, format(2), values)
        assertFalse(sink.precisionActive); assertNotNull(sink.fallbackReason)
        assertEquals(C.ENCODING_PCM_16BIT, output.format?.pcmEncoding)
        assertEquals(values.map { it / 256 }, output.shorts().map { it.toInt() })
        // not asked again with every song
        sink.configure(format(2).buildUpon().setSampleRate(96_000).build(), 0, null)
        feed(sink, values)
        assertEquals(1, output.refused)
        sink.reset()
    }

    @Test fun aFixedRateHoldsForTheFirstStreamAndFollowsTheOutput() {
        val output = Output()
        var rates = ExpectedOutput.rates(intArrayOf())
        val policy = OutputRatePolicy(mode = OutputRateMode.FIXED, fixedRate = 96_000)
        val sink = PrecisionAudioSink(output.sink, PrecisionBlockProcessor(), PcmLevelMeter(), { policy }, { rates })
        sink.configure(format(2), 0, null)
        assertEquals(96_000, output.format?.sampleRate)
        feed(sink, IntArray(4_800))
        rates = intArrayOf(48_000)
        feed(sink, IntArray(4_800))
        assertEquals("only once told", 96_000, output.format?.sampleRate)
        sink.renegotiate()
        feed(sink, IntArray(4_800))
        assertEquals(48_000, output.format?.sampleRate)
        assertNotNull(sink.rateFallbackReason)
        sink.reset()
    }

    @Test fun aSongAboveWhatAndroidTakesIsConvertedOrRefusedButNeverEndsTheApp() {
        for ((rate, wanted) in listOf(352_800 to 176_400, 384_000 to 192_000, 705_600 to 176_400, 768_000 to 192_000)) {
            val output = Output().apply { highest = 192_000 }
            val high = format(2).buildUpon().setSampleRate(rate).build()
            val sink = sink(output, PrecisionBlockProcessor())
            play(sink, high, IntArray(rate / 50 * 2) { 1_000_000 })
            assertEquals(wanted, output.format?.sampleRate)
            assertTrue(sink.precisionActive); assertNotNull(sink.rateFallbackReason)
            assertEquals(wanted / 50.0, output.floats().size / 2.0, 1.0)
            sink.reset()
            val short = PrecisionAudioSink(output.sink, PrecisionBlockProcessor(), PcmLevelMeter(), floatOutput = false)
            assertThrows(AudioSink.ConfigurationException::class.java) { short.configure(high, 0, null) }
            short.reset()
        }
    }

    @Test fun paddingAndSkippedSilenceStayOnTheFloatPath() {
        val output = Output()
        val sink = sink(output, PrecisionBlockProcessor())
        sink.setSkipSilenceEnabled(true)
        play(sink, format(2).buildUpon().setEncoderDelay(576).setEncoderPadding(100).build(), IntArray(2_000))
        assertTrue(sink.precisionActive); assertNull(sink.fallbackReason)
        assertEquals("the sink in front has trimmed already", 0, output.format?.encoderDelay)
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
        var refuseFloat = false
        var highest = Int.MAX_VALUE
        var refused = 0
        var positionUs = 0L
        private val bytes = ByteArrayOutputStream()
        private var ended = false

        fun floats(): FloatArray = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { b -> FloatArray(b.remaining()).also(b::get) }

        fun shorts(): ShortArray = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { b -> ShortArray(b.remaining()).also(b::get) }

        val sink = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            when (method.name) {
                "configure" -> { format = args[0] as Format; check(format!!.sampleRate <= highest); framesBefore = bytes.size() / 8; bytes.reset(); ended = false; null }
                "handleBuffer" -> {
                    val opened = checkNotNull(format)
                    if (refuseFloat && opened.pcmEncoding == C.ENCODING_PCM_FLOAT) {
                        refused++
                        throw AudioSink.InitializationException(0, 48_000, 12, 4_096, opened, false, null)
                    }
                    val buffer = args[0] as ByteBuffer; bytes.write(ByteArray(buffer.remaining()).also(buffer::get)); true
                }
                "playToEndOfStream" -> { ended = true; null }
                "isEnded" -> ended
                "getCurrentPositionUs" -> positionUs
                "hasPendingData", "getSkipSilenceEnabled" -> false
                else -> null
            }
        } as AudioSink
    }
}
