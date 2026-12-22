package com.aurora.music.ui.screens.visualizer

import org.junit.Assert.assertTrue
import org.junit.Test

// the desktop app has the same renderers and also tests what they draw
class VisualizerMotionTest {
    @Test fun theWormholeOnlyGoesForward() {
        val flight = WormholeFlight()
        flight.update(0.5f, 600f) // ten minutes in, a change of the bass used to move the rings by whole lengths
        var before = flight.way
        for (i in 1..600) {
            flight.update(if (i % 2 == 0) 0.2f else 0.9f, 600f + i / 60f)
            val step = (flight.way - before + 1f) % 1f
            assertTrue("moved by $step", step in 0.01f..0.04f)
            before = flight.way
        }
    }
}
