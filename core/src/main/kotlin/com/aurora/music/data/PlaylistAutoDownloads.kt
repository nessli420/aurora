package com.aurora.music.data

import com.aurora.music.data.settings.CollectionSettings
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class AutoDownloadPlaylist(val account: String, val id: String)

// the server in an account key
internal fun accountServer(account: String): String = account.split('|').getOrElse(1) { "" }

// these would fill the storage again after the downloads of one server, or of all, were deleted
fun autoDownloadsOf(playlists: Set<AutoDownloadPlaylist>, serverId: String?): List<AutoDownloadPlaylist> =
    playlists.filter { serverId == null || accountServer(it.account) == serverId }

class PlaylistAutoDownloads(
    scope: CoroutineScope,
    private val settings: CollectionSettings,
    private val repository: MusicRepository,
    private val backend: () -> MediaBackend?,
    private val canDownload: () -> Boolean,
    private val appRefreshAllowed: () -> Boolean = { true },
) {
    private val refreshes = MutableSharedFlow<String?>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val sync = Mutex()

    init {
        scope.launch {
            settings.autoDownloadPlaylists.collectLatest { playlists ->
                if (playlists.isEmpty()) return@collectLatest
                // Edits in Aurora have an event. Edits from other devices need a fresh read.
                val periodic = flow<String?> {
                    while (true) {
                        emit(null)
                        delay(15 * 60_000L)
                    }
                }
                merge(refreshes, repository.playlistChanges, periodic).collect { changedId ->
                    if (appRefreshAllowed()) reconcile(playlists, changedId)
                }
            }
        }
    }

    fun refresh() { refreshes.tryEmit(null) }

    suspend fun refreshNow(): Set<String> {
        val tracks = mutableSetOf<String>()
        reconcile(settings.autoDownloadPlaylists.first(), changedId = null, requestedTracks = tracks)
        return tracks
    }

    private suspend fun reconcile(playlists: Set<AutoDownloadPlaylist>, changedId: String?, requestedTracks: MutableSet<String>? = null) = sync.withLock {
        val source = backend() ?: return@withLock
        if (!canDownload()) return@withLock
        val account = source.session.accountKey()
        for (playlist in playlists) {
            if (playlist.account != account || (!changedId.isNullOrEmpty() && changedId != playlist.id)) continue
            if (backend() !== source || !canDownload()) break
            try {
                val tracks = repository.syncPlaylistDownload(source, playlist.id) {
                    playlist in settings.autoDownloadPlaylists.first() && canDownload()
                }
                if (requestedTracks != null) tracks.mapTo(requestedTracks) { it.id }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLog.w("PlaylistAutoDownloads", "Could not refresh a downloaded playlist", error)
            }
        }
    }
}
