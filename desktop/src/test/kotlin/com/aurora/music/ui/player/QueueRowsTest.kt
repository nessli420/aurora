package com.aurora.music.ui.player

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.RadioNowPlaying
import com.aurora.music.desktop.player.PlayerUiState
import com.aurora.music.desktop.player.shown
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.rating.LocalRate
import com.aurora.music.ui.rating.LocalSongRatings
import com.aurora.music.ui.rating.MenuRatings
import com.aurora.music.ui.rating.RateRequest
import com.aurora.music.ui.screens.player.QueueContent
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class QueueRowsTest {
    private val moves = mutableListOf<Pair<Int, Int>>()
    private var editable by mutableStateOf(true)
    private val ratings = MenuRatings()
    private val rated = mutableListOf<RateRequest>()
    private var connected by mutableStateOf(true)
    private val up = appString(R.string.nav_move_up)
    private val down = appString(R.string.nav_move_down)

    private fun queue(songs: List<Song>, playing: Int, heard: Song? = null, test: ComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        runSkikoComposeUiTest(size = Size(480f, 900f)) {
            setContent {
                environment.Content {
                    CompositionLocalProvider(LocalSongRatings provides ratings, LocalRate provides { request: RateRequest -> rated += request; Unit }.takeIf { connected }) {
                        QueueContent(songs, playing, true, onJump = {}, onRemove = {}, onMove = { from, to -> moves += from to to },
                            editable = editable, modifier = Modifier.fillMaxSize(), heard = heard)
                    }
                }
            }
            test()
        }
    }

    private fun ComposeUiTest.actions(title: String): List<CustomAccessibilityAction> =
        onNodeWithText(title).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    @Test fun aScreenReaderCanMoveASongUpAndDown() = queue(PlayerFixtures.queue, 1) {
        assertEquals(listOf(up, down), actions("Gravity").map { it.label })
        runOnIdle { actions("Gravity").forEach { it.action() } }
        assertEquals(listOf(3 to 2, 3 to 4), moves)
        // the first one can't trade places with the song that plays, the last one has nothing below it
        assertEquals(listOf(down), actions("Velvet Skyline").map { it.label })
        assertEquals(listOf(up), actions("Northern Lights").map { it.label })
        runOnIdle { editable = false }
        waitForIdle()
        assertEquals(emptyList<String>(), actions("Gravity").map { it.label })
    }

    @Test fun theMenuOfASongRatesItOnceAServiceIsConnected() = queue(PlayerFixtures.queue, 1) {
        val rate = appString(R.string.rate_menu_rate)
        onNodeWithText("Gravity").performMouseInput { rightClick() }
        onNodeWithText(rate).performClick()
        assertEquals("Gravity", rated.single().song!!.title)
        // the menu is gone
        onNodeWithText(rate).assertDoesNotExist()
        connected = false
        onNodeWithText("Gravity").performMouseInput { rightClick() }
        onNodeWithText(appString(R.string.text_play_5d12bd)).assertExists()
        onNodeWithText(rate).assertDoesNotExist()
    }

    @Test fun aStationIsListedWithTheSongItPlays() {
        val station = Song("radio:7", "Night FM", "Radio", "", "", 0)
        val state = PlayerUiState(current = station, radioNowPlaying = RadioNowPlaying("Velvet Skyline", "Mara Quinn"))
        queue(listOf(station), 0, state.shown) {
            onNodeWithText("Velvet Skyline").assertExists()
        }
        // one that belongs to the song before is not shown over the next
        queue(PlayerFixtures.queue.take(1), 0, state.shown) {
            onNodeWithText("Paper Planes").assertExists()
        }
    }
}
