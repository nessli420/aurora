package com.aurora.music.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.aurora.music.ui.components.AdaptiveShelf
import com.aurora.music.ui.screens.library.LibInsets
import com.aurora.music.ui.screens.library.LibraryCardGrid
import com.aurora.music.ui.screens.library.LocalLibInsets
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.testing.edt
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryPaneMotionTest {
    @Test fun collectionCardsMoveBetweenRowsAndResizeWhenTheDragReverses() {
        val width = mutableStateOf(535.dp)
        lateinit var cover: LayoutCoordinates
        EdtScene(800, 900) {
            CompositionLocalProvider(LocalLibInsets provides LibInsets(0.dp, 0.dp)) {
                Box(Modifier.width(width.value)) {
                    LibraryCardGrid(168.dp, 0.dp, 40, key = { "album:$it" }) { i ->
                        Box(Modifier.fillMaxWidth().aspectRatio(1f).onGloballyPositioned { if (i == 2) cover = it })
                    }
                }
            }
        }.use { scene ->
            fun frame(delta: Long = 16): Rect {
                scene.frame(delta).close()
                return edt {
                    val origin = cover.localToRoot(Offset.Zero)
                    Rect(origin, origin + Offset(cover.size.width.toFloat(), cover.size.height.toFloat()))
                }
            }
            frame()
            val before = frame(1000)
            width.value = 537.dp
            val movement = List(5) { frame() }
            width.value = 535.dp
            val reverse = List(30) { frame() }
            assertTrue("cover skipped its intermediate width", movement.map { it.width }.distinct().size >= 3)
            assertTrue("card jumped rows: $movement", movement.filter { it.top in 12f..before.top - 1f }.distinct().size >= 2)
            assertTrue("card failed to go back to its row", reverse.last().top >= before.top - 1f)
        }
    }

    @Test fun shelfCoversResizeThroughIntermediateWidthsWhenAColumnFits() {
        val width = mutableStateOf(535.dp)
        lateinit var cover: LayoutCoordinates
        EdtScene(800, 400) {
            Box(Modifier.width(width.value)) {
                AdaptiveShelf(10, minItemWidth = 168.dp) { i, _ ->
                    Box(Modifier.fillMaxWidth().height(100.dp).onGloballyPositioned { if (i == 0) cover = it })
                }
            }
        }.use { scene ->
            fun frame(delta: Long = 16): Int {
                scene.frame(delta).close()
                return edt { cover.size.width }
            }
            frame()
            val wide = frame()
            width.value = 537.dp
            val widths = List(30) { frame() }
            val narrow = frame(1000)
            assertTrue("cover snapped from $wide to $narrow", widths.filter { it in narrow + 1 until wide }.distinct().size >= 3)
        }
    }
}
