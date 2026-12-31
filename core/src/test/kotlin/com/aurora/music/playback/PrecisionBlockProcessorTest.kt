package com.aurora.music.playback

import com.aurora.music.data.ConcertPrefs
import com.aurora.music.data.ConcertVenue
import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.ParsedEq
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackNodeKind
import com.aurora.music.data.RackSpace
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.AudioStreamFormat
import com.aurora.music.playback.engine.ChannelLayout
import com.aurora.music.playback.engine.PrecisionConvolver
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

class PrecisionBlockProcessorTest {
    private val format = AudioStreamFormat(48_000, ChannelLayout.STEREO)
    private val neutral = DspParams(limiterEnabled = false, graphicFreqs = floatArrayOf(24_000f))

    @Test fun bypassPreservesBinary64SamplesAndOutputIsTakenOnce() {
        val processor = PrecisionBlockProcessor()
        processor.configure(48_000)
        val input = block(doubleArrayOf(1.0 + 2.0.pow(-40), -2.0.pow(-80), 2.0, -3.0), 42)
        val original = input.samples.copyOf()
        assertTrue(processor.queueInput(input))
        assertArrayEquals(original, input.samples, 0.0)
        assertTrue(processor.hasPendingData)
        val output = requireNotNull(processor.getOutput())
        assertEquals(42L, output.firstFramePosition)
        assertArrayEquals(original.copyOf(input.sampleCount), output.samples.copyOf(output.sampleCount), 0.0)
        assertNull(processor.getOutput())
        assertFalse(processor.hasPendingData)
        assertFalse(processor.processingActive)
        processor.queueEndOfStream(); assertTrue(processor.isEnded)
        processor.reset()
    }

    @Test fun effectsAndConvolutionKeepQuietSamplesWithoutIntermediateQuantization() {
        val processor = prepared(floatArrayOf(1f, 0.5f), floatArrayOf(0.5f, -0.25f)).apply {
            update(neutral.copy(preampDb = -6f)); enabled = true; setMakeup(3f); awaitPrepared(this)
        }
        val input = DoubleArray(1_907 * 2) { ((it % 17) - 8) * 2.0.pow(-30) }
        val gain = 10.0.pow(-6.0 / 20.0) * 10.0.pow(3.0 / 20.0)
        val output = stream(processor, input, 227, tailFrames = 1)
        output.indices.forEach { i ->
            val current = input.getOrElse(i) { 0.0 }
            val previous = input.getOrElse(i - 2) { 0.0 }
            val expected = if (i % 2 == 0) current + previous * 0.5
                else current * 0.5 - previous * 0.25
            assertEquals(expected * gain, output[i], 2e-21)
        }
        assertTrue(output.any { it != 0.0 })
        assertTrue(processor.processingActive)
        processor.reset()
    }

    @Test fun aCorrectionPlaysWithEverythingElseOffAndLeavesExactSamplesWhenItGoes() {
        val processor = PrecisionBlockProcessor().apply { correction = HeadphoneCorrection("HD 600", ParsedEq(-6f, emptyList())); configure(48_000); awaitPrepared(this) }
        val input = DoubleArray(6_000) { ((it % 17) - 8) * 2.0.pow(-9) }
        val output = stream(processor, input, 227)
        // the first 20 ms may still blend
        for (i in 3_000 until input.size) assertEquals(input[i] * 10.0.pow(-6.0 / 20), output[i], 1e-12)
        assertTrue(processor.processingActive)
        assertEquals("Headphone correction: HD 600 (-6.0 dB)", processor.correctionDescription)
        processor.correction = null; processor.configure(48_000); awaitPrepared(processor)
        assertArrayEquals(input.copyOfRange(3_000, 6_000), stream(processor, input, 227).copyOfRange(3_000, 6_000), 0.0)
        assertFalse(processor.processingActive)
        assertNull(processor.correctionDescription)
        processor.reset()
    }

    @Test fun aCorrectionGoesOnAndOffWithoutAClick() {
        val processor = PrecisionBlockProcessor().apply { update(neutral); configure(48_000) }
        val listener = Listener(processor)
        listener.play(20)
        for (on in listOf(true, false, true)) {
            processor.correction = HeadphoneCorrection("HD 600", ParsedEq(-3f, emptyList())).takeIf { on }
            awaitPrepared(processor); listener.play(40)
        }
        listener.assertSmooth(30_000)
        assertTrue(processor.processingActive)
        processor.reset()
    }

    @Test fun aRejectedInputDoesNotAdvanceEffectsOrChangeCallerSamples() {
        val processor = PrecisionBlockProcessor().apply { enabled = true; update(neutral.copy(delayLeftMs = 1f)) }
        processor.configure(48_000)
        val first = block(DoubleArray(120) { 0.25 }, 0)
        val next = block(DoubleArray(24) { -0.5 }, 60)
        assertTrue(processor.queueInput(first))
        val before = next.samples.copyOf()
        repeat(3) { assertFalse(processor.queueInput(next)); assertArrayEquals(before, next.samples, 0.0) }
        val firstOutput = requireNotNull(processor.getOutput()).samples.copyOf(120)
        repeat(48) { assertEquals(0.0, firstOutput[it * 2], 0.0) }
        assertTrue(processor.queueInput(next))
        val nextOutput = requireNotNull(processor.getOutput())
        repeat(12) { assertEquals(0.25, nextOutput.samples[it * 2], 0.0) }
        processor.reset()
    }

    @Test fun theStandardLimiterComesAfterTheConvolutionAndLosesNoFrames() {
        val processor = prepared(floatArrayOf(4f), floatArrayOf(4f)).apply { update(neutral.copy(limiterEnabled = true, limiterCeilingDb = -3f)); enabled = true }
        processor.configure(48_000); awaitPrepared(processor)
        val input = DoubleArray(9_001 * 2) { if (it < 9_000) .1 else .5 * kotlin.math.sin(it / 2 * .07) }
        val output = stream(processor, input, 251)
        assertTrue(processor.rackLatencyFrames in 96..144)
        assertEquals("the track stays in its place", 0, processor.outputDelayFrames)
        for (i in 0 until 8_000) assertEquals(.4, output[i], 1e-12)
        assertTrue(output.all { abs(it) <= 10.0.pow(-3.0 / 20) })
        assertTrue(processor.rackMeters().single { it.id == com.aurora.music.playback.engine.ProductionSerialRack.STANDARD_LIMITER }.changeDb < -6)
        processor.reset()
    }

    @Test fun theStandardLimiterGoesOnAndOffWithoutAClick() {
        val processor = PrecisionBlockProcessor().apply { update(neutral); enabled = true; configure(48_000) }
        val listener = Listener(processor)
        listener.play(20)
        assertEquals("nothing looks ahead yet", 0, processor.rackLatencyFrames)
        for (on in listOf(true, false, true)) {
            processor.update(neutral.copy(limiterEnabled = on))
            awaitPrepared(processor); listener.play(40)
        }
        assertTrue(processor.rackLatencyFrames > 90)
        processor.enabled = false; awaitPrepared(processor); listener.play(40)
        listener.assertSmooth(40_000)
        assertFalse("what is off changes nothing, even if it still runs a little later", processor.processingChangesSamples)
        processor.reset()
    }

    @Test fun convolutionAndTheLimiterGoOnAndOffWithoutAClick() {
        val room = FloatArray(4_800) { if (it == 0) .5f else (.004 * kotlin.math.exp(-it / 900.0)).toFloat() }
        val processor = PrecisionBlockProcessor().apply { update(neutral); setImpulse(ImpulseResponse(room, room, 48_000), 0f); configure(48_000) }
        val listener = Listener(processor)
        listener.play(20)
        fun change(edit: PrecisionBlockProcessor.() -> Unit) { processor.edit(); awaitPrepared(processor); listener.play(60) }
        change { convolutionEnabled = true }
        change { update(neutral.copy(limiterEnabled = true)); enabled = true }
        change { convolutionEnabled = false }
        change { convolutionEnabled = true }
        change { enabled = false }
        listener.assertSmooth(80_000)
        processor.reset()
    }

    @Test fun tracksFollowEachOtherWithoutAGapWhileTheLimiterLooksAhead() {
        val processor = PrecisionBlockProcessor().apply { update(neutral.copy(limiterEnabled = true, limiterCeilingDb = -1f)); enabled = true }
        val heard = ArrayList<Double>()
        var frame = 0L
        fun drain() { while (true) { val b = processor.getOutput() ?: break; repeat(b.frameCount) { heard += b.samples[it * 2] } } }
        for ((track, drainTail) in listOf(true, true, false, true).withIndex()) {
            processor.configure(48_000); awaitPrepared(processor)
            assertEquals("before the first block of track $track", 0, processor.outputDelayFrames)
            repeat(21) {
                val input = block(DoubleArray(500) { .5 * kotlin.math.sin((frame + it / 2) * .02) }, frame)
                while (!processor.queueInput(input)) drain()
                frame += 250; drain()
            }
            processor.queueEndOfStream(drainTail)
            while (!processor.isEnded) drain()
            assertEquals(frame, heard.size.toLong())
        }
        for (i in heard.indices) assertEquals("frame $i", .5 * kotlin.math.sin(i * .02), heard[i], 1e-12)
        processor.reset()
    }

    @Test fun theLimiterRunsNoMatterWhenItIsSwitchedOn() {
        val loud = block(DoubleArray(512) { 2.0 }, 0)
        repeat(300) { attempt ->
            val processor = PrecisionBlockProcessor().apply { update(neutral.copy(limiterEnabled = true, limiterCeilingDb = -1f)) }
            val control = Thread { val until = System.nanoTime() + attempt * 1_000L; while (System.nanoTime() < until) Thread.onSpinWait(); processor.enabled = true }
            control.start(); processor.configure(48_000); control.join()
            awaitPrepared(processor)
            var last = 9.0
            repeat(12) {
                while (!processor.queueInput(loud)) processor.getOutput()?.let { last = it.samples[0] }
                while (true) last = (processor.getOutput() ?: break).samples[0]
            }
            assertTrue("attempt $attempt gave $last", last <= 10.0.pow(-1 / 20.0))
            processor.reset()
        }
    }

    // plays a tone and keeps what comes out
    private inner class Listener(private val processor: PrecisionBlockProcessor) {
        private val heard = ArrayList<Double>()
        private var frame = 0L
        fun play(blocks: Int) = repeat(blocks) {
            val input = block(DoubleArray(512) { .5 * kotlin.math.sin((frame + it / 2) * .02) }, frame)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!processor.queueInput(input)) { drain(); check(System.nanoTime() < deadline) }
            frame += 256
            drain()
        }
        private fun drain() { while (true) { val b = processor.getOutput() ?: break; repeat(b.frameCount) { heard += b.samples[it * 2] } } }
        fun assertSmooth(frames: Int) {
            for (i in 1 until heard.size) assertTrue("step of ${heard[i] - heard[i - 1]} at $i", abs(heard[i] - heard[i - 1]) < .0125)
            assertTrue(heard.size > frames)
        }
    }

    @Test fun theLevelOfASongComesFirstAndStartsExactlyWithIt() {
        val processor = PrecisionBlockProcessor().also { it.configure(format.sampleRate); it.startInputGain(.5) }
        val input = DoubleArray(512) { .25 }
        fun play(): DoubleArray { assertTrue(processor.queueInput(block(input, 0))); return processor.getOutput()!!.let { it.samples.copyOf(it.sampleCount) } }
        assertTrue(play().all { it == .125 })
        assertTrue(processor.processingChangesSamples)
        processor.startInputGain(1.0)
        assertTrue(play().all { it == .25 })
        assertFalse(processor.processingChangesSamples)
        processor.inputGain = .5
        val ramp = List(20) { play().toList() }.flatten()
        assertTrue(ramp.zipWithNext().all { (a, b) -> b <= a && a - b < 1e-3 })
        assertEquals(.125, ramp.last(), 0.0)
        assertTrue("the input is left as it was", input.all { it == .25 })
        // a loud song that is turned down doesn't reach the limiter
        val limited = PrecisionBlockProcessor().also { it.configure(format.sampleRate); it.startInputGain(.25); it.update(DspParams(limiterEnabled = true)); it.enabled = true; awaitPrepared(it) }
        val loud = DoubleArray(4096) { 2.0 }
        assertEquals(.5, stream(limited, loud, 256).last(), 1e-9)
    }

    @Test fun oddInputSizesCrossConvolverBoundariesWithoutLossOrMetadataDrift() {
        val processor = prepared(floatArrayOf(1f), floatArrayOf(1f))
        val input = DoubleArray(7_013 * 2) { ((it % 101) - 50) / 128.0 }
        val output = stream(processor, input, 253)
        assertArrayEquals(input, output, 2e-14)
        assertTrue(processor.isEnded)
        processor.reset()
    }

    @Test fun aNewImpulseAndSwitchingOffBlendWithoutLosingAFrame() {
        val processor = prepared(floatArrayOf(1f), floatArrayOf(1f))
        val levels = ArrayList<Double>()
        fun drain() { while (true) { val b = processor.getOutput() ?: break; assertEquals(levels.size.toLong(), b.firstFramePosition); repeat(b.frameCount) { levels += b.samples[it * 2] } } }
        var frame = 0L
        fun play(blocks: Int) = repeat(blocks) {
            val input = block(DoubleArray(146) { 0.25 }, frame)
            while (!processor.queueInput(input)) drain()
            frame += 73; drain()
        }
        play(50)
        processor.setImpulse(ImpulseResponse(floatArrayOf(2f), floatArrayOf(2f), 48_000), 0f)
        awaitPrepared(processor); play(60)
        assertEquals(.5, levels.last(), 1e-12)
        processor.convolutionEnabled = false
        awaitPrepared(processor); play(60)
        processor.queueEndOfStream(); while (!processor.isEnded) drain()
        assertEquals(frame, levels.size.toLong())
        assertEquals(.25, levels.first(), 1e-12); assertEquals(.25, levels.last(), 1e-12)
        for (i in 1 until levels.size) assertTrue(abs(levels[i] - levels[i - 1]) < .001)
        assertFalse(processor.convolutionProcessingActive)
        processor.reset()
    }

    @Test fun failedPreparationFallsBackToDryAudioAndExplainsTheFailure() {
        val processor = PrecisionBlockProcessor().apply { convolutionEnabled = true }
        processor.setImpulse(ImpulseResponse(floatArrayOf(), floatArrayOf(), 48_000), 0f)
        processor.configure(48_000)
        awaitPrepared(processor, ConvolutionPreparationState.FAILED)
        assertTrue(requireNotNull(processor.preparationFailure).contains("empty"))
        val input = block(doubleArrayOf(2.0.pow(-50), -2.0.pow(-50)), 0)
        assertTrue(processor.queueInput(input))
        val output = requireNotNull(processor.getOutput())
        assertArrayEquals(input.samples.copyOf(2), output.samples.copyOf(2), 0.0)
        assertFalse(processor.convolutionProcessingActive)
        processor.reset()
    }

    @Test fun settingsStillWorkWhileTheImpulseCantBePrepared() {
        val processor = PrecisionBlockProcessor()
        processor.convolutionEnabled = true
        val long = FloatArray(PrecisionConvolver.MAX_IR_FRAMES + 1) { 1f }
        processor.setImpulse(ImpulseResponse(long, long, 48_000), 0f)
        processor.update(DspParams(limiterEnabled = false)); processor.enabled = true
        processor.configure(48_000); awaitPrepared(processor, ConvolutionPreparationState.FAILED)
        fun last(): Double {
            var value = 0.0
            repeat(40) { i ->
                processor.queueInput(block(DoubleArray(512) { .5 }, i * 256L))
                while (true) { val out = processor.getOutput() ?: break; value = out.samples[out.sampleCount - 2] }
            }
            return value
        }
        assertEquals(.5, last(), 1e-9)
        processor.update(DspParams(limiterEnabled = false, preampDb = -20f)); awaitPrepared(processor, ConvolutionPreparationState.FAILED)
        assertEquals(.05, last(), 1e-6)
        processor.reset()
    }

    @Test fun aLimiterChangedAfterTheLastInputLosesNoFrame() {
        val processor = limited(-1f)
        val input = DoubleArray(5_120 * 2) { .3 * kotlin.math.sin(it / 2 * .05) }
        val heard = ArrayList<Double>()
        fun drain() { while (true) { val out = processor.getOutput() ?: break; repeat(out.sampleCount) { heard += out.samples[it] } } }
        for (start in 0 until 5_120 step 256) { assertTrue(processor.queueInput(block(input.copyOfRange(start * 2, start * 2 + 512), start.toLong()))); drain() }
        processor.update(DspParams(limiterEnabled = true, limiterCeilingDb = -2f)); awaitPrepared(processor)
        drain()
        processor.queueEndOfStream(); drain()
        assertTrue(processor.isEnded)
        assertArrayEquals(input, heard.toDoubleArray(), 1e-9)
        processor.reset()
    }

    @Test fun aLimiterSwitchedOnWhilePausedLeavesTheNextStartWhole() {
        val processor = limited(-1f, on = false)
        val input = DoubleArray(4_096 * 2) { .3 * kotlin.math.sin(it / 2 * .05) }
        processor.queueInput(block(input.copyOf(512), 0)); while (processor.getOutput() != null) Unit
        processor.update(DspParams(limiterEnabled = true, limiterCeilingDb = -1f)); awaitPrepared(processor)
        processor.flush()
        assertArrayEquals(input, stream(processor, input, 256), 1e-9)
        processor.reset()
    }

    private fun limited(ceiling: Float, on: Boolean = true) = PrecisionBlockProcessor().also {
        // convolution keeps the graph in use without the limiter
        it.setImpulse(ImpulseResponse(floatArrayOf(1f), floatArrayOf(1f), 48_000), 0f)
        it.convolutionEnabled = !on
        it.update(DspParams(limiterEnabled = on, limiterCeilingDb = ceiling)); it.enabled = true
        it.configure(48_000); awaitPrepared(it)
    }

    @Test fun seekClearsEffectsAndConvolutionHistoryWhileRetainingPreparedControls() {
        val processor = prepared(floatArrayOf(1f, 0.5f, 0.25f), floatArrayOf(1f)).apply {
            update(neutral.copy(delayLeftMs = 2f, crossfeed = 0.7f)); enabled = true; awaitPrepared(this)
        }
        assertTrue(processor.queueInput(block(DoubleArray(200) { 0.5 }, 0)))
        assertTrue(processor.hasPendingData)
        processor.flush()
        assertFalse(processor.hasPendingData)
        assertFalse(processor.processingActive)
        assertEquals(ConvolutionPreparationState.READY, processor.preparationState)
        val output = stream(processor, DoubleArray(2_046), 255, tailFrames = 2)
        assertTrue(output.all { it == 0.0 })
        processor.reset()
    }

    @Test fun latestImpulseRequestWinsAndAFormatChangeRepreparesItsRate() {
        val processor = PrecisionBlockProcessor().apply { convolutionEnabled = true }
        processor.configure(48_000)
        processor.setImpulse(ImpulseResponse(FloatArray(8_192) { 1f }, FloatArray(8_192) { 1f }, 48_000), 0f)
        processor.setImpulse(ImpulseResponse(floatArrayOf(3f), floatArrayOf(3f), 48_000), 0f)
        awaitPrepared(processor)
        assertArrayEquals(doubleArrayOf(0.75, -0.75), stream(processor, doubleArrayOf(0.25, -0.25), 1), 1e-15)
        processor.configure(96_000)
        awaitPrepared(processor)
        assertEquals(ConvolutionPreparationState.READY, processor.preparationState)
        processor.queueEndOfStream(); assertTrue(processor.isEnded)
        processor.reset()
    }

    @Test fun theReverbRingsOutWhereTheMusicStops() {
        val music = DoubleArray(96_000 * 2) { 0.3 * kotlin.math.sin(it / 2 * 0.05) }
        val hall = ReverbPrefs(enabled = true, mix = 0.5f, decaySec = 4f)
        val rung = ended(hall, music) { queueEndOfStream() }
        assertTrue("${rung.size / 2} frames", rung.size / 2 in 3 * 48_000..5 * 48_000)
        fun level(from: Int) = (from * 2 until (from + 4_800) * 2).maxOf { abs(rung[it]) }
        assertTrue("it goes on where the music stopped", level(0) > 0.05)
        assertTrue("it dies away", level(48_000) < level(0) && level(2 * 48_000) < level(48_000))
        assertTrue("and isn't cut", rung.takeLast(200).all { abs(it) < 1e-4 })
        // the next track follows without a break, or a song only changed its speed
        assertEquals(0, ended(hall, music) { queueEndOfStream(drainTail = false) }.size)
        assertEquals(0, ended(hall, music) { queueEndOfStream(ringOut = false) }.size)
        assertEquals(0, ended(hall.copy(enabled = false), music) { queueEndOfStream() }.size)
    }

    @Test fun aMeasuredRoomPlaysUntilTheNextOneIsReady() {
        fun room(seconds: Double) = FloatArray((48_000 * seconds).toInt()) { if (it == 50) 1f else .05f / (1 + it / 500) }.let { ImpulseResponse(it, it, 48_000) }
        fun concert(id: String?) = ReverbPrefs(enabled = true, concert = ConcertPrefs(enabled = true, roomImpulse = id))
        val processor = PrecisionBlockProcessor()
        fun await(condition: () -> Boolean) {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!condition()) { check(System.nanoTime() < deadline); Thread.sleep(1) }
        }
        val first = room(.5)
        processor.reverbSettings = concert("a"); processor.setRackImpulses(mapOf("a" to first)); processor.configure(48_000)
        await { processor.measuredRoomLoaded }
        processor.reverbSettings = concert("b")
        assertTrue("b isn't loaded yet", processor.measuredRoomLoaded)
        processor.setRackImpulses(mapOf("a" to first))
        assertTrue("and what was there comes again", processor.measuredRoomLoaded)
        processor.setRackImpulses(mapOf("b" to room(.3)))
        repeat(200) { assertTrue(processor.measuredRoomLoaded); Thread.sleep(1) }
        // a silent one can't be prepared, and says so when it is its turn
        processor.reverbSettings = concert("c")
        processor.setRackImpulses(mapOf("c" to ImpulseResponse(FloatArray(100), FloatArray(100), 48_000)))
        await { processor.measuredRoomFailure != null }
        assertFalse(processor.measuredRoomLoaded)
        fun playing(id: String) { processor.reverbSettings = concert(id); processor.setRackImpulses(mapOf(id to room(.3))); await { processor.measuredRoomLoaded } }
        playing("d")
        processor.setRackImpulses(emptyMap())
        assertFalse("it is gone", processor.measuredRoomLoaded)
        playing("e")
        processor.reverbSettings = concert(null)
        assertFalse("the modelled one is wanted", processor.measuredRoomLoaded)
        playing("f")
        processor.reverbSettings = concert("g"); processor.configure(96_000)
        assertFalse("it has another rate", processor.measuredRoomLoaded)
        processor.reset()
    }

    @Test fun aSongThatAlreadyFadedOutEndsSoonAndApplauseHasALimit() {
        val hall = ReverbPrefs(enabled = true, mix = 0.5f, decaySec = 2f)
        val quiet = ended(hall, DoubleArray(6 * 96_000) { if (it < 96_000) 0.3 else 0.0 }) { queueEndOfStream() }
        assertTrue("${quiet.size / 2} frames", quiet.size / 2 in 1..48_000 / 2)
        val stadium = ReverbPrefs(enabled = true, concert = ConcertPrefs(enabled = true, venue = ConcertVenue.STADIUM, crowd = 1f))
        val applause = ended(stadium, DoubleArray(96_000 * 2) { 0.3 * kotlin.math.sin(it / 2 * 0.05) }) { queueEndOfStream() }
        assertTrue("${applause.size / 2} frames", applause.size / 2 in 48_000..5 * 48_000)
        assertTrue(applause.takeLast(200).all { abs(it) < 1e-3 })
    }

    @Test fun theReverbOfARackRingsOutAfterItsOwnTail() {
        val echo = ProcessingRackNode(java.util.UUID.randomUUID().toString(), "Echo", RackNodeKind.SPACE, space = RackSpace(timeMs = 100.0, feedback = 0.0))
        val processor = PrecisionBlockProcessor().apply {
            reverbSettings = ReverbPrefs(enabled = true, mix = 0.5f)
            updateRack(ProcessingRack(enabled = true, nodes = listOf(echo))); configure(48_000)
        }
        awaitPrepared(processor)
        var frames = 0L
        val input = block(DoubleArray(256 * 2) { 0.2 }, 0)
        repeat(100) {
            assertTrue(processor.queueInput(input))
            while (true) frames += (processor.getOutput() ?: break).frameCount
        }
        val expected = 25_600L + processor.rackTailFrames
        processor.queueEndOfStream()
        var last = 0.0
        while (!processor.isEnded) processor.getOutput()?.let { frames += it.frameCount; last = it.samples[it.sampleCount - 1] }
        assertTrue("$frames of $expected", frames in 25_600L + 4_800 + 48_000..expected)
        assertEquals(0.0, last, 1e-3)
        assertFalse(processor.hasPendingData)
        processor.configure(96_000)
        processor.reset()
    }

    // what still comes after the end of the input
    private fun ended(reverb: ReverbPrefs, input: DoubleArray, end: PrecisionBlockProcessor.() -> Unit): DoubleArray {
        val processor = PrecisionBlockProcessor().apply { reverbSettings = reverb; configure(48_000) }
        var position = 0
        while (position < input.size) {
            val count = minOf(512, input.size - position)
            assertTrue(processor.queueInput(block(input.copyOfRange(position, position + count), position / 2L)))
            position += requireNotNull(processor.getOutput()).sampleCount
        }
        assertNull(processor.getOutput())
        processor.end()
        val rest = ArrayList<Double>()
        while (!processor.isEnded) {
            assertTrue(processor.hasPendingData)
            val output = requireNotNull(processor.getOutput())
            assertEquals((input.size + rest.size) / 2L, output.firstFramePosition)
            assertEquals(1_000_000 + (input.size + rest.size) / 2 * 1_000_000L / 48_000.0, output.presentationTimeUs.toDouble(), 2.0)
            repeat(output.sampleCount) { rest += output.samples[it] }
        }
        assertNull(processor.getOutput()); assertFalse(processor.hasPendingData)
        processor.configure(44_100)
        assertFalse(processor.hasPendingData)
        processor.reset()
        return rest.toDoubleArray()
    }

    private fun prepared(left: FloatArray, right: FloatArray): PrecisionBlockProcessor = PrecisionBlockProcessor().also {
        it.convolutionEnabled = true
        it.setImpulse(ImpulseResponse(left, right, 48_000), 0f)
        it.configure(48_000)
        awaitPrepared(it)
    }

    private fun awaitPrepared(processor: PrecisionBlockProcessor, state: ConvolutionPreparationState = ConvolutionPreparationState.READY) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (processor.preparationState == ConvolutionPreparationState.PREPARING && System.nanoTime() < deadline) Thread.sleep(1)
        assertEquals(processor.preparationFailure, state, processor.preparationState)
    }

    private fun block(samples: DoubleArray, firstFrame: Long): AudioBlock = AudioBlock(format, samples.size / 2).apply {
        begin(samples.size / 2, 1_000_000 + firstFrame * 1_000_000L / 48_000, firstFrame)
        samples.copyInto(this.samples)
    }

    private fun stream(processor: PrecisionBlockProcessor, input: DoubleArray, chunk: Int, tailFrames: Int = 0): DoubleArray {
        val result = ArrayList<Double>()
        var position = 0
        var iterations = 0
        fun drain() {
            while (true) {
                val output = processor.getOutput() ?: return
                assertTrue(output.frameCount <= PrecisionBlockProcessor.OUTPUT_FRAMES)
                val expectedFrame = result.size / 2L
                assertEquals(expectedFrame, output.firstFramePosition)
                val expectedTime = 1_000_000 + expectedFrame * 1_000_000L / 48_000
                assertTrue("timestamp ${output.presentationTimeUs} expected $expectedTime", abs(output.presentationTimeUs - expectedTime) <= 2)
                repeat(output.sampleCount) { result += output.samples[it] }
            }
        }
        while (position < input.size) {
            check(iterations++ < 10_000) { "Pipeline stalled" }
            drain()
            val count = minOf(chunk * 2, input.size - position)
            val owned = block(input.copyOfRange(position, position + count), position / 2L)
            if (processor.queueInput(owned)) position += count
        }
        processor.queueEndOfStream()
        while (!processor.isEnded) { check(iterations++ < 10_000) { "EOS stalled" }; drain() }
        drain()
        assertEquals(input.size + tailFrames * 2, result.size)
        return result.toDoubleArray()
    }
}
