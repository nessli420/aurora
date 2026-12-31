package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class AuroraDspProcessorTest {
    private val stereo = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)

    @Test fun theLimiterOfAMixNeitherShiftsNorShortensATrack() {
        val quiet = tone(5_000, .3)
        for (frames in listOf(5_000, 256, 100, 1)) for (chunk in listOf(1_000, 77)) {
            val input = quiet.copyOf(frames * 2)
            assertArrayEquals("$frames frames by $chunk", play(processor(false), input, chunk), play(processor(true), input, chunk))
        }
    }

    @Test fun aLoudTrackStaysUnderTheCeiling() {
        val loud = tone(20_000, 1.0)
        val output = play(processor(true, preampDb = 9f), loud, 1_000)
        assertEquals(loud.size, output.size)
        val top = output.maxOf { abs(it.toInt()) } / 32767.0
        assertTrue("$top", top <= 10.0.pow(-.5 / 20) && top > .9)
    }

    @Test fun aSeekForgetsWhatTheLimiterHeld() {
        val processor = processor(true)
        val input = tone(3_000, .3)
        val first = play(processor, input, 500)
        processor.queueInput(bytes(tone(700, .9)))
        processor.flush()
        assertTrue(!processor.isEnded)
        assertArrayEquals(first, play(processor, input, 500))
    }

    @Test fun anEmptyStreamEndsWithoutSound() {
        assertEquals(0, play(processor(true), ShortArray(0), 100).size)
    }

    private fun processor(limiter: Boolean, preampDb: Float = 0f) = AuroraDspProcessor().apply {
        enabled = true
        update(DspParams(preampDb = preampDb, limiterEnabled = limiter, limiterCeilingDb = -.5f))
        configure(stereo); flush()
    }

    private fun tone(frames: Int, level: Double) = ShortArray(frames * 2) { (sin(2 * PI * 440 * (it / 2) / 48_000) * level * 32767).toInt().toShort() }

    private fun bytes(samples: ShortArray): ByteBuffer =
        ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { samples.forEach(::putShort); flip() }

    private fun play(processor: AuroraDspProcessor, input: ShortArray, chunk: Int): ShortArray {
        val result = mutableListOf<Short>()
        fun drain() {
            val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)
            while (output.hasRemaining()) result += output.short
        }
        for (start in input.indices step chunk * 2) {
            processor.queueInput(bytes(input.copyOfRange(start, minOf(start + chunk * 2, input.size))))
            drain()
        }
        processor.queueEndOfStream()
        repeat(5) { if (!processor.isEnded) drain() }
        assertTrue(processor.isEnded)
        return result.toShortArray()
    }
}
