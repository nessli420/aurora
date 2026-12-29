package com.aurora.music.ui.explore

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import com.aurora.music.explore.DigList
import com.aurora.music.explore.RelatedPage
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.components.FeedSection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class RelatedListTest {
    private val sample = DigSample()
    private val songs = sample.cards.map { it.song }
    private val asked = mutableListOf<String>()

    private fun pane(model: StillRelated = StillRelated(sample), sheet: Boolean = false, list: DigList? = null, block: SkikoComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        val host = stillHost(CoroutineScope(Dispatchers.Unconfined), asked).over({ asked += "leave"; it() }) { section, open -> FeedSection(section, 0.dp, open) { _, _ -> } }
        runSkikoComposeUiTest(size = Size(520f, 900f)) {
            setContent {
                environment.Content {
                    CompositionLocalProvider(LocalDig provides { asked += "dig ${it.title}" }, LocalRelated provides { asked += "related ${it.title}" }, LocalDigList provides { asked += "dig list ${it.title}" }) {
                        if (list != null) RelatedSheet(model, host, list, 16.dp) { asked += "closed" }
                        else if (sheet) RelatedSheet(model, host, sample.seed, 16.dp) { asked += "closed" } else RelatedPane(model, host, sample.seed)
                    }
                }
            }
            waitForIdle()
            block()
        }
    }

    @Test fun aSongPlaysWithTheRestOfTheListBehindIt() = pane {
        onNodeWithText(songs[1].title).performClick()
        onNodeWithText("Play All").performClick()
        assertEquals(listOf("play ${songs[1].title} of ${songs.size}", "play ${songs[0].title} of ${songs.size}"), asked)
    }

    @Test fun theSongItselfCanBeDugFrom() = pane {
        onNodeWithText("Dig From This Song").performClick()
        assertEquals(listOf("dig ${sample.seed.title}"), asked)
    }

    @Test fun aSongInTheListLeadsToItsOwn() = pane {
        onAllNodesWithContentDescription("More").onFirst().performClick()
        waitForIdle()
        onNodeWithText("Related").performClick()
        assertEquals(listOf("related ${songs[0].title}"), asked)
    }

    @Test fun anArtistOpensOnceThePlayerIsOutOfTheWay() = pane {
        onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Similar Artists"))
        waitForIdle()
        onAllNodesWithText(songs[0].artist).onFirst().performClick()
        assertEquals("leave", asked.first())
        assertEquals(2, asked.size)
    }

    @Test fun nothingRelatedSaysSo() {
        pane(StillRelated(RelatedPage(waiting = false))) {
            onAllNodesWithText("Play All").assertCountEquals(0)
            onNodeWithText("Dig From This Song").assertIsDisplayed()
            onNodeWithText("None of your sources", substring = true).assertExists()
        }
        pane(StillRelated(RelatedPage())) { onAllNodesWithText("None of your sources", substring = true).assertCountEquals(0) }
    }

    @Test fun aListHasASheetOfItsOwn() {
        val list = DigList("playlist", "p1", "Late Night Drive")
        pane(list = list) {
            onNodeWithText("Explore").assertIsDisplayed()
            onNodeWithText("Late Night Drive").assertIsDisplayed()
            onNodeWithText(songs[0].title).performClick()
            onNodeWithText("Dig Deeper").performClick()
            assertEquals(listOf("play ${songs[0].title} of ${songs.size}", "dig list Late Night Drive"), asked)
        }
        pane(StillRelated(RelatedPage(waiting = false)), list = list) { onNodeWithText("like these songs", substring = true).assertExists() }
        pane(StillRelated(RelatedPage(waiting = false, unread = true)), list = list) { onNodeWithText("read these songs", substring = true).assertExists() }
    }

    @Test fun theSheetSaysWhichSongItIsAbout() = pane(sheet = true) {
        onNodeWithText(sample.seed.title + " · " + sample.seed.artist).assertIsDisplayed()
        onNodeWithText(songs[0].title).assertIsDisplayed()
    }
}
