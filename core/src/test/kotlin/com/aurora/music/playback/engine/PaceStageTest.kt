package com.aurora.music.playback.engine

import com.aurora.music.playback.measure.AudioMeasure
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

class PaceStageTest {
    private fun run(stage: PaceStage, input: DoubleArray, chunk: Int = 1_024): DoubleArray {
        val frames = input.size / 2
        val out = DoubleArray((stage.pace.framesOf(frames.toLong(), stage.sourceRate).toInt() + stage.stepFrames * 2) * 2)
        var fed = 0
        var made = 0
        while (!stage.isEnded) {
            val step = stage.step(out, made)
            assertTrue(step <= stage.stepFrames)
            made += step
            if (step > 0) continue
            if (fed == frames) stage.finish() else {
                val count = minOf(chunk, frames - fed)
                stage.push(input, count, fed)
                fed += count
            }
        }
        return out.copyOf(made * 2)
    }

    private fun play(mono: DoubleArray, rate: Int, pace: Pace, filter: ResamplerQuality = ResamplerQuality.HIGH) =
        AudioMeasure.left(run(PaceStage(rate, pace, filter), AudioMeasure.stereo(mono)))

    private fun convert(mono: DoubleArray, from: Int, to: Int) = if (from == to) mono else BandlimitedResampler(from, to, 1).let { converter ->
        val out = DoubleArray((mono.size.toDouble() * to / from).toInt() + 64)
        var fed = 0
        var made = 0
        while (!converter.isEnded) {
            if (fed < mono.size) fed += converter.queueInput(mono, fed, minOf(1_024, mono.size - fed)) else converter.queueEndOfInput()
            made += converter.readOutput(out, made, out.size - made)
        }
        out.copyOf(made)
    }

    // from the first to the last upward crossing, each found between two samples
    private fun pitchOf(tone: DoubleArray, rate: Int): Double {
        val rises = (1 until tone.size).filter { tone[it - 1] < 0 && tone[it] >= 0 }.map { it - tone[it] / (tone[it] - tone[it - 1]) }
        return (rises.size - 1) * rate / (rises.last() - rises.first())
    }

    private fun middle(x: DoubleArray) = x.copyOfRange(x.size / 10, x.size - x.size / 10)

    @Test fun aToneComesOutAtEverySemitoneWithItsLevelAndLength() {
        val rate = 44_100
        for (speed in listOf(0.5, 1.0, 2.0)) for (semitones in -6..6) {
            val frames = (rate * 2 * speed).toInt()
            val out = play(AudioMeasure.tone(440.0, rate, frames, 0.5), rate, Pace.of(speed, semitones, true))
            val name = "$semitones at $speed"
            assertEquals(name, frames / speed, out.size.toDouble(), 2.0)
            assertEquals(name, 0.0, 1_200 * log2(pitchOf(middle(out), rate) / 440) - 100 * semitones, 1.0)
            assertEquals(name, 0.0, AudioMeasure.db(AudioMeasure.rms(middle(out)) / 0.35355), 0.1)
        }
    }

    @Test fun theLengthIsTheSpeedsWhateverThePitch() {
        for (speed in listOf(0.5, 0.75, 1.1, 2.0)) for (semitones in listOf(-6, -3, 0, 6)) for (rate in listOf(22_050, 48_000)) for (frames in listOf(1, 1_000, 70_000)) {
            val pace = Pace.of(speed, semitones, true)
            val out = run(PaceStage(rate, pace), DoubleArray(frames * 2) { 0.1 })
            assertEquals("$frames at $speed, $semitones, $rate", pace.framesOf(frames.toLong(), rate).toDouble(), out.size / 2.0, 2.0)
            assertEquals(frames * (pace.rateOf(rate) / rate) / speed, out.size / 2.0, 3.0)
        }
    }

    @Test fun aPitchThatFollowsTheSpeedNeverNeedsTheStretcher() {
        val steps = (10..40).map { it * 0.05f }
        // a saved speed or one from a preset may lie anywhere
        for (speed in steps + listOf(1.1f, 1.35f, 1.2345f, 0.5001f, 1.9999f)) {
            val pace = Pace.of(speed.toDouble(), 5, false)
            assertFalse("$speed", pace.stretches)
            assertEquals(speed.toDouble(), pace.speed, 0.0004)
            val steady = Pace.of(speed.toDouble(), 0, true)
            assertFalse("$speed", steady.changesPitch)
            assertEquals(pace.speed, steady.speed, 0.0)
        }
        assertEquals(Pace.NONE, Pace.of(1.0, 3, false))
        assertEquals(Pace.NONE, Pace.of(1.0, 0, true))
        assertFalse(Pace.of(1.0, 3, true) == Pace.NONE)
        for (semitones in -6..6) assertEquals(2.0.pow(semitones / 12.0), Pace.of(1.0, semitones, true).let { 1 / it.tempo }, 0.0004)
    }

    @Test fun withoutAChangeEverySampleStays() {
        val random = Random(5)
        val noise = DoubleArray(20_002) { random.nextGaussian() * 0.1 }
        assertArrayEquals(noise, run(PaceStage(44_100, Pace.NONE), noise, 777), 0.0)
    }

    @Test fun theSizeOfThePiecesPutInDoesNotMatterAndAResetStartsOver() {
        val tone = AudioMeasure.stereo(AudioMeasure.tone(300.0, 44_100, 30_000, 0.5), AudioMeasure.tone(500.0, 44_100, 30_000, 0.5))
        for (pace in listOf(Pace.of(1.25, 3, true), Pace.of(1.25, 0, false), Pace.of(0.8, 0, true))) {
            val stage = PaceStage(44_100, pace)
            val once = run(stage, tone, 7)
            stage.reset()
            assertArrayEquals(once, run(stage, tone, 20_000), 0.0)
            stage.reset()
            stage.push(DoubleArray(20_000) { 0.9 }, 10_000)
            stage.step(DoubleArray(stage.stepFrames * 2))
            stage.reset()
            assertArrayEquals(once, run(stage, tone), 0.0)
        }
    }

    @Test fun raisedTrebleDisappearsInsteadOfFoldingBack() {
        val out = play(AudioMeasure.tone(17_000.0, 44_100, 88_200, 0.5), 44_100, Pace.of(1.0, 6, true))
        assertTrue("${AudioMeasure.peak(middle(out))}", AudioMeasure.peak(middle(out)) < 1e-6)
    }

    // what the chain made of a speed before the stage existed: the file's rate times the speed, straight to the output's
    @Test fun aTurntableSoundsLikeBefore() {
        val random = Random(9)
        for (rate in listOf(8_000, 22_050, 24_000, 44_100, 48_000)) for (speed in listOf(0.5, 1.5, 2.0)) {
            val tones = List(12) { Triple(60 * (rate * 0.4 / 60).pow(it / 11.0), 0.07, random.nextDouble()) }.filter { it.first * speed < 19_000 }
            val frames = rate * 2
            val music = DoubleArray(frames)
            for ((hertz, level, phase) in tones) AudioMeasure.tone(hertz, rate, frames, level, phase).forEachIndexed { i, value -> music[i] += value }
            val stage = PaceStage(rate, Pace.of(speed, 0, false))
            val now = convert(AudioMeasure.left(run(stage, AudioMeasure.stereo(music))), stage.outputRate, 48_000)
            val before = convert(music, (rate * speed).roundToInt(), 48_000)
            assertEquals("$rate at $speed", before.size.toDouble(), now.size.toDouble(), 2.0)
            val apart = DoubleArray(minOf(now.size, before.size)) { now[it] - before[it] }
            assertTrue("$rate at $speed ${AudioMeasure.peak(middle(apart))}", AudioMeasure.peak(middle(apart)) < 1e-5)
        }
    }

    @Test fun aLowRateFileKeepsItsTrebleWhenItIsRaised() {
        for (rate in listOf(8_000, 22_050, 24_000, 32_000)) for (pace in listOf(Pace.of(1.5, 0, false), Pace.of(2.0, 0, false), Pace.of(1.0, 6, true))) {
            val hertz = minOf(0.43 * rate, 19_000 * pace.tempo / pace.speed)
            val out = play(AudioMeasure.tone(hertz, rate, rate * 2, 0.5), rate, pace)
            assertEquals("$hertz of $rate at $pace", 0.0, AudioMeasure.db(AudioMeasure.rms(middle(out)) / 0.35355), 0.2)
        }
    }

    @Test fun theLowestAndTheHighestRatesPlay() {
        for ((rate, pace) in listOf(8_000 to Pace.of(0.5, 0, false), 8_000 to Pace.of(0.5, -6, true), 705_600 to Pace.of(1.1, 0, false), 705_600 to Pace.of(1.1, 6, true), 768_000 to Pace.of(2.0, 0, false))) {
            val frames = rate / 2
            val out = play(AudioMeasure.tone(440.0, rate, frames, 0.5), rate, pace)
            assertEquals("$rate", frames / pace.speed, out.size.toDouble(), 2.0)
            assertEquals("$rate", 0.0, AudioMeasure.db(AudioMeasure.rms(middle(out)) / 0.35355), 0.15)
        }
    }

    @Test fun theFilterIsTheChosenOneAndOnlyThereWhenThePitchChanges() {
        assertEquals(ResamplerQuality.MINIMUM_PHASE, PaceStage(44_100, Pace.of(1.0, 2, true), ResamplerQuality.MINIMUM_PHASE).quality)
        assertEquals(null, PaceStage(44_100, Pace.of(1.5, 0, true)).quality)
        // twice as fast at twice the rate is the file's own samples
        assertEquals(null, PaceStage(22_050, Pace.of(2.0, 0, false)).quality)
    }
}
