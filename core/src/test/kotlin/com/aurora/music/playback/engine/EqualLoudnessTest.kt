package com.aurora.music.playback.engine

import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackInput
import com.aurora.music.data.RackLoudness
import com.aurora.music.data.RackLoudnessCurve
import com.aurora.music.data.RackNodeKind
import com.aurora.music.playback.PrecisionBlockProcessor
import com.aurora.music.playback.measure.AudioMeasure
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import kotlin.math.*

class EqualLoudnessTest {
    private val rate = 48_000
    private val wide = RackLoudness(referenceVolume = 1.0, bassCapDb = 12.0, trebleCapDb = 6.0)
    private fun level(frequency: Double, phon: Double) = EqualLoudness.levelDb(EqualLoudness.frequencies.indexOf(frequency), phon)

    @Test fun contoursAreThoseOfTheStandard() {
        for (phon in listOf(20.0, 40.0, 60.0, 80.0)) assertEquals(phon, level(1000.0, phon), .02)
        for ((f, db) in listOf(31.5 to 88.2, 63.0 to 73.1, 100.0 to 64.4, 4000.0 to 36.65)) assertEquals("$f", db, level(f, 40.0), .1)
    }

    private fun heard(settings: RackLoudness, sampleRate: Int = rate, setup: EqualLoudnessKernel.() -> Double): List<Double> {
        val kernel = EqualLoudnessKernel(settings, sampleRate); val volume = kernel.setup()
        val block = AudioBlock(AudioStreamFormat(sampleRate, ChannelLayout.STEREO), 1000); val output = DoubleArray(sampleRate / 2000 * 1000)
        for (at in output.indices step 1000) {
            block.begin(1000); block.samples.fill(0.0); if (at == 0) block.samples[0] = 1.0
            kernel.process(block, volume)
            for (i in 0 until 1000) output[at + i] = block.samples[i * 2]
        }
        return AudioMeasure.response(output, EqualLoudness.frequencies, sampleRate)
    }

    @Test fun theFiltersFollowTheDifferenceBetweenTwoContours() {
        for (sampleRate in listOf(44_100, 192_000)) for (below in listOf(10.0, 20.0)) {
            val curve = heard(wide, sampleRate) { AudioMeasure.ratio(-below) }
            for ((i, f) in EqualLoudness.frequencies.withIndex()) {
                val want = level(f, EqualLoudness.REFERENCE_PHON - below) - level(f, EqualLoudness.REFERENCE_PHON) + below
                assertEquals("$f Hz $below dB down at $sampleRate", want, curve[i], .4)
            }
        }
    }

    @Test fun nothingChangesAtTheReferenceAndTheLimitsHold() {
        assertTrue(heard(wide) { 1.0 }.all { abs(it) < 1e-6 })
        for (settings in listOf(wide, RackLoudness(1.0), RackLoudness(1.0, 3.0, 0.0), RackLoudness(1.0, 12.0, 6.0, .5))) for (below in listOf(30.0, 45.0, 60.0)) {
            val curve = heard(settings) { AudioMeasure.ratio(-below) }
            for ((i, f) in EqualLoudness.frequencies.withIndex())
                assertTrue("$settings $f Hz: ${curve[i]}", curve[i] < (if (f < 1000) settings.bassCapDb else settings.trebleCapDb) + .9)
        }
    }

    @Test fun aCalibratedLevelIsUsedInsteadOfTheVolume() {
        // music is quieter than the full scale sine the calibration speaks of
        val atReference = EqualLoudness.REFERENCE_PHON + EqualLoudness.PROGRAM_DB
        assertTrue(heard(wide) { fullScaleDb = atReference; .01 }.all { abs(it) < 1e-6 })
        val quiet = heard(wide) { fullScaleDb = atReference - 20; 1.0 }
        val same = heard(wide) { AudioMeasure.ratio(-20.0) }
        for (i in quiet.indices) assertEquals(same[i], quiet[i], 1e-6)
    }

    @Test fun aVolumeStepMovesTheFiltersSmoothly() {
        val kernel = EqualLoudnessKernel(wide, rate); val block = AudioBlock(AudioStreamFormat(rate, ChannelLayout.STEREO), 256)
        val output = ArrayList<Double>()
        for (n in 0 until 400) {
            block.begin(256)
            for (i in 0 until 256) { val x = .1 * sin(2 * PI * 50 * (n * 256 + i) / rate); block.samples[i * 2] = x; block.samples[i * 2 + 1] = x }
            kernel.process(block, if (n < 100) 1.0 else .1)
            for (i in 0 until 256) output += block.samples[i * 2]
        }
        val bend = (2 until output.size).maxOf { abs(output[it] - 2 * output[it - 1] + output[it - 2]) }
        assertTrue("$bend", bend < .1 * AudioMeasure.ratio(9.0) * (2 * PI * 50 / rate).pow(2) * 1.2)
        assertEquals(8.2, 20 * log10(output.takeLast(rate / 10).maxOf(::abs) / .1), .3)
    }

    private fun played(rack: ProcessingRack, volume: Double, fraction: Double): DoubleArray {
        val processor = PrecisionBlockProcessor().apply { updateRack(rack); relativeVolume = volume; volumeFraction = fraction; configure(rate) }
        val block = AudioBlock(AudioStreamFormat(rate, ChannelLayout.STEREO), 256); val output = ArrayList<Double>()
        val until = System.nanoTime() + 10_000_000_000L
        for (n in 0 until 96) {
            block.begin(256)
            for (i in 0 until 256) { val x = .1 * sin(2 * PI * 50 * (n * 256 + i) / rate); block.samples[i * 2] = x; block.samples[i * 2 + 1] = x }
            while (!processor.queueInput(block)) { check(System.nanoTime() < until); Thread.sleep(1) }
            while (true) { val next = processor.getOutput() ?: break; for (i in 0 until next.sampleCount) output += next.samples[i] }
        }
        processor.reset()
        return output.toDoubleArray()
    }

    @Test fun storedShelvesGoByTheStepOfThePhoneAndTheStandardByItsGain() {
        // half of the steps of a phone are 25 dB down
        val gain = AudioMeasure.ratio(-25.0); val id = UUID(0, 1).toString()
        for (routed in listOf(false, true)) {
            fun rack(loudness: RackLoudness) = ProcessingRack(enabled = true, output = if (routed) listOf(RackInput(id)) else null,
                nodes = listOf(ProcessingRackNode(id, "Loudness", RackNodeKind.LOUDNESS, loudness = loudness)))
            val stored = rack(RackLoudness.STORED); val standard = rack(RackLoudness(.25))
            assertArrayEquals("the sound it had", played(stored, .5, Double.NaN), played(stored, gain, .5), 0.0)
            assertArrayEquals(played(standard, gain, Double.NaN), played(standard, gain, .5), 0.0)
            assertTrue("a desktop has one volume", played(stored, gain, Double.NaN).maxOf(::abs) > played(stored, .5, Double.NaN).maxOf(::abs) * 1.2)
        }
    }

    @Test fun oldStagesKeepTheTwoShelvesAndHeadroomKnowsBoth() {
        fun rack(loudness: RackLoudness?) = ProcessingRack(autoHeadroom = true,
            nodes = listOf(ProcessingRackNode(UUID(0, 1).toString(), "Loudness", RackNodeKind.LOUDNESS, loudness = loudness)))
        fun boost(loudness: RackLoudness?) = RackHeadroomAnalyzer.analyze(rack(loudness), rate, null).estimatedBoostDb
        assertEquals(RackLoudnessCurve.SHELVES, RackLoudness.STORED.curve)
        assertEquals(boost(RackLoudness.STORED), boost(null), 0.0)
        assertTrue("${boost(wide)}", boost(wide) in 12.0..15.0)
        assertTrue(ProductionSerialRack.compile(rack(wide), rate, null).description.endsWith("LOUDNESS (ISO 226)"))
    }
}
