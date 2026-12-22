package com.aurora.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.aurora.music.localization.AppStrings
import com.aurora.music.ui.library.Harness
import com.aurora.music.ui.library.Samples
import com.aurora.music.ui.testing.region
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SongTableResizeTest {
    @Test fun artworkIndicatorStaysStillDuringPlaybackAndDisappearsWhenPaused() {
        val song = Samples.songs.first().copy(artworkUrl = "")
        var playing by mutableStateOf(true)
        Harness(420, 60) {
            SongRow(song, playing, false, {}, {})
        }.use { scene ->
            fun artwork() = scene.frame(135).use { it.region(18, 18, 38, 38) }
            scene.settle(200).close()
            val first = artwork()
            assertTrue("The desktop playing indicator should stay still", (1..4).all { artwork().contentEquals(first) })
            playing = false
            scene.settle(200).close()
            val paused = artwork()
            assertTrue("Pausing should remove the playing indicator", !paused.contentEquals(first))
            assertTrue("Paused artwork should be still", (1..4).all { artwork().contentEquals(paused) })
        }
    }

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

    @Test fun theDateAddedColumnFollowsALanguageChange() {
        val song = Samples.songs.first().copy(dateAddedSec = 1_772_668_800)
        var language by mutableStateOf("en")
        try {
            Harness(900, 60) {
                // the app rebuilds its screens like this, and the harness's own container sets the language back
                key(language) {
                    AppStrings.setLocale(language)
                    SongRow(song, false, false, {}, {}, showArt = false, showDateAdded = true)
                }
            }.use { scene ->
                fun date(tag: String): IntArray {
                    language = tag
                    return scene.settle(200).use { it.region(600, 0, 900, 60) }
                }
                assertFalse("The date still reads as in English", date("en").contentEquals(date("de")))
            }
        } finally {
            AppStrings.setLocale("")
        }
    }
}
