package com.aurora.music.ui.lights

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.test.withKeyDown
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.lights.LightsPalette
import com.aurora.music.lights.LightsPrefs
import com.aurora.music.ui.screens.player.lightsNight
import com.aurora.music.ui.theme.AuroraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class LightsSurfacesTest {
    private val dark = UiPrefs(themeMode = ThemeMode.DARK, themeStyle = ThemeStyle.LIGHTS)
    private val slider = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    @Test fun theArrowKeysMoveTheLineAndSeekWhenLetGo() = runSkikoComposeUiTest(size = Size(412f, 240f)) {
        val seeks = mutableListOf<Float>()
        var progress by mutableFloatStateOf(.5f)
        setContent { AuroraTheme(dark) { CompositionLocalProvider(LocalLightsStill provides true) { LightsSeek(progress, { seeks += it; progress = it }, durationSec = 200) } } }
        val line = onNode(slider)
        val before = onRoot().captureToImage().toPixelMap()
        line.requestFocus()
        waitForIdle()
        val focused = onRoot().captureToImage().toPixelMap()
        assertTrue("the focus can be seen", (0 until before.width).any { x -> (0 until before.height).any { y -> before[x, y] != focused[x, y] } })
        line.performKeyInput { keyDown(Key.DirectionRight) }
        waitForIdle()
        assertEquals("nothing seeks while a key is held", emptyList<Float>(), seeks)
        line.performKeyInput { keyUp(Key.DirectionRight) }
        waitForIdle()
        assertEquals(1, seeks.size)
        assertEquals(.51f, seeks[0], .001f)
        line.performKeyInput { pressKey(Key.DirectionLeft); pressKey(Key.DirectionLeft) }
        waitForIdle()
        assertEquals(.49f, seeks.last(), .001f)
        line.performKeyInput { pressKey(Key.MoveHome) }
        waitForIdle()
        assertEquals(0f, seeks.last(), 0f)
        // these belong to the shortcuts for the next song and for seeking
        val count = seeks.size
        line.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.DirectionRight) }; withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionRight) } }
        waitForIdle()
        assertEquals(count, seeks.size)
    }

    private fun night(mode: Int, palette: Int): List<Int> {
        var out = emptyList<Int>()
        runSkikoComposeUiTest(size = Size(412f, 300f)) {
            setContent {
                CompositionLocalProvider(LocalLightsStill provides true) {
                    AuroraTheme(dark.copy(themeMode = mode, lights = LightsPrefs(palette = palette))) { MaterialTheme(colorScheme = lightsNight()) { LightsRoom(Modifier.fillMaxSize()); LightsSeek(.4f, {}) } }
                }
            }
            waitForIdle()
            val map = onRoot().captureToImage().toPixelMap()
            out = (0 until 300 step 3).flatMap { y -> (0 until 412 step 3).map { x -> map[x, y].hashCode() } }
        }
        return out
    }

    @Test fun aDarkPageOfALightAppHasTheChosenPalette() {
        assertEquals(night(ThemeMode.DARK, LightsPalette.ICE), night(ThemeMode.LIGHT, LightsPalette.ICE))
        assertFalse(night(ThemeMode.LIGHT, LightsPalette.ICE) == night(ThemeMode.LIGHT, LightsPalette.AURORA))
    }

    // how many colours a line has, few without its rays
    private fun colours(prefs: LightsPrefs, home: Boolean): Int {
        var out = 0
        runSkikoComposeUiTest(size = Size(412f, 60f)) {
            setContent { CompositionLocalProvider(LocalLightsStill provides true) { AuroraTheme(dark.copy(lights = prefs)) { if (home) LightsLine(1f, playing = false, rays = prefs.onHome) else LightsLine(1f, playing = false) } } }
            waitForIdle()
            val map = onRoot().captureToImage().toPixelMap()
            out = (0 until 412).flatMap { x -> (0 until 60).map { y -> map[x, y] } }.distinct().size
        }
        return out
    }

    @Test fun theLineOnHomeDoesNotListenToTheMiniPlayersSwitch() {
        val prefs = LightsPrefs(inMiniPlayer = false)
        assertTrue(colours(prefs, home = true) > colours(prefs, home = false) * 4)
    }
}
