package com.aurora.music.playback.loudness

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/** The signals of ebu tech 3341 and 3342 that can be made from sines. */
class LoudnessMeterTest {
    private fun play(rate: Int, channels: Int, vararg parts: Pair<Double, (Int) -> Double>): LoudnessMeter {
        val meter = LoudnessMeter(rate, channels)
        var at = 0L
        val block = DoubleArray(1000 * channels)
        for ((seconds, level) in parts) {
            val gains = DoubleArray(channels) { level(it).let { db -> if (db.isFinite()) 10.0.pow(db / 20) else 0.0 } }
            var left = (seconds * rate).toInt()
            while (left > 0) {
                val count = minOf(left, 1000)
                for (i in 0 until count) { val wave = sin(2 * PI * 1000 * at++ / rate); for (c in 0 until channels) block[i * channels + c] = wave * gains[c] }
                meter.add(block, count)
                left -= count
            }
        }
        return meter
    }
    private fun all(seconds: Double, db: Double): Pair<Double, (Int) -> Double> = seconds to { _ -> db }

    @Test fun integratedLoudnessMeetsTheEbuSignals() {
        for (rate in intArrayOf(44_100, 48_000, 96_000)) {
            assertEquals(-23.0, play(rate, 2, all(20.0, -23.0)).integrated!!, .1)
            assertEquals(-33.0, play(rate, 2, all(20.0, -33.0)).integrated!!, .1)
        }
        assertEquals(-23.0, play(48_000, 2, all(10.0, -36.0), all(60.0, -23.0), all(10.0, -36.0)).integrated!!, .1)
        assertEquals(-23.0, play(48_000, 2, all(10.0, -72.0), all(10.0, -36.0), all(60.0, -23.0), all(10.0, -36.0), all(10.0, -72.0)).integrated!!, .1)
        assertEquals(-23.0, play(48_000, 2, all(20.0, -26.0), all(20.1, -20.0), all(20.0, -26.0)).integrated!!, .1)
        val surround = doubleArrayOf(-28.0, -28.0, -24.0, Double.NEGATIVE_INFINITY, -30.0, -30.0)
        assertEquals(-23.0, play(48_000, 6, 20.0 to { surround[it] }).integrated!!, .1)
    }

    @Test fun theLowFrequencyChannelIsNotHeard() {
        assertNull(play(48_000, 6, 5.0 to { if (it == 3) 0.0 else Double.NEGATIVE_INFINITY }).integrated)
    }

    @Test fun rangeMeetsTheEbuSignals() {
        assertEquals(10.0, play(48_000, 2, all(20.0, -20.0), all(20.0, -30.0)).range!!, 1.0)
        assertEquals(5.0, play(48_000, 2, all(20.0, -20.0), all(20.0, -15.0)).range!!, 1.0)
        assertEquals(20.0, play(48_000, 2, all(20.0, -40.0), all(20.0, -20.0)).range!!, 1.0)
        assertEquals(15.0, play(48_000, 2, all(20.0, -50.0), all(20.0, -35.0), all(20.0, -20.0), all(20.0, -35.0), all(20.0, -50.0)).range!!, 1.0)
    }

    @Test fun theTruePeakIsFoundBetweenTheSamples() {
        for ((phase, sampled) in listOf(0.0 to .5, PI / 4 to .5 * sin(PI / 4))) {
            val meter = LoudnessMeter(48_000, 1)
            val samples = DoubleArray(4800) { .5 * sin(PI / 2 * it + phase) * minOf(1.0, it / 500.0, (4799 - it) / 500.0) }
            assertEquals(sampled, samples.max(), 1e-3)
            meter.add(samples, samples.size)
            assertEquals(-6.0, meter.truePeakDb!!, .2)
        }
    }

    @Test fun anAlbumIsMeasuredAsOnePiece() {
        val loud = play(48_000, 2, all(20.0, -20.0)); val quiet = play(48_000, 2, all(20.0, -26.0))
        val both = play(48_000, 2, all(20.0, -20.0), all(20.0, -26.0))
        assertEquals(both.integrated!!, LoudnessMeter.integrated(listOf(loud.blockEnergies, quiet.blockEnergies))!!, .05)
        assertNull(LoudnessMeter.integrated(emptyList()))
        assertNull(LoudnessMeter(48_000, 2).apply { add(DoubleArray(96_000), 48_000) }.integrated)
    }

    @Test fun shortAndMomentaryFollowTheMusicAndResetForgetsIt() {
        val meter = play(48_000, 2, all(5.0, -23.0), all(.4, -13.0))
        assertEquals(-13.0, meter.momentary!!, .3)
        assertTrue(meter.shortTerm!! in -22.5..-14.0)
        meter.reset()
        assertNull(meter.momentary); assertNull(meter.integrated); assertNull(meter.truePeakDb)
    }
}
