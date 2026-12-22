package com.aurora.music.ui.library

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PageLayout
import com.aurora.music.data.Pin
import com.aurora.music.data.UiPrefs
import com.aurora.music.data.likeWindow
import com.aurora.music.localization.appString
import com.aurora.music.model.LibraryFilter
import com.aurora.music.model.LibraryLayout
import com.aurora.music.model.LibrarySort
import com.aurora.music.model.Song
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.library.LibraryScreen
import com.aurora.music.viewmodel.LibraryUiState
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class LibraryRowsTest {
    private var state by mutableStateOf(Samples.library(LibraryFilter.PLAYLISTS))
    private var pins by mutableStateOf(emptyList<Pin>())
    private var page by mutableIntStateOf(PageLayout.CLASSIC)
    private val played = mutableListOf<String>()
    private val deleted = mutableListOf<String>()
    private var visible = emptyList<Song>()

    private fun library(test: ComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        runSkikoComposeUiTest(size = Size(1180f, 1400f)) {
            setContent {
                environment.Content(UiPrefs(pageLayout = page)) {
                    LibraryScreen(
                        contentPadding = PaddingValues(bottom = 96.dp), state = state, username = "Mara", likedIds = emptySet(), currentSongId = "", isPlaying = false,
                        onFilter = { state = state.copy(filter = it) }, onSort = { state = state.copy(sort = it) }, onToggleLayout = {}, onOpenDrawer = {},
                        onPlayAll = { _, _ -> }, onAddToQueue = {}, onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> },
                        downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onOpenSearch = {}, onCreatePlaylist = { _, _, _ -> true },
                        onCreateSmart = {}, onEditSmart = {}, onDeleteSmart = { deleted += "smart $it" }, onImportM3u = {}, onExportPlaylist = { _, _, _ -> }, onOpenFolders = {},
                        onPlayCollection = { id, _ -> played += id }, onShuffleCollection = { _, _ -> }, onQueueCollection = { _, _ -> },
                        onToggleLikeKind = { _, _ -> }, onDeletePlaylist = { deleted += it }, pins = pins, onVisibleSongs = { visible = it },
                    )
                }
            }
            test()
        }
    }

    // the menu may close with the change or stay with its row, but it never passes to another one
    private fun ComposeUiTest.playFromMenuAfter(title: String, change: () -> Unit): List<String> {
        played.clear()
        onAllNodesWithText(title).onFirst().performMouseInput { rightClick() }
        val play = appString(R.string.text_play_5d12bd)
        onNodeWithText(play).assertExists()
        runOnIdle { change() }
        waitForIdle()
        onAllNodesWithText(play).fetchSemanticsNodes().firstOrNull()?.let { onNodeWithText(play).performClick() }
        waitForIdle()
        return played.toList()
    }

    @Test fun anOpenMenuNeverPassesToTheRowThatTakesItsPlace() = library {
        val before = Samples.library(LibraryFilter.PLAYLISTS)
        for (layout in LibraryLayout.entries) {
            runOnIdle { state = before.copy(layouts = mapOf(LibraryFilter.PLAYLISTS to layout)) }
            assertEquals("$layout", listOf("p2"), playFromMenuAfter("Late Night Drive") { state = state.copy(playlists = state.playlists.drop(1)) })
        }
        for (shape in PageLayout.CLASSIC..PageLayout.DRIFT) {
            runOnIdle { page = shape; state = before.copy(filter = LibraryFilter.ALL) }
            val heard = playFromMenuAfter("Late Night Drive") { state = state.copy(playlists = state.playlists.drop(1)) }
            assertEquals("$shape played $heard", emptyList<String>(), heard - "p2")
            runOnIdle { pins = listOf(Pin("x1", "playlist", "First pin", ""), Pin("x2", "playlist", "Second pin", ""), Pin("x3", "playlist", "Third pin", "")) }
            val pinned = playFromMenuAfter("Second pin") { pins = pins.drop(1) }
            assertEquals("$shape played pin $pinned", emptyList<String>(), pinned - "x2")
            runOnIdle { pins = emptyList() }
        }
    }

    @Test fun deletingAPlaylistAsksForItByNameFirst() = library {
        val delete = appString(R.string.text_delete_f6fdbe)
        for (answer in listOf(appString(R.string.text_cancel_77dfd2), delete)) {
            onNodeWithText("Late Night Drive").performMouseInput { rightClick() }
            onNodeWithText(appString(R.string.text_delete_playlist_b55b18)).performClick()
            onNodeWithText(appString(R.string.text_delete_137cdc, "Late Night Drive")).assertExists()
            assertEquals(emptyList<String>(), deleted)
            // the question keeps its playlist when the list moves behind it
            runOnIdle { state = state.copy(playlists = state.playlists.reversed()) }
            onNodeWithText(answer).performClick()
        }
        waitForIdle()
        assertEquals(listOf("p2"), deleted)
        onNodeWithText("Heavy rotation").performMouseInput { rightClick() }
        onNodeWithText(delete).performClick()
        onNodeWithText(appString(R.string.text_delete_137cdc, "Heavy rotation")).assertExists()
        assertEquals(listOf("p2"), deleted)
        onNodeWithText(delete).performClick()
        waitForIdle()
        assertEquals(listOf("p2", "smart smart-1"), deleted)
    }

    @Test fun theSongsNearTheScreenAreAskedAboutForLikesFromOtherAccounts() = library {
        val songs = List(400) { Samples.songs[0].copy(id = "n$it", title = "Song $it") }
        runOnIdle { state = Samples.library(LibraryFilter.SONGS).copy(songs = songs) }
        waitForIdle()
        assertEquals(likeWindow(songs, 0), visible)
        onAllNodes(hasScrollToIndexAction()).onLast().performScrollToIndex(210)
        waitForIdle()
        assertEquals(likeWindow(songs, 4), visible)
        runOnIdle { state = Samples.library(LibraryFilter.DOWNLOADED) }
        waitForIdle()
        assertEquals(state.downloads.songs, visible)
    }

    @Test fun anEntryListedTwiceIsShownOnce() = library {
        val twice = Samples.library(LibraryFilter.PLAYLISTS).let {
            it.copy(playlists = it.playlists + it.playlists.first(), albums = it.albums + it.albums.first(), artists = it.artists + it.artists.first())
        }
        for ((tab, title) in listOf(LibraryFilter.PLAYLISTS to "Daily Mix 1", LibraryFilter.ALBUMS to "Nocturne", LibraryFilter.ARTISTS to "Lunar Tide")) {
            for (layout in LibraryLayout.entries) {
                runOnIdle { state = twice.copy(filter = tab, sort = LibrarySort.ALPHABETICAL, layouts = mapOf(tab to layout)) }
                waitForIdle()
                onAllNodesWithText(title).assertCountEquals(1)
            }
        }
        for (shape in PageLayout.CLASSIC..PageLayout.DRIFT) {
            runOnIdle { page = shape; state = twice.copy(filter = LibraryFilter.ALL) }
            waitForIdle()
        }
    }
}
