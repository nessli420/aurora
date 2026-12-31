package com.aurora.music.playback.engine

import com.aurora.music.data.*
import com.aurora.music.playback.DspParams
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import kotlin.math.*

class PhasedEqTest {
    private val music = AudioPrefs(dspEqCurve = EqCurve.MATCHED, dspParametric = listOf(ParamBand(105f, 6f, .7f, 1), ParamBand(400f, -4f, 1f), ParamBand(3_000f, 3f, 1.4f), ParamBand(9_000f, 5f, .7f, 2)))
    private fun eq(audio: AudioPrefs, phase: RackEqPhase? = null, channel: RackEqChannel = RackEqChannel.BOTH) =
        ProcessingRackNode(UUID(0, 1).toString(), "EQ", RackNodeKind.EQ, audio = audio, eqChannel = channel, eqPhase = phase)
    private fun rack(vararg nodes: ProcessingRackNode) = ProcessingRack(enabled = true, nodes = nodes.toList())
    private val long = listOf(RackEqPhase.MIXED, RackEqPhase.LINEAR)

    private fun play(rack: ProcessingRack, rate: Int, seconds: Double, signal: (Int, Int) -> Double): DoubleArray {
        val graph = ProductionSerialRack.compile(rack, rate, null)
        val out = ArrayList<Double>(); val block = AudioBlock(graph.format, 256); var at = 0
        repeat((seconds * rate / 256).toInt()) {
            block.begin(256); for (i in 0 until 512) block.samples[i] = signal(at + i / 2, i % 2)
            at += 256; assertTrue(graph.queueInput(block))
            while (true) { val b = graph.getOutput() ?: break; for (i in 0 until b.sampleCount) out += b.samples[i] }
        }
        return out.toDoubleArray()
    }

    @Test fun everyPhaseHasTheMagnitudeOfTheRecursiveFilter() {
        for (rate in listOf(44_100, 96_000, 192_000)) {
            val exact = EqResponseCalculator.calculateNode(eq(music), rate, 200)
            for (phase in long) {
                val long = EqResponseCalculator.calculateNode(eq(music, phase), rate, 200)
                for (i in exact.magnitudeDb.indices) assertEquals("$phase ${exact.frequenciesHz[i]} at $rate", exact.magnitudeDb[i], long.magnitudeDb[i], .01)
                assertEquals(PhasedEq.latencyFrames(phase, rate), long.latencyFrames)
            }
        }
    }

    @Test fun linearHasNoPhaseAndMixedKeepsTheNaturalOneOnlyInTheBass() {
        val natural = EqResponseCalculator.calculateNode(eq(music), 48_000, 300)
        val linear = EqResponseCalculator.calculateNode(eq(music, RackEqPhase.LINEAR), 48_000, 300)
        val mixed = EqResponseCalculator.calculateNode(eq(music, RackEqPhase.MIXED), 48_000, 300)
        assertTrue(linear.phaseDegrees.all { abs(it) < 1e-6 })
        for ((i, hz) in natural.frequenciesHz.withIndex()) when {
            hz < 140 -> assertEquals("$hz", natural.phaseDegrees[i], mixed.phaseDegrees[i], .2)
            hz > 610 -> assertEquals("$hz", 0.0, mixed.phaseDegrees[i], .01)
        }
        assertTrue(natural.phaseDegrees.any { abs(it) > 5 })
        val taps = PhasedEq.design(ProductionEqCoefficients.build(music, 48_000), RackEqPhase.LINEAR, 48_000)
        for (n in 1 until taps.latencyFrames) assertEquals(taps.impulse[taps.latencyFrames + n], taps.impulse[taps.latencyFrames - n], 1e-12)
    }

    @Test fun theDelayIsReportedAndAParallelBranchWaitsForIt() {
        for (phase in long) {
            val stage = eq(AudioPrefs(dspParametric = listOf(ParamBand(80f, 9f, 1f))), phase).copy(inputs = listOf(RackInput()))
            val both = rack(stage).copy(output = listOf(RackInput(stage.id), RackInput()))
            val graph = ProductionSerialRack.compile(both, 48_000, null)
            assertEquals(PhasedEq.latencyFrames(phase, 48_000), graph.latencyFrames)
            assertTrue(graph.description, graph.description.contains("${phase.name.lowercase()} phase, ${if (phase == RackEqPhase.LINEAR) 171 else 43} ms"))
            for (hz in listOf(1_237.0, 9_871.0)) {
                val out = play(both, 48_000, 1.2) { n, _ -> .25 * sin(2 * PI * hz * n / 48_000) }
                val delay = graph.latencyFrames
                for (n in 40_000 until 41_000) assertEquals(.5 * sin(2 * PI * hz * (n - delay) / 48_000), out[n * 2], .003)
            }
        }
    }

    @Test fun aStageForOneSideOnlyDelaysTheOther() {
        for (phase in long) {
            val random = java.util.Random(4); val input = DoubleArray(96_000) { random.nextDouble() - .5 }
            val out = play(rack(eq(music, phase, RackEqChannel.LEFT)), 48_000, 1.0) { n, channel -> input[n * 2 + channel] }
            val delay = PhasedEq.latencyFrames(phase, 48_000)
            for (n in 20_000 until 21_000) assertEquals(input[(n - delay) * 2 + 1], out[n * 2 + 1], 1e-12)
            assertTrue((20_000 until 21_000).any { abs(input[(it - delay) * 2] - out[it * 2]) > .01 })
        }
    }

    @Test fun moreConvolutionThanARateAllowsFallsBackToMinimumPhaseAndSaysSo() {
        val stages = List(4) { eq(music, RackEqPhase.LINEAR).copy(id = UUID(0, it + 1L).toString()) } +
            ProcessingRackNode(UUID(0, 9).toString(), "Room", RackNodeKind.CONVOLUTION)
        val room = com.aurora.music.playback.ImpulseResponse(FloatArray(40_000) { .01f }, FloatArray(40_000) { .01f }, 768_000)
        val graph = ProductionSerialRack.compile(rack(*stages.toTypedArray()), 768_000, room)
        assertTrue(graph.description, graph.description.contains("minimum phase: too much convolution"))
        assertTrue(graph.description, graph.description.contains("linear phase, "))
    }

    // both settled outputs are known, an edit has no business outside of them
    private fun stray(from: ProcessingRack, to: ProcessingRack, hz: Double): Double {
        val rate = 48_000; val off = DspParams(limiterEnabled = false)
        fun run(first: ProcessingRack, second: ProcessingRack): List<Double> {
            val processor = ProductionRackProcessor(); val out = ArrayList<Double>(); var fed = 0
            fun set(rack: ProcessingRack) {
                processor.update(rack, off, false, false, 0f, null); processor.configure(rate)
                val end = System.nanoTime() + 60_000_000_000
                while (!processor.canTakeOver) { check(System.nanoTime() < end); Thread.sleep(2) }
            }
            fun pull() { while (true) { val b = processor.getOutput() ?: break; for (i in 0 until b.frameCount) out += b.samples[i * 2] } }
            val block = AudioBlock(AudioStreamFormat(rate, ChannelLayout.STEREO), 256)
            for (rack in listOf(first, second)) {
                set(rack)
                repeat(280) {
                    block.begin(256, 0, fed.toLong())
                    for (i in 0 until 512) block.samples[i] = .5 * sin(2 * PI * hz * (fed + i / 2) / rate)
                    while (!processor.queueInput(block)) pull()
                    fed += 256; pull()
                }
            }
            return out
        }
        val old = run(from, from); val new = run(to, to); val edited = run(from, to)
        val worst = (rate until minOf(old.size, new.size, edited.size)).maxOf { max(min(old[it], new[it]) - edited[it], edited[it] - max(old[it], new[it])) }
        return 20 * log10(max(worst, 1e-15) / .5)
    }

    // the level of every 10 ms, the edit comes after some blocks and the tone fits a whole number of times into each delay
    private fun levels(from: ProcessingRack, to: ProcessingRack, blocks: Int, skip: Int = 0): List<Double> {
        val rate = 48_000; val off = DspParams(limiterEnabled = false)
        val processor = ProductionRackProcessor(); val out = ArrayList<Double>(); var fed = 0
        fun set(rack: ProcessingRack) {
            processor.update(rack, off, false, false, 0f, null); processor.prepareRate(rate)
            val end = System.nanoTime() + 60_000_000_000
            while (!processor.canTakeOver) { check(System.nanoTime() < end); Thread.sleep(2) }
            assertNull(processor.preparationFailure)
        }
        fun pull() { while (true) { val b = processor.getOutput() ?: break; for (i in 0 until b.frameCount) out += b.samples[i * 2] } }
        val block = AudioBlock(AudioStreamFormat(rate, ChannelLayout.STEREO), 256)
        for ((rack, count) in listOf(from to blocks, to to 400)) {
            set(rack)
            repeat(count) {
                block.begin(256, 0, fed.toLong())
                for (i in 0 until 512) block.samples[i] = .25 * sin(2 * PI * 172 * (fed + i / 2) / 8192)
                while (!processor.queueInput(block)) pull()
                fed += 256; pull()
            }
        }
        return out.drop(skip).chunked(480).filter { it.size == 480 }.map { sqrt(it.sumOf { x -> x * x } / 480) * sqrt(2.0) / .25 }
    }

    private val treble = AudioPrefs(dspParametric = listOf(ParamBand(12_000f, 3f, 1f)))
    private fun assertNoGap(name: String, levels: List<Double>) =
        assertTrue("$name ${levels.min()} at ${levels.indexOf(levels.min())}, ${levels.max()}", levels.min() > .9 && levels.max() < 1.1)

    @Test fun switchingALongPhaseOnOrOffLeavesNoGap() {
        val limiter = ProcessingRackNode(UUID(0, 2).toString(), "Limiter", RackNodeKind.LIMITER)
        for (phase in long) {
            assertNoGap("$phase off", levels(rack(eq(treble, phase), limiter), rack(eq(treble), limiter), 300, 48_000))
            assertNoGap("$phase removed", levels(rack(eq(treble, phase), limiter), rack(limiter), 300, 48_000))
            assertNoGap("$phase on", levels(rack(eq(treble), limiter), rack(eq(treble, phase), limiter), 300, 48_000))
        }
    }

    @Test fun aDelayLongerThanWhatHasPlayedLeavesNoGap() {
        val gain = ProcessingRackNode(UUID(0, 3).toString(), "Gain", RackNodeKind.GAIN)
        val sides = listOf(RackEqChannel.LEFT, RackEqChannel.RIGHT).map { eq(treble, RackEqPhase.LINEAR, it).copy(id = UUID(1, it.ordinal.toLong()).toString()) }
        assertNoGap("two at once", levels(rack(gain), rack(*sides.toTypedArray()), 300))
        assertNoGap("one soon after the start", levels(rack(gain), rack(eq(treble, RackEqPhase.LINEAR)), 12))
    }

    @Test fun anEditKeepsTheHistoryOfTheBassFilters() {
        val bass = ParamBand(40f, 6f, 3f); val treble = ParamBand(8_000f, 3f, 1f)
        fun of(vararg bands: ParamBand) = rack(eq(AudioPrefs(dspParametric = bands.toList())))
        assertTrue("turned", stray(of(bass), of(bass.copy(gainDb = 7f)), 40.0) < -35)
        assertTrue("added", stray(of(bass), of(bass, treble), 40.0) < -80)
        assertTrue("removed", stray(of(treble, bass), of(bass), 40.0) < -70)
        val long = { band: ParamBand -> rack(eq(AudioPrefs(dspParametric = listOf(band)), RackEqPhase.LINEAR)) }
        assertTrue("linear phase", stray(long(bass), long(bass.copy(gainDb = 7f)), 40.0) < -35)
    }
}
