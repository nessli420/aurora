package com.aurora.music.data

import java.util.TreeMap
import kotlin.random.Random

/** Where the songs of a long list go that arrive once it plays, whatever was added, moved or removed since. "Listed" are those of the list. */
object QueueFill {
    /** The place of the songs that follow, or null when nothing of the list is left. Songs somebody put in at the end stay behind them. */
    fun following(size: Int, current: Int, listed: (Int) -> Boolean): Int? {
        val last = (size - 1 downTo 0).firstOrNull(listed) ?: return null
        // the list has played up to here, so what comes next was put there by hand
        return if (last > current) last + 1 else size
    }

    /** The place of the songs that go before the first one here. */
    fun preceding(size: Int, current: Int, listed: (Int) -> Boolean): Int? = (0 until size).firstOrNull(listed)?.coerceAtMost(current)

    /** What is still to come of a shuffled list. The next song stays where it is, it may be loading already, and so do songs picked to play next. */
    fun ahead(size: Int, current: Int, listed: (Int) -> Boolean): IntRange? {
        val end = following(size, current, listed) ?: return null
        val picked = (current + 1 until end).firstOrNull(listed) ?: end
        return maxOf(picked, current + 2).coerceAtMost(end) until end
    }

    /**
     * A shuffled queue back in the order of its list, as the index each song has now. [place] is where one stands in the list, or null when
     * somebody put it in: up to the next song of the list those stay behind the one they follow, any others go to the end.
     */
    fun inOrder(size: Int, current: Int, place: (Int) -> Int?): List<Int> {
        val places = List(size, place)
        val last = places.indexOfLast { it != null }
        val listed = TreeMap<Int, ArrayList<Int>>()
        val end = ArrayList<Int>()
        var follows = -1
        var near = true
        places.forEachIndexed { index, at ->
            if (at != null) {
                follows = at
                near = near && index <= current
            }
            (if (at != null || near && index < last) listed.getOrPut(follows) { ArrayList() } else end).add(index)
        }
        return listed.values.flatten() + end
    }

    /** [more] at random places between the songs [ahead], which keep their order. */
    fun <T> mix(ahead: List<T>, more: List<T>, random: Random = Random): List<T> {
        val left = ahead.iterator()
        val right = more.shuffled(random).iterator()
        var a = ahead.size
        var b = more.size
        return List(a + b) { if (random.nextInt(a + b) < a) left.next().also { a-- } else right.next().also { b-- } }
    }
}
