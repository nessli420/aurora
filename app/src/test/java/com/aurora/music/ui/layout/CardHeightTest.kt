package com.aurora.music.ui.layout

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CardHeightTest {
    private val title = TextStyle(fontSize = 14.sp, lineHeight = 20.sp)
    private val detail = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
    private fun height(scale: Float) = Density(1f, scale).cardHeight(76.dp, listOf(title, title, detail))

    @Test fun aCardKeepsItsSizeWhileTheTextFits() {
        assertEquals(76.dp, height(1f))
        assertEquals(76.dp, height(0.85f))
    }

    @Test fun largeTextMakesRoomForAllItsLines() {
        for (scale in listOf(1.5f, 2f)) {
            // two lines of the title and the one under it
            val text = with(Density(1f, scale)) { title.fontSize.toDp() * (20f / 14f) * 2 + detail.fontSize.toDp() * (16f / 12f) }
            assertTrue("$scale: ${height(scale)} for $text", height(scale) >= text && height(scale) > 76.dp)
        }
    }

    @Test fun aRowOfTwoLinesGrowsOnlyWhenItHasTo() {
        fun row(least: Int, scale: Float) = Density(1f, scale).cardHeight(least.dp, listOf(title, detail))
        // the player's up next rows and the songs on a shelf
        for (least in listOf(46, 60)) {
            assertEquals(least.dp, row(least, 1f))
            assertTrue(row(least, 2f) >= 72.dp)
        }
    }
}
