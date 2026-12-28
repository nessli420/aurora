package com.aurora.music.ui.explore

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.withKeyDown
import com.aurora.music.explore.DigEnd
import com.aurora.music.explore.DigList
import com.aurora.music.explore.DigPlace
import com.aurora.music.explore.DigStage
import com.aurora.music.explore.DigState
import com.aurora.music.explore.DigTraits
import com.aurora.music.explore.ExploreState
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.explore.DigScreen
import com.aurora.music.ui.screens.explore.ExploreScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DigScreenTest {
    private val sample = DigSample()
    private val asked = mutableListOf<String>()
    private val previews = HeardPreviews()
    private var left = 0

    private fun page(state: DigState, width: Float = 1208f, online: Boolean = true, block: SkikoComposeUiTest.(StillDig) -> Unit) = AccountEnvironment().use { environment ->
        val model = StillDig(state, sample)
        val host = stillHost(CoroutineScope(Dispatchers.Unconfined), asked, previews)
        runSkikoComposeUiTest(size = Size(width, 900f)) {
            setContent { environment.Content { DigScreen(model, host, online, PaddingValues(), onBack = { left++ }) } }
            waitForIdle()
            block(model)
        }
    }

    private fun titleOf(i: Int) = sample.cards[i].song.title

    @Test fun aSongLeadsToTheDialsAndTheDialsToTheDeck() = page(sample.pick) { model ->
        onNodeWithText("Or One Of Yours").assertIsDisplayed()
        onNodeWithText(sample.pick.suggestions!!.first().title).performClick()
        waitForIdle()
        assertEquals(DigStage.DIALS, model.state.value.stage)
        onNodeWithText("Start Digging").performClick()
        waitForIdle()
        onNodeWithText(titleOf(0)).assertIsDisplayed()
        assertEquals(listOf("open", "start ${sample.pick.suggestions!!.first().title}", "dig"), model.asked)
        // one step back at a time, and only then off the page
        repeat(2) { onNodeWithContentDescription("Back").performClick(); waitForIdle() }
        assertEquals(DigStage.PICK, model.state.value.stage)
        assertEquals(0, left)
        onNodeWithContentDescription("Back").performClick()
        assertEquals(1, left)
    }

    @Test fun aPlaylistIsReadBeforeItsDigStartsAndBackLeavesIt() {
        val list = sample.dials.copy(seed = null, seedTraits = DigTraits(), list = DigList("playlist", "p1", "Late Night Drive"), fromElsewhere = true, ready = false)
        page(list) { _ ->
            onNodeWithText("Late Night Drive").assertExists()
            onNodeWithText("Start Digging").assertIsNotEnabled()
        }
        page(list.copy(ready = true, listSize = 24)) { model ->
            onNodeWithText("Start Digging").performClick()
            waitForIdle()
            assertEquals("dig", model.asked.last())
            onNodeWithContentDescription("Back").performClick()
            waitForIdle()
            assertEquals(0, left)
            onNodeWithContentDescription("Back").performClick()
            assertEquals(1, left)
        }
    }

    @Test fun anySongCanBeLookedFor() = page(sample.pick) { model ->
        onAllNodes(hasSetTextAction()).onFirst().performTextInput(titleOf(4))
        mainClock.advanceTimeBy(600)
        waitForIdle()
        onAllNodesWithText(titleOf(4)).onLast().performClick()
        assertEquals("start ${titleOf(4)}", model.asked.last())
    }

    @Test fun theButtonsAnswerAndTakeBack() = page(sample.deck) { model ->
        onNodeWithContentDescription("Undo").assertIsNotEnabled()
        onNodeWithContentDescription("Like").performClick()
        waitForIdle()
        assertEquals("yes ${titleOf(0)}", model.asked.last())
        onNodeWithText(titleOf(1)).assertIsDisplayed()
        onNodeWithContentDescription("Don't Like").performClick()
        waitForIdle()
        assertEquals("no ${titleOf(1)}", model.asked.last())
        onNodeWithContentDescription("Undo").performClick()
        waitForIdle()
        onNodeWithText(titleOf(1)).assertIsDisplayed()
        assertEquals(1, model.state.value.answers.size)
    }

    @Test fun aSwipeSaysYesToTheRightAndNoToTheLeft() = page(sample.deck, 390f) { model ->
        onNodeWithText(titleOf(0)).performTouchInput { swipe(center, center.copy(x = center.x + 230f), 300) }
        waitForIdle()
        assertEquals(listOf("yes ${titleOf(0)}"), model.asked)
        onNodeWithText(titleOf(1)).performTouchInput { swipe(center, center.copy(x = center.x - 230f), 300) }
        waitForIdle()
        assertEquals("no ${titleOf(1)}", model.asked.last())
        // a nudge is no answer
        val now = model.state.value.card!!.song.title
        onNodeWithText(now).performTouchInput { swipe(center, center.copy(x = center.x + 40f), 600) }
        waitForIdle()
        assertEquals(2, model.asked.size)
        onNodeWithText(now).assertIsDisplayed()
    }

    @Test fun theArrowKeysAnswerToo() = page(sample.deck) { model ->
        onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        onAllNodes(isRoot()).onFirst().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
        waitForIdle()
        assertEquals(listOf("yes ${titleOf(0)}", "no ${titleOf(1)}", "undo"), model.asked)
    }

    @Test fun everyCardIsHeardAsItComesUp() = page(sample.deck) { _ ->
        mainClock.advanceTimeBy(500)
        waitForIdle()
        assertEquals(listOf(titleOf(0)), previews.played)
        onNodeWithContentDescription("Like").performClick()
        mainClock.advanceTimeBy(900)
        waitForIdle()
        assertEquals(listOf(titleOf(0), titleOf(1)), previews.played)
        onNodeWithContentDescription("Stop Preview").performClick()
        waitForIdle()
        onNodeWithContentDescription("Play Preview").assertIsDisplayed()
    }

    @Test fun theDialsStayWithinReachWhileYouSwipe() = page(sample.deck) { model ->
        onNodeWithContentDescription("Popularity").performSemanticsAction(SemanticsActions.SetProgress) { it(80f) }
        waitForIdle()
        assertEquals(80, model.state.value.dials.popularity)
        onAllNodesWithText("Any").onFirst().performClick()
        waitForIdle()
        assertEquals(null, model.state.value.dials.popularity)
        assertTrue(onAllNodes(hasStateDescription("Any")).fetchSemanticsNodes().size >= 3)
    }

    @Test fun likedSongsGoWhereYouSay() = page(sample.dials.copy(chosen = listOf(sample.places[0]))) { model ->
        onNodeWithText("Liked songs on YouTube Music").performClick()
        waitForIdle()
        onAllNodesWithText("Liked songs on YouTube Music").onLast().assertIsOn()
        onNodeWithText("Liked songs on Spotify").assertIsOff().performClick()
        onNodeWithText("Late Night Drive").performClick()
        onAllNodes(hasSetTextAction()).onLast().performTextInput("Finds")
        onNodeWithText("Add").performClick()
        waitForIdle()
        assertEquals(listOf(DigPlace.Kind.LIKED, DigPlace.Kind.LIKED, DigPlace.Kind.PLAYLIST, DigPlace.Kind.NEW), model.state.value.chosen.map { it.kind })
        onNodeWithText("Done").performClick()
        waitForIdle()
        assertEquals("Finds", model.state.value.chosen.last().title)
    }

    @Test fun whatYouKeptCanBePlayedAndSaved() = page(sample.later) { _ ->
        onNodeWithText("Play All").performClick()
        onNodeWithText("Save As Playlist").performClick()
        assertEquals(listOf("play ${titleOf(0)} of 4", "save Around ${sample.seed.title} 4"), asked)
        onNodeWithText("Not found for Late Night Drive").assertExists()
    }

    @Test fun anEndSaysWhatToDoNext() {
        page(sample.later.copy(card = null, ifLiked = null, ifDisliked = null, end = DigEnd.NO_ANSWER)) { model ->
            onNodeWithText("Try Again").performClick()
            assertEquals("retry", model.asked.last())
        }
        page(sample.later.copy(card = null, ifLiked = null, ifDisliked = null, end = DigEnd.NOTHING_LEFT)) { model ->
            onNodeWithText("Another Song").performClick()
            waitForIdle()
            assertEquals(DigStage.PICK, model.state.value.stage)
        }
        page(sample.deck, online = false) { _ -> assertFalse(onAllNodesWithText(titleOf(0)).fetchSemanticsNodes().isNotEmpty()) }
    }

    @Test fun exploreLeadsHere() = AccountEnvironment().use { environment ->
        val explore = ExploreSample()
        val model = StillDig(sample.pick, sample)
        val host = stillHost(CoroutineScope(Dispatchers.Unconfined), asked, previews, model)
        runSkikoComposeUiTest(size = Size(1208f, 900f)) {
            setContent { environment.Content { CompositionLocalProvider(LocalDig provides { asked += "dig from ${it.title}" }) { ExploreScreen(StillExplore(ExploreState(page = explore.page), explore), host, true, PaddingValues()) } } }
            waitForIdle()
            onNodeWithText("Pick A Song").performClick()
            assertEquals(listOf("dig"), asked)
        }
    }
}
