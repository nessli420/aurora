package com.aurora.music.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aurora.music.AuroraApplication
import com.aurora.music.data.DetailData
import com.aurora.music.data.PlaylistEdits
import com.aurora.music.data.PlaylistWrite
import com.aurora.music.data.SuggestionShelf
import com.aurora.music.data.hasMore
import com.aurora.music.data.pageRetryPause
import com.aurora.music.data.remote.ArtistInfo
import com.aurora.music.data.suggestionsFor
import com.aurora.music.data.withPage
import com.aurora.music.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DetailUiState(
    val loading: Boolean = true,
    val data: DetailData? = null,
    val loadingMore: Boolean = false,
    val canLoadMore: Boolean = false,
    val artistInfo: ArtistInfo? = null,
)

class DetailViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as AuroraApplication).container
    private val _state = MutableStateFlow(DetailUiState())
    val state: StateFlow<DetailUiState> = _state.asStateFlow()

    private var loadedKey: String? = null
    private var curKind: String? = null
    private var curId: String? = null
    private var fetchJob: Job? = null
    private var pageJob: Job? = null
    private var failedPages = 0
    private var refreshJob: Job? = null
    private var edits = PlaylistEdits()
    private var shelf: Pair<String, SuggestionShelf>? = null

    init {
        viewModelScope.launch {
            container.repository.playlistChanges.collect { id ->
                if (curKind == "playlist" && curId == id) refresh(id)
            }
        }
        viewModelScope.launch {
            container.repository.copiedPlaylists.collect { ids ->
                val id = curId?.takeIf { com.aurora.music.data.stripMergeNamespace(it) in ids } ?: return@collect
                if (curKind == "playlist") refresh(id) else if (curKind == "smart") fetch("smart", id)
            }
        }
        // a mark changed on the open book or show comes back in place, without the page emptying first
        viewModelScope.launch {
            container.repository.spokenChanges.collect { album ->
                val id = curId
                val shown = id == album || _state.value.data?.tracks?.any { it.albumId == album } == true
                if (curKind != "album" || id == null || !shown) return@collect
                val data = try { container.repository.detail("album", id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
                if (data != null && curKind == "album" && curId == id) _state.update { it.copy(data = data) }
            }
        }
    }

    fun load(kind: String, id: String) {
        // another account can have something else under the same id
        val key = "${container.accountEpoch.value}/$kind/$id"
        if (key == loadedKey) return
        loadedKey = key
        shelf = null
        fetch(kind, id)
    }

    private fun fetch(kind: String, id: String) {
        // a late answer for the page before must not land on this one
        fetchJob?.cancel()
        curKind = kind; curId = id
        pageJob?.cancel(); refreshJob?.cancel()
        failedPages = 0
        edits = PlaylistEdits()
        fetchJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, data = null, loadingMore = false, canLoadMore = false, artistInfo = null) }
            // a collection that just went away (a deleted playlist reloading) shows the empty state instead of crashing
            val data = try { container.repository.detail(kind, id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
            val canMore = data?.hasMore(container.repository.isOffline) == true
            _state.update { it.copy(loading = false, data = data, canLoadMore = canMore) }
            if (kind == "artist" && data != null) enrichArtist(data.info.title)
        }
    }

    // an edited playlist comes back in place, so the page keeps its scroll position and what is selected
    private fun refresh(id: String) {
        val shown = _state.value
        val before = shown.data ?: return fetch("playlist", id)
        pageJob?.cancel(); refreshJob?.cancel()
        val more = shown.canLoadMore || shown.loadingMore
        _state.update { it.copy(loadingMore = more, canLoadMore = false) }
        val laid = edits
        refreshJob = viewModelScope.launch {
            val fetched = try {
                container.repository.detail("playlist", id)?.let { first ->
                    var tracks = first.tracks
                    while (tracks.size < minOf(before.tracks.size, first.info.songCount)) {
                        val page = container.repository.detailPage("playlist", id, tracks.size).ifEmpty { break }
                        tracks = tracks + page
                    }
                    first.copy(tracks = tracks)
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
            _state.update {
                if (fetched == null) it.copy(loadingMore = false, canLoadMore = more)
                else it.copy(data = edits.over(fetched), loadingMore = false, canLoadMore = fetched.hasMore(container.repository.isOffline))
            }
            // an edit made meanwhile has a refresh of its own coming
            if (fetched != null && edits == laid) edits = PlaylistEdits()
        }
    }

    /** Takes songs out of the open playlist; they leave the page at once and come back if that fails. */
    fun removeSongs(id: String, songs: List<Song>, onResult: (PlaylistWrite) -> Unit) {
        val before = _state.value.data
        edits = edits.remove(songs)
        _state.update { state -> state.copy(data = state.data?.let(edits::over)) }
        viewModelScope.launch {
            // this takes several requests, and leaving the page must not stop it halfway
            val done = try { withContext(NonCancellable) { container.repository.removeFromPlaylist(id, songs) } }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { PlaylistWrite(0, complete = false) }
            if (!done.complete && curId == id) {
                edits = PlaylistEdits()
                // the ones that did go are settled by the refresh their removal started
                if (done.changed == 0) _state.update { it.copy(data = before) } else refresh(id)
            }
            onResult(done)
        }
    }

    /** Suggestions for the open playlist, kept while its page is in the back stack. */
    fun suggestions(id: String, count: Int): SuggestionShelf = shelf?.takeIf { it.first == id }?.second ?: SuggestionShelf(
        viewModelScope,
        container.repository.suggestionsFor(id,
            history = { if (container.settingsStore.privateSession.first()) emptyList() else container.playHistory.history.value },
            sonic = { container.sonicStore.get(it) }),
        count,
        playlist = { _state.value.data?.tracks.orEmpty() },
    ) { song ->
        var added = false
        edits = edits.add(listOf(song))
        try {
            added = withContext(NonCancellable) { container.repository.addSongsToPlaylist(id, listOf(song)) }
        } finally {
            if (!added) edits = edits.withoutAdded(song)
        }
        if (added) _state.update { state -> state.copy(data = state.data?.let(edits::over)) }
        added
    }.also { shelf = id to it }

    private fun enrichArtist(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            if (!container.settingsStore.artistEnrichment.first()) return@launch
            val info = withContext(Dispatchers.IO) { container.artistInfoStore.get(name) }
                ?: runCatching { container.artistInfoClient.lookup(name) }.getOrNull()?.also {
                    withContext(Dispatchers.IO) { container.artistInfoStore.put(name, it) }
                }
            // only apply if this artist is still on screen
            if (info != null && info.found && _state.value.data?.info?.title == name) {
                _state.update { it.copy(artistInfo = info) }
            }
        }
    }

    fun loadMore() {
        val kind = curKind ?: return
        val id = curId ?: return
        val s = _state.value
        val data = s.data ?: return
        if (s.loadingMore || !s.canLoadMore) return
        _state.update { it.copy(loadingMore = true) }
        pageJob = viewModelScope.launch {
            val more = try { container.repository.detailPage(kind, id, data.tracks.size) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
            // the page asks again as soon as this is over, so a source that fails gets a break first
            if (more == null) delay(pageRetryPause(++failedPages)) else failedPages = 0
            _state.update { cur ->
                val (longer, canMore) = cur.data?.withPage(more) ?: return@update cur.copy(loadingMore = false)
                cur.copy(data = longer, loadingMore = false, canLoadMore = canMore)
            }
        }
    }
}
