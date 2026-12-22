package com.aurora.music.desktop

import com.aurora.music.desktop.platform.WindowPlacement
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Rectangle

class WindowPositionTest {
    private val screen = Rectangle(0, 0, 1920, 1080)

    private fun reachable(x: Int, y: Int, vararg screens: Rectangle = arrayOf(screen)): Boolean =
        reachable(WindowPlacement(x, y, 1440, 900), screens.toList())

    @Test fun aWindowReopensWhereItWasWhileItsTitleBarCanBeGrabbed() {
        assertTrue(reachable(200, 100))
        assertTrue("halfway over the right edge", reachable(1200, 100))
        assertTrue("snapped to the left, borders and all", reachable(-7, 0))
        assertTrue("on the second screen", reachable(2000, 50, screen, Rectangle(1920, 0, 1920, 1080)))
    }

    @Test fun aWindowThatIsOnlyASliverIsCentredInstead() {
        assertFalse("its screen was taken away", reachable(1910, 100))
        assertFalse("title bar above the screen", reachable(200, -500))
        assertFalse("title bar below the screen", reachable(200, 1070))
        assertFalse("only its right border left", reachable(-1430, 100))
        assertFalse(reachable(2000, 50))
    }
}
