package com.aurora.music.playback.engine

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.EqCurve
import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.ParamBand
import com.aurora.music.data.ParsedEq
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackNodeKind
import com.aurora.music.playback.DspParams
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

class CorrectionStageTest {
    private val format = AudioStreamFormat(48_000, ChannelLayout.STEREO)
    private val correction = HeadphoneCorrection("HD 600", ParsedEq(-6f, listOf(ParamBand(1000f, 4f, 1f), ParamBand(200f, -3f, 2f))))
    private val neutral = DspParams(limiterEnabled = false, graphicFreqs = floatArrayOf(24_000f))

    private fun node(kind: RackNodeKind, audio: AudioPrefs) =
        ProcessingRackNode(UUID.nameUUIDFromBytes(kind.name.toByteArray()).toString(), kind.name, kind, audio = audio)
    private fun tone(level: Double) = DoubleArray(9_600 * 2) { level * sin(2 * PI * 1000 * (it / 2) / 48_000) }
    private fun legacy(correction: HeadphoneCorrection?, enabled: Boolean = false, params: DspParams = neutral) =
        ProductionSerialRack.compileLegacy(48_000, params, enabled, false, 0f, null, correction)

    private fun play(graph: ProductionSerialRack, input: DoubleArray): DoubleArray {
        val heard = ArrayList<Double>()
        fun drain() { while (true) { val b = graph.getOutput() ?: break; repeat(b.sampleCount) { heard += b.samples[it] } } }
        for (first in 0 until input.size / 2 step 256) {
            val count = minOf(256, input.size / 2 - first)
            val block = AudioBlock(format, 256)
            block.begin(count, first * 1_000_000L / 48_000, first.toLong())
            input.copyInto(block.samples, 0, first * 2, (first + count) * 2)
            var tries = 0
            while (!graph.queueInput(block)) { drain(); check(tries++ < 20) }
            drain()
        }
        return heard.toDoubleArray()
    }

    @Test fun itRunsBeforeTheRackAndNotAfterIt() {
        val gain = node(RackNodeKind.GAIN, AudioPrefs(dspPreampDb = -6f))
        val filters = node(RackNodeKind.EQ, AudioPrefs(dspGraphicBands = emptyList(), dspParametric = correction.eq.bands))
        val saturation = node(RackNodeKind.SATURATION, AudioPrefs(dspSaturation = .8f))
        val expected = play(ProductionSerialRack.compile(ProcessingRack(enabled = true, nodes = listOf(gain, filters, saturation)), 48_000, null), tone(.7))
        val corrected = play(ProductionSerialRack.compile(ProcessingRack(enabled = true, nodes = listOf(saturation)), 48_000, null, correction = correction), tone(.7))
        assertArrayEquals(expected, corrected, 1e-6)
    }

    @Test fun itPlaysTheCurveItWasMadeWith() {
        val treble = HeadphoneCorrection("Treble", ParsedEq(-7f, listOf(ParamBand(16_000f, 6f, 1f))), curve = EqCurve.MATCHED)
        fun rack(curve: EqCurve) = ProcessingRack(enabled = true, nodes = listOf(node(RackNodeKind.GAIN, AudioPrefs(dspPreampDb = -7f)),
            node(RackNodeKind.EQ, AudioPrefs(dspGraphicBands = emptyList(), dspParametric = treble.eq.bands, dspEqCurve = curve))))
        val input = DoubleArray(9_600 * 2) { .5 * sin(2 * PI * 15_000 * (it / 2) / 48_000) }
        val heard = play(legacy(treble), input)
        fun apart(curve: EqCurve) = play(ProductionSerialRack.compile(rack(curve), 48_000, null), input).zip(heard) { a, b -> abs(a - b) }.max()
        assertEquals(0.0, apart(EqCurve.MATCHED), 1e-9)
        assertTrue(apart(EqCurve.COMPATIBLE) > .01)
    }

    @Test fun itRunsWithTheEqualizerOnAndOff() {
        val alone = play(legacy(correction), tone(.5))
        val withEq = play(legacy(correction, true, neutral.copy(preampDb = -6f)), tone(.5))
        assertEquals(.5 * 10.0.pow(-2.0 / 20), alone.drop(9_600).maxOf { abs(it) }, .01)
        for (i in alone.indices) assertEquals(alone[i] * 10.0.pow(-6.0 / 20), withEq[i], 1e-9)
    }

    @Test fun itsBoostsNeverGoOverFullScale() {
        val hot = CorrectionStage(HeadphoneCorrection("Hot", ParsedEq(0f, listOf(ParamBand(1000f, 6f, 1f)))), 48_000)
        assertEquals(-6.0, hot.preampDb, .01)
        assertTrue(hot.description, hot.description.startsWith("Headphone correction: Hot (-6.0 dB") && "lowered" in hot.description)
        assertEquals("Headphone correction: HD 600 (-6.0 dB)", CorrectionStage(correction, 48_000).description)
    }

    @Test fun autoHeadroomCountsWhatTheCorrectionLeaves() {
        val boost = node(RackNodeKind.EQ, AudioPrefs(dspGraphicBands = emptyList(), dspParametric = listOf(ParamBand(1000f, 6f, 1f))))
        val rack = ProcessingRack(enabled = true, autoHeadroom = true, nodes = listOf(boost))
        fun boostDb(correction: HeadphoneCorrection?) = ProductionSerialRack.compile(rack, 48_000, null, correction = correction).headroom!!.estimatedBoostDb
        assertEquals(6.0, boostDb(null), .05)
        assertEquals("4 dB up behind a preamp of -6 dB", 4.0, boostDb(correction), .3)
    }

    @Test fun leftFiltersStayOnTheirSide() {
        val left = HeadphoneCorrection("Left", ParsedEq(0f, emptyList(), left = listOf(ParamBand(1000f, -6f, 1f))))
        val heard = play(legacy(left), tone(.5)).drop(9_600)
        assertEquals(.25, heard.filterIndexed { i, _ -> i % 2 == 0 }.maxOf { abs(it) }, .01)
        assertEquals(.5, heard.filterIndexed { i, _ -> i % 2 == 1 }.maxOf { abs(it) }, 1e-9)
    }

    @Test fun withoutOneNothingIsNamedOrChanged() {
        val graph = legacy(null)
        assertNull(graph.correction)
        assertArrayEquals(tone(.5), play(graph, tone(.5)), 0.0)
    }
}
