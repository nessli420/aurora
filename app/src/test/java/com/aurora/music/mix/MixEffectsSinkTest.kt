package com.aurora.music.mix

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.aurora.music.playback.DspBand
import com.aurora.music.playback.DspParams
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class MixEffectsSinkTest {
    @Test fun theLimiterNeitherShiftsNorShortensATrackAndNothingIsRoundedTo16Bits() {
        for (frames in listOf(5_000, 256, 100, 1)) for (chunk in listOf(1_000, 77)) {
            val output = Output()
            val input = tone(frames, .3)
            play(sink(output), input, chunk, startUs = 2_000_000)
            assertArrayEquals("$frames frames by $chunk", input, output.floats(), 1e-6f)
            assertEquals(C.ENCODING_PCM_FLOAT, output.format?.pcmEncoding)
            var at = 0
            for ((timeUs, count) in output.blocks) { assertTrue(abs(2_000_000 + at * 1_000_000L / 48_000 - timeUs) <= 25); at += count }
        }
    }

    @Test fun aLoudTrackStaysUnderTheCeiling() {
        val output = Output()
        val input = tone(20_000, 1.0)
        play(sink(output, DspParams(preampDb = 9f)), input, 1_000)
        val played = output.floats()
        assertEquals(input.size, played.size)
        val top = played.maxOf { abs(it) }
        assertTrue("$top", top <= 10.0.pow(-.5 / 20) && top > .9)
    }

    @Test fun aSeekForgetsWhatTheLimiterHeld() {
        val output = Output()
        val sink = sink(output)
        val input = tone(3_000, .3)
        assertTrue(sink.handleBuffer(bytes(tone(700, .9)), 0, 1))
        sink.flush()
        output.clear()
        play(sink, input, 500)
        assertArrayEquals(input, output.floats(), 1e-6f)
    }

    @Test fun anEmptyStreamEndsWithoutSound() {
        val output = Output()
        play(sink(output), FloatArray(0), 100)
        assertEquals(0, output.floats().size)
    }

    @Test fun monoOf16BitsPlaysOnBothChannels() {
        val output = Output()
        val sink = MixEffectsSink(output.sink).apply { update(DspParams()) }
        sink.configure(format(1, C.ENCODING_PCM_16BIT), 0, null)
        val input = ByteBuffer.allocateDirect(1_000).order(ByteOrder.LITTLE_ENDIAN).apply { repeat(500) { putShort((it * 10).toShort()) }; flip() }
        assertTrue(sink.handleBuffer(input, 0, 1))
        end(sink)
        assertArrayEquals(FloatArray(1_000) { it / 2 * 10 / 32_768f }, output.floats(), 1e-6f)
        assertEquals(2, output.format?.channelCount)
    }

    @Test fun anotherRateWaitsForTheLastFramesOfTheOldOne() {
        val output = Output()
        val sink = sink(output)
        val input = tone(1_000, .3)
        assertTrue(sink.handleBuffer(bytes(input), 0, 1))
        sink.configure(format(2, C.ENCODING_PCM_FLOAT, 96_000), 0, null)
        assertTrue(sink.handleBuffer(bytes(input), 20_833, 1))
        assertArrayEquals(input, output.before, 1e-6f)
        end(sink)
        assertArrayEquals(input, output.floats(), 1e-6f)
        assertEquals(96_000, output.format?.sampleRate)
    }

    @Test fun aRefusedBlockIsOfferedAgain() {
        val output = Output()
        val sink = sink(output)
        val input = tone(4_000, .3)
        val buffer = bytes(input)
        output.refuse = true
        assertFalse(sink.handleBuffer(buffer, 0, 1))
        assertFalse(sink.handleBuffer(buffer, 0, 1))
        output.refuse = false
        assertTrue(sink.handleBuffer(buffer, 0, 1))
        end(sink)
        assertArrayEquals(input, output.floats(), 1e-6f)
    }

    @Test fun aBlockThatWasReadButNotTakenIsOfferedAgainBeforeTheNext() {
        val output = Output()
        val sink = sink(output)
        val input = tone(4_000, .3)
        val buffer = bytes(input)
        output.readAndRefuse = 2
        repeat(2) { assertFalse(sink.handleBuffer(buffer, 0, 1)) }
        assertTrue(sink.handleBuffer(buffer, 0, 1))
        end(sink)
        assertTrue(output.blocks[0].second > 0)
        // empty by now, but only the same block again tells the sink below where the next one starts
        assertEquals(listOf(output.blocks[0].first to 0, output.blocks[0].first to 0), output.blocks.subList(1, 3))
        assertArrayEquals(input, output.floats(), 1e-6f)
        // the last block of a song can be the one that isn't taken
        output.clear()
        output.readAndRefuse = 1
        val last = bytes(tone(256, .3))
        assertFalse(sink.handleBuffer(last, 0, 1))
        assertTrue(sink.handleBuffer(last, 0, 1))
        assertEquals(output.blocks[0].first to 0, output.blocks[1])
        // and a seek forgets it
        output.readAndRefuse = 1
        assertFalse(sink.handleBuffer(bytes(tone(256, .3)), 0, 1))
        sink.flush()
        output.clear()
        play(sink, input, 500)
        assertArrayEquals(input, output.floats(), 1e-6f)
        assertTrue(output.blocks.none { it.second == 0 })
    }

    @Test fun theEqualizerCanChangeWhileItPlays() {
        val output = Output()
        val sink = sink(output)
        sink.update(DspParams(parametric = listOf(DspBand(150f, -18f, .7f, 1))))
        val input = tone(48_000, .3, hertz = 40)
        play(sink, input, 1_000)
        assertTrue(output.floats().drop(48_000).maxOf { abs(it) } < .06f)
    }

    private fun sink(output: Output, params: DspParams = DspParams()) = MixEffectsSink(output.sink).apply {
        update(params)
        configure(format(2, C.ENCODING_PCM_FLOAT), 0, null)
    }

    private fun format(channels: Int, encoding: Int, rate: Int = 48_000) = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setSampleRate(rate).setChannelCount(channels).setPcmEncoding(encoding).build()

    private fun tone(frames: Int, level: Double, hertz: Int = 440) =
        FloatArray(frames * 2) { (sin(2 * PI * hertz * (it / 2) / 48_000) * level).toFloat() }

    private fun bytes(samples: FloatArray): ByteBuffer =
        ByteBuffer.allocateDirect(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { samples.forEach(::putFloat); flip() }

    private fun play(sink: MixEffectsSink, input: FloatArray, chunk: Int, startUs: Long = 0) {
        for (start in input.indices step chunk * 2)
            assertTrue(sink.handleBuffer(bytes(input.copyOfRange(start, minOf(start + chunk * 2, input.size))), startUs + start / 2 * 1_000_000L / 48_000, 1))
        end(sink)
    }

    private fun end(sink: MixEffectsSink) {
        repeat(5) { if (!sink.isEnded) sink.playToEndOfStream() }
        assertTrue(sink.isEnded)
    }

    private class Output {
        var format: Format? = null
        var before = FloatArray(0)
        var refuse = false
        // as PrecisionAudioSink does while what it made of a block finds no room
        var readAndRefuse = 0
        val blocks = mutableListOf<Pair<Long, Int>>()
        private val samples = mutableListOf<Float>()
        private var ended = false

        fun floats() = samples.toFloatArray()
        fun clear() { samples.clear(); blocks.clear() }

        val sink = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            when (method.name) {
                "configure" -> { format = args[0] as Format; before = floats(); clear(); ended = false; null }
                "handleBuffer" -> {
                    val buffer = args[0] as ByteBuffer
                    if (!refuse) {
                        blocks += (args[1] as Long) to buffer.remaining() / 8
                        while (buffer.hasRemaining()) samples += buffer.float
                    }
                    !refuse && readAndRefuse-- <= 0
                }
                "playToEndOfStream" -> { ended = true; null }
                "flush" -> { ended = false; null }
                "isEnded" -> ended
                "hasPendingData", "getSkipSilenceEnabled" -> false
                else -> null
            }
        } as AudioSink
    }
}
