package com.aurora.music.explore

import com.aurora.music.data.EverySource
import com.aurora.music.data.LOCAL_PLAYLIST_PREFIX
import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.ServerType
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

// puts a song where the listener wants it, whatever source it came from, and takes it out again
class SongKeeper(private val repository: MusicRepository, private val sources: EverySource) {
    class Outcome(val saved: DigSaved, val place: DigPlace? = null)

    // one after the other, so two likes in a row don't make two new playlists
    private val turn = Mutex()
    private val twins = ConcurrentHashMap<String, Song>()
    // what was added here, and so may be taken out again
    private val added = ConcurrentHashMap<String, Song>()

    // every heart and playlist there is to choose from, one source after the other
    suspend fun places(sample: Song): List<DigPlace> = coroutineScope {
        val all = sources.all()
        val own = async { quietly { repository.allPlaylists() }.orEmpty().filter(::isOurs).map { of(it, OURS, "Aurora") } }
        val theirs = all.filter { it.type != ServerType.LOCAL }.map { source ->
            async {
                val label = labelOf(source, all)
                val hearts = if (source.likes) listOf(DigPlace(DigPlace.Kind.LIKED, source.key, label = label)) else emptyList()
                val lists = if (!source.isOwn) emptyList() else quietly {
                    // only spotify looks at the song, to tell which of its playlists can be edited
                    val id = if (source.type == ServerType.SPOTIFY) twinOn(source, sample, emptyMap())?.id else source.idOf("0")
                    if (id == null) source.backend.allPlaylists() else source.backend.playlistsForSong(id)
                }.orEmpty().filterNot(::isOurs).distinctBy { it.id }.map { of(repository.filed(it, source.backend), source.key, label) }
                hearts + lists
            }
        }
        theirs.awaitAll().flatten().sortedBy { it.kind } + own.await()
    }

    private fun of(playlist: Playlist, source: String, label: String) =
        DigPlace(DigPlace.Kind.PLAYLIST, source, playlist.id, playlist.title, label, playlist.coverUrl, playlist.songCount)

    private fun isOurs(playlist: Playlist) = playlist.id.substringAfter(MERGE_NAMESPACE_SEP).startsWith(LOCAL_PLAYLIST_PREFIX)

    private fun labelOf(source: EverySource.Source, all: List<EverySource.Source>) =
        if (all.count { it.type == source.type } > 1 && source.isOwn) "${source.label} · ${source.session.username}" else source.label

    // what a place has already, so it isn't offered again
    suspend fun held(place: DigPlace): List<Song> = quietly {
        when {
            place.kind != DigPlace.Kind.PLAYLIST -> emptyList()
            place.source == OURS -> repository.detail("playlist", place.id)?.tracks
            else -> sources.all().firstOrNull { it.key == place.source }?.backend?.collectionTracks("playlist", place.id)
        }
    }.orEmpty()

    // [copies] are the same recording on other sources, as far as they came by already
    suspend fun keep(song: Song, copies: Map<String, Song>, place: DigPlace): Outcome = turn.withLock {
        try {
            when (place.kind) {
                DigPlace.Kind.NEW -> repository.savePlaylistCopy(place.title, listOf(song))?.let { id ->
                    val made = place.copy(kind = DigPlace.Kind.PLAYLIST, source = OURS, id = id, label = "Aurora", art = song.artworkUrl, count = 1)
                    added[mark(song, made)] = song
                    Outcome(DigSaved.SAVED, made)
                } ?: Outcome(DigSaved.FAILED)
                else -> Outcome(put(song, copies, place))
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            AppLog.w("Dig", "not saved: ${e.message}")
            Outcome(DigSaved.FAILED)
        }
    }

    private suspend fun put(song: Song, copies: Map<String, Song>, place: DigPlace): DigSaved {
        val target = if (place.source == OURS) song else {
            val source = sources.all().firstOrNull { it.key == place.source } ?: return DigSaved.FAILED
            twinOn(source, song, copies) ?: return DigSaved.NOT_THERE
        }
        val had = if (place.kind == DigPlace.Kind.LIKED) isLiked(target, place) else false
        if (had == true) return DigSaved.SAVED
        val done = when {
            place.kind == DigPlace.Kind.LIKED -> repository.like(target, true)
            isInLibrary(place) -> repository.addSongsToPlaylist(place.id, listOf(target))
            else -> backendOf(place)?.addSongsToPlaylist(place.id, listOf(target)) == true
        }
        // when nobody could say whether it was liked before, taking it back leaves it
        if (done && had == false) added[mark(song, place)] = target
        return if (done) DigSaved.SAVED else DigSaved.FAILED
    }

    private suspend fun isLiked(song: Song, place: DigPlace): Boolean? = quietly {
        val source = sources.all().firstOrNull { it.key == place.source }
        source?.let { song.id in if (it.isCatalogue) it.backend.likedSongIds(listOf(song.id)) else it.backend.starredIds() }
    }

    // takes out only what was put there here
    suspend fun drop(song: Song, place: DigPlace): Boolean = turn.withLock {
        val target = added.remove(mark(song, place)) ?: return@withLock true
        try {
            when {
                place.kind == DigPlace.Kind.LIKED -> repository.like(target, false)
                isInLibrary(place) -> repository.removeFromPlaylist(place.id, listOf(target)).complete
                else -> backendOf(place)?.removeFromPlaylist(place.id, listOf(target.id)) == true
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    }

    private fun mark(song: Song, place: DigPlace) = place.key + "\u0000" + song.id
    private fun isInLibrary(place: DigPlace) = place.source == OURS || sources.all().firstOrNull { it.key == place.source }?.inLibrary == true
    private fun backendOf(place: DigPlace) = sources.all().firstOrNull { it.key == place.source }?.backend

    private suspend fun twinOn(source: EverySource.Source, song: Song, copies: Map<String, Song>): Song? {
        if (sources.of(song.id)?.key == source.key) return song
        copies[source.key]?.let { return it }
        val mark = source.key + "\u0000" + song.id
        return twins[mark] ?: withTimeoutOrNull(TWIN_MS) { source.copyOf(song) }?.also { twins[mark] = it }
    }

    private suspend fun <T> quietly(block: suspend () -> T?): T? = try { withTimeoutOrNull(LIST_MS) { block() } }
        catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    companion object {
        const val OURS = "aurora"
        private const val TWIN_MS = 10_000L
        private const val LIST_MS = 25_000L
    }
}
