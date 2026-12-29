package com.aurora.music.ui.player

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.data.PlayerStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.desktop.ui.LocalPlayer
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.playing.labelRes
import com.aurora.music.ui.screens.player.PlayerPane
import com.aurora.music.ui.screens.player.PlayerScreen
import com.aurora.music.ui.screens.player.coverShade
import com.aurora.music.ui.shell.ShellPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class CoverPlayerTest {
    private val calls = mutableListOf<String>()
    private val state = PlayerFixtures.playing.copy(isPlaying = false)

    private fun cover(width: Float, height: Float, test: ComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        runSkikoComposeUiTest(size = Size(width, height)) {
            setContent {
                environment.Content(UiPrefs(playerStyle = PlayerStyle.COVER)) {
                    CompositionLocalProvider(LocalPlayer provides ShellPlayer(state)) {
                        PlayerScreen(
                            state = state, onCollapse = {}, onTogglePlay = { calls += "play" }, onNext = { calls += "next" }, onPrevious = { calls += "previous" }, onSeek = {},
                            onToggleLike = { calls += "like" }, onToggleShuffle = { calls += "shuffle" }, onCycleRepeat = { calls += "repeat" }, onOpenSpeedPitch = {},
                            onGoToAlbum = {}, onGoToArtist = {}, onOpenOutput = { calls += "output" }, onOpenSleep = {}, onOpenVisualizer = {},
                            onOpenSignalPath = { calls += "signal path" }, onSonicRadio = {}, onAutoDj = {},
                            paneContent = { pane, _ -> Text("pane $pane") },
                        )
                    }
                }
            }
            test()
        }
    }

    private fun ComposeUiTest.press(name: Int) = onAllNodesWithContentDescription(appString(name)).onLast().performClick()

    // the smallest window has to reach the same buttons as a big one
    @Test fun everyButtonWorksInASmallAndABigWindow() = listOf(1440f to 900f, 960f to 640f).forEach { (width, height) ->
        cover(width, height) {
            listOf(CollectionShuffle.from(state.shuffle, state.smartShuffle).labelRes, R.string.text_previous_50f942, R.string.text_play_pause_14a1d0, R.string.text_next_bc9819, R.string.text_repeat_659eba,
                R.string.text_like_c7e02c, R.string.text_output_device_709178).forEach { press(it) }
            onNodeWithText(appString(R.string.text_lossless_32e74a), substring = true).performMouseInput { click(Offset(20f, 14f)) }
            waitForIdle()
            assertEquals(listOf("shuffle", "previous", "play", "next", "repeat", "like", "output", "signal path"), calls)
            calls.clear()
        }
    }

    @Test fun lyricsAndQueueOpenBesideTheCoverAndCloseAgain() = cover(1440f, 900f) {
        fun shown(pane: PlayerPane, count: Int) { waitForIdle(); onAllNodesWithText("pane $pane").assertCountEquals(count) }
        listOf(R.string.text_lyrics_8670cb, R.string.text_queue_d325fc).forEach { name ->
            while (onAllNodesWithText("pane ", substring = true).fetchSemanticsNodes().isNotEmpty()) {
                press(if (onAllNodesWithText("pane ${PlayerPane.LYRICS}").fetchSemanticsNodes().isNotEmpty()) R.string.text_lyrics_8670cb else R.string.text_queue_d325fc)
                waitForIdle()
            }
            val pane = if (name == R.string.text_lyrics_8670cb) PlayerPane.LYRICS else PlayerPane.QUEUE
            press(name)
            shown(pane, 1)
            press(name)
            shown(pane, 0)
        }
    }

    // a darker cover needs less of it, a white one never less than keeps the text readable
    @Test fun aBrighterCoverGetsADeeperShade() {
        val shades = listOf(0.05f, 0.5f, 0.7f, 1f).map(::coverShade)
        assertEquals(shades.sorted(), shades)
        assertTrue(shades.first() >= 0.2f && 1f - shades.last() <= 0.36f)
    }
}
