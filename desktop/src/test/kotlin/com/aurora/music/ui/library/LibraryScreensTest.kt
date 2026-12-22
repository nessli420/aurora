package com.aurora.music.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import com.aurora.music.data.FolderContent
import com.aurora.music.data.FolderNode
import com.aurora.music.data.PageLayout
import com.aurora.music.data.Pin
import com.aurora.music.data.TrackSort
import com.aurora.music.data.TrackSortOrder
import com.aurora.music.data.UiPrefs
import com.aurora.music.localization.AppStrings
import com.aurora.music.model.Album
import com.aurora.music.model.LibraryFilter
import com.aurora.music.model.LibraryLayout
import com.aurora.music.model.LibrarySort
import com.aurora.music.model.Song
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.detail.DetailScreen
import com.aurora.music.ui.screens.library.AlphabetRail
import com.aurora.music.ui.screens.library.DuplicatesScreen
import com.aurora.music.ui.screens.library.FolderScreen
import com.aurora.music.ui.screens.library.LibraryScreen
import com.aurora.music.ui.screens.library.libraryRow
import com.aurora.music.ui.screens.library.SmartPlaylistEditScreen
import com.aurora.music.ui.testing.distinctColors
import com.aurora.music.ui.testing.region
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.viewmodel.DetailUiState
import com.aurora.music.viewmodel.LibraryUiState
import com.aurora.music.viewmodel.sortLibrarySongs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryScreensTest {
    private val label = "browse-b"
    private val padding = PaddingValues(bottom = 96.dp)

    @Test fun likedPinIgnoresOldArtWhileAnOrdinaryPlaylistWithTheSameNameKeepsItsCover() {
        val pin = Pin(id = "liked", kind = "liked", title = "Liked Songs", coverUrl = Samples.art(4))
        assertEquals("", pin.libraryRow().art)
        assertEquals(pin.coverUrl, pin.copy(kind = "playlist").libraryRow().art)
    }

    @Composable
    private fun Library(state: LibraryUiState, selected: String? = null, onFilter: (LibraryFilter) -> Unit = {},
                        onPlay: (List<Song>, Int) -> Unit = { _, _ -> }, onOpenDetail: (String, String) -> Unit = { _, _ -> }) = LibraryScreen(
        contentPadding = padding, state = state, username = "Mara", likedIds = setOf("s1", "s3", "a1"), currentSongId = "s2", isPlaying = true,
        onFilter = onFilter, onSort = {}, onToggleLayout = {}, onOpenDrawer = {}, onPlayAll = onPlay, onAddToQueue = {}, onPlayNext = {},
        onToggleLike = {}, onOpenDetail = onOpenDetail, downloadedIds = setOf("s4"), onDownload = {}, onRemoveDownload = {}, onOpenSearch = {},
        onCreatePlaylist = { _, _, _ -> true }, onCreateSmart = {}, onEditSmart = {}, onDeleteSmart = {}, onImportM3u = {}, onExportPlaylist = { _, _, _ -> },
        onOpenFolders = {}, onPlayCollection = { _, _ -> }, onShuffleCollection = { _, _ -> }, onQueueCollection = { _, _ -> },
        onToggleLikeKind = { _, _ -> }, onDeletePlaylist = {}, pins = Samples.pins, selectedItem = selected,
    )

    private fun shot(name: String, width: Int = 1180, height: Int = 860, dark: Boolean = true, content: @Composable () -> Unit) =
        Harness(width, height, dark, content).use { it.settle().save(label, name) }

    @Test fun downloadsTileOpensSortedSongsEvenWithItsTabHidden() {
        val library = Samples.library(LibraryFilter.ALL).copy(signedIn = false)
        var filter by mutableStateOf(LibraryFilter.ALL)
        var played: Pair<List<Song>, Int>? = null
        Harness(1180, 860) {
            val settings = com.aurora.music.desktop.ui.LocalDesktopContainer.current.settingsStore
            androidx.compose.runtime.LaunchedEffect(settings) {
                settings.setTrackSort("downloaded:${library.view}", TrackSortOrder(TrackSort.TITLE))
            }
            val prefs = LocalUiPrefs.current
            CompositionLocalProvider(LocalUiPrefs provides prefs.copy(libraryTabs = prefs.libraryTabs.toggle(LibraryFilter.DOWNLOADED))) {
                Library(library.copy(filter = filter), onFilter = { filter = it }, onPlay = { songs, index -> played = songs to index })
            }
        }.use { h ->
            h.settle(450).use { it.save(label, "downloads-tile") }
            h.click(500f, 166f)
            h.settle(450).use { it.save(label, "downloads-tracks") }
            assertEquals(LibraryFilter.DOWNLOADED, filter)
            h.click(130f, 208f)
            h.settle(100).close()
            assertEquals(library.downloads.songs.sortedBy { it.title } to 0, played)
        }
    }

    @Test fun sortKeepsLibraryAndQueueOrderInSync() {
        val songs = Samples.songs
        assertEquals(songs.map { it.title }.sortedBy { it.lowercase() }, sortLibrarySongs(songs, LibrarySort.ALPHABETICAL, emptyMap()).map { it.title })
        assertEquals(songs.maxBy { it.dateAddedSec }.id, sortLibrarySongs(songs, LibrarySort.RECENT, emptyMap()).first().id)
        assertEquals("s5", sortLibrarySongs(songs, LibrarySort.MOST_PLAYED, mapOf("s5" to 999)).first().id)
    }

    @Test fun overviewRendersTilesAndShelves() {
        val dark = shot("library-all") { Library(Samples.library(LibraryFilter.ALL)) }
        val light = shot("library-all-light", dark = false) { Library(Samples.library(LibraryFilter.ALL)) }
        assertTrue(dark.distinctColors(6) > 200)
        assertFalse(dark.pixels().contentEquals(light.pixels()))
    }

    @Test fun loadingShowsOnlyTheLoader() {
        val loading = shot("library-loading") { Library(LibraryUiState(loading = true)) }
        val loaded = shot("library-empty-playlists") { Library(LibraryUiState(filter = LibraryFilter.PLAYLISTS, loading = false)) }
        assertFalse(loading.pixels().contentEquals(loaded.pixels()))
    }

    @Test fun gridAndListLayoutsDiffer() {
        val grid = shot("library-albums-grid") { Library(Samples.library(LibraryFilter.ALBUMS, LibraryLayout.GRID)) }
        val list = shot("library-albums-list") { Library(Samples.library(LibraryFilter.ALBUMS, LibraryLayout.LIST)) }
        val artists = shot("library-artists-grid") { Library(Samples.library(LibraryFilter.ARTISTS, LibraryLayout.GRID)) }
        val playlists = shot("library-playlists-list") { Library(Samples.library(LibraryFilter.PLAYLISTS, LibraryLayout.LIST)) }
        val downloads = shot("library-downloads") { Library(Samples.library(LibraryFilter.DOWNLOADED, LibraryLayout.LIST)) }
        listOf(grid, list, artists, playlists, downloads).map { it.pixels().contentHashCode() }.let { assertEquals(it.size, it.distinct().size) }
    }

    @Test fun selectedItemIsTinted() {
        val plain = shot("library-grid-unselected") { Library(Samples.library(LibraryFilter.ALBUMS, LibraryLayout.GRID, LibrarySort.ALPHABETICAL)) }
        val picked = shot("library-grid-selected") { Library(Samples.library(LibraryFilter.ALBUMS, LibraryLayout.GRID, LibrarySort.ALPHABETICAL), selected = "album:a6") }
        assertFalse(plain.region(0, 170, 400, 460).contentEquals(picked.region(0, 170, 400, 460)))
    }

    @Test fun songsTabShowsAlphabetRail() {
        val alpha = shot("library-songs-alpha") { Library(Samples.library(LibraryFilter.SONGS, sort = LibrarySort.ALPHABETICAL)) }
        val recent = shot("library-songs-recent") { Library(Samples.library(LibraryFilter.SONGS)) }
        assertFalse(alpha.region(1180 - 40, 300, 1180 - 12, 700).contentEquals(recent.region(1180 - 40, 300, 1180 - 12, 700)))
    }

    @Test fun alphabetRailJumpsWithTheLatestList() {
        val jumps = mutableListOf<String>()
        var list by mutableStateOf("albums")
        Harness(40, 540) {
            val current = list
            AlphabetRail(onJump = { jumps += "$current:$it" }, modifier = Modifier.fillMaxHeight())
        }.use { h ->
            h.settle(100)
            h.click(12f, 10f)
            list = "artists"
            h.settle(100)
            h.click(12f, 250f)
            h.settle(100)
        }
        assertEquals(listOf("albums:A", "artists:M"), jumps)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun anotherOrderStartsAtItsTopInsteadOfFollowingTheAlbumThatWasFirst() {
        // the one the letters put first is the oldest of sixty
        val albums = (10..69).map { Album("a$it", "Album $it", "Artist", "", 1950 + it, 12) }
        var sort by mutableStateOf(LibrarySort.ALPHABETICAL)
        AccountEnvironment().use { environment ->
            runSkikoComposeUiTest(size = Size(1180f, 860f)) {
                setContent {
                    environment.Content { Library(LibraryUiState(filter = LibraryFilter.ALBUMS, sort = sort, loading = false, albums = albums)) }
                }
                onNodeWithText("Album 10").assertIsDisplayed()
                sort = LibrarySort.RECENT
                waitForIdle()
                onNodeWithText("Album 69").assertIsDisplayed()
            }
        }
    }

    // arabic puts the noun in front of the number
    @OptIn(ExperimentalTestApi::class)
    @Test fun consoleCountsTheLikedSongsInEveryLanguage() {
        AccountEnvironment().use { environment ->
            try {
                AppStrings.setLocale("ar")
                // as a row beside the page and as a tile on it
                for (width in listOf(1180f, 620f)) runSkikoComposeUiTest(size = Size(width, 860f)) {
                    setContent { environment.Content(UiPrefs(pageLayout = PageLayout.CONSOLE)) { Library(Samples.library(LibraryFilter.ALL)) } }
                    onNodeWithText("128").assertIsDisplayed()
                }
            } finally {
                AppStrings.setLocale("")
            }
        }
    }

    @Test fun rightClickOpensCollectionMenu() {
        Harness(1180, 860) { Library(Samples.library(LibraryFilter.ALBUMS, LibraryLayout.LIST)) }.use { h ->
            val before = h.settle().save(label, "library-context-before")
            h.rightClick(420f, 280f)
            val after = h.settle(400).save(label, "library-context-menu")
            assertFalse(before.region(420, 280, 640, 520).contentEquals(after.region(420, 280, 640, 520)))
        }
    }

    @Test fun layoutIsRememberedPerTab() {
        val albums = LibraryUiState(filter = LibraryFilter.ALBUMS)
        assertEquals(LibraryLayout.GRID, albums.layout)
        assertEquals(LibraryLayout.GRID, albums.copy(filter = LibraryFilter.ARTISTS).layout)
        assertEquals(LibraryLayout.LIST, albums.copy(filter = LibraryFilter.PLAYLISTS).layout)
        assertEquals(LibraryLayout.LIST, albums.copy(filter = LibraryFilter.DOWNLOADED).layout)
        val listed = albums.copy(layouts = mapOf(LibraryFilter.ALBUMS to LibraryLayout.LIST))
        assertEquals(LibraryLayout.LIST, listed.layout)
        assertEquals(LibraryLayout.GRID, listed.copy(filter = LibraryFilter.ARTISTS).layout)
    }

    @Test fun splitListKeepsEveryTabUsable() {
        val shots = listOf(LibraryFilter.ALL, LibraryFilter.ALBUMS, LibraryFilter.SONGS, LibraryFilter.PLAYLISTS).map { f ->
            shot("library-split-list-${f.name.lowercase()}", width = 440) { Library(Samples.library(f, sort = LibrarySort.ALPHABETICAL), selected = "album:a0") }
        }
        shots.forEach { assertTrue(it.distinctColors(6) > 60) }
        shots.map { it.pixels().contentHashCode() }.let { assertEquals(it.size, it.distinct().size) }
    }

    @Test fun eachLibraryLayoutCanShrinkAndExpandWithACollectionOpen() {
        var width by mutableStateOf(960.dp)
        var page by mutableStateOf(PageLayout.CLASSIC)
        val sample = Samples.library(LibraryFilter.ALL)
        Harness(1000, 780) {
            CompositionLocalProvider(LocalUiPrefs provides LocalUiPrefs.current.copy(pageLayout = page)) {
                Box(Modifier.width(width)) { Library(sample, selected = "album:a0") }
            }
        }.use { h ->
            for (layout in listOf(PageLayout.CLASSIC, PageLayout.SPOTLIGHT, PageLayout.CONSOLE, PageLayout.DRIFT)) {
                page = layout
                for (w in listOf(960, 690, 540, 721, 960)) {
                    width = w.dp
                    h.settle(180).use { assertTrue("$layout at $w", it.distinctColors(6) > 60) }
                }
            }
        }
    }

    @Test fun splitPaneHostsDetailBesideLibrary() {
        shot("library-split", width = 1352) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.width(440.dp).fillMaxHeight()) { Library(Samples.library(LibraryFilter.ALBUMS, LibraryLayout.GRID), selected = "album:a0") }
                Box(
                    Modifier.weight(1f).fillMaxHeight().padding(end = 12.dp)
                        .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f)),
                ) {
                    DetailScreen(
                        contentPadding = padding, state = DetailUiState(loading = false, data = Samples.albumDetail), likedIds = setOf("s1"),
                        currentSongId = "s2", isPlaying = true, onBack = {}, onPlayAll = { _, _ -> }, onShufflePlay = {}, onAddToQueue = {},
                        onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> }, itemKind = "album", isItemLiked = true, onToggleItemLike = {},
                        downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onDownloadAll = {}, onRemoveDownloads = {},
                        onEditPlaylist = { _, _ -> true }, onDeletePlaylist = {},
                    )
                }
            }
        }.let { assertTrue(it.distinctColors(6) > 200) }
    }

    @Test fun folderBrowserListsFoldersThenTracks() {
        val full = shot("folder") {
            FolderScreen(
                contentPadding = padding, title = "", loading = false, content = Samples.folder, likedIds = setOf("s1"), currentSongId = "s2",
                isPlaying = true, onBack = {}, onOpenFolder = { _, _ -> }, onPlayAll = { _, _ -> }, onShufflePlay = {}, onAddToQueue = {},
                onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> }, downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {},
            )
        }
        val empty = shot("folder-empty") {
            FolderScreen(
                contentPadding = padding, title = "Empty", loading = false, content = null, likedIds = emptySet(), currentSongId = "",
                isPlaying = false, onBack = {}, onOpenFolder = { _, _ -> }, onPlayAll = { _, _ -> }, onShufflePlay = {}, onAddToQueue = {},
                onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> }, downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {},
            )
        }
        assertTrue(full.distinctColors(6) > empty.distinctColors(6))
    }

    @Test fun aServerWithThousandsOfFoldersBuildsOnlyTheTilesOnScreen() {
        val built = HashSet<Int>()
        val folders = object : AbstractList<FolderNode>() {
            override val size = 3_001
            override fun get(index: Int) = FolderNode("f$index", "Artist $index").also { built += index }
        }
        val opened = ArrayList<String>()
        Harness(1180, 860) {
            FolderScreen(
                contentPadding = padding, title = "Music", loading = false, content = FolderContent("", "Music", folders, Samples.folder.songs),
                likedIds = emptySet(), currentSongId = "", isPlaying = false, onBack = {}, onOpenFolder = { id, name -> opened += "$id $name" },
                onPlayAll = { _, _ -> }, onShufflePlay = {}, onAddToQueue = {}, onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> },
                downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {},
            )
        }.use { h ->
            h.settle().use { it.save(label, "folder-many") }
            assertTrue("${built.size} tiles built", built.size in 20..200)
            for (y in 100..240 step 34) h.click(200f, y.toFloat())
        }
        assertEquals("The first tiles of the first two lines", listOf("f0 Artist 0", "f4 Artist 4"), opened.distinct().take(2))
    }

    @Test fun duplicatesListsGroups() {
        val found = shot("duplicates") {
            DuplicatesScreen(contentPadding = padding, loading = false, scanned = 412, groups = Samples.duplicates, currentSongId = "s0", onBack = {}, onPlay = {})
        }
        val none = shot("duplicates-none") {
            DuplicatesScreen(contentPadding = padding, loading = false, scanned = 412, groups = emptyList(), currentSongId = "", onBack = {}, onPlay = {})
        }
        assertTrue(found.distinctColors(6) > none.distinctColors(6))
    }

    @Test fun smartPlaylistEditorShowsRules() {
        val edit = shot("smart-edit") {
            SmartPlaylistEditScreen(contentPadding = padding, playlist = Samples.smart, isNew = false, onUpdate = {}, onSave = {}, onBack = {})
        }
        val new = shot("smart-new") {
            SmartPlaylistEditScreen(contentPadding = padding, playlist = com.aurora.music.data.SmartPlaylist(id = "x", name = "", rules = listOf(com.aurora.music.data.SmartRule())), isNew = true, onUpdate = {}, onSave = {}, onBack = {})
        }
        assertFalse(edit.pixels().contentEquals(new.pixels()))
    }
}
