package com.aurora.music.util

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

class SpeedTextTest {
    private val locale = Locale.getDefault()

    @Before fun english() = Locale.setDefault(Locale.US)
    @After fun restore() = Locale.setDefault(locale)

    @Test fun everyStepOfTheSpeedReadsAsItIs() {
        assertEquals(listOf("0.75", "1.0", "1.05", "1.25", "1.5", "2.0"), listOf(0.75f, 1f, 1.05f, 1.25f, 1.5f, 2f).map(::speedText))
        val steps = (5..60).map { it * 0.05f }
        assertEquals(steps.size, steps.map(::speedText).toSet().size)
        // the sum of many small steps is not exactly the number it stands for
        assertEquals("1.1", speedText(generateSequence(1f) { it + 0.01f }.elementAt(10)))
    }

    @Test fun theDecimalMarkIsTheListenersOwn() {
        Locale.setDefault(Locale.GERMANY)
        assertEquals("1,25", speedText(1.25f))
    }
}
