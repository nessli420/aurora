package com.aurora.music.ui.player

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.LikeOption
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.components.LikeHeart
import com.aurora.music.ui.components.LikeMenu
import com.aurora.music.ui.components.LocalLikeMenu
import com.aurora.music.ui.screens.player.QueueContent
import org.junit.Assert.assertEquals
import org.junit.Test

// the mouse is over the row or button while a song plays, which starts its gestures; the next song must not leave them behind
@OptIn(ExperimentalTestApi::class)
class SongChangeGesturesTest {
    private val songs = PlayerFixtures.queue
    private var playing by mutableIntStateOf(1)

    private fun scene(content: @androidx.compose.runtime.Composable () -> Unit, test: ComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        runSkikoComposeUiTest(size = Size(480f, 800f)) {
            setContent { environment.Content { content() } }
            test()
        }
    }

    @Test fun theHeartListsTheAccountsForTheSongThatPlaysNow() {
        val asked = mutableListOf<String>()
        val option = LikeOption("jellyfin", "Jellyfin", "x", liked = false, guest = false, playing = false)
        val menu = LikeMenu(options = { asked += it.id; listOf(option) }, set = { _, _, _ -> listOf(option) })
        scene({
            CompositionLocalProvider(LocalLikeMenu provides menu) { LikeHeart(songs[playing], {}, Modifier.testTag("heart").size(48.dp)) {} }
        }) {
            onNodeWithTag("heart").performMouseInput { moveTo(center) }
            runOnIdle { playing = 2 }
            onNodeWithTag("heart").performMouseInput { rightClick() }
            waitForIdle()
            assertEquals(listOf("q2"), asked)
            onNodeWithText("Jellyfin").assertExists()
        }
    }

    @Test fun aQueueRowOpensItsMenuAfterTheNextSongStarted() {
        val moves = mutableListOf<Pair<Int, Int>>()
        scene({
            QueueContent(songs, playing, true, onJump = {}, onRemove = {}, onMove = { from, to -> moves += from to to }, editable = true, modifier = Modifier.fillMaxSize())
        }) {
            onNodeWithText("Gravity").performMouseInput { moveTo(center) }
            runOnIdle { playing = 2 }
            onNodeWithText("Saltwater").performMouseInput { rightClick() }
            onNodeWithText(appString(R.string.text_play_next_40d33c)).performClick()
            waitForIdle()
            assertEquals(listOf(4 to 3), moves)
        }
    }
}
