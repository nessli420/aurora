package com.aurora.music.explore

import com.aurora.music.data.EverySource
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.ServerType
import com.aurora.music.data.isImportedSongId
import com.aurora.music.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

// what the sources play after a song, for whatever goes on from one song to others
internal class SongRadios(private val repository: MusicRepository, private val sources: EverySource, private val explore: () -> ExploreState) {
    // one account of a service is enough to ask what goes with a song
    fun asked(): List<EverySource.Source> {
        val off = explore().off
        val all = sources.all()
        val on = all.filter { it.key !in off }.ifEmpty { all }
        return on.filter { it.isCatalogue }.distinctBy { it.type } + on.filter { !it.isCatalogue && it.type != ServerType.LOCAL }
    }

    fun isFrom(song: Song, source: EverySource.Source) = sources.of(song.id)?.key == source.key && !isImportedSongId(song.id)

    // [own] is the song as [source] has it
    suspend fun after(own: Song, source: EverySource.Source): List<Song> =
        fitting(source.backend.radio(own.id).take(LENGTH).filter { Versions.isSeasonal(own) || !Versions.isSeasonal(it) }, own, source).map { repository.filed(it, source.backend) }

    // soundcloud slips a song hardly anybody plays in between the hits, and it is rarely anything like them
    private fun fitting(songs: List<Song>, to: Song, source: EverySource.Source): List<Song> {
        if (source.type != ServerType.SOUNDCLOUD) return songs
        fun known(song: Song) = source.reach(song.id)?.let(DigScale::popularity)
        val usual = (songs + to).mapNotNull(::known).sorted().let { it.getOrNull(it.size / 2) } ?: return songs
        return songs.filter { (known(it) ?: usual) >= usual - SLIPPED_IN }
    }

    // it calls anything related to what a label delivered and hardly anybody plays there
    fun speaksFor(own: Song, source: EverySource.Source): Boolean {
        val plays = source.plays(own.id)?.takeIf { source.type == ServerType.SOUNDCLOUD } ?: return true
        return plays >= PLAYED_THERE || (source.reach(own.id) ?: 0) < plays * DELIVERED
    }

    private companion object {
        const val LENGTH = 40
        // points less known than the middle of a radio, 100 times fewer plays
        const val SLIPPED_IN = 28
        const val PLAYED_THERE = 5_000
        // an upload by a listener or the artist reaches less than this many times its plays, one by a label more
        const val DELIVERED = 10
    }
}

// some sources block instead of suspending, so the wait is bounded rather than the work itself
internal suspend fun <T : Any> CoroutineScope.within(ms: Long, block: suspend () -> T?): T? {
    val work = async { block() }
    return try { withTimeoutOrNull(ms) { work.await() } }
    catch (_: CancellationException) {
        // a time limit of the source itself ends its answer, not this
        currentCoroutineContext().ensureActive()
        null
    } catch (_: Exception) { null } finally { if (!work.isCompleted) work.cancel() }
}
