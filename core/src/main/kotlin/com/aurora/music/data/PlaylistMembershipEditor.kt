package com.aurora.music.data

import com.aurora.music.model.Playlist
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** Pins the track and its provider for the lifetime of the playlist picker. */
class PlaylistMembershipEditor internal constructor(
    private val backend: MediaBackend,
    private val songId: String,
    private val song: com.aurora.music.model.Song? = null,
    private val isActive: () -> Boolean = { true },
    private val onChanged: (String) -> Unit = {},
    private val dressed: (Playlist) -> Playlist = { it },
) {
    private val writes = Mutex()
    private var allowedIds: Set<String> = emptySet()
    private val changedIds = linkedSetOf<String>()
    // a long playlist takes many requests to read, so the read behind its check mark also serves the tap
    private val known = ConcurrentHashMap<String, Boolean>()

    fun publishChanges() {
        changedIds.forEach(onChanged)
        changedIds.clear()
    }

    suspend fun playlists(): List<Playlist> = backend.playlistsForSong(songId).map(dressed).also {
        allowedIds = it.map { playlist -> playlist.id }.toSet()
        known.clear()
    }

    suspend fun contains(playlistId: String): Boolean {
        check(playlistId in allowedIds)
        return backend.collectionTracks("playlist", playlistId).any { it.id == songId }.also { known[playlistId] = it }
    }

    suspend fun setIncluded(playlistId: String, included: Boolean): Boolean = writes.withLock {
        if (!isActive() || playlistId !in allowedIds) return@withLock false
        val alreadyIncluded = known[playlistId] ?: contains(playlistId)
        if (alreadyIncluded == included) return@withLock true
        if (!isActive()) return@withLock false
        // a write that fails may still have arrived, so the next try reads the playlist again
        known.remove(playlistId)
        val changed = if (included) song?.let { backend.addSongsToPlaylist(playlistId, listOf(it)) } ?: backend.addToPlaylist(playlistId, listOf(songId))
            else backend.removeFromPlaylist(playlistId, listOf(songId))
        if (changed) {
            known[playlistId] = included
            changedIds += playlistId
        }
        changed
    }
}
