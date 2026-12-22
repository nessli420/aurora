package com.aurora.music.data

import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.AudioStreamFormat
import com.aurora.music.playback.engine.ChannelLayout
import com.aurora.music.playback.engine.ProductionSerialRack
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin

class RackStagesTest {
    private fun gain(db: Float, inputs: List<RackInput>? = null) = ProcessingRackNode(UUID.randomUUID().toString(), "Gain", RackNodeKind.GAIN,
        audio = AudioPrefs(dspPreampDb = db, dspLimiterEnabled = false), inputs = inputs)
    private fun limiter(inputs: List<RackInput>? = null) = ProcessingRackNode(UUID.randomUUID().toString(), "Limiter", RackNodeKind.LIMITER,
        audio = AudioPrefs(dspLimiterCeilingDb = -1f), inputs = inputs)

    // the highest sample a tone reaches after the rack, in dBFS
    private fun peak(rack: ProcessingRack, level: Double = .1): Double {
        val graph = ProductionSerialRack.compile(ProcessingRackCodec.validate(rack), 48_000, null)
        val block = AudioBlock(AudioStreamFormat(48_000, ChannelLayout.STEREO), 256)
        var peak = 0.0
        repeat(64) { index ->
            block.begin(256)
            for (i in 0 until 512) block.samples[i] = level * sin(2 * PI * 1000 * (index * 256 + i / 2) / 48_000)
            assertTrue(graph.queueInput(block))
            while (true) { val output = graph.getOutput() ?: break; if (index > 32) for (i in 0 until output.sampleCount) peak = maxOf(peak, abs(output.samples[i])) }
        }
        return 20 * log10(peak)
    }

    @Test fun newStagesAreHeardBehindACustomOutputMix() {
        val a = gain(0f, listOf(RackInput())); val b = gain(0f, listOf(RackInput()))
        val mix = listOf(RackInput(a.id, gainDb = -6.0), RackInput(b.id, gainDb = -6.0))
        val rack = ProcessingRack(nodes = listOf(a, b), output = mix)
        val added = listOf(gain(-12f), gain(-3f))
        val result = ProcessingRackCodec.validate(RackStages.append(rack, added))
        assertEquals(listOf(a, b, added[0].copy(inputs = mix), added[1]), result.nodes)
        assertEquals(listOf(RackInput(added[1].id)), result.output)
        assertEquals(peak(rack) - 15, peak(result), 1e-6)
        val again = RackStages.append(result, listOf(gain(-1f)))
        assertEquals(peak(rack) - 16, peak(again), 1e-6)
    }

    @Test fun anOutputThatOnlyNamesTheLastStageStaysSerial() {
        val first = gain(-2f)
        val added = gain(-4f)
        val result = RackStages.append(ProcessingRack(nodes = listOf(first), output = listOf(RackInput(first.id))), listOf(added))
        assertEquals(ProcessingRack(nodes = listOf(first, added)), result)
        assertEquals(-26.0, peak(result), 1e-3)
        assertEquals(ProcessingRack(nodes = listOf(added)), RackStages.append(ProcessingRack(output = listOf(RackInput())), listOf(added)))
    }

    @Test fun aFinalLimiterWithItsOwnInputsStaysLastAndHandsThemOver() {
        val a = gain(0f, listOf(RackInput())); val b = gain(6f, listOf(RackInput()))
        for (output in listOf(null, "limiter")) {
            val last = limiter(listOf(RackInput(a.id), RackInput(b.id)))
            val rack = ProcessingRack(nodes = listOf(a, b, last), output = output?.let { listOf(RackInput(last.id)) })
            val added = listOf(gain(-12f), gain(-3f))
            val result = ProcessingRackCodec.validate(RackStages.append(rack, added, beforeLimiter = true))
            assertEquals(listOf(a, b, added[0].copy(inputs = last.inputs), added[1], last.copy(inputs = null)), result.nodes)
            assertEquals(rack.output, result.output)
            assertEquals(peak(rack) - 15, peak(result), 1e-3)
        }
    }

    @Test fun aLimiterThatIsOnlyPartOfTheMixIsNotThePlaceForACorrection() {
        val dry = gain(0f); val last = limiter()
        val mix = listOf(RackInput(dry.id, gainDb = -6.0), RackInput(last.id, gainDb = -6.0))
        val rack = ProcessingRack(nodes = listOf(dry, last), output = mix)
        val added = gain(-10f)
        val result = RackStages.append(rack, listOf(added), beforeLimiter = true)
        assertEquals(listOf(dry, last, added.copy(inputs = mix)), result.nodes)
        assertEquals(peak(rack) - 10, peak(result), 1e-3)
    }

    @Test fun aDuplicatedStageKeepsTheLimiterReachable() {
        val boost = gain(12f, listOf(RackInput()))
        val last = limiter()
        val rack = ProcessingRack(nodes = listOf(boost, last))
        val copyId = UUID.randomUUID().toString()
        val result = ProcessingRackCodec.validate(RackStages.duplicate(rack, boost.id, copyId, "Gain copy"))
        assertEquals(listOf(boost, boost.copy(id = copyId, name = "Gain copy", inputs = null), last), result.nodes)
        assertTrue("without the limiter it would be 18 dB: ${peak(result, .5)}", peak(result, .5) < 1)
        assertEquals(peak(ProcessingRack(nodes = listOf(boost))) + 12, peak(result.copy(nodes = result.nodes.take(2))), 1e-6)
    }

    @Test fun whateverListenedToTheOriginalListensToTheCopy() {
        val a = gain(-6f, listOf(RackInput())); val b = gain(-6f, listOf(RackInput()))
        val sum = gain(0f, listOf(RackInput(a.id, RackChannel.LEFT), RackInput(b.id)))
        val rack = ProcessingRack(nodes = listOf(a, b, sum), output = listOf(RackInput(sum.id), RackInput(a.id, gainDb = -20.0)))
        val copyId = UUID.randomUUID().toString()
        val result = ProcessingRackCodec.validate(RackStages.duplicate(rack, a.id, copyId, "Copy"))
        assertEquals(listOf(RackInput(copyId, RackChannel.LEFT), RackInput(b.id)), result.nodes[3].inputs)
        assertEquals(listOf(RackInput(sum.id), RackInput(copyId, gainDb = -20.0)), result.output)
        assertEquals(rack, RackStages.duplicate(rack, "missing", copyId, "Copy"))
    }
}
