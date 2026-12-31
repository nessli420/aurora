package com.aurora.music.playback.engine

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.CrossfeedModel
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackNodeKind
import com.aurora.music.playback.DspParams
import com.aurora.music.playback.measure.AudioMeasure
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import kotlin.math.*

class CrossfeedTest {
    private val flat = listOf(CrossfeedModel.NATURAL, CrossfeedModel.CHU_MOY, CrossfeedModel.MEIER)
    private val spots = AudioMeasure.sweep(20.0, 20_000.0, 60)

    private fun coefficients(model: CrossfeedModel, strength: Float, rate: Int) =
        PrecisionDspCoeffBuilder.build(DspParams(crossfeed = strength, crossfeedModel = model, limiterEnabled = false), rate)

    private fun play(kernel: PrecisionEffectsKernel, coefficients: PrecisionDspCoefficients, rate: Int, input: DoubleArray): DoubleArray {
        val block = AudioBlock(AudioStreamFormat(rate, ChannelLayout.STEREO), 256)
        val output = DoubleArray(input.size)
        for (at in input.indices step 512) {
            val count = min(512, input.size - at)
            block.begin(count / 2); input.copyInto(block.samples, 0, at, at + count)
            kernel.process(block, coefficients); block.samples.copyInto(output, at, 0, count)
        }
        return output
    }

    private fun impulse(model: CrossfeedModel, strength: Float, rate: Int, left: Double, right: Double): Pair<DoubleArray, DoubleArray> {
        val input = DoubleArray(rate / 4 * 2).also { it[0] = left; it[1] = right }
        val output = play(PrecisionEffectsKernel(AudioStreamFormat(rate, ChannelLayout.STEREO)), coefficients(model, strength, rate), rate, input)
        return DoubleArray(input.size / 2) { output[it * 2] } to DoubleArray(input.size / 2) { output[it * 2 + 1] }
    }

    @Test fun soundInTheMiddleStaysAsItIs() {
        for (rate in listOf(44_100, 192_000)) for (model in flat) for (strength in listOf(.3f, 1f)) {
            val (left, right) = impulse(model, strength, rate, 1.0, 1.0)
            assertTrue("$model $rate", AudioMeasure.response(left, spots, rate).all { abs(it) < .001 })
            assertArrayEquals(left, right, 0.0)
        }
        // the classic one is not flat, which is why there are others
        assertTrue(AudioMeasure.response(impulse(CrossfeedModel.CLASSIC, 1f, 44_100, 1.0, 1.0).first, listOf(30.0), 44_100)[0] > 3)
    }

    @Test fun theBassReachesTheOtherSideAsQuietAsTheModelSays() {
        for ((model, level) in flat.zip(listOf(4.5, 6.0, 9.5))) for (rate in listOf(44_100, 192_000)) {
            val (own, other) = impulse(model, 1f, rate, 1.0, 0.0)
            val near = AudioMeasure.response(own, listOf(20.0, 10_000.0), rate); val far = AudioMeasure.response(other, listOf(20.0, 10_000.0), rate)
            assertEquals(level, near[0] - far[0], .05)
            assertTrue("$model ${near[1] - far[1]}", near[1] - far[1] > 20)
        }
    }

    @Test fun theOtherSideIsAsLateAtEverySampleRate() {
        for (model in flat) {
            val delays = listOf(44_100, 48_000, 96_000, 192_000, 352_800, 768_000).map { rate ->
                val out = DoubleArray(2)
                CrossfeedCoefficients.of(model, 1.0, rate).response(2 * PI * 50 / rate, out)
                -atan2(out[1], out[0]) / (2 * PI * 50) * 1e6
            }
            assertTrue("$model $delays", delays.all { it in 260.0..310.0 } && delays.max() - delays.min() < 2)
        }
    }

    @Test fun changingTheModelOrTheStrengthDoesNotClick() {
        val rate = 48_000
        val input = DoubleArray(rate) { if (it % 2 == 0) .5 * sin(2 * PI * 200 * (it / 2) / rate) else 0.0 }
        val kernel = PrecisionEffectsKernel(AudioStreamFormat(rate, ChannelLayout.STEREO))
        val steps = listOf(CrossfeedModel.NATURAL to 0f, CrossfeedModel.NATURAL to 1f, CrossfeedModel.MEIER to 1f, CrossfeedModel.CHU_MOY to .2f,
            CrossfeedModel.CLASSIC to 1f, CrossfeedModel.NATURAL to 1f)
        val part = input.size / steps.size / 512 * 512
        val output = steps.flatMapIndexed { i, (model, strength) ->
            play(kernel, coefficients(model, strength, rate), rate, input.copyOfRange(i * part, (i + 1) * part)).asList()
        }
        for (channel in 0..1) {
            val samples = output.filterIndexed { i, _ -> i % 2 == channel }
            // the tone itself bends by .0004 a sample, a switch without a ramp by a hundred times more
            val bend = (2 until samples.size).maxOf { abs(samples[it] - 2 * samples[it - 1] + samples[it - 2]) }
            assertTrue("$channel $bend", bend < .004)
        }
    }

    @Test fun theRackStageSoundsLikeTheStandardChain() {
        val rate = 44_100
        val audio = AudioPrefs(dspLimiterEnabled = false, dspCrossfeed = .7f, dspCrossfeedModel = CrossfeedModel.CHU_MOY)
        val input = DoubleArray(2048) { sin(it * .11) * .4 }
        val stage = ProcessingRackNode(UUID(0, 1).toString(), "Crossfeed", RackNodeKind.CROSSFEED, audio = audio)
        val graph = ProductionSerialRack.compile(ProcessingRack(nodes = listOf(stage)), rate, null)
        val block = AudioBlock(AudioStreamFormat(rate, ChannelLayout.STEREO), 256); val output = ArrayList<Double>()
        for (at in input.indices step 512) {
            block.begin(256); input.copyInto(block.samples, 0, at, at + 512); assertTrue(graph.queueInput(block))
            while (true) { val out = graph.getOutput() ?: break; repeat(out.sampleCount) { output += out.samples[it] } }
        }
        val chain = play(PrecisionEffectsKernel(AudioStreamFormat(rate, ChannelLayout.STEREO)), coefficients(CrossfeedModel.CHU_MOY, .7f, rate), rate, input)
        assertArrayEquals(chain, output.toDoubleArray(), 1e-12)
    }
}
