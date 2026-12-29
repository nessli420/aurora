package com.aurora.music.data

import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What a write of several songs did: how many went through, how many were in place already, and if any were left out. */
data class PlaylistWrite(val changed: Int, val already: Int = 0, val complete: Boolean = true)

/** Adds several songs to one playlist at a time, pinned to the library they were picked in. */
class PlaylistSongsEditor internal constructor(
    private val backend: MediaBackend,
    val songs: List<Song>,
    /** Picked songs this library has no playlists for. */
    val skipped: Int = 0,
    private val isActive: () -> Boolean = { true },
    private val onChanged: (String) -> Unit = {},
    private val dressed: (Playlist) -> Playlist = { it },
) {
    private val writes = Mutex()
    private var allowedIds: Set<String> = emptySet()

    /** The playlists that take every one of the songs; picks from two accounts leave only the ones that mix sources. */
    suspend fun playlists(): List<Playlist> {
        val perSource = songs.distinctBy { it.id.substringBefore(MERGE_NAMESPACE_SEP, "") }.map { backend.playlistsForSong(it.id) }
        val shared = perSource.drop(1).fold(perSource.first()) { kept, next ->
            val ids = next.mapTo(HashSet()) { it.id }
            kept.filter { it.id in ids }
        }
        allowedIds = shared.mapTo(HashSet()) { it.id }
        return shared.map(dressed)
    }

    suspend fun add(playlistId: String): PlaylistWrite = writes.withLock {
        if (!isActive() || playlistId !in allowedIds) return@withLock PlaylistWrite(0, complete = false)
        val present = backend.collectionTracks("playlist", playlistId).mapTo(HashSet()) { it.id }
        val missing = songs.filterNot { it.id in present }
        if (!isActive()) return@withLock PlaylistWrite(0, complete = false)
        val added = writeInBatches(missing) { backend.addSongsToPlaylist(playlistId, it) }
        if (added > 0) onChanged(playlistId)
        PlaylistWrite(added, songs.size - missing.size, added == missing.size && skipped == 0)
    }

    /** Starts a playlist with the songs; picks from several sources go in one that can mix them. */
    suspend fun create(name: String): PlaylistWrite = writes.withLock {
        if (!isActive() || name.isBlank()) return@withLock PlaylistWrite(0, complete = false)
        val first = songs.take(WRITE_BATCH)
        val rest = songs.drop(WRITE_BATCH)
        val id = backend.createPlaylistWithId(name.trim(), first.map { it.id }) ?: backend.createMixedPlaylist(name.trim(), first)
            ?: return@withLock PlaylistWrite(0, complete = false)
        val added = first.size + writeInBatches(rest) { backend.addSongsToPlaylist(id, it) }
        onChanged(id)
        PlaylistWrite(added, complete = added == songs.size && skipped == 0)
    }
}

// servers take the ids in the request line, which only holds so many
internal const val WRITE_BATCH = 100

/** How many songs were written before a batch failed. */
internal suspend fun <T> writeInBatches(songs: List<T>, write: suspend (List<T>) -> Boolean): Int {
    var done = 0
    for (batch in songs.chunked(WRITE_BATCH)) {
        val written = try { write(batch) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { false }
        if (!written) break
        done += batch.size
    }
    return done
}
