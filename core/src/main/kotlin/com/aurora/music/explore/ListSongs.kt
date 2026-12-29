package com.aurora.music.explore

import com.aurora.music.data.DetailData
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.isImportedSongId
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlin.math.ln
import kotlin.random.Random

// everything a page has; an artist is what their page plays, not every album
internal suspend fun CoroutineScope.songsOf(list: DigList, repository: MusicRepository, page: suspend () -> DetailData?): List<Song> {
    val played = if (list.kind == "artist") page()?.tracks.orEmpty() else emptyList()
    return played.ifEmpty { within(READ_MS) { repository.allTracks(list.kind, list.id) }.orEmpty() }.ifEmpty { page()?.tracks.orEmpty() }
}

// a handful out of a whole list, more often by the artists it has most of
internal fun standFor(songs: List<Song>, count: Int): List<Song> {
    val byArtist = songs.filter { ExploreEngine.isSong(it) && !isImportedSongId(it.id) }.distinctBy(ExploreEngine::trackKey).groupBy { ExploreEngine.artistKey(it.artist) }.values
        .sortedByDescending { ln(Random.nextDouble().coerceAtLeast(1e-9)) / it.size }.map { it.shuffled() }
    return (0 until (byArtist.maxOfOrNull { it.size } ?: 0)).asSequence().flatMap { i -> byArtist.asSequence().mapNotNull { it.getOrNull(i) } }.take(count).toList()
}

internal const val READ_MS = 30_000L
