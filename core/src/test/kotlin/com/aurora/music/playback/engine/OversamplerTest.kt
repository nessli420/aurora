package com.aurora.music.playback.engine

import com.aurora.music.data.RackTone
import com.aurora.music.data.RackToneMode
import com.aurora.music.playback.measure.AudioMeasure
import com.aurora.music.playback.measure.AudioMeasure.db
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class OversamplerTest {
    private val factors = listOf(2, 4, 8)

    private fun through(factor: Int, input: DoubleArray): DoubleArray {
        val oversampler = Oversampler(factor); val output = DoubleArray(input.size); val chunk = DoubleArray(Oversampler.MAX_FRAMES)
        for (at in input.indices step chunk.size) {
            val count = min(chunk.size, input.size - at)
            input.copyInto(chunk, 0, at, at + count)
            oversampler.raise(chunk, count); oversampler.lower(chunk, count)
            chunk.copyInto(output, at, 0, count)
        }
        return output
    }

    @Test fun nothingUpTo20KilohertzGetsQuieterAndTheDelayIsAWholeNumber() {
        for (factor in factors) {
            val output = through(factor, DoubleArray(4096).also { it[0] = 1.0 })
            val latency = Oversampler.latencyFrames(factor)
            assertEquals(latency, output.indices.maxBy { abs(output[it]) })
            for (i in 0..latency) assertEquals(output[latency - i], output[latency + i], 1e-15)
            val worst = AudioMeasure.response(output, AudioMeasure.sweep(20.0, 20_000.0), 44_100).maxOf(::abs)
            assertTrue("$factor $worst", worst < .001)
        }
    }

    @Test fun imagesAndEverythingFrom24KilohertzOnAre100DecibelsDown() {
        val frames = AudioMeasure.FRAMES
        for (factor in factors) {
            val high = 44_100 * factor
            for (f in listOf(1_000.0, 10_000.0, 19_990.0)) {
                val oversampler = Oversampler(factor); val raised = DoubleArray(frames * 2)
                val hz = (f * frames / high).roundToInt() * high.toDouble() / frames
                val input = AudioMeasure.tone(hz, 44_100, raised.size / factor, 1.0)
                for (at in input.indices step 256) oversampler.raise(input.copyOfRange(at, at + 256), 256).copyInto(raised, at * factor, 0, 256 * factor)
                val levels = AudioMeasure.spectrum(raised.copyOfRange(frames, frames * 2))
                val own = (hz * frames / high).roundToInt()
                val image = levels.indices.filter { it != own }.maxOf { levels[it] }
                assertTrue("$factor times, image of $f: ${db(image)}", db(image) < -100)
            }
            for (f in listOf(24_110.0, 25_000.0, 30_000.0, 40_000.0)) {
                val oversampler = Oversampler(factor); val output = DoubleArray(8192); val chunk = DoubleArray(256)
                for (at in output.indices step 256) {
                    val raised = oversampler.raise(DoubleArray(256), 256)
                    for (i in 0 until 256 * factor) raised[i] = sin(2 * PI * ((f * (at * factor + i) / high) % 1.0))
                    oversampler.lower(chunk, 256); chunk.copyInto(output, at)
                }
                val left = AudioMeasure.peak(output.copyOfRange(4096, 8192))
                assertTrue("$factor times, alias of $f: ${db(left)}", db(left) < -100)
            }
        }
    }

    private fun play(input: DoubleArray, process: (AudioBlock) -> Unit): DoubleArray {
        val block = AudioBlock(AudioStreamFormat(44_100, ChannelLayout.STEREO), 512); val output = DoubleArray(input.size)
        for (at in input.indices step 512) {
            val count = min(512, input.size - at)
            block.begin(count)
            for (i in 0 until count) { block.samples[i * 2] = input[at + i]; block.samples[i * 2 + 1] = input[at + i] }
            process(block)
            for (i in 0 until count) output[at + i] = block.samples[i * 2]
        }
        return output
    }

    @Test fun quietTrebleComesOutOfEveryToneStageAndTheSaturatorUnchanged() {
        val quiet = DoubleArray(4096).also { it[0] = 1e-4 }
        fun treble(output: DoubleArray) = AudioMeasure.response(output, listOf(18_000.0, 20_000.0), 44_100).map { it + 80 }
        for (factor in factors) {
            for (mode in listOf(RackToneMode.TAPE, RackToneMode.TUBE)) {
                val kernel = ToneKernel(RackTone(mode, driveDb = 6.0, amount = 1.0, oversampling = factor), 44_100)
                assertEquals(Oversampler.latencyFrames(factor), kernel.latencyFrames)
                assertTrue("$mode $factor", treble(play(quiet, { kernel.process(it) })).all { abs(it) < .1 })
            }
            assertTrue("$factor", treble(play(quiet, OversampledSaturator(factor, .5, 44_100)::process)).all { abs(it) < .1 })
        }
    }

    @Test fun fourTimesFoldsFarLessBackThanTwoTimes() {
        val f = AudioMeasure.fitting(9_000.0, 44_100)
        val folded = factors.map { factor ->
            val kernel = ToneKernel(RackTone(RackToneMode.TAPE, driveDb = 12.0, amount = 1.0, oversampling = factor), 44_100)
            db(AudioMeasure.analyze(play(AudioMeasure.tone(f, 44_100, AudioMeasure.FRAMES + 8192, 1.0), { kernel.process(it) }), f, 44_100).alias)
        }
        assertTrue("$folded", folded[0] > -35 && folded[1] < -60 && folded[2] < -90)
    }

    @Test fun aStageThatDoesNothingOnlyKeepsTheDelay() {
        val input = DoubleArray(2048) { sin(it * .37) }
        for (factor in factors) {
            val output = play(input, OversampledSaturator(factor, 0.0, 44_100)::process); val latency = Oversampler.latencyFrames(factor)
            assertArrayEquals(DoubleArray(input.size) { input.getOrElse(it - latency) { 0.0 } }, output, 0.0)
            val idle = ToneKernel(RackTone(RackToneMode.TAPE, amount = 0.0, oversampling = factor), 44_100)
            assertEquals(0, idle.latencyFrames)
            assertArrayEquals(input, play(input, { idle.process(it) }), 0.0)
        }
    }

}
