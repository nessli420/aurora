package com.aurora.music.playback.engine

import com.aurora.music.playback.measure.AudioMeasure
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

class TimeStretcherTest {
    private val rate = 48_000
    // half the speed with the highest pitch to twice the speed with the lowest
    private val tempos = listOf(0.3536, 0.5, 0.75, 1.25, 1.5, 2.0, 2.38, 2.83)

    private fun stretch(input: DoubleArray, tempo: Double, rate: Int = this.rate, chunk: Int = 1_024): DoubleArray {
        val stretcher = TimeStretcher(rate).also { it.tempo = tempo }
        val out = DoubleArray((input.size / tempo).toInt() + stretcher.hopFrames * 4)
        val frames = input.size / 2
        var fed = 0
        var made = 0
        while (!stretcher.isEnded) {
            val step = stretcher.step(out, made)
            made += step
            if (step > 0) continue
            if (fed == frames) stretcher.finish() else {
                val count = minOf(chunk, frames - fed)
                stretcher.push(input, count, fed)
                fed += count
            }
        }
        return out.copyOf(made * 2)
    }

    @Test fun theLengthFollowsTheTempoToTheFrame() {
        for (tempo in tempos) for (frames in listOf(1, 1_000, 30_000, 100_000)) {
            val out = stretch(DoubleArray(frames * 2) { 0.1 }, tempo)
            assertEquals("$frames at $tempo", frames / tempo, out.size / 2.0, 0.51)
        }
    }

    // the power that is not close to one of the notes, against that of the notes
    private fun astray(out: DoubleArray, notes: List<Double>): Double {
        val levels = AudioMeasure.spectrum(out.copyOfRange(rate / 10, rate / 10 + AudioMeasure.FRAMES))
        val bins = notes.flatMap { note -> (note * AudioMeasure.FRAMES / rate).roundToInt().let { it - 6..it + 6 } }.toSet()
        val (kept, rest) = levels.indices.drop(1).partition { it in bins }.let { (a, b) -> a.sumOf { levels[it] * levels[it] } to b.sumOf { levels[it] * levels[it] } }
        return 10 * log10(rest / kept)
    }

    @Test fun aToneKeepsItsPitchAndLevel() {
        val pitch = AudioMeasure.fitting(440.0, rate)
        for (tempo in tempos) {
            val out = AudioMeasure.left(stretch(AudioMeasure.stereo(AudioMeasure.tone(pitch, rate, (rate * 1.5 * tempo).toInt(), 0.5)), tempo))
            assertTrue("$tempo ${astray(out, listOf(pitch))}", astray(out, listOf(pitch)) < -25)
            assertEquals("$tempo", 0.35355, AudioMeasure.rms(out.copyOfRange(rate / 10, rate)), 0.004)
        }
    }

    // the pieces of a chord never fit exactly, and the old short fades left it only 6 to 14 dB above what they added
    @Test fun aChordStaysAChord() {
        val notes = listOf(110.0, 138.6, 164.8, 220.0, 329.6).map { AudioMeasure.fitting(it, rate) }
        for (tempo in tempos) {
            val frames = (rate * 1.5 * tempo).toInt()
            val chord = DoubleArray(frames)
            notes.forEachIndexed { i, note -> AudioMeasure.tone(note, rate, frames, 0.1, i.toDouble()).forEachIndexed { at, value -> chord[at] += value } }
            val out = AudioMeasure.left(stretch(AudioMeasure.stereo(chord), tempo))
            assertTrue("$tempo ${astray(out, notes)}", astray(out, notes) < if (tempo > 2) -16.5 else -17.0)
        }
    }

    @Test fun noiseKeepsItsLevel() {
        val random = Random(7)
        val noise = DoubleArray(rate * 4) { random.nextGaussian() * 0.1 }
        for (tempo in tempos) assertEquals("$tempo", 0.0, AudioMeasure.db(AudioMeasure.rms(stretch(noise, tempo)) / AudioMeasure.rms(noise)), 0.3)
    }

    @Test fun aTempoOfOneChangesNothing() {
        val random = Random(3)
        val noise = DoubleArray(rate) { random.nextGaussian() * 0.1 }
        assertArrayEquals(noise, stretch(noise, 1.0), 1e-12)
    }

    @Test fun theSizeOfThePiecesPutInDoesNotMatter() {
        val tone = AudioMeasure.stereo(AudioMeasure.tone(300.0, 44_100, 20_000, 0.5), AudioMeasure.tone(500.0, 44_100, 20_000, 0.5))
        assertArrayEquals(stretch(tone, 1.5, 44_100, 7), stretch(tone, 1.5, 44_100, 9_000), 0.0)
    }

    @Test fun oppositeChannelsAreNotLostToTheSearch() {
        val left = AudioMeasure.tone(AudioMeasure.fitting(440.0, rate), rate, rate * 2, 0.5)
        val out = AudioMeasure.left(stretch(AudioMeasure.stereo(left, DoubleArray(left.size) { -left[it] }), 1.25))
        val windows = (rate / 10 until out.size - rate / 5 step 480).map { at -> sqrt((at until at + 480).sumOf { out[it] * out[it] } / 480) }
        assertTrue(windows.all { abs(it / 0.35355 - 1) < 0.1 })
    }

    @Test fun aResetStartsOver() {
        val stretcher = TimeStretcher(rate).also { it.tempo = 2.0 }
        val out = DoubleArray(stretcher.hopFrames * 2)
        stretcher.push(DoubleArray(20_000) { 0.5 }, 10_000)
        stretcher.step(out, 0)
        stretcher.finish()
        stretcher.reset()
        assertEquals(0, stretcher.step(out, 0))
        stretcher.push(DoubleArray(20_000) { 0.25 }, 10_000)
        val count = stretcher.step(out, 0)
        assertTrue(count > 0)
        assertEquals(0.25, out[0], 0.0)
    }
}
