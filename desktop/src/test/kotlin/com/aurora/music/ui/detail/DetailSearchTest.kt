package com.aurora.music.ui.detail

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.backhandler.LocalBackGestureDispatcher
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.data.DetailData
import com.aurora.music.desktop.ui.BackDispatcher
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Song
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.playlist.LocalSongSelecting
import com.aurora.music.ui.playlist.SongSelecting
import com.aurora.music.ui.screens.detail.DetailScreen
import com.aurora.music.viewmodel.DetailUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class DetailSearchTest {
    private fun song(title: String, artist: String, album: String, genre: String = "Rock") = Song(title, title, artist, album, "", 200, genre = genre)
    private val songs = listOf(
        song("Halo", "Beyoncé", "I Am… Sasha Fierce", "Pop"), song("Bohemian Rhapsody", "Queen", "A Night at the Opera"), song("Dancing Queen", "ABBA", "Arrival", "Pop"),
        song("Love of My Life", "Queen", "A Night at the Opera"), song("Smells Like Teen Spirit", "Nirvana", "Nevermind"), song("Jóga", "Björk", "Homogenic", "Electronic"),
    )
    private val selecting = SongSelecting()
    private fun page(songs: List<Song>) = DetailUiState(loading = false, data = DetailData(DetailInfo("Mix", "", "", 0xFFFF2E7E, false, songs.size, "Playlist"), songs))
    private var state by mutableStateOf(page(songs))
    private var open by mutableStateOf(true)
    private var id by mutableStateOf("mix")
    private val back = BackDispatcher()
    private var asked = 0

    private fun playlist(body: SkikoComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        runSkikoComposeUiTest(size = Size(1180f, 1100f)) {
            setContent {
                environment.Content {
                    CompositionLocalProvider(LocalSongSelecting provides selecting, LocalBackGestureDispatcher provides back) {
                        val pages = rememberSaveableStateHolder()
                        if (open) pages.SaveableStateProvider("detail") { DetailScreen(contentPadding = PaddingValues(), state = state, likedIds = emptySet(), currentSongId = "", isPlaying = false, onBack = {}, onPlayAll = { _, _ -> },
                            onShufflePlay = {}, onAddToQueue = {}, onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> }, itemKind = "playlist", isItemLiked = false,
                            onToggleItemLike = {}, downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onDownloadAll = {}, onRemoveDownloads = {},
                            onEditPlaylist = { _, _ -> true }, onDeletePlaylist = {}, onAllTracks = { asked++; songs + song("Later", "Nirvana", "Bleach") }, collectionKey = "playlist:$id") }
                    }
                }
            }
            body()
        }
    }

    private fun SkikoComposeUiTest.search() = onNode(hasSetTextAction())
    private fun SkikoComposeUiTest.genre(name: String) = onNode(isSelectable() and hasText(name))
    private fun SkikoComposeUiTest.listed() = songs.map { it.title }.filter { onAllNodes(hasText(it)).fetchSemanticsNodes().isNotEmpty() }
    private fun SkikoComposeUiTest.expect(typed: String, vararg titles: String) {
        onNode(hasSetTextAction()).performTextReplacement(typed)
        try { waitUntil(timeoutMillis = 20_000) { listed() == titles.toList() } }
        catch (e: Throwable) { throw AssertionError("\"$typed\" lists ${listed()}", e) }
    }

    @Test fun aPlaylistIsSearchedLikeTheLibrary() = playlist {
        onNodeWithContentDescription("Search Tracks").performClick()
        onNode(hasSetTextAction()).assertIsFocused()
        expect("beyonce", "Halo")
        expect("queen bohemian", "Bohemian Rhapsody")
        expect("night opera", "Bohemian Rhapsody", "Love of My Life")
        expect("nirvna", "Smells Like Teen Spirit")
        expect("queen ", "Bohemian Rhapsody", "Dancing Queen", "Love of My Life")
        expect("zzz")
        onNodeWithContentDescription("Clear").performClick()
        waitUntil(timeoutMillis = 20_000) { listed().size == songs.size }
        onNode(hasSetTextAction()).assertIsFocused()
    }

    @Test fun theChosenGenreIsToldAndCombinesWithTheSearch() = playlist {
        val pop = onNode(isSelectable() and hasText("Pop"))
        pop.assertIsNotSelected()
        pop.performClick()
        pop.assertIsSelected()
        onNode(isSelectable() and hasText("All")).assertIsNotSelected()
        assertEquals(listOf("Halo", "Dancing Queen"), listed())
        onNodeWithContentDescription("Search Tracks").performClick()
        expect("queen", "Dancing Queen")
    }

    @Test fun allOfALongPlaylistIsReadBeforeItIsSelected() = playlist {
        selecting.selectAll()
        waitForIdle()
        assertEquals("the page has all of it", 0, asked)
        assertTrue(selecting.coversAll)
        selecting.clear()
        state = state.copy(canLoadMore = true)
        waitForIdle()
        selecting.selectAll()
        waitUntil(timeoutMillis = 20_000) { selecting.fetching == null }
        assertEquals(1, asked)
        assertEquals(7, selecting.picks.size)
        selecting.clear()
        // only what a search leaves is meant
        onNodeWithContentDescription("Search Tracks").performClick()
        expect("queen", "Bohemian Rhapsody", "Dancing Queen", "Love of My Life")
        selecting.selectAll()
        waitForIdle()
        assertEquals(1, asked)
        assertEquals(3, selecting.picks.size)
        assertTrue(selecting.coversAll)
        expect("", *songs.map { it.title }.toTypedArray())
        assertFalse(selecting.coversAll)
    }
}
