package com.aurora.music.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.aurora.music.ui.screens.library.QuickTileGrid
import com.aurora.music.ui.testing.EdtScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickTileGridTest {
    // dragging the split pane sweeps the width a fraction of a dp at a time; the grid must never drop a column on the way
    @Test fun dragginTheWidthNeverWrapsATileOntoItsOwnRow() {
        listOf(false, true).forEach { compact ->
            var width by mutableFloatStateOf(300f)
            val tops = FloatArray(7)
            val rights = FloatArray(7)
            EdtScene(1100, 900) {
                Box(Modifier.width(width.dp)) {
                    QuickTileGrid(7, compact) { i, modifier ->
                        Box(modifier.height(64.dp).onGloballyPositioned { tops[i] = it.boundsInRoot().top; rights[i] = it.boundsInRoot().right })
                    }
                }
            }.use { scene ->
                var lastColumns = 1
                while (width <= 1050f) {
                    scene.frame(16)
                    val columns = tops.count { it == tops[0] }
                    val rows = tops.distinct().size
                    assertEquals("rows at $width dp (compact=$compact)", (7 + columns - 1) / columns, rows)
                    assertTrue("columns fell from $lastColumns to $columns at $width dp (compact=$compact)", columns >= lastColumns)
                    assertTrue("a tile runs past the pane at $width dp", rights.max() <= width + 0.5f)
                    lastColumns = columns
                    width += 0.5f
                }
                assertTrue(lastColumns >= 3)
            }
        }
    }
}
