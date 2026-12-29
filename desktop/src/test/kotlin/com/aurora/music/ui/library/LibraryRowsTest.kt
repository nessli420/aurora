package com.aurora.music.ui.library

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PageLayout
import com.aurora.music.data.Pin
import com.aurora.music.data.PlaylistFolder
import com.aurora.music.data.PlaylistFolderEntry
import com.aurora.music.data.SmartPlaylist
import com.aurora.music.data.UiPrefs
import com.aurora.music.data.likeWindow
import com.aurora.music.localization.appString
import com.aurora.music.model.Album
import com.aurora.music.model.LibraryFilter
import com.aurora.music.model.LibraryLayout
import com.aurora.music.model.LibrarySort
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.collection.WithMenus
import com.aurora.music.ui.screens.library.FolderEdits
import com.aurora.music.ui.screens.library.LibraryScreen
import com.aurora.music.ui.screens.library.buildRows
import com.aurora.music.viewmodel.LibraryUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
class LibraryRowsTest {
    private var state by mutableStateOf(Samples.library(LibraryFilter.PLAYLISTS))
    private var pins by mutableStateOf(emptyList<Pin>())
    private var page by mutableIntStateOf(PageLayout.CLASSIC)
    private var open by mutableStateOf(true)
    private var direction by mutableStateOf(LayoutDirection.Ltr)
    private val done = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val named = mutableListOf<String>()
    private lateinit var smart: Flow<List<SmartPlaylist>>
    private var visible = emptyList<Song>()

    private fun library(test: ComposeUiTest.() -> Unit) = AccountEnvironment { settingsStore.saveSmartPlaylist(Samples.smart) }.use { environment ->
        smart = environment.container.settingsStore.smartPlaylists
        runSkikoComposeUiTest(size = Size(1180f, 1400f)) {
            setContent {
                val pages = rememberSaveableStateHolder()
                environment.Content(UiPrefs(pageLayout = page)) { WithMenus(done) {
                    if (open) CompositionLocalProvider(LocalLayoutDirection provides direction) { pages.SaveableStateProvider("library") { LibraryScreen(
                        contentPadding = PaddingValues(bottom = 96.dp), state = state, username = "Mara", likedIds = emptySet(), currentSongId = "", isPlaying = false,
                        onFilter = { state = state.copy(filter = it) }, onSort = { state = state.copy(sort = it) }, onToggleLayout = {}, onOpenDrawer = {},
                        onPlayAll = { _, _ -> }, onAddToQueue = {}, onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> },
                        downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onOpenSearch = {}, onCreatePlaylist = { name, _, _ -> named += name; true },
                        onCreateSmart = {}, onImportM3u = {}, onOpenFolders = {},
                        onPlayCollection = { _, _ -> }, onShuffleCollection = { _, _ -> },
                        pins = pins, onVisibleSongs = { visible = it },
                        folderEdits = FolderEdits({ name, _ -> named += name; true }, { id, name -> named += "$id $name"; true }, { true }, { _, _ -> true }),
                    ) } }
                } }
            }
            test()
        }
    }

    // the menu may close with the change or stay with its row, but it never passes to another one
    private fun ComposeUiTest.likeFromMenuAfter(title: String, change: () -> Unit): List<String> {
        done.clear()
        onAllNodesWithText(title).onFirst().performMouseInput { rightClick() }
        val like = appString(R.string.text_like_c7e02c)
        onNodeWithText(like).assertExists()
        runOnIdle { change() }
        waitForIdle()
        onAllNodesWithText(like).fetchSemanticsNodes().firstOrNull()?.let { onNodeWithText(like).performClick() }
        waitForIdle()
        return done.map { it.substringAfterLast(' ') }
    }

    @Test fun anOpenMenuNeverPassesToTheRowThatTakesItsPlace() = library {
        val before = Samples.library(LibraryFilter.PLAYLISTS)
        for (layout in LibraryLayout.entries) {
            runOnIdle { state = before.copy(layouts = mapOf(LibraryFilter.PLAYLISTS to layout)) }
            assertEquals("$layout", listOf("p2"), likeFromMenuAfter("Late Night Drive") { state = state.copy(playlists = state.playlists.drop(1)) })
        }
        for (shape in PageLayout.CLASSIC..PageLayout.COVER) {
            runOnIdle { page = shape; state = before.copy(filter = LibraryFilter.ALL) }
            val heard = likeFromMenuAfter("Late Night Drive") { state = state.copy(playlists = state.playlists.drop(1)) }
            assertEquals("$shape liked $heard", emptyList<String>(), heard - "p2")
            runOnIdle { pins = listOf(Pin("x1", "playlist", "First pin", ""), Pin("x2", "playlist", "Second pin", ""), Pin("x3", "playlist", "Third pin", "")) }
            val pinned = likeFromMenuAfter("Second pin") { pins = pins.drop(1) }
            assertEquals("$shape liked pin $pinned", emptyList<String>(), pinned - "x2")
            runOnIdle { pins = emptyList() }
        }
    }

    @Test fun aMenuOpensAtThePointerAlsoFromRightToLeft() = library {
        fun opens(where: String, title: String) {
            waitForIdle()
            // the middle of a row is in the same place from both sides
            val clicked = onAllNodesWithText(title).onFirst().fetchSemanticsNode().run { positionInWindow.x + size.width * 0.4f }
            onAllNodesWithText(title).onFirst().performMouseInput { rightClick(Offset(width * 0.4f, height / 2f)) }
            waitForIdle()
            val menu = onAllNodes(hasClickAction() and hasAnyAncestor(isPopup())).onFirst().fetchSemanticsNode().boundsInWindow
            // on either side of it, whichever has room
            assertTrue("$where $direction, clicked at $clicked, menu at $menu", minOf(abs(menu.left - clicked), abs(menu.right - clicked)) < 2f)
            onNode(isPopup()).performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            onAllNodes(isPopup()).assertCountEquals(0)
        }
        for (to in LayoutDirection.entries) {
            runOnIdle { direction = to }
            for (layout in LibraryLayout.entries) {
                runOnIdle { page = PageLayout.CLASSIC; state = Samples.library(LibraryFilter.PLAYLISTS, layout) }
                opens("$layout", "Late Night Drive")
            }
            for (shape in PageLayout.CLASSIC..PageLayout.COVER) {
                runOnIdle { page = shape; state = Samples.library(LibraryFilter.ALL) }
                opens("layout $shape", "Late Night Drive")
            }
            runOnIdle { page = PageLayout.CLASSIC; state = Samples.library(LibraryFilter.SONGS) }
            opens("songs", Samples.songs.last().title)
        }
    }

    @Test fun deletingAPlaylistAsksForItByNameFirst() = library {
        val delete = appString(R.string.text_delete_f6fdbe)
        for (answer in listOf(appString(R.string.text_cancel_77dfd2), delete)) {
            onNodeWithText("Late Night Drive").performMouseInput { rightClick() }
            onNodeWithText(appString(R.string.text_delete_playlist_b55b18)).performClick()
            onNodeWithText(appString(R.string.text_delete_137cdc, "Late Night Drive")).assertExists()
            assertEquals(emptyList<String>(), done.toList())
            // the question keeps its playlist when the list moves behind it
            runOnIdle { state = state.copy(playlists = state.playlists.reversed()) }
            onNodeWithText(answer).performClick()
        }
        // without a server the deletion fails, which says that it was asked for
        waitUntil(timeoutMillis = 10_000) { done.isNotEmpty() }
        assertEquals(listOf(appString(R.string.playlist_delete_failed)), done.toList())
        onNodeWithText("Heavy rotation").performMouseInput { rightClick() }
        onNodeWithText(delete).performClick()
        onNodeWithText(appString(R.string.text_delete_137cdc, "Heavy rotation")).assertExists()
        onNodeWithText(delete).performClick()
        waitUntil(timeoutMillis = 10_000) { runBlocking { smart.first() }.isEmpty() }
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

    private fun ComposeUiTest.scrollTo(index: Int) {
        onAllNodes(hasScrollToIndexAction()).onLast().performScrollToIndex(index)
        waitForIdle()
    }

    @Test fun theListIsWhereItWasAfterAFolderOrAnotherTab() = library {
        val lists = List(120) { Playlist("l$it", "List ${it + 100}", "", "", 3) }
        val folder = PlaylistFolder("f1", "Road trips", lists.take(20).map { PlaylistFolderEntry.Item(it.id) })
        for (layout in LibraryLayout.entries) {
            runOnIdle {
                state = Samples.library(LibraryFilter.PLAYLISTS, layout, LibrarySort.ALPHABETICAL).copy(playlists = lists,
                    playlistFolders = PlaylistFolder("", "", listOf(PlaylistFolderEntry.Folder(folder)) + lists.drop(20).map { PlaylistFolderEntry.Item(it.id) }))
            }
            waitForIdle()
            onNodeWithText("Road trips").assertDoesNotExist()
            scrollTo(102)
            onNodeWithText("Road trips").assertIsDisplayed().performClick()
            onNodeWithText("List 100").assertIsDisplayed()
            // a page over the library on a narrow window takes it off the screen
            runOnIdle { open = false }
            waitForIdle()
            runOnIdle { open = true }
            waitForIdle()
            onNodeWithText("List 100").assertIsDisplayed()
            onNodeWithContentDescription(appString(R.string.text_back_b52b36)).performClick()
            waitForIdle()
            onNodeWithText("Road trips").assertIsDisplayed()
            for (other in listOf(LibraryFilter.ALBUMS, LibraryFilter.ALL)) {
                runOnIdle { state = state.copy(filter = other) }
                waitForIdle()
                runOnIdle { state = state.copy(filter = LibraryFilter.PLAYLISTS) }
                waitForIdle()
                onNodeWithText("Road trips").assertIsDisplayed()
            }
            // another order is another list
            runOnIdle { state = state.copy(sort = LibrarySort.RECENT) }
            waitForIdle()
            onNodeWithText(appString(R.string.text_liked_songs_58c3a9)).assertIsDisplayed()
        }
    }

    @Test fun theAlphabetStripPassesOverLikedSongs() = library {
        val lists = List(60) { Playlist("b$it", "Bach ${it + 100}", "", "", 3) } + Playlist("l", "Lounge", "", "", 3) + List(60) { Playlist("z$it", "Zen ${it + 100}", "", "", 3) }
        runOnIdle { state = Samples.library(LibraryFilter.PLAYLISTS, LibraryLayout.LIST, LibrarySort.ALPHABETICAL).copy(playlists = lists) }
        waitForIdle()
        onNodeWithText("Lounge").assertDoesNotExist()
        onNodeWithText("L").performClick()
        waitForIdle()
        onNodeWithText("Lounge").assertIsDisplayed()
        onNodeWithText("Bach 159").assertDoesNotExist()
    }

    @Test fun theSongsAreWhereTheyWereAfterAnotherTab() = library {
        val songs = List(400) { Samples.songs[0].copy(id = "n$it", title = "Song ${it + 100}", dateAddedSec = 1_000L - it) }
        runOnIdle { state = Samples.library(LibraryFilter.SONGS).copy(songs = songs) }
        waitForIdle()
        scrollTo(210)
        onNodeWithText("Song 310").assertIsDisplayed()
        runOnIdle { state = state.copy(filter = LibraryFilter.ARTISTS) }
        waitForIdle()
        runOnIdle { state = state.copy(filter = LibraryFilter.SONGS) }
        waitForIdle()
        onNodeWithText("Song 310").assertIsDisplayed()
        runOnIdle { state = state.copy(sort = LibrarySort.ALPHABETICAL) }
        waitForIdle()
        onNodeWithText("Song 100").assertIsDisplayed()
    }

    private fun ComposeUiTest.typed(text: String) {
        val field = onNode(hasSetTextAction() and isFocused())
        if (text.isNotEmpty()) field.performTextInput(text)
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    @Test fun aNameIsTypedAndConfirmedWithoutTheMouse() = library {
        val label = appString(R.string.text_playlist_name_544f75)
        onNodeWithContentDescription(appString(R.string.text_create_playlist_62c988)).performClick()
        typed("")
        onNodeWithText(label).assertExists()
        typed("Night bus")
        onNodeWithText(label).assertDoesNotExist()
        assertEquals(listOf("Night bus"), named)

        runOnIdle { state = state.copy(playlistFolders = PlaylistFolder("", "", listOf(PlaylistFolderEntry.Folder(PlaylistFolder("f1", "Road trips"))))) }
        onNodeWithText("Road trips").performMouseInput { rightClick() }
        onNodeWithText(appString(R.string.playlist_folder_rename)).performClick()
        typed("")
        assertEquals(listOf("Night bus"), named)
        // the keyboard goes on behind the name
        typed(" 2")
        assertEquals(listOf("Night bus", "f1 Road trips 2"), named)
    }

    @Test fun sortingByCreatorGoesByNameWhereThereIsNone() {
        val library = Samples.library(LibraryFilter.PLAYLISTS).copy(smartPlaylists = emptyList(),
            playlists = listOf(Playlist("a", "Zen", "", "", 10), Playlist("b", "bach", "", "", 100), Playlist("c", "Lounge", "", "", 2)),
            albums = listOf(Album("1", "Tidal", "Coastlines", "", 2021, 13), Album("2", "Ebb", "coastlines", "", 2019, 4), Album("3", "Lightyears", "Aerial", "", 2024, 12)))
        fun titles(tab: LibraryFilter) = buildRows(library, tab, LibrarySort.CREATOR, emptyList()).map { it.title }
        assertEquals(listOf("bach", "Lounge", "Zen"), titles(LibraryFilter.PLAYLISTS).drop(1))
        assertEquals(listOf("Lightyears", "Ebb", "Tidal"), titles(LibraryFilter.ALBUMS))
        assertEquals(library.artists.map { it.name }.sorted(), titles(LibraryFilter.ARTISTS))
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
        for (shape in PageLayout.CLASSIC..PageLayout.COVER) {
            runOnIdle { page = shape; state = twice.copy(filter = LibraryFilter.ALL) }
            waitForIdle()
        }
    }
}
