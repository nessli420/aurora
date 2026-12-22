package com.aurora.music.data

import com.aurora.music.model.Song

// switching merged libraries on or off changes the prefix of a song's id, so plays and downloads are also found
// without it. two servers can number their songs alike, so the title and artist have to agree then
internal fun unmergedKey(id: String, title: String, artist: String) =
    "${stripMergeNamespace(id)}\n${title.trim().lowercase()}\n${artist.trim().lowercase()}"

internal val PlayEvent.keys: List<String> get() = listOf(songId, unmergedKey(songId, title, artist))
internal val Song.keys: List<String> get() = listOf(id, unmergedKey(id, title, artist))

/** How often each song was played here. Read it with [playsOf]. */
fun countPlays(events: List<PlayEvent>): Map<String, Int> {
    val counts = HashMap<String, Int>()
    for (event in events) if (event.qualifiesAsPlay) for (key in event.keys) counts[key] = (counts[key] ?: 0) + 1
    return counts
}

fun Map<String, Int>.playsOf(song: Song): Int = if (isEmpty()) 0 else song.keys.maxOf { this[it] ?: 0 }
