package com.aurora.music.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.UiPrefs
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.testing.EdtScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WheelScrollTest {
    private fun EdtScene.wheel(x: Float, y: Float, dy: Float) {
        input {
            sendPointerEvent(PointerEventType.Move, Offset(x, y), timeMillis = millis)
            sendPointerEvent(PointerEventType.Scroll, Offset(x, y), scrollDelta = Offset(0f, dy), timeMillis = millis)
        }
        repeat(20) { Thread.sleep(10); frame(16) }
    }

    private fun EdtScene.shown(text: String) = labels().firstOrNull { it.first == text }?.second

    @Test fun aMouseReachesEverySongOfAShelfWithItsArrows() {
        val played = mutableListOf<Int>()
        AccountEnvironment().use { environment ->
            EdtScene(1000, 400) {
                environment.Content(UiPrefs()) { TrackGrid(List(40) { Song("s$it", "Song $it", "Artist", "", "", 180) }) { played += it } }
            }.use { scene ->
                fun turn(label: String) {
                    scene.input { sendPointerEvent(PointerEventType.Move, Offset(400f, 100f), timeMillis = scene.millis) }
                    repeat(30) { scene.frame(16) }
                    scene.shown(label)!!.let { scene.click(it.x, it.y) }
                    repeat(80) { Thread.sleep(2); scene.frame(16) }
                }
                scene.frame(16)
                val next = appString(R.string.text_next_bc9819)
                assertEquals(null, scene.shown(next))
                turn(next)
                scene.shown("Song 9")!!.let { scene.click(it.x, it.y) }
                scene.frame(16)
                assertEquals(listOf(9), played)
                repeat(6) { if (scene.shown("Song 39") == null) turn(next) }
                assertTrue(scene.shown("Song 39") != null && scene.shown("Song 0") == null)
                // there is nothing further on, but a way back
                repeat(30) { scene.frame(16) }
                assertEquals(null, scene.shown(next))
                turn(appString(R.string.text_previous_50f942))
                assertEquals(null, scene.shown("Song 39"))
            }
        }
    }

    @Test fun theWheelMovesALineOfChoices() {
        val options = List(12) { Triple("$it", "A long choice $it", Icons.Filled.PlayArrow) }
        AccountEnvironment().use { environment ->
            EdtScene(500, 200) {
                environment.Content(UiPrefs()) {
                    Column {
                        ChoiceTabs(options, "0", {})
                        Row(Modifier.chipScroll()) { options.forEach { Text("Pill ${it.second}", Modifier.width(140.dp), maxLines = 1) } }
                    }
                }
            }.use { scene ->
                scene.frame(16)
                assertEquals(null, scene.shown("A long choice 11"))
                val pill = scene.shown("Pill A long choice 1")!!
                scene.wheel(200f, 18f, 60f)
                assertTrue(scene.shown("A long choice 11") != null)
                scene.wheel(200f, pill.y, 60f)
                assertTrue(scene.shown("Pill A long choice 11") != null)
            }
        }
    }

    @Test fun verticalWheelScrollsTheStripThenHandsOverToThePage() {
        val page = LazyListState()
        val strip = LazyListState()
        EdtScene(400, 300) {
            LazyColumn(Modifier.fillMaxWidth().height(300.dp), state = page) {
                item {
                    LazyRow(Modifier.fillMaxWidth().height(80.dp).wheelScrollsHorizontally(strip), state = strip) {
                        items(12) { Box(Modifier.size(80.dp)) }
                    }
                }
                items(20) { Box(Modifier.size(80.dp)) }
            }
        }.use { scene ->
            scene.frame(16)
            scene.wheel(200f, 40f, 2f)
            assertTrue(strip.firstVisibleItemIndex > 0)
            assertEquals(0, page.firstVisibleItemIndex)
            assertEquals(0, page.firstVisibleItemScrollOffset)

            scene.wheel(200f, 40f, 40f)
            assertTrue(strip.canScrollForward.not())
            scene.wheel(200f, 40f, 3f)
            assertTrue(page.firstVisibleItemIndex > 0 || page.firstVisibleItemScrollOffset > 0)
        }
    }
}
