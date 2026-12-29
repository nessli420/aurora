package com.aurora.music.ui.search

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.data.PageLayout
import com.aurora.music.data.SearchResults
import com.aurora.music.data.UiPrefs
import com.aurora.music.model.Song
import com.aurora.music.search.SearchFilters
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.home.Sample
import com.aurora.music.ui.playlist.LocalSongSelecting
import com.aurora.music.ui.playlist.SongSelecting
import com.aurora.music.ui.screens.search.SearchScreen
import com.aurora.music.viewmodel.SearchUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class SearchPageTest {
    private val layouts = listOf(PageLayout.CLASSIC, PageLayout.SPOTLIGHT, PageLayout.CONSOLE, PageLayout.DRIFT, PageLayout.COVER)
    private val events = mutableListOf<String>()
    private val selecting = SongSelecting()
    private var state by mutableStateOf(SearchUiState())
    private var recents by mutableStateOf(emptyList<String>())
    private var open by mutableStateOf(true)
    private var calls by mutableStateOf(0)

    private fun songs(name: String, count: Int = 60) = List(count) { Song("$name$it", "$name number $it", "Lunar Tide", "Nocturne", "", 200) }
    private fun found(query: String, songs: List<Song> = Sample.songs, albums: Int = 0, artists: Int = 0) =
        SearchUiState(query = query, results = SearchResults(songs, Sample.albums.take(albums), Sample.artists.take(artists)), resultsFor = query)

    @Composable
    private fun Page() = SearchScreen(
        contentPadding = PaddingValues(), state = state, likedIds = emptySet(), currentSongId = "", isPlaying = false,
        // what the app does with it: an empty field has no results
        onQuery = { events += "query:$it"; state = if (it.isEmpty()) SearchUiState() else state.copy(query = it) },
        onPlayAll = { songs, index -> events += "play:${songs[index].id}" }, onAddToQueue = {}, onPlayNext = {}, onToggleLike = {},
        onOpenDetail = { kind, id -> events += "$kind:$id" }, downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {},
        recentSearches = recents, onRecentClick = { events += "recent:$it"; state = found(it) }, onRemoveRecent = { recents = recents - it },
        onClearRecents = { recents = emptyList() }, onCommitSearch = { events += "commit" }, onRetry = { events += "retry" }, onFilters = { events += "filters:${it.with("")}" },
        calls = calls,
    )

    private fun page(layout: Int = PageLayout.CLASSIC, width: Float = 1208f, height: Float = 820f, body: SkikoComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        events.clear()
        runSkikoComposeUiTest(size = Size(width, height)) {
            setContent {
                environment.Content(UiPrefs(pageLayout = layout, searchStyle = layout, songListStyle = layout)) {
                    CompositionLocalProvider(LocalSongSelecting provides selecting) {
                        val places = rememberSaveableStateHolder()
                        if (open) places.SaveableStateProvider("search") { Page() }
                    }
                }
            }
            body()
        }
        selecting.clear()
    }

    private fun drained() = events.toList().also { events.clear() }
    private fun SkikoComposeUiTest.field() = onNode(hasSetTextAction())
    private fun SkikoComposeUiTest.tab(label: String) = onNode(isSelectable() and hasText(label))
    private fun SkikoComposeUiTest.clear() = onNodeWithContentDescription("Clear").performClick()

    // letters go to whatever has the keyboard, each with the awt event a text field takes them from
    private fun SkikoComposeUiTest.type(text: String) = text.forEach { char ->
        val typed = java.awt.event.KeyEvent(javax.swing.JLabel(), java.awt.event.KeyEvent.KEY_TYPED, 0, 0, java.awt.event.KeyEvent.VK_UNDEFINED, char)
        onRoot().performKeyPress(KeyEvent(Key.Unknown, KeyEventType.Unknown, codePoint = char.code, nativeEvent = typed))
        waitForIdle()
    }

    private fun SkikoComposeUiTest.press(key: Key) {
        onRoot().performKeyPress(KeyEvent(key, KeyEventType.KeyDown))
        onRoot().performKeyPress(KeyEvent(key, KeyEventType.KeyUp))
        waitForIdle()
    }

    // rows in the list; the card of the best match stays where it is
    private fun SkikoComposeUiTest.listed(name: String) =
        (0 until 60).filter { onAllNodes(hasText("$name number $it") and hasAnyAncestor(hasScrollToIndexAction())).fetchSemanticsNodes().isNotEmpty() }

    @Test fun typingGoesOnAtTheEndOfWhatIsThere() = layouts.forEach { layout ->
        state = found("queen")
        page(layout) {
            type("s")
            assertEquals(listOf("query:queens"), drained())
        }
    }

    @Test fun theFieldKeepsTheKeyboardAfterClearingAndAfterRecentSearches() = layouts.forEach { layout ->
        state = found("queen")
        recents = listOf("abba", "blondie", "cher")
        page(layout) {
            clear()
            type("a")
            assertEquals(listOf("query:", "query:a"), drained())
            clear()
            drained()
            onNodeWithText("abba").performClick()
            type("s")
            assertEquals(listOf("recent:abba", "query:abbas"), drained())
            clear()
            onAllNodes(hasContentDescription("Remove"))[0].performClick()
            assertEquals(listOf("blondie", "cher"), recents)
            field().assertIsFocused()
            onNodeWithText("Clear").performClick()
            assertTrue(recents.isEmpty())
            field().assertIsFocused()
        }
    }

    @Test fun theShortcutBringsTheKeyboardBackToTypeOverTheLastSearch() = layouts.forEach { layout ->
        state = found("queen")
        page(layout) {
            press(Key.DirectionDown)
            field().assertIsNotFocused()
            calls++
            waitForIdle()
            field().assertIsFocused()
            type("a")
            assertEquals(listOf("query:a"), drained())
        }
    }

    @Test fun newResultsStartAtTheTopAndTheSameOnesKeepTheirPlace() = layouts.forEach { layout ->
        state = found("a", songs("First"))
        page(layout) {
            fun list(name: String) = onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("$name number", substring = true)))
            tab("Songs").performClick()
            list("First").performScrollToIndex(40)
            assertFalse(0 in listed("First"))
            // more of the same search came in
            state = found("a", songs("First") + songs("Late", 5))
            waitForIdle()
            assertFalse("the place is kept", 0 in listed("First"))
            // an album was opened and closed again
            open = false
            waitForIdle()
            open = true
            waitForIdle()
            assertFalse("the place is kept on the way back", 0 in listed("First"))
            state = found("b", songs("Second"))
            waitForIdle()
            assertTrue("$layout", 0 in listed("Second"))
        }
    }

    @Test fun aTabStaysWhileTheSearchIsRefined() = layouts.forEach { layout ->
        state = found("a", albums = 4, artists = 3)
        page(layout) {
            tab("Albums").performClick()
            tab("Albums").assertIsSelected()
            state = found("ab", albums = 2, artists = 3)
            tab("Albums").assertIsSelected()
            tab("All").assertIsNotSelected()
            // nothing to show there, so all of it
            state = found("abc", artists = 3)
            tab("All").assertIsSelected()
            state = SearchUiState()
            waitForIdle()
            state = found("d", albums = 4)
            tab("All").assertIsSelected()
        }
    }

    @Test fun selectingAllTakesWhatTheTabLists() {
        for (layout in layouts) for (width in listOf(1208f, 700f)) {
            state = found("night", songs("Listed"), albums = 4, artists = 3)
            // high enough for every row to be there
            page(layout, width, 1400f) {
                fun all(): List<String> { waitForIdle(); selecting.clear(); selecting.selectAll(); waitForIdle(); return selecting.songs.map { it.title } }
                assertEquals("$layout at $width", listed("Listed").map { "Listed number $it" }, all())
                assertTrue(selecting.coversAll)
                // the compact console says how many there are on its tabs
                onNode(isSelectable() and hasText("Albums", substring = true)).performClick()
                assertTrue("$layout at $width", all().isEmpty())
                onNode(isSelectable() and hasText("Songs", substring = true)).performClick()
                assertEquals(60, all().size)
            }
        }
    }

    @Test fun theBestSongIsPickedLikeItsRowWhilePicking() = layouts.forEach { layout ->
        state = found("Midnight Bloom")
        page(layout) {
            val card = onNode(if (layout == PageLayout.DRIFT) SemanticsMatcher("a cover that opens it") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Midnight Bloom" }
                else hasClickAction() and hasText("Midnight Bloom") and hasText("Song", substring = true, ignoreCase = true))
            card.performClick()
            assertEquals(listOf("commit", "play:s1"), drained())
            selecting.selectAll()
            waitForIdle()
            assertTrue(selecting.songs.any { it.id == "s1" })
            card.performClick()
            assertEquals("$layout", emptyList<String>(), drained())
            assertFalse(selecting.songs.any { it.id == "s1" })
            assertTrue(selecting.active)
            card.performClick()
            assertTrue(selecting.songs.any { it.id == "s1" })
        }
    }

    @Test fun aFailedSearchCanBeTriedAgain() = layouts.forEach { layout ->
        state = SearchUiState(query = "queen", error = "Could not search this source.")
        page(layout) {
            onNodeWithText("Try Again").performClick()
            assertEquals(listOf("retry"), drained())
            field().performClick()
            press(Key.Enter)
            assertEquals(listOf("commit", "retry"), drained())
            state = found("queen")
            press(Key.Enter)
            assertEquals(listOf("commit"), drained())
        }
    }

    @Test fun anEmptyPageNamesTheFiltersAndClearsThem() = layouts.forEach { layout ->
        state = SearchUiState(query = "queen", filters = SearchFilters(1970..1979, 180..300, lyrics = true))
        page(layout) {
            onNodeWithText("Filters: 1970–1979 · 3:00–5:00 · Lyrics", substring = true).assertIsDisplayed()
            onNode(hasStateDescription("On")).assertIsDisplayed()
            onNodeWithText("Clear Filters").performClick()
            assertEquals(listOf("filters:"), drained())
            state = SearchUiState(query = "queen")
            onNodeWithText("Clear Filters").assertDoesNotExist()
            onNode(hasStateDescription("Off")).assertIsDisplayed()
        }
    }

    @Test fun aRangeThatWasTypedShowsOnItsChip() {
        state = found("queen").copy(filters = SearchFilters(1994..1994, 180..270))
        page {
            onNode(isSelectable() and hasText("1994")).assertIsSelected()
            onNode(isSelectable() and hasText("3:00-4:30")).assertIsSelected()
        }
    }

    @Test fun theArrowKeysGoFromTheFieldIntoTheResults() = layouts.forEach { layout ->
        state = found("night", artists = 3)
        page(layout) {
            press(Key.DirectionDown)
            press(Key.Enter)
            assertEquals("$layout", listOf("commit", "play:s1"), drained())
            press(Key.DirectionDown)
            press(Key.Enter)
            assertEquals("$layout", listOf("commit", "play:s2"), drained())
            press(Key.DirectionUp)
            press(Key.Enter)
            assertEquals("$layout", listOf("commit", "play:s1"), drained())
        }
    }
}
