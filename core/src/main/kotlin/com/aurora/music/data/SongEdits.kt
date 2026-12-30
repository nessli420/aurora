package com.aurora.music.data

/**
 * When the listener last put a song in a playlist or took it out, by song id. A song with a time that isn't in the list
 * was taken out. That is how a copy on another device tells a song that was removed from one it never had.
 */
internal object SongEdits {
    // how many removed songs a playlist remembers
    private const val MAX_REMOVED = 2_000

    /** [times] after the listener changed the songs from [before] to [after]. */
    fun noted(times: Map<String, Long>?, before: List<String>, after: List<String>, now: Long = System.currentTimeMillis()): Map<String, Long>? {
        val old = before.toSet()
        val new = after.toSet()
        val changed = (old - new) + (new - old)
        if (changed.isEmpty()) return times
        // later than all that is known, also when the clock of the other device runs ahead
        val at = maxOf(now, (times?.values?.maxOrNull() ?: 0L) + 1)
        return trimmed(times.orEmpty() + changed.associateWith { at }, new)
    }

    fun later(a: Map<String, Long>?, b: Map<String, Long>?): Map<String, Long> {
        if (a.isNullOrEmpty()) return b.orEmpty()
        val out = LinkedHashMap(a)
        b?.forEach { (id, at) -> out.merge(id, at, ::maxOf) }
        return out
    }

    /** The same songs under other ids. */
    fun renamed(times: Map<String, Long>?, name: (String) -> String?): Map<String, Long>? {
        if (times.isNullOrEmpty()) return times
        val out = LinkedHashMap<String, Long>()
        for ((id, at) in times) name(id)?.let { out.merge(it, at, ::maxOf) }
        return out.ifEmpty { null }
    }

    // when a name or description was last changed, a save without a new one doesn't count
    fun written(at: Long?, before: String?, after: String?, now: Long = System.currentTimeMillis()): Long? =
        if (before.orEmpty() == after.orEmpty()) at else maxOf(now, (at ?: 0L) + 1)

    fun trimmed(times: Map<String, Long>, songs: Set<String>): Map<String, Long>? {
        val removed = times.filterKeys { it !in songs }
        val kept = if (removed.size <= MAX_REMOVED) times
            else times - removed.entries.sortedByDescending { it.value }.drop(MAX_REMOVED).map { it.key }.toSet()
        return kept.ifEmpty { null }
    }
}
