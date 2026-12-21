package com.aurora.music.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import com.aurora.music.data.UiPrefs
import com.aurora.music.desktop.linux.X11MoveResize
import com.aurora.music.desktop.platform.CaptionFrame
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.theme.AuroraTheme
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Dimension
import java.awt.Rectangle

class TitleBarTest {
    private val from = Rectangle(100, 100, 1200, 800)
    private val min = Dimension(960, 600)

    @Test fun movingKeepsTheSize() =
        assertEquals(Rectangle(130, 90, 1200, 800), dragBounds(from, min, X11MoveResize.MOVE, 30, -10))

    @Test fun edgesMoveOnlyTheirOwnSides() {
        assertEquals(Rectangle(80, 100, 1220, 800), dragBounds(from, min, X11MoveResize.LEFT, -20, 50))
        assertEquals(Rectangle(100, 100, 1200, 850), dragBounds(from, min, X11MoveResize.BOTTOM, 40, 50))
        assertEquals(Rectangle(100, 60, 1240, 840), dragBounds(from, min, X11MoveResize.TOP_RIGHT, 40, -40))
    }

    @Test fun shrinkingStopsAtTheMinimumWithTheOppositeEdgeFixed() {
        assertEquals(Rectangle(340, 300, 960, 600), dragBounds(from, min, X11MoveResize.TOP_LEFT, 900, 900))
        assertEquals(Rectangle(100, 100, 960, 600), dragBounds(from, min, X11MoveResize.BOTTOM_RIGHT, -900, -900))
    }

    private var bar = CaptionFrame.Bar()
    private var closes = 0

    private fun titleBar(state: WindowState, direction: LayoutDirection, drag: Modifier? = null) = EdtScene(960, 60) {
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            AuroraTheme(UiPrefs()) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { TitleBarContent(state, drag, { closes++ }) { bar = it } }
            }
        }
    }.apply { repeat(2) { frame(16) } }

    // one button is 46 wide and the bar 36 high at this density
    @Test fun theButtonsSitWhereWindowsIsToldInEveryLanguage() {
        for (direction in LayoutDirection.entries) {
            val state = WindowState()
            closes = 0
            titleBar(state, direction).use { scene ->
                assertEquals("$direction", 960 - 3 * 46 until 960, bar.buttons)
                scene.click(bar.buttons.last - 23f, 18f)
                assertEquals("$direction closes", 1, closes)
                scene.click(bar.maximize.first + 23f, 18f)
                assertEquals("$direction", WindowPlacement.Maximized, state.placement)
                scene.click(bar.buttons.first + 23f, 18f)
                assertTrue("$direction minimizes", state.isMinimized)
                val bitmap = Bitmap.makeFromImage(scene.frame(16))
                val background = bitmap.getColor(480, 18)
                assertTrue("$direction shows the name at the left end", (14 until 100).any { bitmap.getColor(it, 18) != background })
            }
        }
    }

    @Test fun everyDoubleClickSwitchesBetweenMaximizedAndFloating() {
        val state = WindowState()
        titleBar(state, LayoutDirection.Ltr, drag = Modifier).use { scene ->
            for (expected in listOf(WindowPlacement.Maximized, WindowPlacement.Floating, WindowPlacement.Maximized)) {
                scene.click(400f, 18f)
                scene.frame(80)
                scene.click(400f, 18f)
                scene.frame(80)
                assertEquals(expected, state.placement)
                // past the time in which a third click would still count as part of this one
                Thread.sleep(400)
                scene.frame(400)
            }
        }
    }
}
