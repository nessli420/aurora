package com.aurora.music.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aurora.music.data.DownloadedLibrary
import com.aurora.music.data.ALL_LIBRARY_VIEW
import com.aurora.music.data.countPlays
import com.aurora.music.data.playsOf
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.LibraryFilter
import com.aurora.music.model.LibraryLayout
import com.aurora.music.model.LibrarySort
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LibraryUiState(
    val filter: LibraryFilter = LibraryFilter.ALL,
    val sort: LibrarySort = LibrarySort.RECENT,
    val layouts: Map<LibraryFilter, LibraryLayout> = emptyMap(),
    val loading: Boolean = true,
    val albums: List<Album> = emptyList(),
    // audiobooks and podcast shows the servers file as albums, which get their own screens
    val spoken: com.aurora.music.data.SpokenShelves = com.aurora.music.data.SpokenShelves(),
    val artists: List<Artist> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    // the view's playlist folders, null where its source keeps playlists flat
    val playlistFolders: com.aurora.music.data.PlaylistFolder? = null,
    val songs: List<Song> = emptyList(),
    val songsLoadingMore: Boolean = false,
    val canLoadMoreSongs: Boolean = false,
    val downloads: DownloadedLibrary = DownloadedLibrary(),
    val likedSongCount: Int = 0,
    val supportsFolders: Boolean = false,
    // a guest source has no liked songs or playlists of its own
    val signedIn: Boolean = true,
    val smartPlaylists: List<com.aurora.music.data.SmartPlaylist> = emptyList(),
    val localPlayCounts: Map<String, Int> = emptyMap(),
    val views: List<com.aurora.music.data.LibraryViewChoice> = emptyList(),
    val view: String = ALL_LIBRARY_VIEW,
) {
    val layout: LibraryLayout get() = layouts[filter] ?: defaultLibraryLayout(filter)
    val likedId: String get() = if (views.isEmpty()) "liked" else view

    internal fun with(lists: LibraryLists) = copy(loading = lists.loading, views = lists.views, view = lists.view, downloads = if (lists.view == view) downloads else DownloadedLibrary(),
        playlists = lists.playlists, playlistFolders = lists.playlistFolders, albums = lists.albums, spoken = lists.spoken, artists = lists.artists,
        songs = lists.songs, songsLoadingMore = lists.songsLoadingMore, canLoadMoreSongs = lists.nextSongs != null,
        likedSongCount = lists.likedSongCount, supportsFolders = lists.supportsFolders, signedIn = lists.signedIn)
}

fun defaultLibraryLayout(filter: LibraryFilter): LibraryLayout =
    if (filter == LibraryFilter.ALBUMS || filter == LibraryFilter.ARTISTS) LibraryLayout.GRID else LibraryLayout.LIST

fun sortLibrarySongs(songs: List<Song>, sort: LibrarySort, localPlayCounts: Map<String, Int>): List<Song> = when (sort) {
    LibrarySort.ALPHABETICAL -> songs.sortedBy { it.title.lowercase() }
    LibrarySort.CREATOR -> songs.sortedBy { it.artist.lowercase() }
    LibrarySort.MOST_PLAYED -> songs.map { it to maxOf(it.playCount, localPlayCounts.playsOf(it)) }.sortedByDescending { it.second }.map { it.first }
    LibrarySort.RECENT -> songs.sortedByDescending { it.dateAddedSec }
}

class LibraryViewModel(private val container: DesktopContainer) : ViewModel() {
    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()
    private val loader = LibraryLoader(container.repository, viewModelScope) { container.report(loadErrorText(it, container.repository.activeSession)) }

    init {
        viewModelScope.launch { loader.lists.collect { lists -> _state.update { it.with(lists) } } }
        viewModelScope.launch { container.offline.collect { loader.offlineChanged() } }
        viewModelScope.launch { container.accountEpoch.drop(1).collect { load() } }
        viewModelScope.launch { container.libraryReload.drop(1).collect { load() } }
        viewModelScope.launch {
            val view = _state.map { it.view }.distinctUntilChanged()
            var shownAccount = container.accountEpoch.value
            // which downloads belong here also changes with the sources that are merged
            combine(container.downloadManager.downloads, container.downloadManager.collections, combine(container.offline, container.libraryReload, container.repository.playlistChanges.onStart { emit("") }, ::Triple),
                container.accountEpoch, view) { _, _, _, epoch, selected -> epoch to selected }.collectLatest { (epoch, selected) ->
                if (shownAccount != epoch) {
                    _state.update { it.copy(downloads = DownloadedLibrary()) }
                    shownAccount = epoch
                }
                val downloads = withContext(Dispatchers.IO) { container.repository.downloadedLibrary(selected) }
                if (epoch == container.accountEpoch.value && selected == _state.value.view) _state.update { it.copy(downloads = downloads) }
            }
        }
        viewModelScope.launch {
            // the library opens on the first tab in the user's order until they pick one
            val first = container.settingsStore.uiPrefs.first().libraryTabs.visible.firstOrNull()
            if (first != null && !filterChosen) _state.update { it.copy(filter = first) }
        }
        viewModelScope.launch {
            container.settingsStore.smartPlaylists.collect { sps ->
                _state.update { s -> s.copy(smartPlaylists = sps) }
            }
        }
        viewModelScope.launch {
            // listening ticks keep the size and head timestamp, so only new plays regroup
            container.playHistory.history
                .distinctUntilChangedBy { it.size to it.firstOrNull()?.timestamp }
                .map(::countPlays)
                .flowOn(Dispatchers.Default)
                .collect { counts -> _state.update { s -> s.copy(localPlayCounts = counts) } }
        }
    }

    fun load() { loader.load() }

    fun refreshIfStale() = loader.loadIfStale()

    // the library view to ask for, null when the backend has only one library
    fun scope(): String? = loader.view

    fun selectView(id: String) = loader.selectView(id)

    fun loadMoreSongs() = loader.loadMoreSongs()

    // the whole library in the current sort order, or the songs on screen while it is still being read
    suspend fun songQueue(): SongQueue = loader.songQueue(::sorted)

    suspend fun allSongs(): List<Song> = loader.allSongs(::sorted)

    private suspend fun sorted(songs: List<Song>): List<Song> {
        val s = _state.value
        return withContext(Dispatchers.Default) { sortLibrarySongs(songs, s.sort, s.localPlayCounts) }
    }

    // the repository announces a change, which reloads the playlists and folders
    suspend fun createFolder(name: String, parentId: String) = folderEdit { container.repository.createPlaylistFolder(name, parentId, scope()) }
    suspend fun renameFolder(id: String, name: String) = folderEdit { container.repository.renamePlaylistFolder(id, name, scope()) }
    suspend fun deleteFolder(id: String) = folderEdit { container.repository.deletePlaylistFolder(id, scope()) }
    suspend fun moveToFolder(playlistId: String, folderId: String) = folderEdit { container.repository.movePlaylistToFolder(playlistId, folderId, scope()) }

    private suspend fun folderEdit(edit: suspend () -> Boolean): Boolean =
        try { edit() } catch (e: CancellationException) { throw e } catch (_: Exception) { false }

    @Volatile private var filterChosen = false

    fun setFilter(f: LibraryFilter) {
        filterChosen = true
        _state.update { it.copy(filter = f) }
    }

    fun setTabs(tabs: com.aurora.music.data.LibraryTabs) {
        viewModelScope.launch { container.settingsStore.setLibraryTabs(tabs) }
    }
    fun setSort(s: LibrarySort) = _state.update { it.copy(sort = s) }
    fun toggleLayout() = _state.update {
        it.copy(layouts = it.layouts + (it.filter to if (it.layout == LibraryLayout.LIST) LibraryLayout.GRID else LibraryLayout.LIST))
    }
}
