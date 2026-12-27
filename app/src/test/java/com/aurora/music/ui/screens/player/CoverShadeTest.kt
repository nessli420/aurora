package com.aurora.music.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class CoverShadeTest {
    private fun whiteTextContrast(grey: Float): Double {
        val luminance = if (grey <= 0.04045f) grey / 12.92 else ((grey + 0.055) / 1.055).pow(2.4)
        return 1.05 / (luminance + 0.05)
    }

    @Test fun whiteTextStaysReadableOnEveryCover() {
        for (step in 0..100) {
            val brightness = step / 100f
            val contrast = whiteTextContrast(brightness * (1f - coverShade(brightness)))
            assertTrue("$brightness gives $contrast", contrast >= 4.5)
        }
    }

    @Test fun aDarkCoverKeepsItsColours() = assertEquals(0.2f, coverShade(0.1f), 0.001f)
}
