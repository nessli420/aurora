package com.aurora.music.ui.lights

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.lights.LightsColorSource
import com.aurora.music.lights.LightsPalette
import com.aurora.music.lights.LightsPrefs
import com.aurora.music.ui.theme.AuroraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class NorthernLightsTest {
    private val dark = UiPrefs(themeMode = ThemeMode.DARK, themeStyle = ThemeStyle.LIGHTS)
    private val slider = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    @Test fun aTapAndADragSeekWhereTheyLand() = runSkikoComposeUiTest(size = Size(412f, 240f)) {
        val seeks = mutableListOf<Float>()
        var progress by mutableFloatStateOf(.1f)
        setContent { AuroraTheme(dark) { CompositionLocalProvider(LocalLightsStill provides true) { Column { LightsSeek(progress, { seeks += it }, durationSec = 200) { Text(it?.let { at -> "held ${(at * 100).toInt()}" } ?: "free") } } } } }
        onNodeWithText("free").assertExists()
        // above the hem the rays let a finger through
        onRoot().performMouseInput { moveTo(Offset(206f, 20f)); press(); release() }
        waitForIdle()
        assertEquals(emptyList<Float>(), seeks)
        onRoot().performMouseInput { moveTo(Offset(206f, 160f)); press(); release() }
        waitForIdle()
        assertEquals(1, seeks.size)
        assertEquals(.5f, seeks[0], .03f)
        progress = seeks[0]
        mainClock.advanceTimeBy(2_000)
        onNodeWithText("free").assertExists()
        onRoot().performMouseInput { moveTo(Offset(206f, 160f)); press(); moveTo(Offset(300f, 160f)); moveTo(Offset(410f, 160f)) }
        onNodeWithText("held 100").assertExists()
        assertEquals(1, seeks.size)
        onRoot().performMouseInput { release() }
        waitForIdle()
        assertEquals(1f, seeks[1], 0f)
    }

    @Test fun aTouchBesideTheLineIsNoSeek() = runSkikoComposeUiTest(size = Size(412f, 240f)) {
        val seeks = mutableListOf<Float>()
        setContent { AuroraTheme(dark) { CompositionLocalProvider(LocalLightsStill provides true) { LightsSeek(.4f, { seeks += it }, durationSec = 200) } } }
        for (x in listOf(3f, 409f)) onRoot().performMouseInput { moveTo(Offset(x, 160f)); press(); release() }
        waitForIdle()
        assertEquals(emptyList<Float>(), seeks)
        // the knob's half beyond the end still takes a finger
        for (x in listOf(16f, 396f)) onRoot().performMouseInput { moveTo(Offset(x, 160f)); press(); release() }
        waitForIdle()
        assertEquals(listOf(0f, 1f), seeks)
    }

    @Test fun theLineWithoutLightsKeepsNoClockRunning() {
        val pulses = LightsState::class.java.getDeclaredField("pulses").apply { isAccessible = true }
        fun line(on: Boolean): Int {
            var watched = -1
            runSkikoComposeUiTest(size = Size(412f, 60f)) {
                var state: LightsState? = null
                var progress by mutableFloatStateOf(.2f)
                setContent { CompositionLocalProvider(LocalLightsStill provides true) { AuroraTheme(dark.copy(lights = LightsPrefs(inMiniPlayer = on))) { state = LocalLights.current; LightsLine(progress, playing = true) } } }
                waitForIdle()
                val before = onRoot().captureToImage().toPixelMap()
                progress = .8f
                waitForIdle()
                val after = onRoot().captureToImage().toPixelMap()
                watched = (pulses.get(state) as List<*>).size
                assertTrue("the line follows the song", (0 until 60).any { before[206, it] != after[206, it] })
            }
            return watched
        }
        assertEquals(1, line(on = true))
        assertEquals(0, line(on = false))
    }

    @Test fun aScreenReaderHearsAndMovesThePlace() = runSkikoComposeUiTest(size = Size(412f, 240f)) {
        val seeks = mutableListOf<Float>()
        setContent { AuroraTheme(dark) { CompositionLocalProvider(LocalLightsStill provides true) { LightsSeek(.25f, { seeks += it }, durationSec = 200, height = 20.dp) } } }
        val node = onNode(slider).fetchSemanticsNode()
        assertEquals(.25f, node.config[SemanticsProperties.ProgressBarRangeInfo].current, .001f)
        assertEquals("0:50 / 3:20", node.config[SemanticsProperties.StateDescription])
        assertTrue("the bar can be touched at 48 dp and more", node.size.height >= 48)
        onNode(slider).performSemanticsAction(SemanticsActions.SetProgress) { it(.75f) }
        assertEquals(listOf(.75f), seeks)
    }

    // the frames one picture has drawn while a second and a half of the clock pass
    private fun frames(playing: Boolean, still: Boolean, lights: LightsPrefs = LightsPrefs(), shown: Boolean = true): Pair<Int, Int> {
        var first = 0; var later = 0
        runSkikoComposeUiTest(size = Size(412f, 400f)) {
            mainClock.autoAdvance = false
            var state: LightsState? = null
            var plays by mutableStateOf(true)
            setContent {
                CompositionLocalProvider(LocalLightsStill provides still, LocalLightsShown provides { shown }) {
                    AuroraTheme(dark.copy(lights = lights)) { state = LocalLights.current; LightsPlaying("a", "", plays); LightsHeader() }
                }
            }
            repeat(94) { mainClock.advanceTimeByFrame() }
            first = state!!.sky.frame
            plays = playing
            // long enough to ease out
            repeat(600) { mainClock.advanceTimeByFrame() }
            val before = state!!.sky.frame
            repeat(94) { mainClock.advanceTimeByFrame() }
            later = state!!.sky.frame - before
        }
        return first to later
    }

    @Test fun theLightsMoveAtThirtyFramesAndRestWhenTheMusicDoes() {
        val (first, later) = frames(playing = true, still = false)
        assertTrue("$first and $later frames in a second and a half", first in 30..50 && later in 30..47)
        assertEquals(0, frames(playing = false, still = false).second)
    }

    @Test fun nothingMovesWithoutAnimationsWithMovementAtZeroOrBehindAPlayer() {
        assertEquals(0, frames(playing = true, still = true).second)
        assertEquals(0, frames(playing = true, still = false, lights = LightsPrefs(movement = 0f)).second)
        assertEquals(0 to 0, frames(playing = true, still = false, shown = false))
    }

    private fun colors(prefs: UiPrefs): ColorScheme {
        var out: ColorScheme? = null
        runSkikoComposeUiTest(size = Size(40f, 40f)) { setContent { CompositionLocalProvider(LocalLightsStill provides true) { AuroraTheme(prefs) { out = MaterialTheme.colorScheme } } } }
        return out!!
    }

    private fun contrast(a: Color, b: Color) = (maxOf(a.luminance(), b.luminance()) + .05f) / (minOf(a.luminance(), b.luminance()) + .05f)

    @Test fun theDefaultKeepsTheRoseOfTheApp() {
        assertEquals(Color(0xFFFF2E7E), colors(dark).primary)
        assertEquals(Color(0xFFC7245C), colors(dark.copy(themeMode = ThemeMode.LIGHT)).primary)
        assertEquals(Color.Black, colors(dark.copy(themeMode = ThemeMode.AMOLED)).background)
    }

    @Test fun everyPaletteCanBeRead() {
        val looks = LightsPalette.ALL.map { LightsPrefs(palette = it) } + listOf(0xFF102A7A, 0xFFFFF36B, 0xFF808080, 0xFF00FF40).map { LightsPrefs(colorSource = LightsColorSource.OWN, ownMain = it.toInt()) }
        for (look in looks) for (mode in listOf(ThemeMode.DARK, ThemeMode.LIGHT, ThemeMode.AMOLED)) with(colors(dark.copy(themeMode = mode, lights = look))) {
            val pairs = listOf(primary to background, primary to surface, onPrimary to primary, secondary to surfaceContainerHigh, onSecondary to secondary, onSurface to surfaceContainerHigh, onSurfaceVariant to surfaceContainerHigh,
                onPrimaryContainer to primaryContainer, inverseOnSurface to inverseSurface, error to background, error to surfaceContainerHigh)
            pairs.forEachIndexed { i, (a, b) -> assertTrue("pair $i of $look in mode $mode is ${contrast(a, b)}", contrast(a, b) >= 4.45f) }
            assertTrue("snackbar of $look in mode $mode is ${contrast(inversePrimary, inverseSurface)}", contrast(inversePrimary, inverseSurface) >= 3f)
        }
    }
}
