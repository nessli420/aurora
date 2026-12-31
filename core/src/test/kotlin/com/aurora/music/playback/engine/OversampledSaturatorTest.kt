package com.aurora.music.playback.engine

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class OversampledSaturatorTest {
    private val rate = 48_000
    private val format = AudioStreamFormat(rate, ChannelLayout.STEREO)

    @Test fun oversamplingReducesFoldedThirdHarmonicAtAllSupportedFactors() {
        val size = 49_024
        val input = DoubleArray(size) { .9 * sin(2 * PI * 9375 * it / rate) }
        fun amplitude(samples: DoubleArray, frequency: Int): Double {
            var real = 0.0; var imaginary = 0.0
            for (i in 1024 until samples.size) { real += samples[i] * cos(2 * PI * frequency * i / rate); imaginary += samples[i] * sin(2 * PI * frequency * i / rate) }
            return hypot(real, imaginary) * 2 / (samples.size - 1024)
        }
        val direct = DoubleArray(size) { val y = tanh(6 * input[it]) / 6; y + .2 * y * y }
        val alias = amplitude(direct, 19_875)
        assertTrue(alias > .01)
        for (factor in listOf(2, 4, 8)) {
            val processor = OversampledSaturator(factor, 1.0, rate)
            val output = process(processor, input)
            assertTrue("$factor times alias: ${amplitude(output, 19_875)} vs $alias", amplitude(output, 19_875) < alias / 10)
            assertTrue(amplitude(output, 9375) > .1)
        }
    }

    @Test fun quietTrebleKeepsItsLevelAndLoudSoundIsBent() {
        for (factor in listOf(2, 4, 8)) {
            val quiet = process(OversampledSaturator(factor, .4, 44_100), DoubleArray(20_480) { 1e-4 * sin(2 * PI * 20_000 * it / 44_100) }).drop(4096)
            assertEquals(0.0, 20 * log10(sqrt(quiet.sumOf { it * it } * 2 / quiet.size) / 1e-4), .02)
            val loud = process(OversampledSaturator(factor, .4, rate), DoubleArray(20_480) { .9 * sin(2 * PI * 100 * it / rate) }).drop(4096)
            // tanh(3 * .9) / 3 and its even part
            assertEquals(.33, (loud.max() - loud.min()) / 2, .01)
        }
    }

    @Test fun neutralOversamplingHasDeclaredDelayAndResetClearsHistory() {
        for (factor in listOf(2, 4, 8)) {
            val processor = OversampledSaturator(factor, 0.0, rate)
            val impulse = DoubleArray(512).apply { this[0] = 1.0 }
            val output = process(processor, impulse)
            assertEquals(processor.latencyFrames, output.indices.maxBy { abs(output[it]) })
            assertEquals(1.0, output.sum(), 1e-5)
            processor.reset()
            assertArrayEquals(DoubleArray(512), process(processor, DoubleArray(512)), 0.0)
        }
    }

    @Test fun stateMigrationKeepsBothFilterHistoriesAcrossEveryFactor() {
        fun stereo(processor: OversampledSaturator, input: DoubleArray): DoubleArray {
            val block = AudioBlock(format, input.size)
            block.begin(input.size)
            for (i in input.indices) { block.samples[i * 2] = input[i]; block.samples[i * 2 + 1] = input[i] * .3 }
            processor.process(block)
            return block.samples.copyOf(input.size * 2)
        }
        for (factor in listOf(2, 4, 8)) {
            val previous = OversampledSaturator(factor, .6, rate)
            val replacement = OversampledSaturator(factor, .6, rate)
            stereo(previous, DoubleArray(377) { .7 * sin(it * .23) })
            stereo(replacement, DoubleArray(83) { -.2 })
            assertFalse(replacement.copyStateFrom(OversampledSaturator(factor, .4, rate)))
            assertFalse(replacement.copyStateFrom(OversampledSaturator(if (factor == 2) 4 else 2, .6, rate)))
            assertTrue(replacement.copyStateFrom(previous))
            val suffix = DoubleArray(503) { .5 * cos(it * .17) }
            assertArrayEquals(stereo(previous, suffix), stereo(replacement, suffix), 0.0)
            assertArrayEquals(stereo(previous, DoubleArray(256)), stereo(replacement, DoubleArray(256)), 0.0)
        }
    }

    private fun process(processor: OversampledSaturator, input: DoubleArray): DoubleArray {
        val result = DoubleArray(input.size)
        val block = AudioBlock(format, 256)
        var offset = 0
        while (offset < input.size) {
            val count = minOf(256, input.size - offset)
            block.begin(count)
            for (i in 0 until count) { block.samples[i * 2] = input[offset + i]; block.samples[i * 2 + 1] = -input[offset + i] }
            processor.process(block)
            for (i in 0 until count) result[offset + i] = block.samples[i * 2]
            offset += count
        }
        return result
    }
}
