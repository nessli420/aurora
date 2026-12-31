package com.aurora.music.data

import com.aurora.music.playback.DspCoeffBuilder
import com.aurora.music.playback.DspParams
import com.aurora.music.playback.GraphicLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class EqShapesTest {
    private val layouts = DspCoeffBuilder.GRAPHIC_LAYOUTS + (DspCoeffBuilder.MIN_GRAPHIC..DspCoeffBuilder.MAX_GRAPHIC).map { DspCoeffBuilder.customLayout(it) }
    private fun each(check: (GraphicLayout, EqShape, List<Float>) -> Unit) = layouts.forEach { layout -> EqShape.entries.forEach { check(layout, it, EqShapes.gains(it, layout.freqs)) } }

    @Test fun everyCurveIsFoundAgainInEveryLayout() = each { layout, curve, gains ->
        assertEquals(layout.freqs.size, gains.size)
        assertEquals("$curve in ${layout.name}", curve, EqShapes.matching(layout.freqs, gains))
    }

    @Test fun everyCurveStaysGentle() = each { layout, curve, gains ->
        assertTrue("$curve in ${layout.name}: $gains", gains.all { abs(it) <= 6f })
        val peak = DspCoeffBuilder.eqPeakDb(DspParams(graphic = gains.toFloatArray(), graphicFreqs = layout.freqs, graphicQ = layout.q))
        assertTrue("$curve in ${layout.name} adds up to $peak dB", peak <= 6.3f)
    }

    @Test fun readsStraightOverLogFrequencyAndLevelPastTheEnds() {
        // 88.4 hz lies half way between 62 and 125 in octaves
        assertEquals(listOf(4f, 3f, 2.5f, 0f, 0f), EqShapes.gains(EqShape.MORE_BASS, floatArrayOf(20f, 88f, 125f, 500f, 20_000f)))
        assertEquals(listOf(-4.5f), EqShapes.gains(EqShape.LESS_TREBLE, floatArrayOf(20_000f)))
    }

    @Test fun aSliderMovedByHandLeavesTheCurve() {
        val freqs = DspCoeffBuilder.GRAPHIC_FREQS
        val warm = EqShapes.gains(EqShape.WARM, freqs)
        assertEquals(EqShape.WARM, EqShapes.matching(freqs, warm.mapIndexed { i, db -> if (i == 3) db + .05f else db }))
        assertNull(EqShapes.matching(freqs, warm.mapIndexed { i, db -> if (i == 3) db + .1f else db }))
        assertEquals("missing gains count as 0", EqShape.FLAT, EqShapes.matching(freqs, emptyList()))
    }
}
