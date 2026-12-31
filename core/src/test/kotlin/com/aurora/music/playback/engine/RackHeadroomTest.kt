package com.aurora.music.playback.engine

import com.aurora.music.data.*
import com.aurora.music.playback.ImpulseResponse
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import kotlin.math.*

class RackHeadroomTest {
    private fun node(kind: RackNodeKind, audio: AudioPrefs = AudioPrefs()) =
        ProcessingRackNode(UUID.randomUUID().toString(), kind.name, kind, audio = audio)
    private fun rack(vararg nodes: ProcessingRackNode) = ProcessingRack(enabled = true, nodes = nodes.toList(), autoHeadroom = true)

    @Test fun unityAndCutsDoNotRaiseOrReduceInput() {
        assertEquals(0.0, RackHeadroomAnalyzer.analyze(rack(), 48_000, null).attenuationDb, 0.0)
        assertEquals(0.0, RackHeadroomAnalyzer.analyze(rack(node(RackNodeKind.GAIN, AudioPrefs(dspPreampDb = -6f))), 96_000, null).attenuationDb, 0.0)
    }

    @Test fun combinedGainStereoCrossfeedAndFirAreIncluded() {
        val graph = rack(node(RackNodeKind.GAIN, AudioPrefs(dspPreampDb = 6f)),
            node(RackNodeKind.STEREO, AudioPrefs(dspWidth = 2f)),
            node(RackNodeKind.CROSSFEED, AudioPrefs(dspCrossfeed = 1f)), node(RackNodeKind.CONVOLUTION))
        val impulse = ImpulseResponse(floatArrayOf(1f, -1f), floatArrayOf(.5f), 48_000)
        val estimate = RackHeadroomAnalyzer.analyze(graph, 48_000, impulse)
        // widening is loudest for the side and the crossfeed for the middle, so the two do not add up in full
        assertTrue(estimate.estimatedBoostDb < 6 + 20 * log10(2.0 * 1.5 * 2) - 1)
        assertEquals(20.13, estimate.estimatedBoostDb, .05)
        assertEquals(-estimate.estimatedBoostDb - 1, estimate.attenuationDb, 1e-8)
        assertTrue(estimate.firBound)
        val bypass = graph.copy(nodes = graph.nodes.map { it.copy(bypass = true) })
        assertEquals(0.0, RackHeadroomAnalyzer.analyze(bypass, 48_000, impulse).attenuationDb, 0.0)
    }

    @Test fun aRoomImpulseCostsNoMoreThanItsLoudestTone() {
        val random = java.util.Random(7)
        fun room() = FloatArray(48_000) { (random.nextGaussian() * exp(-6.9 * it / 48_000)).toFloat() }
        fun loudest(taps: FloatArray): DoubleArray {
            val real = DoubleArray(262_144) { taps.getOrElse(it) { 0f }.toDouble() }; val imaginary = DoubleArray(262_144)
            PrecisionFft(262_144).transform(real, imaginary, false)
            return DoubleArray(131_073) { hypot(real[it], imaginary[it]) }
        }
        val left = room(); val right = room()
        val impulse = ImpulseResponse(left, right, 48_000)
        val expected = 20 * log10(max(loudest(left).max(), loudest(right).max()))
        val stage = node(RackNodeKind.CONVOLUTION)
        val estimate = RackHeadroomAnalyzer.analyze(rack(stage), 48_000, impulse)
        assertEquals(-expected - 1, estimate.attenuationDb, .5)
        // the same room from the library, by itself and behind other stages
        val library = stage.copy(impulseId = "room")
        assertEquals(estimate.attenuationDb, RackHeadroomAnalyzer.analyze(rack(library), 48_000, null, mapOf("room" to impulse)).attenuationDb, 1e-9)
        assertEquals(estimate.attenuationDb - 6, RackHeadroomAnalyzer.analyze(rack(node(RackNodeKind.GAIN, AudioPrefs(dspPreampDb = 6f)), stage), 48_000, impulse).attenuationDb, 1e-6)
    }

    @Test fun highQBoostCompensationMatchesProcessedToneAtBothRates() {
        for (rate in listOf(48_000, 96_000)) {
            val eq = node(RackNodeKind.EQ, AudioPrefs(dspGraphicBands = emptyList(), dspParametric = listOf(ParamBand(3000f, 12f, 40f))))
            val graph = ProductionSerialRack.compile(rack(eq), rate, null)
            assertEquals(-13.0, requireNotNull(graph.headroom).attenuationDb, .001)
            var outputPeak = 0.0
            repeat(400) { part ->
                val input = AudioBlock(graph.format, 256).apply {
                    begin(256)
                    for (i in 0 until 256) {
                        val sample = .5 * sin(2 * PI * 3000 * (part * 256 + i) / rate)
                        samples[i * 2] = sample; samples[i * 2 + 1] = sample
                    }
                }
                assertTrue(graph.queueInput(input))
                val output = requireNotNull(graph.getOutput())
                if (part > 300) outputPeak = max(outputPeak, output.samples.take(output.sampleCount).maxOf(::abs))
            }
            assertEquals(.5 * 10.0.pow(-1.0 / 20), outputPeak, 1e-6)
        }
    }

    @Test fun wetChannelSelectionAndNonlinearLimitAreExplicit() {
        val eq = node(RackNodeKind.EQ, AudioPrefs(dspGraphicBands = emptyList(), dspParametric = listOf(ParamBand(1000f, 6f, 1f))))
            .copy(eqChannel = RackEqChannel.LEFT, wet = .5f)
        val expected = 20 * log10(.5 + .5 * 10.0.pow(.3))
        assertEquals(expected, RackHeadroomAnalyzer.analyze(rack(eq), 48_000, null).estimatedBoostDb, .001)
        val sat = node(RackNodeKind.SATURATION, AudioPrefs(dspSaturation = .5f))
        assertTrue(RackHeadroomAnalyzer.analyze(rack(eq, sat), 48_000, null).nonlinear)
        assertNull(ProductionSerialRack.compile(rack(eq).copy(autoHeadroom = false), 48_000, null).headroom)
    }

    @Test fun aStageAtRestCostsNothingAndAParallelOneOnlyWhatItAdds() {
        fun boost(rack: ProcessingRack) = RackHeadroomAnalyzer.analyze(rack, 48_000, null).estimatedBoostDb
        val split = node(RackNodeKind.MULTIBAND)
        for (stage in listOf(split, node(RackNodeKind.DYNAMIC_EQ), node(RackNodeKind.DYNAMICS), node(RackNodeKind.UTILITY),
            node(RackNodeKind.DYNAMICS).copy(dynamics = RackDynamicsEffect(RackDynamicsMode.DEESSER)))) assertEquals(stage.name, 0.0, boost(rack(stage)), .01)
        assertEquals(20 * log10(2.0), boost(rack(split.copy(inputs = listOf(RackInput()))).copy(output = listOf(RackInput(split.id), RackInput()))), .01)
        // a make-up gain is still counted in its own band
        assertEquals(6.0, boost(rack(split.copy(multiband = RackMultiband(bands = List(3) { RackDynamics(makeupDb = if (it == 1) 6.0 else 0.0) })))), .2)
    }

    @Test fun noToneComesOutLouderThanTheEstimate() {
        val rate = 48_000
        val stages = listOf(
            rack(node(RackNodeKind.MULTIBAND).copy(multiband = RackMultiband(bands = List(3) { RackDynamics(makeupDb = 6.0 - 3 * it) }))),
            rack(node(RackNodeKind.DYNAMIC_EQ).copy(dynamic = RackDynamicEq(upward = true, dynamics = RackDynamics(thresholdDb = -6.0, ratio = 20.0, makeupDb = 3.0)))),
            rack(node(RackNodeKind.TONE).copy(tone = RackTone(RackToneMode.EXCITER, 12.0, .5))),
            rack(node(RackNodeKind.TONE).copy(tone = RackTone(RackToneMode.TUBE, 12.0, 1.0))),
            rack(node(RackNodeKind.MODULATION).copy(modulation = RackModulation(RackModulationMode.PHASER, .5, 1.0, 0.0, .6))),
            rack(node(RackNodeKind.UTILITY).copy(utility = RackUtility(monoBassHz = 120.0, dcBlock = true))),
            rack(node(RackNodeKind.STEREO, AudioPrefs(dspWidth = 2f)), node(RackNodeKind.CROSSFEED, AudioPrefs(dspCrossfeed = 1f))),
            rack(node(RackNodeKind.EQ, AudioPrefs(dspParametric = listOf(ParamBand(200f, 9f, 2f)))).copy(eqPhase = RackEqPhase.LINEAR)))
        for (rack in stages) {
            val estimate = RackHeadroomAnalyzer.analyze(rack, rate, null).estimatedBoostDb
            for (hz in listOf(50.0, 200.0, 1_000.0, 5_000.0)) for (turn in listOf(0.0, PI / 2, PI)) {
                val graph = ProductionSerialRack.compile(rack, rate, null); val block = AudioBlock(graph.format, 256); var loudest = 0.0
                for (part in 0 until 300) {
                    block.begin(256)
                    for (i in 0 until 512) { val n = part * 256 + i / 2; block.samples[i] = .05 * min(1.0, n / 9_600.0) * sin(2 * PI * hz * n / rate + i % 2 * turn) }
                    assertTrue(graph.queueInput(block))
                    while (true) { val out = graph.getOutput() ?: break; for (i in 0 until out.sampleCount) loudest = max(loudest, abs(out.samples[i])) }
                }
                assertTrue("${rack.nodes.map { it.kind }} at $hz: ${20 * log10(loudest / .05)} over $estimate", 20 * log10(loudest / .05) < estimate + .1)
            }
        }
    }

    @Test fun stackedExtremeBoostsNeverYieldNanAttenuation() {
        val stages = Array(4) { node(RackNodeKind.EQ, AudioPrefs(dspGraphicBands = emptyList(),
            dspParametric = List(64) { ParamBand(1000f, 30f, 1f) })) }
        val result = RackHeadroomAnalyzer.analyze(rack(*stages), 48_000, null)
        assertTrue(result.estimatedBoostDb.isFinite())
        assertEquals(7680.0, result.estimatedBoostDb, .001)
        assertTrue(result.attenuationDb.isFinite())
        assertEquals(0.0, result.gain, 0.0)
    }
}
