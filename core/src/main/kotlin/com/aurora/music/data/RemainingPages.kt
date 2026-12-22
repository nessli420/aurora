package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** What a list of [total] songs has beyond those [loaded], page by page and without the hidden ones. */
fun MusicRepository.remainingPages(kind: String, id: String, loaded: List<Song>, total: Int): Flow<List<Song>> = flow {
    val have = loaded.mapTo(HashSet()) { it.id }
    var offset = loaded.size
    while (offset < total) {
        val page = try { detailPage(kind, id, offset) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { emptyList() }
        if (page.isEmpty()) break
        emit(playable(kind, id, page.filter { it.id.isNotEmpty() && have.add(it.id) }))
        offset += page.size
        delay(180) // stay clear of spotify rate limit
    }
}
