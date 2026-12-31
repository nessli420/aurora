package com.aurora.music.playback.engine

import com.aurora.music.playback.measure.AudioMeasure
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger
import kotlin.math.*

class BandlimitedResamplerTest {
    @Test fun streamingSplitsResetAndFullDurationMatchOfflineConversion() {
        val input = DoubleArray(6003) { sin(it * .173) * .4 }
        for (quality in ResamplerQuality.entries) for ((source, target) in listOf(44_100 to 48_000, 96_000 to 44_100, 48_000 to 192_000, 192_000 to 44_100, 45_423 to 48_000)) {
            val expected = BandlimitedResampler.resample(input, source, target, quality)
            val converter = BandlimitedResampler(source, target, 1, quality)
            repeat(2) {
                val result = ArrayList<Double>()
                val output = DoubleArray(137)
                fun drain() {
                    while (true) { val n = converter.readOutput(output, 0, output.size); if (n == 0) break; repeat(n) { result += output[it] } }
                }
                var offset = 0
                while (offset < input.size) { offset += converter.queueInput(input, offset, minOf(37, input.size - offset)); drain() }
                converter.queueEndOfInput(); drain()
                assertTrue(converter.isEnded)
                assertArrayEquals(expected, result.toDoubleArray(), 0.0)
                assertEquals((input.size * target.toDouble() / source).roundToInt(), result.size)
                converter.reset()
            }
        }
    }

    @Test fun everyStandardFrameIsThePlainSumOverTheWholeFilter() {
        for ((source, target) in listOf(44_100 to 48_000, 48_000 to 44_100, 96_000 to 48_000, 192_000 to 44_100, 22_050 to 96_000, 2_000 to 8_000)) {
            // longer than the ring the converter keeps, so that it wraps
            val input = DoubleArray(20_011 * 2) { sin(it * .0173) * .4 + (it % 13 - 6) * .01 }
            val cutoff = min(1.0, target.toDouble() / source) * .94
            val ahead = ceil(32.0 / cutoff).toInt()
            val phases = target / BigInteger.valueOf(source.toLong()).gcd(BigInteger.valueOf(target.toLong())).toInt()
            val kernels = arrayOfNulls<DoubleArray>(phases)
            fun kernel(phase: Int) = kernels[phase] ?: DoubleArray(ahead * 2 + 1) { tap ->
                val x = tap - ahead - phase / phases.toDouble()
                val near = x / ahead
                val window = if (abs(near) >= 1.0) 0.0 else 0.42 + 0.5 * cos(PI * near) + 0.08 * cos(2.0 * PI * near)
                val argument = PI * cutoff * x
                cutoff * (if (abs(argument) < 1e-14) 1.0 else sin(argument) / argument) * window
            }.also { taps -> val gain = taps.sum(); for (i in taps.indices) taps[i] /= gain; kernels[phase] = taps }
            val expected = DoubleArray((input.size / 2 * target.toDouble() / source).roundToInt() * 2)
            for (frame in 0 until expected.size / 2) {
                val center = (frame.toLong() * source / target).toInt()
                val taps = kernel((frame.toLong() * source % target * phases / target).toInt())
                for (channel in 0..1) for (tap in taps.indices) {
                    val sample = input.getOrElse((center + tap - ahead).let { if (it < 0) -1 else it * 2 + channel }) { 0.0 }
                    expected[frame * 2 + channel] += sample * taps[tap]
                }
            }
            val converter = BandlimitedResampler(source, target, quality = ResamplerQuality.STANDARD)
            val result = DoubleArray(expected.size)
            var taken = 0; var made = 0
            while (taken < input.size / 2) {
                taken += converter.queueInput(input, taken, minOf(311, input.size / 2 - taken))
                made += converter.readOutput(result, made, result.size / 2 - made)
            }
            converter.queueEndOfInput()
            made += converter.readOutput(result, made, result.size / 2 - made)
            assertTrue(converter.isEnded)
            assertArrayEquals("$source to $target", expected, result, 1e-12)
        }
    }

    private val best = listOf(ResamplerQuality.HIGH, ResamplerQuality.MINIMUM_PHASE)

    private fun tone(frequency: Double, source: Int, target: Int, quality: ResamplerQuality): AudioMeasure.Tone {
        val f = AudioMeasure.fitting(frequency, target)
        val input = AudioMeasure.tone(f, source, (AudioMeasure.FRAMES * 1.25 * source / target).toInt() + 4_000, 1.0)
        val result = BandlimitedResampler.resample(input, source, target, quality)
        return AudioMeasure.analyze(result.copyOf(result.size - 1_500L.times(target).div(source).toInt()), f, target)
    }

    @Test fun theAudibleRangeStaysFlatAndNothingIsAdded() {
        for (quality in best) for ((source, target) in listOf(44_100 to 48_000, 48_000 to 44_100, 44_100 to 192_000, 96_000 to 44_100, 192_000 to 44_100, 48_000 to 384_000, 45_423 to 48_000)) {
            for (frequency in listOf(100.0, 1_000.0, 15_000.0, 19_990.0)) {
                val heard = tone(frequency, source, target, quality)
                assertEquals("$quality $source to $target, level at $frequency Hz", 0.0, AudioMeasure.db(heard.amplitude), .05)
                assertTrue("$quality $source to $target, thd+n at $frequency Hz: ${AudioMeasure.db(heard.thdN)} dB", AudioMeasure.db(heard.thdN) < -140)
            }
        }
    }

    @Test fun nothingAboveTheNewRangeFoldsBack() {
        for (quality in best) for ((source, target) in listOf(96_000 to 48_000, 96_000 to 44_100, 192_000 to 44_100, 48_000 to 44_100)) {
            for (frequency in listOf(target * .501, target * .53, source * .49)) {
                val result = BandlimitedResampler.resample(AudioMeasure.tone(frequency, source, source / 4, 1.0), source, target, quality)
                val left = AudioMeasure.db(AudioMeasure.rms(result.copyOfRange(target / 16, target * 3 / 16)))
                assertTrue("$quality $source to $target, $frequency Hz leaves $left dB", left < -140)
            }
        }
    }

    @Test fun theStandardFilterKeepsItsOldResponse() {
        assertEquals(-.978, AudioMeasure.db(tone(20_000.0, 44_100, 48_000, ResamplerQuality.STANDARD).amplitude), .01)
        assertEquals(0.0, AudioMeasure.db(tone(18_000.0, 44_100, 48_000, ResamplerQuality.STANDARD).amplitude), .02)
    }

    @Test fun minimumPhaseHardlyRingsAheadAndStaysInTime() {
        fun ahead(quality: ResamplerQuality): Double {
            val result = BandlimitedResampler.resample(DoubleArray(4_410).also { it[2_205] = 1.0 }, 44_100, 48_000, quality)
            val top = AudioMeasure.peak(result)
            return (2_400 - result.indexOfFirst { abs(it) > top * .001 }) / 48.0
        }
        assertTrue(ahead(ResamplerQuality.HIGH) in .8..1.3)
        assertTrue(ahead(ResamplerQuality.MINIMUM_PHASE) < .1)
        for (quality in ResamplerQuality.entries) for ((source, target) in listOf(44_100 to 48_000, 96_000 to 44_100, 48_000 to 192_000)) {
            val result = BandlimitedResampler.resample(AudioMeasure.tone(200.0, source, source / 4, 1.0), source, target, quality)
            val expected = AudioMeasure.tone(200.0, target, target / 4, 1.0)
            assertTrue("$quality $source to $target", (target / 16 until target * 3 / 16).all { abs(result[it] - expected[it]) < 5e-5 })
        }
    }

    @Test fun lookaheadIsWhatTheFirstFrameWaitsFor() {
        for (quality in ResamplerQuality.entries) for ((source, target) in listOf(44_100 to 48_000, 96_000 to 44_100, 48_000 to 384_000, 45_423 to 48_000)) {
            val converter = BandlimitedResampler(source, target, 1, quality)
            var fed = 0
            while (converter.readOutput(DoubleArray(1), 0, 1) == 0) fed += converter.queueInput(DoubleArray(1), 0, 1)
            assertEquals("$quality $source to $target", converter.lookaheadFrames.toDouble(), fed.toDouble(), 1.0)
            val milliseconds = converter.lookaheadFrames * 1_000.0 / source
            assertTrue("$quality $source to $target waits $milliseconds ms", milliseconds < when (quality) {
                ResamplerQuality.STANDARD -> 1.0
                ResamplerQuality.HIGH -> 2.6
                ResamplerQuality.MINIMUM_PHASE -> .5
            })
        }
    }

    @Test fun impulseConversionPreservesDcGainAndReportsIntegerAlignment() {
        for ((source, target) in listOf(48_000 to 96_000, 48_000 to 44_100, 96_000 to 48_000)) {
            val result = BandlimitedResampler.resampleImpulse(doubleArrayOf(1.0, -.2, .1), source, target)
            assertEquals(.9, result.sum(), 4e-5)
            val padding = BandlimitedResampler.impulsePadding(source, target)
            assertEquals(0, padding.toLong().times(target).rem(source).toInt())
            assertEquals(padding.toLong() * target / source, BandlimitedResampler.impulseDelayFrames(source, target).toLong())
        }
    }

    @Test fun capacityBackpressureRejectsExcessWithoutOverwritingHistory() {
        val converter = BandlimitedResampler(48_000, 96_000, 1)
        val input = DoubleArray(20_000) { .25 }
        val accepted = converter.queueInput(input, 0, input.size)
        assertTrue(accepted in 1 until input.size)
        assertEquals(0, converter.queueInput(input, accepted, input.size - accepted))
        val output = DoubleArray(1000)
        assertEquals(1000, converter.readOutput(output, 0, output.size))
        assertEquals(.25, output[999], 1e-10)
        assertTrue(converter.queueInput(input, accepted, input.size - accepted) > 0)
    }
}
