package com.aurora.music.ui.player

import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.player.QueueContent
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class QueueRowsTest {
    private val moves = mutableListOf<Pair<Int, Int>>()
    private var editable by mutableStateOf(true)
    private val up = appString(R.string.nav_move_up)
    private val down = appString(R.string.nav_move_down)

    private fun queue(songs: List<Song>, playing: Int, test: ComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        runSkikoComposeUiTest(size = Size(480f, 900f)) {
            setContent {
                environment.Content {
                    QueueContent(songs, playing, true, onJump = {}, onRemove = {}, onMove = { from, to -> moves += from to to },
                        editable = editable, modifier = Modifier.fillMaxSize())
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
}
