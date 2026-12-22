package com.aurora.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class FrameGateTest {
    private val start = 5_000_000_000L

    // the times at which a screen shows a frame, a little early or late as real ones are
    private fun screen(hz: Double, seconds: Int, jitterMs: Double = 0.3): List<Long> {
        val random = Random(7)
        return (0 until (hz * seconds).toInt()).map { start + (it * 1e9 / hz + random.nextDouble(-jitterMs, jitterMs) * 1e6).toLong() }
    }

    private fun FrameGate.drawn(frames: List<Long>) = frames.filter { pass(it) }

    @Test fun aFastScreenKeepsToTheFrameRateThatWasChosen() {
        for (hz in listOf(75.0, 90.0, 120.0, 144.0, 165.0, 240.0)) for (fps in listOf(30, 60, 90, 120).filter { it < hz }) {
            val perSecond = FrameGate(fps).drawn(screen(hz, 20)).size / 20.0
            assertEquals("$fps on a $hz hz screen", fps.toDouble(), perSecond, fps * 0.11)
        }
    }

    @Test fun aScreenAsFastAsTheSettingLosesNoFrame() {
        for ((hz, fps) in listOf(59.94 to 60, 60.0 to 60, 60.24 to 60, 90.2 to 90, 120.6 to 120, 60.0 to 90)) {
            val frames = screen(hz, 60)
            assertEquals("$fps on a $hz hz screen", frames.size, FrameGate(fps).drawn(frames).size)
        }
    }

    @Test fun halfTheFramesAreEvenlySpread() {
        val drawn = FrameGate(60).drawn(screen(120.0, 20)).drop(3) // the first ones come as they are
        val gaps = drawn.zipWithNext { a, b -> (b - a) / 1e6 }
        assertTrue("gaps between ${gaps.min()} and ${gaps.max()} ms", gaps.all { it in 15.5..17.8 })
    }

    @Test fun aClockThatStartsOverIsNotWaitedFor() {
        val gate = FrameGate(60)
        assertTrue(gate.pass(start))
        assertTrue(gate.pass(0))
        assertTrue(gate.pass(16_000_000))
        assertTrue(gate.pass(start))
    }

    @Test fun aWindowIsLeftAloneBetweenTheFramesThatCount() {
        // a desktop window shows a frame as soon as it is asked for, at best 240 times a second
        val gate = FrameGate(60)
        var now = start
        var asked = 0
        var drawn = 0
        while (now < start + 10_000_000_000L) {
            asked++
            if (gate.pass(now)) drawn++
            now += maxOf(4_166_667L, gate.restMillis(now) * 1_000_000 + 900_000)
        }
        assertEquals(600.0, drawn.toDouble(), 12.0)
        assertTrue("asked for $asked frames to draw $drawn", asked < drawn * 1.05)
    }

    @Test fun nothingWaitsOnAScreenAsFastAsTheSetting() {
        val gate = FrameGate(60)
        assertTrue(screen(60.0, 5).all { gate.pass(it); gate.restMillis(it) == 0L })
    }
}
