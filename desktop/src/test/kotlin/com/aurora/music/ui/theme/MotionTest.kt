package com.aurora.music.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class MotionTest {
    @Test fun whatIsTurnedOffWhileItPopsEndsAtItsFullSize() = runSkikoComposeUiTest {
        var liked by mutableStateOf(false)
        setContent { Box(Modifier.likePop(liked, Unit).testTag("star").size(40.dp)) }
        fun width() = onNodeWithTag("star").fetchSemanticsNode().boundsInRoot.width
        waitForIdle()
        for (frames in listOf(3, 5, 9)) {
            mainClock.autoAdvance = false
            liked = true
            repeat(frames) { mainClock.advanceTimeByFrame() }
            assertTrue("it pops after $frames frames", width() != 40f)
            liked = false
            mainClock.autoAdvance = true
            waitForIdle()
            assertEquals("turned off after $frames frames", 40f, width(), 0.01f)
        }
    }
}
