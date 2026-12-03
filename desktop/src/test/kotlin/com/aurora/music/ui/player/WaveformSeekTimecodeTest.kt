package com.aurora.music.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.data.SeekStyle
import com.aurora.music.ui.screens.player.SeekBar
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class WaveformSeekTimecodeTest {
    @Test fun aShortBackwardSeekOnALongRecordingKeepsTheNewTimeWhileThePlayerCatchesUp() {
        runSkikoComposeUiTest(size = Size(400f, 140f)) {
            mainClock.autoAdvance = false
            var position by mutableIntStateOf(4_010)
            setContent {
                SeekBar(
                    progress = position / 8_000f, positionSec = position, durationSec = 8_000,
                    isLive = false, accent = Color.Red, seed = 1,
                    seekStyle = SeekStyle.WAVEFORM, waveBars = 60, onSeek = {},
                )
            }
            mainClock.advanceTimeByFrame()
            onNodeWithText("1:06:50").assertExists()
            onRoot().performMouseInput {
                moveTo(Offset(200f, 18f))
                press()
                release()
            }
            mainClock.advanceTimeBy(500)
            onNodeWithText("1:06:40").assertExists()
            runOnIdle { position = 4_001 }
            mainClock.advanceTimeBy(32)
            onNodeWithText("1:06:41").assertExists()
        }
    }

    @Test fun elapsedTimeFollowsThePointerUntilPlaybackTakesOver() {
        runSkikoComposeUiTest(size = Size(400f, 140f)) {
            mainClock.autoAdvance = false
            val seeks = mutableListOf<Float>()
            var position by mutableIntStateOf(24)
            setContent {
                SeekBar(
                    progress = position / 240f, positionSec = position, durationSec = 240,
                    isLive = false, accent = Color.Red, seed = 1,
                    seekStyle = SeekStyle.WAVEFORM, waveBars = 60, onSeek = { seeks += it },
                )
            }
            mainClock.advanceTimeByFrame()
            onNodeWithText("0:24").assertExists()
            onRoot().performMouseInput {
                moveTo(Offset(100f, 18f))
                press()
            }
            mainClock.advanceTimeBy(32)
            onNodeWithText("1:00").assertExists()

            onRoot().performMouseInput { moveTo(Offset(300f, 18f)) }
            runOnIdle { position = 25 }
            mainClock.advanceTimeBy(32)
            onNodeWithText("3:00").assertExists()
            onNodeWithText("4:00").assertExists()
            assertEquals(emptyList<Float>(), seeks)

            onRoot().performMouseInput { release() }
            mainClock.advanceTimeBy(32)
            assertEquals(listOf(0.75f), seeks)
            onNodeWithText("3:00").assertExists()
            runOnIdle { position = 181 }
            mainClock.advanceTimeBy(32)
            onNodeWithText("3:01").assertExists()
        }
    }
}
