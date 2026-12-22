package com.aurora.music.viewmodel

import com.aurora.music.data.ALL_LIBRARY_VIEW
import com.aurora.music.data.MediaAccountExpiredException
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlaylistFolder
import com.aurora.music.data.SpokenShelves
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.util.tryLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

class UnreachableLibraryException : IOException("The library can't be reached.")

// reads the library for both apps' view models, on their main thread. what can't be read leaves the rows on screen alone
class LibraryLoader(
    private val repository: MusicRepository,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val failed: (Throwable) -> Unit,
) {
    private val _lists = MutableStateFlow(LibraryLists())
    val lists: StateFlow<LibraryLists> = _lists.asStateFlow()

    // the library on screen: another account, merge or view gives every row a new id
    private data class Shown(val identity: String, val view: String)
    private var shown: Shown? = null
    // once the user picks a view it stays, even an empty one, and comes back when it is available again
    private var selectedView: String? = null

    private var loadJob: Job? = null
    private var countJob: Job? = null
    private var pageJob: Job? = null
    private var walkJob: Job? = null
    private var loadedAt = 0L
    private var loadedOffline = false
    // how the songs on screen were read: the ones kept on this device are not the library, and the library doesn't play without a connection
    private var songsOffline = false
    // something could not be read, so the next visit asks again
    private var incomplete = false
    private var failedPages = 0

    private class Online(val library: Shown, val lists: LibraryLists, val loadedAt: Long)
    private var online: Online? = null

    init {
        scope.launch {
            repository.playlistChanges.collect {
                online = null
                val library = shown
                val view = view
                val read = coroutineScope {
                    val folders = async { folders(view) }
                    Read(playlists(view, _lists.value).getOrNull(), folders.await())
                }
                if (library == shown) _lists.update { it.with(read, view) }
            }
        }
        // without waiting for the list to be read again, which can come back empty only once every source has answered
        scope.launch {
            repository.playlistDeletions.collect { id ->
                online = null
                _lists.update { lists -> lists.copy(playlists = lists.playlists.filterNot { it.id == id }) }
            }
        }
    }

    // the library view to ask for, null when the backend has only one library
    val view: String? get() = _lists.value.let { s -> s.view.takeIf { s.views.isNotEmpty() } }

    fun selectView(id: String) {
        val s = _lists.value
        if (s.views.none { it.id == id }) return
        selectedView = id
        if (s.view != id) load()
    }

    // asked means the listener waits for this one, so a failure gets a message even while the old rows stay
    fun load(showLoading: Boolean = true, asked: Boolean = false): Job {
        online = null
        return start(showLoading, asked)
    }

    // the view model lives all session, so a later visit picks up server changes in the background
    fun loadIfStale() {
        if (loadJob?.isActive != true && (incomplete || clock() - loadedAt > STALE_MS)) load(asked = true)
    }

    // the connection came or went, or what plays without one changed.
    // one that is back soon brings the lists back as they were instead of reading the whole library each time
    fun offlineChanged() {
        if (repository.isOffline) {
            val library = shown
            if (library != null && !loadedOffline && !incomplete && loadJob?.isActive != true && countJob?.isActive != true)
                online = Online(library, _lists.value, loadedAt)
            start()
            return
        }
        val kept = online?.takeIf {
            clock() - it.loadedAt < STALE_MS && it.library == Shown(repository.libraryIdentity, selectedView ?: it.library.view)
        }
        online = null
        if (kept == null) { start(); return }
        stop()
        shown = kept.library
        loadedAt = kept.loadedAt
        loadedOffline = false
        songsOffline = false
        // the empty lists read meanwhile say nothing about these
        incomplete = false
        _lists.value = kept.lists.copy(songsLoadingMore = false)
        if (!kept.lists.walked) walk()
    }

    private fun stop() = listOf(loadJob, countJob, pageJob, walkJob).forEach { it?.cancel() }

    private fun start(showLoading: Boolean = true, asked: Boolean = false): Job {
        stop()
        loadedAt = clock()
        loadedOffline = repository.isOffline
        // so Play waits for a walk of its own
        if (loadedOffline != songsOffline) _lists.update { it.copy(walked = false) }
        failedPages = 0
        return scope.launch { read(showLoading, asked) }.also { loadJob = it }
    }

    private suspend fun read(showLoading: Boolean, asked: Boolean) {
        val views = repository.libraryViews
        val library = Shown(repository.libraryIdentity, selectedView?.takeIf { id -> views.any { it.id == id } } ?: views.firstOrNull()?.id ?: ALL_LIBRARY_VIEW)
        _lists.update {
            (if (library == shown) it else LibraryLists(supportsFolders = it.supportsFolders, signedIn = it.signedIn))
                .copy(views = views, view = library.view, loading = showLoading || it.loading, songsLoadingMore = false)
        }
        shown = library
        val view = view
        // this number can take every source's whole liked list, so the lists do not wait for it
        countJob = scope.launch { tryLoad { repository.starredCount(view) }.onSuccess { count -> _lists.update { it.copy(likedSongCount = count) } } }
        val read = everything(view, _lists.value)
        // nothing at all can also mean that no server answered; a guest has nothing anyway
        val error = read.error ?: if (read.isEmpty && repository.signedIn(view) && !repository.answers(view)) UnreachableLibraryException() else null
        // the load that follows an account switch or a merge owns the lists now
        if (repository.libraryIdentity != library.identity) return
        _lists.update { it.with(read, view).copy(loading = false, supportsFolders = repository.supportsFolders, signedIn = repository.signedIn(view)) }
        val nothing = _lists.value.isEmpty
        incomplete = error != null || nothing
        if (error != null && (asked || nothing)) failed(error)
        // in the background, so the first Play covers every song at once
        if (read.songs != null) {
            songsOffline = loadedOffline
            walk()
        }
    }

    // a list that could not be read is null
    private class Read(val playlists: List<Playlist>?, val folders: PlaylistFolder?, val albums: List<Album>? = null, val artists: List<Artist>? = null,
        val songs: List<Song>? = null, val error: Throwable? = null) {
        val isEmpty: Boolean get() = listOf(playlists, albums, artists, songs).all { it?.isEmpty() == true }
    }

    // together, so one slow or unreachable server costs a single timeout rather than one per section
    private suspend fun everything(view: String?, shown: LibraryLists): Read = coroutineScope {
        val playlists = async { playlists(view, shown) }
        val folders = async { folders(view) }
        val albums = async { rows(view, shown.hasAlbums, Album::id) { repository.allAlbums(view) } }
        val artists = async { rows(view, shown.artists.isNotEmpty(), Artist::id) { repository.allArtists(view) } }
        val songs = async { rows(view, shown.songs.isNotEmpty(), Song::id) { repository.songsPage(0, SONG_PAGE, view) } }
        val errors = listOf(playlists.await(), albums.await(), artists.await(), songs.await()).mapNotNull { it.exceptionOrNull() }
        Read(playlists.await().getOrNull(), folders.await(), albums.await().getOrNull(), artists.await().getOrNull(), songs.await().getOrNull(),
            // an expired sign-in says more than what failed along with it
            errors.firstOrNull { it is MediaAccountExpiredException } ?: errors.firstOrNull())
    }

    private suspend fun playlists(view: String?, shown: LibraryLists) = rows(view, shown.playlists.isNotEmpty(), Playlist::id) { repository.allPlaylists(view) }

    private suspend fun folders(view: String?) = tryLoad { repository.playlistFolders(view) }.getOrNull()

    // most servers answer a failed request with an empty list, so rows on screen only go when the library can be reached and is still empty
    private suspend fun <T> rows(view: String?, shown: Boolean, id: (T) -> String, load: suspend () -> List<T>): Result<List<T>> {
        var read = tryLoad(load)
        if (shown && read.getOrNull()?.isEmpty() == true) read = if (repository.answers(view)) tryLoad(load) else Result.failure(UnreachableLibraryException())
        // lists are keyed by id, and an account read page by page can hand out a row twice
        return read.map { it.distinctBy(id) }
    }

    private fun LibraryLists.with(read: Read, view: String?): LibraryLists {
        val shelves = read.albums?.let { SpokenShelves.split(it) }
        val lists = copy(playlists = read.playlists ?: playlists, playlistFolders = read.folders ?: playlistFolders.takeIf { repository.supportsPlaylistFolders(view) },
            albums = shelves?.albums ?: albums, spoken = shelves ?: spoken, artists = read.artists ?: artists)
        return if (read.songs == null) lists else (if (songsOffline == loadedOffline) lists else lists.copy(songs = emptyList())).withFirstSongs(read.songs, SONG_PAGE)
    }

    fun loadMoreSongs() {
        val s = _lists.value
        val from = s.nextSongs ?: return
        if (s.songsLoadingMore || s.loading) return
        _lists.update { it.copy(songsLoadingMore = true) }
        val view = view
        pageJob = scope.launch {
            val page = tryLoad { repository.walkLibrary(SONG_PAGE, SONG_PAGE, view, from) }.getOrNull()
            // the list asks for the page again as soon as this ends
            if (page == null || page.failed) delay(PAGE_RETRY_MS shl (failedPages++).coerceAtMost(4)) else failedPages = 0
            // the walk may have brought these songs meanwhile
            _lists.update { (if (page != null && it.nextSongs == from) it.withMoreSongs(page) else it).copy(songsLoadingMore = false) }
        }
    }

    private fun walk(): Job {
        walkJob?.takeIf { it.isActive }?.let { return it }
        val view = view
        return scope.launch {
            val offline = repository.isOffline
            val walk = tryLoad { repository.walkLibrary(view = view) }.getOrNull() ?: return@launch
            if (walk.failed) incomplete = true
            _lists.update { it.withWalk(walk) }
            if (_lists.value.songs === walk.songs) songsOffline = offline
        }.also { walkJob = it }
    }

    // what Play starts with: the whole library, or the songs on screen while it is still being read
    suspend fun songQueue(sort: suspend (List<Song>) -> List<Song>): SongQueue {
        if (!_lists.value.walked) {
            val walk = walk()
            // a small or downloaded library is in before anyone notices the wait, and hidden songs can't start it
            if (_lists.value.songs.all(repository::isHidden)) walk.join() else withTimeoutOrNull(PLAY_WAIT_MS) { walk.join() }
        }
        val library = shown
        val now = _lists.value
        return SongQueue(sort(now.songs), if (now.walked) null else suspend {
            if (!_lists.value.walked) {
                val walk = walk()
                walk.join()
                // a reload cancels the walk, not the play that waits for it
                if (walk.isCancelled) walk().join()
            }
            if (shown == library) sort(_lists.value.songs) else emptyList()
        })
    }

    // for selecting all of them; fails when the library can't be read to its end
    suspend fun allSongs(sort: suspend (List<Song>) -> List<Song>): List<Song> {
        val queue = songQueue(sort)
        val all = queue.rest?.invoke() ?: return queue.songs
        if (!_lists.value.walked) throw java.io.IOException("The library could not be read to its end")
        return all
    }

    private companion object {
        const val SONG_PAGE = 100
        const val PAGE_RETRY_MS = 2_000L
        const val STALE_MS = 10 * 60_000L
        const val PLAY_WAIT_MS = 500L
    }
}
