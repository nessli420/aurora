package com.aurora.music.data

import com.aurora.music.model.Song

/** What hiding a song or blocking an artist takes out of [queue], so an undo can put it back. */
class DroppedSongs(val queue: List<Song>, hides: (Song) -> Boolean) {
    val indices: List<Int> = queue.indices.filter { hides(queue[it]) }
    private val left = (queue.indices - indices.toSet()).map { queue[it].id }

    /** The songs to insert at each index, front to back. None once the player has another queue; songs added behind it don't count. */
    fun missingFrom(now: List<String>): List<Pair<Int, List<Song>>> {
        if (if (left.isEmpty()) now.isNotEmpty() else now.take(left.size) != left) return emptyList()
        val runs = ArrayList<Pair<Int, MutableList<Song>>>()
        for (index in indices) {
            val run = runs.lastOrNull()?.takeIf { (start, songs) -> start + songs.size == index }
            if (run != null) run.second += queue[index] else runs += index to mutableListOf(queue[index])
        }
        return runs
    }

    /** [order] with these songs where [known] has them again, behind the one that comes before them there. */
    fun placed(order: List<String>, known: List<String>): List<String> {
        val back = indices.mapTo(HashSet()) { queue[it].id }
        val there = order.toHashSet()
        val behind = HashMap<String?, ArrayList<String>>()
        var last: String? = null
        for (id in known) if (id in there) last = id else if (id in back) behind.getOrPut(last) { ArrayList() } += id
        return behind.remove(null).orEmpty() + order.flatMap { id -> listOf(id) + behind.remove(id).orEmpty() }
    }
}
