package com.aurora.music.playback.dsd

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*
import kotlin.random.Random

class DsdDecimatorTest {
    // the filter written out: a sinc with its corner at 48 khz under a blackman window
    private fun filter(bitRate: Int, taps: Int): DoubleArray {
        val values = DoubleArray(taps) { i ->
            val x = i - (taps - 1) / 2.0
            sin(2 * PI * 48_000.0 / bitRate * x) / x * (.42 - .5 * cos(2 * PI * i / (taps - 1)) + .08 * cos(4 * PI * i / (taps - 1)))
        }
        return values.map { it / values.sum() }.toDoubleArray()
    }

    @Test fun everyFrameIsTheFilterOverTheBitsAroundIt() {
        for (rate in DsdFormat.supportedBitRates) for (channels in 1..2) {
            val decimator = DsdDecimator(rate, channels)
            assertEquals(rate, decimator.step * 8 * DsdDecimator.PCM_RATE)
            val taps = decimator.reach * 16
            val filter = filter(rate, taps)
            val frames = 1_500
            val bits = Random(rate + channels).nextBytes(3 + ((frames - 1) * decimator.step + 2 * decimator.reach) * channels)
            val output = DoubleArray(frames * 2 + 10) { 9.0 }
            decimator.decimate(bits, 3, frames, output, 2)
            for (frame in listOf(0, 1, 137, 1_023, 1_024, 1_499)) for (side in 0..1) {
                var expected = 0.0
                for (tap in 0 until taps) {
                    val bit = frame * decimator.step * 8 + tap
                    val byte = bits[3 + bit / 8 * channels + min(side, channels - 1)].toInt()
                    expected += filter[tap] * if (byte shr (7 - bit % 8) and 1 == 1) 1 else -1
                }
                assertEquals("$rate x $channels, frame $frame", expected, output[(frame + 2) * 2 + side], 1e-12)
            }
            assertTrue((output.take(4) + output.takeLast(6)).all { it == 9.0 })
        }
    }

    // the same samples as on android, so that both apps sound the same
    @Test fun itMatchesTheDecoderThatPlaysOnAndroid() {
        for (rate in DsdFormat.supportedBitRates) {
            val decimator = DsdDecimator(rate, 2)
            val format = DsdFormat(DsdContainer.DFF, rate, 2, 400_000, 0, 50_000)
            val channels = Array(2) { Random(it + 1).nextBytes(50_000) }
            val decoder = DsdPcmDecoder(format)
            val expected = FloatArray(format.pcmFrames.toInt() * 2 + 2)
            for (byte in 0 until 50_000) if (!decoder.isEnded) decoder.push(IntArray(2) { channels[it][byte].toInt() and 255 }, 8, expected, decoder.outputFrame.toInt() * 2)
            val skipped = decimator.reach / decimator.step
            val bits = ByteArray(100_000) { channels[it % 2][it / 2] }
            val frames = 400
            val actual = DoubleArray(frames * 2)
            decimator.decimate(bits, 0, frames, actual)
            for (i in actual.indices) assertEquals("$rate at $i", expected[skipped * 2 + i], actual[i].toFloat(), 1e-7f)
        }
    }

    @Test fun aToneKeepsItsLevelAndTheNoiseStaysLow() {
        for (rate in DsdFormat.supportedBitRates) {
            val decimator = DsdDecimator(rate, 1)
            val frames = 17_640
            val bits = ByteArray((frames - 1) * decimator.step + 2 * decimator.reach)
            var first = 0.0; var second = 0.0
            for (bit in 0 until bits.size * 8) {
                val out = if (second >= 0) 1.0 else -1.0
                first += .5 * sin(2 * PI * 1000 * bit / rate) - out
                second += first - out
                if (out > 0) bits[bit / 8] = (bits[bit / 8].toInt() or (128 shr bit % 8)).toByte()
            }
            val output = DoubleArray(frames * 2)
            decimator.decimate(bits, 0, frames, output)
            var re = 0.0; var im = 0.0; var power = 0.0
            for (i in 0 until frames) {
                re += output[i * 2] * cos(2 * PI * 1000 * i / 176_400); im += output[i * 2] * sin(2 * PI * 1000 * i / 176_400)
                power += output[i * 2] * output[i * 2]
            }
            val level = 2 * hypot(re, im) / frames
            val noise = 10 * log10((power / frames - level * level / 2).coerceAtLeast(1e-30))
            assertEquals("$rate", .5, level, 1e-4)
            // mostly the shaped noise of this simple modulator between 20 and 88 khz
            assertTrue("$rate: noise $noise dB", noise < if (rate == 2_822_400) -60 else -75)
        }
    }

    @Test fun silenceOfDsdIsSilent() {
        for (rate in DsdFormat.supportedBitRates) {
            val decimator = DsdDecimator(rate, 2)
            val output = DoubleArray(200)
            decimator.decimate(ByteArray((99 * decimator.step + 2 * decimator.reach) * 2) { 0x69 }, 0, 100, output)
            assertTrue("$rate: ${output.maxOf(::abs)}", output.all { abs(it) < 2e-5 })
        }
    }
}
