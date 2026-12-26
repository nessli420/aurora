package com.aurora.music.ui.explore

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.explore.Explore
import com.aurora.music.explore.ExploreBasis
import com.aurora.music.explore.ExploreState
import com.aurora.music.explore.Reach
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.explore.ExploreScreen
import com.aurora.music.ui.screens.explore.ExploreShelvesScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ExploreScreenTest {
    private val sample = ExploreSample()
    private val asked = mutableListOf<String>()
    private val previews = HeardPreviews()

    private fun page(state: ExploreState = ExploreState(page = sample.page), online: Boolean = true, block: SkikoComposeUiTest.(StillExplore) -> Unit) = AccountEnvironment().use { environment ->
        val model = StillExplore(state, sample)
        val host = stillHost(CoroutineScope(Dispatchers.Unconfined), asked, previews)
        runSkikoComposeUiTest(size = Size(1208f, 900f)) {
            setContent { environment.Content { ExploreScreen(model, host, online, PaddingValues()) } }
            waitForIdle()
            block(model)
        }
    }

    private fun SkikoComposeUiTest.scrollTo(text: String) = onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text))

    @Test fun anArtistOnTheMapOpensBesideItAndCanBeSentAway() = page { model ->
        // whoever is closest without being played yet is open at first
        onNodeWithContentDescription("Wren Holloway").assertIsSelected()
        onNodeWithText("Next to Lunar Tide and Mara Quinn").assertIsDisplayed()
        onNodeWithContentDescription("Glacier").performClick()
        onNodeWithText("Next to Lunar Tide and Nightjar").assertIsDisplayed()
        onNodeWithText("Moraine").performClick()
        assertEquals(listOf("play Moraine of 2"), asked)
        onNodeWithContentDescription("Not For Me").performClick()
        assertEquals(setOf(Explore.artistMark(sample.map[7])), model.state.value.dismissed)
        assertTrue(onAllNodesWithContentDescription("Glacier").fetchSemanticsNodes().isEmpty())
        onNodeWithText("Undo").performClick()
        assertTrue(model.state.value.dismissed.isEmpty())
        onNodeWithContentDescription("Glacier").assertIsSelected()
    }

    @Test fun theReachDecidesWhoIsOnTheMap() = page { model ->
        assertTrue(onAllNodesWithContentDescription("Tidewrack").fetchSemanticsNodes().isEmpty())
        onNodeWithText("Far Out").performClick()
        waitForIdle()
        assertEquals(Reach.FAR, model.state.value.reach)
        assertTrue(onAllNodesWithContentDescription("Tidewrack").fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun aSongIsHeardPlayedAndSentAwayFromItsRow() = page { model ->
        scrollTo("First Listens")
        onAllNodesWithContentDescription("Play Preview").onFirst().performClick()
        assertEquals(1, previews.played.size)
        val first = sample.page.listens(Reach.FURTHER).first().song
        onAllNodesWithText(first.title).onFirst().performClick()
        assertEquals("play ${first.title}", asked.single().substringBefore(" of"))
        // the song itself takes over from the part that was playing
        onAllNodesWithContentDescription("Stop Preview").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
        model.dismiss(Explore.songMark(first))
        waitForIdle()
        onNodeWithText("${first.title} won't show up here again.").assertExists()
        onNodeWithText("Undo").performClick()
        assertTrue(model.state.value.dismissed.isEmpty())
    }

    @Test fun aTrailIsPlayedAndKept() = page {
        scrollTo("Lunar Tide to Abyssal")
        onAllNodesWithText("Save As Playlist").onFirst().performClick()
        assertEquals(listOf("save Lunar Tide to Abyssal 5"), asked)
    }

    @Test fun anAlbumGoesOnWhereYouStopped() = page {
        scrollTo("3 of 11 songs played")
        onAllNodesWithContentDescription("Play The Rest").onFirst().performClick()
        assertEquals(listOf("play Nocturne, part 1 of 8"), asked)
    }

    @Test fun withNothingPlayedTheSourcesSpeakForThemselves() = page(ExploreState(page = sample.page.copy(basis = ExploreBasis.NOTHING, map = emptyList(), listens = emptyList(), trails = emptyList(),
        started = emptyList(), releases = emptyList(), waiting = emptyList(), genres = emptyList()))) {
        onNodeWithText("Your map starts with the first songs you play").assertIsDisplayed()
        scrollTo("Top songs")
        onNodeWithText("Top songs").assertIsDisplayed()
    }

    @Test fun aSourceThatSaysNothingIsNamed() = page(ExploreState(page = sample.page.copy(sources = sample.sources.map { if (it.key == "spotify") it.copy(answered = false) else it }))) {
        onNodeWithText("No answer from Spotify. The rest of the page goes on without it.").assertIsDisplayed()
    }

    @Test fun aFailedPageIsAskedForAgain() = page(ExploreState(failed = true)) { model ->
        onNodeWithText("Try Again").performClick()
        assertEquals(1, model.refreshed)
    }

    @Test fun offlineNothingIsAsked() = page(ExploreState(), online = false) { model ->
        onNodeWithText("You're offline. Explore comes back with your connection.").assertIsDisplayed()
        assertEquals(0, model.opened)
    }

    @Test fun goingBackToThePageFindsItAsItWas() = AccountEnvironment().use { environment ->
        val model = StillExplore(ExploreState(page = sample.page), sample)
        val host = stillHost(CoroutineScope(Dispatchers.Unconfined), asked, previews)
        var open by mutableStateOf(true)
        runSkikoComposeUiTest(size = Size(1208f, 500f)) {
            setContent {
                environment.Content {
                    // what the navigation keeps of a page behind another one
                    val places = rememberSaveableStateHolder()
                    if (open) places.SaveableStateProvider("explore") { ExploreScreen(model, host, true, PaddingValues()) }
                }
            }
            onNodeWithContentDescription("Glacier").performClick()
            scrollTo("Genres Around You")
            runOnIdle { open = false }
            waitForIdle()
            runOnIdle { open = true }
            waitForIdle()
            onNodeWithText("Genres Around You").assertIsDisplayed()
            onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasContentDescription("Glacier"))
            onNodeWithContentDescription("Glacier").assertIsSelected()
        }
    }

    @Test fun aGenreShowsWhatIsYoursBeforeWhatTheSourcesHave() = AccountEnvironment().use { environment ->
        val host = stillHost(CoroutineScope(Dispatchers.Unconfined), asked, previews)
        runSkikoComposeUiTest(size = Size(1208f, 900f)) {
            setContent { environment.Content { ExploreShelvesScreen(StillExplore(ExploreState(page = sample.page), sample), host, "Dream pop", "", PaddingValues(), onBack = { asked += "back" }) } }
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Picked For You").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(sample.genre.yours[1].title).performClick()
            assertEquals(listOf("play ${sample.genre.yours[1].title} of 7"), asked)
            onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("In your library"))
            onNodeWithText("In your library").assertIsDisplayed()
        }
    }
}
