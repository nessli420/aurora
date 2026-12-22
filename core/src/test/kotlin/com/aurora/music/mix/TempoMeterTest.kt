package com.aurora.music.mix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class TempoMeterTest {
    /** A hit at [beat] of a bar of four, [loud] at first and gone after about three times [ms]. */
    private class Hit(val beat: Double, val loud: Double, val ms: Double)

    private fun kick(vararg beats: Double) = beats.map { Hit(it, 1.0, 60.0) }
    private fun snare(vararg beats: Double) = beats.map { Hit(it, 0.7, 40.0) }
    private fun hats(vararg beats: Double) = beats.map { Hit(it, 0.25, 15.0) }
    private val eighths = DoubleArray(8) { it / 2.0 }

    private val house = kick(0.0, 1.0, 2.0, 3.0) + snare(1.0, 3.0) + hats(0.5, 1.5, 2.5, 3.5)
    private val rock = kick(0.0, 2.0, 2.5) + snare(1.0, 3.0) + hats(*eighths)
    private val swing = kick(0.0, 1.66, 2.33) + snare(1.0, 3.0) + hats(0.0, 0.66, 1.0, 1.66, 2.0, 2.66, 3.0, 3.66)
    private val breaks = kick(0.0, 2.5) + snare(1.0, 3.0) + hats(*eighths)

    /** How loud a song is in slices of 20 ms, its first beat [lead] seconds in and its drums from [drumsFrom] on. */
    private fun song(bpm: Double, hits: List<Hit>, lead: Double = 0.41, seconds: Int = 90, drumsFrom: Double = 0.0): List<Float> {
        val random = Random(bpm.toLong())
        val level = DoubleArray(seconds * 1000) { 0.02 + 0.01 * sin(2 * PI * 0.13 * it / 1000) }
        val bar = 240_000 / bpm
        for (n in 0..(seconds * 1000 / bar).toInt()) for (hit in hits) {
            val at = lead * 1000 + n * bar + hit.beat * bar / 4
            val loud = hit.loud * (1 + random.nextGaussian() * 0.1)
            if (at >= drumsFrom * 1000) for (ms in at.roundToInt() until minOf(level.size, (at + hit.ms * 5).toInt())) level[ms] += loud * exp((at - ms) / hit.ms)
        }
        return level.toList().chunked(20) { part -> sqrt(part.sumOf { it * it } / part.size).toFloat() }
    }

    private fun assertOnBeat(message: String, bpm: Double, lead: Double, at: Float) {
        val beat = 60 / bpm
        val off = (at - lead) / beat
        assertTrue("$message: a beat at $at s is ${((off - Math.round(off)) * beat * 1000).toInt()} ms off", abs(off - Math.round(off)) * beat < 0.02)
    }

    @Test fun everyTempoIsMeasuredToAFractionOfABeat() {
        val mistaken = mutableListOf<String>()
        for ((name, hits) in listOf("house" to house, "rock" to rock, "swing" to swing, "breaks" to breaks)) for (step in 0..47) {
            val bpm = 70 + step * 2.33
            val tempo = TempoMeter.measure(song(bpm, hits), 0.02)
            val message = "$name at $bpm is $tempo"
            assertTrue(message, tempo.confidence >= 0.15f)
            // fast songs may be counted at half their pace, which goes along with them just as well
            val counted = if (bpm >= 120 && tempo.bpm < bpm * 0.6) bpm / 2 else bpm
            if (abs(tempo.bpm - counted) > 0.2) { mistaken += message; assertTrue(message, bpm >= 120); continue }
            assertOnBeat(message, bpm, 0.41, tempo.firstBeat)
            assertOnBeat(message, bpm, 0.41, tempo.lastBeat)
            assertTrue(message, tempo.firstBeat < 60 / tempo.bpm && tempo.lastBeat in 89.9f - 60 / tempo.bpm..90f)
        }
        // a few fast rhythms also fit another tempo, such as three beats in the time of four
        assertTrue("$mistaken", mistaken.size <= 4)
    }

    @Test fun houseMusicIsNotTakenForHalfAsFast() {
        for (bpm in 118..132) assertEquals(bpm.toDouble(), TempoMeter.measure(song(bpm.toDouble(), house), 0.02).bpm.toDouble(), 0.2)
    }

    @Test fun aKickOnEveryBeatIsCountedHoweverFast() {
        for (bpm in listOf(136.0, 140.0, 145.5, 150.0, 165.0, 178.0)) {
            val techno = kick(0.0, 1.0, 2.0, 3.0) + hats(*DoubleArray(16) { it / 4.0 })
            assertEquals(bpm, TempoMeter.measure(song(bpm, techno), 0.02).bpm.toDouble(), 0.2)
        }
    }

    @Test fun aLoudBassBetweenTheBeatsDoesNotSlowASongToTwoThirds() {
        val trance = kick(0.0, 1.0, 2.0, 3.0) + listOf(0.5, 1.5, 2.5, 3.5).map { Hit(it, 0.8, 60.0) }
        val measured = (110..178).associateWith { TempoMeter.measure(song(it.toDouble(), trance), 0.02).bpm }
        assertEquals("$measured", emptyMap<Int, Float>(), measured.filter { (bpm, found) -> abs(found - bpm) > 0.2 })
    }

    @Test fun aLoudBassInTripletsDoesNotSpeedASongUp() {
        val shuffle = kick(0.0, 1.0, 2.0, 3.0) + (0..3).flatMap { listOf(it + 1 / 3.0, it + 2 / 3.0) }.map { Hit(it, 0.85, 60.0) }
        val measured = (88..119).associateWith { TempoMeter.measure(song(it.toDouble(), shuffle), 0.02).bpm }
        assertEquals("$measured", emptyMap<Int, Float>(), measured.filter { (bpm, found) -> abs(found - bpm) > 0.2 })
    }

    @Test fun theBeatIsCarriedIntoAnIntroWithoutDrums() {
        val tempo = TempoMeter.measure(song(124.0, house, lead = 0.2, seconds = 120, drumsFrom = 31.0), 0.02)
        assertEquals(124.0, tempo.bpm.toDouble(), 0.2)
        assertOnBeat("intro", 124.0, 0.2, tempo.firstBeat)
    }

    @Test fun slicesOfAnyLengthGiveTheSameTempo() {
        // 220 samples at 11025 Hz
        val slice = 220.0 / 11025
        val beats = List((60 / slice).toInt()) { if ((it * slice) % 0.5 < slice) 0.8f else 0.05f }
        assertEquals(120.0, TempoMeter.measure(beats, slice).bpm.toDouble(), 0.05)
    }

    @Test fun whatHasNoBeatGetsNone() {
        val random = Random(4)
        fun slices(level: (Double) -> Double) = List(6000) { (level(it * 0.02) * (1 + random.nextGaussian() * 0.01)).toFloat() }
        val quiet = mapOf(
            "noise" to slices { 0.1 + random.nextGaussian() * 0.02 },
            "slow pads" to slices { 0.1 + 0.09 * sin(2 * PI * 0.11 * it) },
            "a steady tone" to slices { 0.1 },
            "a fade" to slices { 0.2 * (it / 120) },
            "scattered hits" to slices { if (random.nextInt(25) == 0) 0.6 else 0.02 },
            "silence" to List(6000) { 0f },
            "broken samples" to slices { if (it > 60) Double.NaN else 0.1 },
            "a jingle" to song(120.0, house, seconds = 8),
        )
        for ((name, loudness) in quiet) assertEquals(name, 0f, TempoMeter.measure(loudness, 0.02).bpm, 0f)
    }

    @Test fun songsGoAlongAtTheSameHalfOrTwiceThePace() {
        assertEquals(124f / 126f, TempoMeter.pace(126f, 124f), 0.0001f)
        assertEquals(70f / 71f, TempoMeter.pace(71f, 140f), 0.0001f)
        assertEquals(142f / 140f, TempoMeter.pace(140f, 71f), 0.0001f)
    }
}
