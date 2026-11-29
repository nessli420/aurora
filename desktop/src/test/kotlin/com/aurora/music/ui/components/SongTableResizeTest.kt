package com.aurora.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.aurora.music.ui.library.Harness
import com.aurora.music.ui.library.Samples
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SongTableResizeTest {
    @Test fun albumColumnStaysAlignedWithItsHeadingAcrossTheTableBreakpoint() {
        val song = Samples.songs.first().copy(album = "Album")
        var width by mutableIntStateOf(759)
        Harness(900, 140) {
            Column(Modifier.width(width.dp).background(Color.Black)) {
                SongListHeader(showIndex = false, showArt = false, showDateAdded = true)
                SongRow(song, false, false, {}, {}, showArt = false, showDateAdded = true)
            }
        }.use { scene ->
            fun albumPosition(at: Int): Int {
                width = at
                scene.settle(80).use { image ->
                    Bitmap.makeFromImage(image).use { bitmap ->
                        val background = bitmap.getColor(250, 1)
                        fun firstInk(vertical: IntRange) = (220 until at - 145).firstOrNull { x ->
                            vertical.any { y -> bitmap.getColor(x, y) != background }
                        }
                        val header = requireNotNull(firstInk(4..31)) { "Missing album heading at ${at}dp" }
                        val row = requireNotNull(firstInk(41..86)) { "Missing album cell at ${at}dp" }
                        assertTrue("Header at $header, cell at $row", abs(header - row) <= 2)
                        return row
                    }
                }
            }
            val before = albumPosition(759)
            val after = albumPosition(761)
            assertTrue("Column jumped from $before to $after", abs(after - before) <= 12)
            assertTrue("Column should make room for the title as the pane narrows", before > albumPosition(790) + 20)
            assertEquals(before, albumPosition(759))
        }
    }
}
