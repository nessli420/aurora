package com.aurora.music.ui.player

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PlayerStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.desktop.player.PlayerUiState
import com.aurora.music.desktop.ui.LocalPlayer
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.player.PlayerScreen
import com.aurora.music.ui.screens.player.SpeedPitchSheet
import com.aurora.music.ui.shell.ShellPlayer
import com.aurora.music.ui.testing.runPageTest
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
class SpeedPitchSheetTest {
    private val calls = mutableListOf<String>()
    private var keep by mutableStateOf(true)
    private var pitch by mutableIntStateOf(2)
    private val rightToLeft = listOf("ar", "ur")
    private val sliders = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)

    private fun apart(text: String) = "\u2066$text\u2069"

    // the layout that a test can ask for has another direction than the one on screen, so this looks at the picture
    private fun SkikoComposeUiTest.assertMinusLeads(text: String) {
        mainClock.advanceTimeBy(1_500)
        waitForIdle()
        val place = onNodeWithText(text, substring = true, useUnmergedTree = true).getBoundsInRoot()
        val image = captureToImage().toPixelMap()
        val rows = place.top.value.toInt()..place.bottom.value.toInt()
        val paper = image[place.left.value.toInt() - 2, rows.first].luminance()
        fun ink(x: Int) = rows.filter { abs(image[x, it].luminance() - paper) > 0.04f }
        val start = (place.left.value.toInt() - 1..place.right.value.toInt()).first { ink(it).isNotEmpty() }
        val ink = (start..start + 2).flatMap(::ink)
        assertTrue("$text starts ${ink.max() - ink.min() + 1} high", ink.max() - ink.min() < 4)
    }

    // the container takes the stored language over a moment later
    private fun speaking(language: String) = AccountEnvironment {
        desktopSettings.setLanguageTag(language)
        AppStrings.languageTag.first { it == language }
    }

    private fun sheet(language: String = "en", width: Float = 1_000f, remote: Boolean = false, test: SkikoComposeUiTest.() -> Unit) =
        speaking(language).use { environment ->
            runPageTest(size = Size(width, 900f)) {
                setContent {
                    environment.Content {
                        CompositionLocalProvider(LocalLayoutDirection provides if (language in rightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr) { SpeedPitchSheet(speed = 1f, onSpeed = { calls += "speed $it" }, onReset = { calls += "reset" }, keepPitch = keep,
                            onKeepPitch = if (remote) null else ({ keep = it }), pitch = pitch, onPitch = { pitch = it; calls += "pitch $it" }, onDismiss = {}) }
                    }
                }
                waitForIdle()
                test()
            }
        }

    @Test fun thePitchHasASliderWhileItDoesNotFollowTheSpeed() = sheet {
        onAllNodes(sliders).assertCountEquals(2)
        onNodeWithText(apart("+2 st")).assertExists()
        onAllNodes(sliders).onLast().performSemanticsAction(SemanticsActions.SetProgress) { it(-3.2f) }
        waitForIdle()
        onNodeWithText(apart("-3 st")).assertExists()
        onNodeWithText(appString(R.string.text_reset_to_default_39c90e)).performScrollTo().performClick()
        assertEquals(listOf("pitch -3", "reset"), calls)
        onNode(isToggleable()).performClick()
        waitForIdle()
        onAllNodes(sliders).assertCountEquals(1)
        onAllNodesWithText(appString(R.string.text_pitch_a6c2d0)).assertCountEquals(0)
    }

    @Test fun anotherDeviceKeepsItsOwnPitch() = sheet(remote = true) { onAllNodes(sliders).assertCountEquals(1) }

    @Test fun everythingFitsInLongLanguagesAndFromRightToLeft() {
        for (language in listOf("de", "pl", "ru", "fr", "ar", "ur")) sheet(language, width = 420f) {
            val title = onAllNodesWithText(appString(R.string.text_pitch_a6c2d0)).onLast().performScrollTo().getBoundsInRoot()
            val value = onNodeWithText(apart("%+d st".format(2))).getBoundsInRoot()
            assertTrue("$language $title $value", title.bottom > title.top && value.bottom - value.top < 30.dp)
            assertTrue("$language $title $value", if (language in rightToLeft) value.right <= title.left else title.right <= value.left)
        }
    }

    @Test fun theSignStaysInFrontOfThePitchFromRightToLeft() {
        pitch = -3
        for (language in rightToLeft) {
            sheet(language) { assertMinusLeads("%+d st".format(-3)) }
            button(PlayerFixtures.playing.copy(isPlaying = false, speed = 1f, pitch = -3), PlayerStyle.CLASSIC, language) { assertMinusLeads("%+d st".format(-3)) }
        }
    }

    private fun button(state: PlayerUiState, style: Int, language: String = "en", test: SkikoComposeUiTest.() -> Unit) =
        speaking(language).use { environment ->
            runPageTest(size = Size(1_440f, 900f)) {
                setContent {
                    environment.Content(UiPrefs(playerStyle = style)) {
                        CompositionLocalProvider(LocalPlayer provides ShellPlayer(state), LocalLayoutDirection provides if (language in rightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                            PlayerScreen(state = state, onCollapse = {}, onTogglePlay = {}, onNext = {}, onPrevious = {}, onSeek = {}, onToggleLike = {}, onToggleShuffle = {},
                                onCycleRepeat = {}, onOpenSpeedPitch = { calls += "open" }, onGoToAlbum = {}, onGoToArtist = {}, onOpenOutput = {}, onOpenSleep = {}, onOpenVisualizer = {},
                                onOpenSignalPath = {}, onSonicRadio = {}, onAutoDj = {}, paneContent = { pane, _ -> Text("pane $pane") })
                        }
                    }
                }
                waitForIdle()
                test()
            }
        }

    @Test fun theSpeedButtonNamesAPitchThatIsHeard() {
        val still = PlayerFixtures.playing.copy(isPlaying = false, speed = 1f)
        for ((state, label, shown) in listOf(
            Triple(still, "Speed 1.0x", "Speed 1.0x"),
            Triple(still.copy(pitch = 3), "Pitch +3", apart("+3 st")),
            Triple(still.copy(speed = 1.5f, pitch = -2), "Speed 1.5x · Pitch -2", apart("1.5x · -2 st")),
            Triple(still.copy(pitch = 3, keepPitch = false), "Speed 1.0x", "Speed 1.0x"),
        )) {
            button(state, PlayerStyle.CLASSIC) {
                if (shown != label) onNodeWithContentDescription(label).assertTextEquals(shown)
                onNodeWithText(shown).performClick()
            }
            button(state, PlayerStyle.COVER) { onAllNodesWithContentDescription(label).onLast().performClick() }
        }
        assertEquals(List(8) { "open" }, calls)
    }

    @Test fun theButtonSpeaksEveryLanguage() {
        for (language in listOf("ar", "de", "es", "fr", "hi", "id", "it", "ja", "ko", "nl", "pl", "pt", "ru", "tr", "ur", "zh"))
            button(PlayerFixtures.playing.copy(isPlaying = false, speed = 1f, pitch = 3), PlayerStyle.CLASSIC, language) {
                val value = "%+d".format(3)
                val label = appString(R.string.pitch_value, value)
                assertTrue("$language $label", value in label && !label.startsWith("Pitch"))
                onNodeWithContentDescription(label).assertExists()
            }
    }
}
