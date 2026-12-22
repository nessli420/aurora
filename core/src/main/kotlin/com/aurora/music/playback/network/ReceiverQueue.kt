package com.aurora.music.playback.network

/** The entry that plays after [index], or null at the end of the queue. [repeatMode] is Player's: 1 the song, 2 the queue. */
fun followingIndex(index: Int, size: Int, repeatMode: Int): Int? = when {
    size == 0 -> null
    repeatMode == 1 -> index
    index + 1 < size -> index + 1
    repeatMode == 2 -> 0
    else -> null
}

/** How many songs fit: an Aurora receiver keeps a copy of each of them, the others get one at a time. */
fun queueLimit(ownsQueue: Boolean): Int = if (ownsQueue) 100 else 10_000

/** The part of a queue of [size] songs that is sent when only [max] fit: from the song at [start] on, or the last ones. */
fun queueWindow(size: Int, start: Int, max: Int): IntRange {
    val from = start.coerceIn(0, (size - max).coerceAtLeast(0))
    return from until minOf(size, from + max)
}

/**
 * The receiver's queue as it is shown here: its own order, with the songs it is still [waiting] for kept behind the
 * song they follow in the [local] queue. One that has just arrived there stays in place too until it is sorted in.
 */
fun <T> withWaiting(remote: List<T>, local: List<T>, waiting: Set<T>): List<T> {
    if (waiting.isEmpty()) return remote
    val merged = remote.filterTo(mutableListOf()) { it !in waiting }
    local.forEachIndexed { index, entry ->
        if (entry !in waiting) return@forEachIndexed
        val before = local.subList(0, index).lastOrNull { it in merged }
        merged.add(if (before == null) 0 else merged.indexOf(before) + 1, entry)
    }
    return merged
}
