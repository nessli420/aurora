package com.aurora.music.playback

import com.aurora.music.data.ConcertPrefs
import com.aurora.music.data.ConcertVenue
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackNodeKind
import com.aurora.music.data.RackSpace
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.AudioStreamFormat
import com.aurora.music.playback.engine.ChannelLayout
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
            enabled = true; update(neutral.copy(preampDb = -6f)); setMakeup(3f)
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

    @Test fun oddInputSizesCrossConvolverBoundariesWithoutLossOrMetadataDrift() {
        val processor = prepared(floatArrayOf(1f), floatArrayOf(1f))
        val input = DoubleArray(7_013 * 2) { ((it % 101) - 50) / 128.0 }
        val output = stream(processor, input, 253)
        assertArrayEquals(input, output, 2e-14)
        assertTrue(processor.isEnded)
        processor.reset()
    }

    @Test fun replacingImpulseDrainsTheOldPartialBlockBeforeAcceptingNewInput() {
        val processor = prepared(floatArrayOf(1f), floatArrayOf(1f))
        val old = block(DoubleArray(146) { 0.25 }, 100)
        assertTrue(processor.queueInput(old)); assertNull(processor.getOutput())
        processor.setImpulse(ImpulseResponse(floatArrayOf(2f), floatArrayOf(2f), 48_000), 0f)
        awaitPrepared(processor)
        val next = block(DoubleArray(38) { -0.25 }, 173)
        assertFalse(processor.queueInput(next))
        val oldOutput = requireNotNull(processor.getOutput())
        assertEquals(73, oldOutput.frameCount); assertEquals(100L, oldOutput.firstFramePosition)
        repeat(oldOutput.sampleCount) { assertEquals(0.25, oldOutput.samples[it], 1e-15) }
        assertTrue(processor.queueInput(next))
        processor.queueEndOfStream()
        val nextOutput = requireNotNull(processor.getOutput())
        assertEquals(19, nextOutput.frameCount); assertEquals(173L, nextOutput.firstFramePosition)
        repeat(nextOutput.sampleCount) { assertEquals(-0.5, nextOutput.samples[it], 1e-15) }
        assertNull(processor.getOutput()); assertTrue(processor.isEnded)
        processor.reset()
    }

    @Test fun disablingConvolutionPreservesPreviouslyAcceptedPartialAudio() {
        val processor = prepared(floatArrayOf(2f), floatArrayOf(2f))
        assertTrue(processor.queueInput(block(DoubleArray(26) { 0.25 }, 0)))
        processor.convolutionEnabled = false
        val dry = block(DoubleArray(18) { 0.25 }, 13)
        assertFalse(processor.queueInput(dry))
        val old = requireNotNull(processor.getOutput())
        assertEquals(13, old.frameCount)
        repeat(old.sampleCount) { assertEquals(0.5, old.samples[it], 1e-15) }
        assertTrue(processor.queueInput(dry))
        val next = requireNotNull(processor.getOutput())
        assertEquals(9, next.frameCount)
        repeat(next.sampleCount) { assertEquals(0.25, next.samples[it], 0.0) }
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

    @Test fun seekClearsEffectsAndConvolutionHistoryWhileRetainingPreparedControls() {
        val processor = prepared(floatArrayOf(1f, 0.5f, 0.25f), floatArrayOf(1f)).apply {
            enabled = true; update(neutral.copy(delayLeftMs = 2f, crossfeed = 0.7f))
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
                assertTrue("timestamp ${output.presentationTimeUs} expected $expectedTime", abs(output.presentationTimeUs - expectedTime) <= 1)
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
