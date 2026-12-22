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
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PageLayout
import com.aurora.music.data.Pin
import com.aurora.music.data.UiPrefs
import com.aurora.music.localization.appString
import com.aurora.music.model.LibraryFilter
import com.aurora.music.model.LibraryLayout
import com.aurora.music.model.LibrarySort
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

    private fun library(test: ComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        runSkikoComposeUiTest(size = Size(1180f, 1400f)) {
            setContent {
                environment.Content(UiPrefs(pageLayout = page)) {
                    LibraryScreen(
                        contentPadding = PaddingValues(bottom = 96.dp), state = state, username = "Mara", likedIds = emptySet(), currentSongId = "", isPlaying = false,
                        onFilter = { state = state.copy(filter = it) }, onSort = { state = state.copy(sort = it) }, onToggleLayout = {}, onOpenDrawer = {},
                        onPlayAll = { _, _ -> }, onAddToQueue = {}, onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> },
                        downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onOpenSearch = {}, onCreatePlaylist = { _, _, _ -> true },
                        onCreateSmart = {}, onEditSmart = {}, onDeleteSmart = {}, onImportM3u = {}, onExportPlaylist = { _, _, _ -> }, onOpenFolders = {},
                        onPlayCollection = { id, _ -> played += id }, onShuffleCollection = { _, _ -> }, onQueueCollection = { _, _ -> },
                        onToggleLikeKind = { _, _ -> }, onDeletePlaylist = {}, pins = pins,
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
