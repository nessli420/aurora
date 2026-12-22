package com.aurora.music.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.SeekStyle
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.DockSeek
import com.aurora.music.ui.components.Waveform
import com.aurora.music.ui.components.formatTime
import com.aurora.music.ui.playing.SeekThumb
import com.aurora.music.ui.screens.player.SeekBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class SeekSliderTest {
    private val label = appString(R.string.tablet_seek)
    private val seeks = mutableListOf<Float>()
    private var position by mutableIntStateOf(24)
    private var track by mutableIntStateOf(1)

    @Composable
    private fun Bar(style: Int) = SeekBar(progress = position / 240f, positionSec = position, durationSec = 240, isLive = false,
        accent = Color.Red, seed = track, seekStyle = style, waveBars = 60, onSeek = { seeks += it })

    // the player around the bar takes clicks too
    private fun bar(style: Int = SeekStyle.BAR, test: ComposeUiTest.() -> Unit) = runSkikoComposeUiTest(size = Size(400f, 140f)) {
        mainClock.autoAdvance = false
        setContent { Box(Modifier.clickable {}) { Bar(style) } }
        mainClock.advanceTimeByFrame()
        test()
    }

    private fun ComposeUiTest.drag(vararg to: Float) = onNodeWithContentDescription(label).performMouseInput {
        moveTo(Offset(center.x / 4, center.y))
        press()
        to.forEach { moveTo(Offset(width * it, center.y), delayMillis = 40) }
    }

    @Test fun draggingTheBarSeeksOnceWhereItIsLetGo() = bar {
        onNodeWithText("0:24").assertExists()
        drag(0.3f, 0.5f, 0.9f, 0.75f)
        mainClock.advanceTimeBy(32)
        assertEquals(emptyList<Float>(), seeks)
        onNodeWithText("0:24").assertDoesNotExist()
        onNodeWithContentDescription(label).performMouseInput { release() }
        mainClock.advanceTimeBy(32)
        val to = seeks.single()
        assertEquals(0.75f, to, 0.02f)
        // playback is still at the old place for a moment, the bar and its time already are not
        val place = formatTime((to * 240).toInt())
        onNodeWithText(place).assertExists()
        runOnIdle { position = 25 }
        mainClock.advanceTimeBy(32)
        onNodeWithText(place).assertExists()
        runOnIdle { position = 185 }
        mainClock.advanceTimeBy(32)
        onNodeWithText("3:05").assertExists()
        assertEquals(1, seeks.size)
    }

    @Test fun aClickOnTheBarSeeksOnce() = bar {
        onNodeWithContentDescription(label).performMouseInput { click(center) }
        mainClock.advanceTimeBy(500)
        assertEquals(0.5f, seeks.single(), 0.02f)
    }

    @Test fun theNextSongEndsADragThatWasMeantForTheLastOne() = bar {
        drag(0.5f, 0.8f)
        mainClock.advanceTimeBy(32)
        runOnIdle { track = 2; position = 0 }
        mainClock.advanceTimeBy(32)
        onNodeWithText("0:00").assertExists()
        onNodeWithContentDescription(label).performMouseInput { moveTo(Offset(width * 0.9f, center.y)) }
        mainClock.advanceTimeBy(32)
        onNodeWithText("0:00").assertExists()
        onNodeWithContentDescription(label).performMouseInput { release() }
        mainClock.advanceTimeBy(32)
        assertEquals(emptyList<Float>(), seeks)
        // the next drag is for the song that plays now
        drag(0.5f, 0.6f)
        onNodeWithContentDescription(label).performMouseInput { release() }
        mainClock.advanceTimeBy(32)
        assertEquals(0.6f, seeks.single(), 0.02f)
    }

    @Test fun theNextSongEndsADragOnTheDockToo() {
        var state by mutableStateOf(PlayerFixtures.playing)
        runSkikoComposeUiTest(size = Size(400f, 60f)) {
            mainClock.autoAdvance = false
            setContent { DockSeek(state, { seeks += it }, showTimes = false) }
            mainClock.advanceTimeByFrame()
            drag(0.5f, 0.8f)
            mainClock.advanceTimeBy(32)
            runOnIdle { state = state.copy(current = state.queue[2], positionSec = 0f) }
            mainClock.advanceTimeBy(32)
            onNodeWithContentDescription(label).assertRangeInfoEquals(ProgressBarRangeInfo(0f, 0f..1f))
            onNodeWithContentDescription(label).performMouseInput { moveTo(Offset(width * 0.9f, center.y)); release() }
            mainClock.advanceTimeBy(32)
            assertEquals(emptyList<Float>(), seeks)
            drag(0.5f, 0.6f)
            onNodeWithContentDescription(label).performMouseInput { release() }
            mainClock.advanceTimeBy(32)
            assertEquals(0.6f, seeks.single(), 0.02f)
        }
    }

    @Test fun theBarStaysFocusedWhenTheNextSongStarts() = bar {
        onNodeWithContentDescription(label).performSemanticsAction(SemanticsActions.RequestFocus)
        mainClock.advanceTimeBy(32)
        onNodeWithContentDescription(label).assertIsFocused()
        runOnIdle { track = 2; position = 0 }
        mainClock.advanceTimeBy(32)
        onNodeWithContentDescription(label).assertIsFocused()
    }

    @Test fun aScreenReaderHearsThePlaceAndCanMoveItInBothStyles() {
        for (style in listOf(SeekStyle.BAR, SeekStyle.WAVEFORM)) {
            seeks.clear()
            position = 60
            bar(style) {
                val bar = onNodeWithContentDescription(label)
                // a control of its own, not a part of the player
                bar.assertHasNoClickAction()
                bar.assertRangeInfoEquals(ProgressBarRangeInfo(0.25f, 0f..1f))
                bar.performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
                mainClock.advanceTimeBy(32)
                assertEquals(listOf(0.5f), seeks)
                onNodeWithText("2:00").assertExists()
            }
        }
        position = 60
        bar(SeekStyle.WAVEFORM) {
            onNodeWithContentDescription(label).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "1:00 / 4:00"))
        }
    }

    @Test fun aWaveThatIsOnlyAPictureLeavesTheTapToItsCard() = runSkikoComposeUiTest(size = Size(400f, 140f)) {
        var taps = 0
        setContent { Box(Modifier.clickable { taps++ }) { Waveform(0.3f, Color.Red, onSeek = null, Modifier.testTag("wave")) } }
        val wave = onNodeWithTag("wave", useUnmergedTree = true)
        wave.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ProgressBarRangeInfo))
        wave.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.SetProgress))
        wave.performMouseInput { click(center) }
        waitForIdle()
        assertEquals(1, taps)
    }

    @Test fun theThumbWaitsWhereItWasLetGoUntilPlaybackIsThere() {
        val thumb = SeekThumb()
        assertNull(thumb.held)
        assertNull(thumb.drop(0.1f))
        thumb.drag(0.3f)
        thumb.drag(0.8f)
        thumb.follow(0.1f)
        assertTrue(thumb.dragging)
        assertEquals(0.8f, thumb.held)
        assertEquals(0.8f, thumb.drop(0.1f))
        assertFalse(thumb.dragging)
        // one more report from the old place
        thumb.follow(0.11f)
        assertEquals(0.8f, thumb.held)
        thumb.follow(0.801f)
        assertNull(thumb.held)

        thumb.drag(0.2f)
        thumb.drop(0.9f)
        thumb.follow(0.901f)
        assertEquals(0.2f, thumb.held)
        thumb.follow(0.2f)
        assertNull(thumb.held)

        thumb.drag(0.6f)
        thumb.cancel()
        assertNull(thumb.drop(0.2f))
    }
}
