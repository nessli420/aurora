package com.aurora.music.playback.engine

import com.aurora.music.playback.measure.AudioMeasure
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

class OutputDitherTest {
    private val stereo = AudioStreamFormat(48_000, ChannelLayout.STEREO)

    @Test fun triangularDitherHasExpectedSupportMeanAndVariance() {
        val dither = TpdfDither(733)
        val samples = DoubleArray(131072) { dither.nextLsb() }
        assertTrue(samples.all { it > -1.0 && it < 1.0 })
        assertEquals(0.0, samples.average(), .004)
        assertEquals(1.0 / 6.0, power(samples), .003)
    }

    private fun noise(rate: Int, dither: PcmDither): DoubleArray {
        val source = AudioMeasure.tone(1_000.0, rate, 1 shl 17, 1e-4)
        val output = render(source, AudioStreamFormat(rate, ChannelLayout.MONO), dither)
        return DoubleArray(source.size) { output[it] - source[it] * 32768 }
    }

    @Test fun shapedNoiseIsFarBelowFlatDitherWhereItIsHeard() {
        for ((rate, gain) in listOf(44_100 to 13.0, 48_000 to 14.5)) {
            val flat = noise(rate, TpdfDither(733)); val shaped = noise(rate, NoiseShapedDither(733))
            val better = AudioMeasure.db(AudioMeasure.hearingWeighted(flat, rate) / AudioMeasure.hearingWeighted(shaped, rate))
            assertTrue("$rate Hz: $better dB", better > gain)
            assertTrue("$rate Hz", 10 * log10(power(shaped) / power(flat)) < 13.5)
            assertTrue("$rate Hz", shaped.all { abs(it) < 16 })
        }
    }

    @Test fun highRatesMoveTheNoiseAboveTheAudibleRange() {
        for ((rate, gain) in listOf(88_200 to 15.0, 96_000 to 17.0, 176_400 to 33.0, 192_000 to 34.0, 384_000 to 48.0)) {
            val flat = noise(rate, TpdfDither(5)); val shaped = noise(rate, NoiseShapedDither(5))
            val top = (20_000.0 * flat.size / rate).toInt()
            val better = 10 * log10(band(spectrum(flat), 8, top) / band(spectrum(shaped), 8, top))
            assertTrue("$rate Hz: $better dB", better > gain)
            assertTrue("$rate Hz", 10 * log10(power(shaped) / power(flat)) < 15)
        }
    }

    @Test fun constantInputsLeaveNoIdleTones() {
        for (rate in listOf(44_100, 192_000)) for (level in listOf(0.0, .001, .25, 1 / 3.0, .5)) {
            val output = render(DoubleArray(1 shl 18) { level / 32768 }, AudioStreamFormat(rate, ChannelLayout.MONO), NoiseShapedDither(9))
            val size = 4_096
            val mean = DoubleArray(size / 2)
            for (start in 0..output.size - size step size) spectrum(DoubleArray(size) { output[start + it] - level }).forEachIndexed { i, value -> mean[i] += value }
            for (bin in 20 until size / 2 - 20) {
                val around = (band(mean, bin - 12, bin - 3) + band(mean, bin + 4, bin + 13)) / 2
                assertTrue("$rate Hz, $level lsb, bin $bin", mean[bin] < around * 2.2)
            }
        }
    }

    @Test fun lowLevelSignalsKeepTheirMeanWithoutSignalDependentNoisePower() {
        for (level in listOf(-.9, -.5, -.1, 0.0, .1, .5, .9)) {
            val source = DoubleArray(65536) { level / 32768.0 }
            val output = render(source, AudioStreamFormat(48_000, ChannelLayout.MONO), NoiseShapedDither(71))
            val error = DoubleArray(output.size) { output[it] - level }
            assertEquals("mean at $level LSB", 0.0, error.average(), .001)
            assertEquals("noise at $level LSB", 4.05, power(error), .15)
            assertTrue(error.all { abs(it) < 16 })
        }
    }

    @Test fun channelsHaveIndependentNoiseAndFeedbackState() {
        val source = DoubleArray(65536 * 2)
        val baseline = render(source, stereo, NoiseShapedDither(12))
        val changed = source.copyOf().apply {
            for (frame in 0 until size / 2) this[frame * 2] = when (frame % 4) {
                0 -> Double.NaN
                1 -> 400.0
                2 -> -400.0
                else -> .001 * sin(frame.toDouble())
            }
        }
        val output = render(changed, stereo, NoiseShapedDither(12))
        var cross = 0.0
        for (frame in 0 until source.size / 2) {
            assertEquals(baseline[frame * 2 + 1], output[frame * 2 + 1], 0.0)
            cross += baseline[frame * 2] * baseline[frame * 2 + 1]
        }
        assertTrue(abs(cross / (source.size / 2)) < .15)
        val mono = render(DoubleArray(source.size / 2), AudioStreamFormat(48_000, ChannelLayout.MONO), NoiseShapedDither(12))
        mono.indices.forEach { assertEquals(mono[it], baseline[it * 2], 0.0) }
    }

    @Test fun clippingAndMalformedSamplesCannotWindUpTheFeedback() {
        val source = DoubleArray(4096 * 2) { index -> when (index % 8) {
            0 -> Double.NaN
            1 -> Double.POSITIVE_INFINITY
            2 -> Double.NEGATIVE_INFINITY
            3 -> Double.MAX_VALUE
            4 -> -Double.MAX_VALUE
            5 -> 1.0
            6 -> -1.0
            else -> 0.0
        } }
        val dither = NoiseShapedDither(31)
        val result = render(source, stereo, dither)
        result.indices.forEach { index ->
            assertTrue(result[index].isFinite() && result[index] in -32768.0..32767.0)
            when (index % 8) {
                0, 1, 2 -> assertEquals(0.0, result[index], 0.0)
                3, 5 -> assertEquals(32767.0, result[index], 0.0)
                4 -> assertEquals(-32768.0, result[index], 0.0)
            }
        }
        val recovered = render(DoubleArray(32768), stereo, dither)
        assertTrue(recovered.all { abs(it) < 16 })
        assertEquals(0.0, recovered.average(), .001)
    }

    @Test fun aClippedToneDoesNotDisturbWhatFollows() {
        val source = DoubleArray(65536) { 1.2 * sin(it * .031) }
        val output = render(source, AudioStreamFormat(44_100, ChannelLayout.MONO), NoiseShapedDither(3))
        source.indices.forEach { if (abs(source[it]) < .999) assertEquals(source[it] * 32768, output[it], 16.0) }
    }

    @Test fun resetModeAndFormatChangesDiscardOldErrors() {
        val source = DoubleArray(4096) { .3 / 32768.0 }
        val dither = NoiseShapedDither(15)
        val first = render(source, stereo, dither)
        render(DoubleArray(4096) { .12345 }, stereo, dither)
        dither.reset()
        assertArrayEquals(first, render(source, stereo, dither), 0.0)
        val changedRate = AudioStreamFormat(96_000, ChannelLayout.STEREO)
        assertArrayEquals(render(source, changedRate, NoiseShapedDither(15)), render(source, changedRate, dither), 0.0)
        assertArrayEquals(render(source, changedRate, NoiseShapedDither(15), encoding = PcmEncoding.SIGNED_24_LE),
            render(source, changedRate, dither, encoding = PcmEncoding.SIGNED_24_LE), 0.0)
        val modes = OutputDither()
        val initial = render(source, stereo, requireNotNull(modes.select(OutputDitherMode.NOISE_SHAPED)))
        assertNull(modes.select(OutputDitherMode.OFF))
        assertArrayEquals(initial, render(source, stereo, requireNotNull(modes.select(OutputDitherMode.NOISE_SHAPED))), 0.0)
    }

    @Test fun everyIntegerWidthUsesItsOwnLsbAndBlockSplitsAreTransparent() {
        for (encoding in listOf(PcmEncoding.SIGNED_16_LE, PcmEncoding.SIGNED_24_LE, PcmEncoding.SIGNED_32_LE)) {
            val scale = (1L shl (encoding.integerBits - 1)).toDouble()
            val source = DoubleArray(16384) { .13 * sin(it * .173) + .3 / scale }
            val full = render(source, stereo, NoiseShapedDither(79), encoding = encoding)
            val split = render(source, stereo, NoiseShapedDither(79), chunk = 17, encoding = encoding)
            assertArrayEquals(full, split, 0.0)
            assertTrue(full.indices.all { abs(full[it] - source[it] * scale) < 16 })
        }
    }

    @Test fun lowRatesFallBackToTpdfAndFloatOutputDoesNotDither() {
        for (rate in listOf(8000, 22050, 32000)) {
            val format = AudioStreamFormat(rate, ChannelLayout.STEREO)
            val source = DoubleArray(4096) { .25 / 32768.0 }
            assertArrayEquals(render(source, format, TpdfDither(17)), render(source, format, NoiseShapedDither(17)), 0.0)
        }
        val block = AudioBlock(stereo, 16).apply {
            begin(16)
            samples.indices.forEach { samples[it] = it / 31.0 - .5 }
        }
        for (encoding in listOf(PcmEncoding.FLOAT_32_LE, PcmEncoding.FLOAT_64_LE)) {
            val dry = ByteBuffer.allocate(block.sampleCount * encoding.bytesPerSample)
            val shaped = ByteBuffer.allocate(dry.capacity())
            PcmBoundary.encode(block, encoding, dry)
            PcmBoundary.encode(block, encoding, shaped, NoiseShapedDither())
            assertArrayEquals(dry.array(), shaped.array())
        }
    }

    private fun render(source: DoubleArray, format: AudioStreamFormat, dither: PcmDither,
        chunk: Int = 8192, encoding: PcmEncoding = PcmEncoding.SIGNED_16_LE): DoubleArray {
        val output = DoubleArray(source.size)
        val block = AudioBlock(format, chunk)
        val bytes = ByteBuffer.allocate(chunk * format.channelCount * encoding.bytesPerSample)
        val scale = (1L shl (encoding.integerBits - 1)).toDouble()
        var offset = 0
        while (offset < source.size) {
            val count = minOf(chunk, (source.size - offset) / format.channelCount)
            block.begin(count)
            source.copyInto(block.samples, 0, offset, offset + block.sampleCount)
            bytes.clear()
            PcmBoundary.encode(block, encoding, bytes, dither)
            bytes.flip()
            PcmBoundary.decode(bytes, encoding, block)
            for (index in 0 until block.sampleCount) output[offset + index] = block.samples[index] * scale
            offset += block.sampleCount
        }
        return output
    }

    private fun power(values: DoubleArray) = values.sumOf { it * it } / values.size

    private fun spectrum(samples: DoubleArray): DoubleArray {
        val real = DoubleArray(samples.size) { samples[it] * (.5 - .5 * cos(2 * PI * it / samples.size)) }
        val imaginary = DoubleArray(samples.size)
        PrecisionFft(samples.size).transform(real, imaginary, false)
        return DoubleArray(samples.size / 2) { real[it] * real[it] + imaginary[it] * imaginary[it] }
    }

    private fun band(spectrum: DoubleArray, start: Int, end: Int) = (start until end).sumOf { spectrum[it] } / (end - start)
}
