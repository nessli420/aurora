package com.aurora.music.ui.lights

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

class LightsPaceTest {
    // steps and asked frames a second; a sleep ends at the next tick of the timer, a frame comes with the screen, or at once when hertz is 0
    private fun run(hertz: Int, tick: Double): Pair<Double, Double> {
        val pace = LightsPace()
        var ms = 1.0; var steps = 0; var asked = 0
        while (ms < 10_000) {
            ms = if (hertz > 0) ceil(ms * hertz / 1000 + 1e-6) * 1000 / hertz else ms + .5
            asked++
            if (pace.frame((ms * 1e6).toLong()) != null) steps++
            if (pace.wait > 0) ms = (ceil((ms + pace.wait) / tick) * tick).coerceAtLeast(ms)
            ms += .3
        }
        return steps / 10.0 to asked / 10.0
    }

    @Test fun thirtyStepsOnEveryScreenAndHardlyAFrameInVain() {
        for (hertz in listOf(0, 60, 90, 120, 144, 165, 240, 280)) for (tick in listOf(1.0, 15.625)) {
            val (steps, asked) = run(hertz, tick)
            assertTrue("$steps steps at $hertz hz with a timer of $tick ms", steps in 25.5..34.0)
            // the coarse timer of windows can't meet a fixed grid, but there something else draws those frames anyway
            if (tick == 1.0 || hertz == 0) assertTrue("$asked frames for $steps steps at $hertz hz with a timer of $tick ms", asked <= steps * 1.1)
        }
    }
}
