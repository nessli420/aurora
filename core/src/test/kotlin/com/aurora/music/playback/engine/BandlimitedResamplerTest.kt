package com.aurora.music.playback.engine

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class BandlimitedResamplerTest {
    @Test fun streamingSplitsResetAndFullDurationMatchOfflineConversion() {
        val input = DoubleArray(6003) { sin(it * .173) * .4 }
        for ((source, target) in listOf(44_100 to 48_000, 96_000 to 44_100, 48_000 to 192_000)) {
            val expected = BandlimitedResampler.resample(input, source, target)
            val converter = BandlimitedResampler(source, target, 1)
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

    @Test fun everyFrameIsThePlainSumOverTheWholeFilter() {
        for ((source, target) in listOf(44_100 to 48_000, 48_000 to 44_100, 96_000 to 48_000, 192_000 to 44_100, 22_050 to 96_000, 2_000 to 8_000)) {
            // longer than the ring the converter keeps, so that it wraps
            val input = DoubleArray(20_011 * 2) { sin(it * .0173) * .4 + (it % 13 - 6) * .01 }
            val cutoff = min(1.0, target.toDouble() / source) * .94
            val ahead = ceil(32.0 / cutoff).toInt()
            val kernels = arrayOfNulls<DoubleArray>(257)
            fun kernel(phase: Int) = kernels[phase] ?: DoubleArray(ahead * 2 + 1) { tap ->
                val x = tap - ahead - phase / 256.0
                val near = x / ahead
                val window = if (abs(near) >= 1.0) 0.0 else 0.42 + 0.5 * cos(PI * near) + 0.08 * cos(2.0 * PI * near)
                val argument = PI * cutoff * x
                cutoff * (if (abs(argument) < 1e-14) 1.0 else sin(argument) / argument) * window
            }.also { taps -> val gain = taps.sum(); for (i in taps.indices) taps[i] /= gain; kernels[phase] = taps }
            val expected = DoubleArray((input.size / 2 * target.toDouble() / source).roundToInt() * 2)
            for (frame in 0 until expected.size / 2) {
                val position = frame.toDouble() * source / target
                val center = floor(position).toInt()
                val phase = (position - center) * 256
                val first = kernel(phase.toInt()); val second = kernel(phase.toInt() + 1)
                for (channel in 0..1) for (tap in first.indices) {
                    val sample = input.getOrElse((center + tap - ahead).let { if (it < 0) -1 else it * 2 + channel }) { 0.0 }
                    expected[frame * 2 + channel] += sample * (first[tap] + (second[tap] - first[tap]) * (phase - phase.toInt()))
                }
            }
            val converter = BandlimitedResampler(source, target)
            val result = DoubleArray(expected.size)
            var taken = 0; var made = 0
            while (taken < input.size / 2) {
                taken += converter.queueInput(input, taken, minOf(311, input.size / 2 - taken))
                made += converter.readOutput(result, made, result.size / 2 - made)
            }
            converter.queueEndOfInput()
            made += converter.readOutput(result, made, result.size / 2 - made)
            assertTrue(converter.isEnded)
            assertArrayEquals("$source to $target", expected, result, 0.0)
        }
    }

    @Test fun passbandAmplitudeAndStopbandAliasingMeetMeasuredBounds() {
        fun amplitude(frequency: Double, source: Int, target: Int): Double {
            val input = DoubleArray(source / 2) { sin(2 * PI * frequency * it / source) }
            val result = BandlimitedResampler.resample(input, source, target)
            return sqrt(result.copyOfRange(1000, result.size - 1000).map { it * it }.average() * 2)
        }
        for (frequency in listOf(100.0, 1000.0, 10_000.0, 18_000.0)) {
            assertEquals("44.1 to 48 kHz, $frequency Hz", 1.0, amplitude(frequency, 44_100, 48_000), .003)
        }
        assertTrue("30 kHz must not alias when reducing to 48 kHz", amplitude(30_000.0, 96_000, 48_000) < .0002)
        assertTrue("40 kHz must not alias when reducing to 44.1 kHz", amplitude(40_000.0, 96_000, 44_100) < .0002)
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
