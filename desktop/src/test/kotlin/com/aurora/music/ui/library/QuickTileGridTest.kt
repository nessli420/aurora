package com.aurora.music.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.aurora.music.ui.screens.library.QuickTileGrid
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.testing.edt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class QuickTileGridTest {
    private class Grid(initialWidth: Float, density: Float = 1f) : AutoCloseable {
        var width by mutableFloatStateOf(initialWidth)
        var paneWidth = 0
        private val tiles = arrayOfNulls<LayoutCoordinates>(7)
        private val scene = EdtScene(1400, 800) {
            CompositionLocalProvider(LocalDensity provides Density(density)) {
                Box(Modifier.width(width.dp).onGloballyPositioned { paneWidth = it.size.width }) {
                    QuickTileGrid(tiles.size) { index, modifier ->
                        Box(modifier.height(64.dp).onGloballyPositioned { tiles[index] = it })
                    }
                }
            }
        }

        fun frame(millis: Long = 16L): List<Rect> {
            scene.frame(millis).close()
            return edt {
                tiles.map { tile ->
                    val coords = requireNotNull(tile)
                    Rect(coords.localToRoot(Offset.Zero),
                        coords.localToRoot(Offset(coords.size.width.toFloat(), coords.size.height.toFloat())))
                }
            }
        }

        fun settle(): List<Rect> {
            frame()
            frame()
            return frame(1_000)
        }

        override fun close() = scene.close()
    }

    @Test fun fullRowsReachTheEdgeAndNeverLoseAColumnAsThePaneGrows() {
        // Probe either side of column breakpoints and of the Library's 720 dp compact-layout switch.
        val widths = listOf(300f, 351.25f, 352f, 353.5f, 550f, 719f, 719.5f, 720f, 720.5f,
            785.25f, 803f, 803.5f, 804f, 805f, 949.25f, 950f, 950.5f, 985f, 1050f)
        for (density in listOf(1f, 1.25f)) {
            Grid(widths.first(), density).use { grid ->
                var lastColumns = 1
                for (width in widths) {
                    grid.width = width
                    val tiles = grid.settle()
                    val rows = tiles.groupBy { it.top }.values
                    val columns = rows.first().size
                    val at = "$width dp at density $density"
                    assertEquals("unexpected wrap at $at", (tiles.size + columns - 1) / columns, rows.size)
                    assertTrue("columns fell from $lastColumns to $columns at $at", columns >= lastColumns)
                    assertTrue("a tile overflowed at $at", tiles.all { it.left >= 0 && it.right <= grid.paneWidth + 0.01f })
                    rows.filter { it.size == columns }.forEach { row ->
                        assertEquals("complete row leaves a gap at $at", grid.paneWidth.toFloat(), row.last().right, 1f)
                    }
                    lastColumns = columns
                }
                assertTrue(lastColumns >= 3)
            }
        }
    }

    @Test fun crossingAColumnBoundaryAnimatesTilePlacementInBothDirections() {
        Grid(803f).use { grid ->
            val before = grid.settle()[2]
            grid.width = 805f
            val growing = List(24) { grid.frame()[2] }
            val after = grid.settle()[2]
            assertTrue("third tile did not move up and right", before.top > after.top && before.left < after.left)
            fun between(rect: Rect) = rect.top > after.top + 1 && rect.top < before.top - 1 &&
                rect.left > before.left + 1 && rect.left < after.left - 1
            assertTrue("third tile snapped into the first row", growing.filter(::between).distinct().size >= 2)

            grid.width = 803f
            val shrinking = List(24) { grid.frame()[2] }
            assertTrue("third tile snapped back into the second row", shrinking.filter(::between).distinct().size >= 2)
            assertEquals(before, grid.settle()[2])
        }
    }

    @Test fun reversingTheDragContinuesFromTheTilesCurrentPosition() {
        Grid(803f).use { grid ->
            val start = grid.settle()[2]
            grid.width = 805f
            val mid = (1..24).asSequence().map { grid.frame()[2] }
                .firstOrNull { it.top in start.top * 0.25f .. start.top * 0.75f }
                ?: throw AssertionError("third tile skipped the middle of the transition")
            grid.width = 803f
            val reverse = List(24) { grid.frame()[2] }
            assertTrue("reversal jumped to a row endpoint", abs(reverse.first().top - mid.top) < start.top / 3)
            assertTrue("tile did not return through intermediate positions", reverse.any { it.top > mid.top + 1 && it.top < start.top - 1 })
            assertEquals(start, grid.settle()[2])
        }
    }
}
