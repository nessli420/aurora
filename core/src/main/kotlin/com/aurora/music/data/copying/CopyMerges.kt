package com.aurora.music.data.copying

import com.aurora.music.data.HistoryImports
import com.aurora.music.data.LocalPlaylist
import com.aurora.music.data.PlayEvent
import com.aurora.music.data.SavedTrack
import com.aurora.music.util.TrackMatch

/** What came of putting one list into another. Nothing that was there is ever missing from [list]. */
internal class Merged<T>(val list: List<T>, val added: Int, val same: Int, val grown: Int = 0, val grownSongs: Int = 0)

/** [incoming] entries whose key isn't there yet, behind what is there or in front of it. */
internal fun <T, K> union(here: List<T>, incoming: List<T>, infront: Boolean = false, key: (T) -> K): Merged<T> {
    val known = here.mapTo(HashSet(), key)
    val fresh = incoming.filter { known.add(key(it)) }
    return Merged(if (fresh.isEmpty()) here else if (infront) fresh + here else here + fresh, fresh.size, incoming.size - fresh.size)
}

/** Works the same for playlists of files and for those kept for a service, which store their songs differently. */
internal class PlaylistMerge<P>(private val id: (P) -> String, private val title: (P) -> String, private val songs: (P) -> List<String>, private val join: (P, P) -> P) {
    fun merge(here: List<P>, incoming: List<P>): Merged<P> {
        val out = ArrayList(here)
        val at = HashMap<String, Int>()
        here.forEachIndexed { i, p -> at.putIfAbsent(id(p), i) }
        var added = 0; var same = 0; var grown = 0; var grownSongs = 0
        for (p in incoming) {
            val ids = songs(p)
            val i = at[id(p)]
            if (i != null) {
                val known = songs(out[i]).toSet()
                val more = ids.filterNot { it in known }.distinct().size
                if (more == 0) same++ else { out[i] = join(out[i], p); grown++; grownSongs += more }
                continue
            }
            // made by hand on both devices, or imported on both
            val twin = ids.isNotEmpty() && here.any { title(it).trim().equals(title(p).trim(), ignoreCase = true) && songs(it).toSet().containsAll(ids) }
            if (twin) { same++; continue }
            at[id(p)] = out.size
            out += p
            added++
        }
        return Merged(out, added, same, grown, grownSongs)
    }
}

internal val localPlaylistMerge = PlaylistMerge<LocalPlaylist>({ it.id }, { it.title.orEmpty() }, { it.trackIds.orEmpty() }) { mine, theirs ->
    val lent: List<SavedTrack> = mine.foreign.orEmpty()
    val known = lent.mapTo(HashSet()) { it.id }
    mine.copy(trackIds = (mine.trackIds.orEmpty() + theirs.trackIds.orEmpty()).distinct(),
        foreign = (lent + theirs.foreign.orEmpty().filter { it.id !in known }).ifEmpty { null })
}

/** [add] are plays this device doesn't have; [longer] plays it has a shorter count of, old to new. */
internal class HistoryAdditions(val add: List<PlayEvent>, val longer: List<Pair<PlayEvent, PlayEvent>>, val same: Int, val leftOut: Int)

internal object HistoryMerge {
    /**
     * A play is the same one when its song started at the same moment. An export of a service that was imported on one
     * device also lists what the other one recorded itself, at slightly other times, so those are compared by overlap.
     */
    fun additions(here: List<PlayEvent>, incoming: List<PlayEvent>, max: Int): HistoryAdditions {
        val byTime = HashMap<Long, Any>(here.size * 2)
        fun note(e: PlayEvent) {
            when (val old = byTime[e.timestamp]) {
                null -> byTime[e.timestamp] = e
                is PlayEvent -> byTime[e.timestamp] = arrayListOf(old, e)
                else -> @Suppress("UNCHECKED_CAST") (old as ArrayList<PlayEvent>).add(e)
            }
        }
        fun at(time: Long): List<PlayEvent> = when (val found = byTime[time]) {
            null -> emptyList()
            is PlayEvent -> listOf(found)
            else -> @Suppress("UNCHECKED_CAST") (found as ArrayList<PlayEvent>)
        }
        here.forEach(::note)
        val overlaps = HistoryImports.Overlaps(here, incoming)
        val add = ArrayList<PlayEvent>()
        val longer = ArrayList<Pair<PlayEvent, PlayEvent>>()
        val fresh = HashSet<PlayEvent>()
        var same = 0
        for (e in incoming) {
            val twin = at(e.timestamp).firstOrNull { it.songId == e.songId || TrackMatch.identity((it.title as String?).orEmpty()) == TrackMatch.identity(e.title) }
            if (twin != null) {
                same++
                // copied while it was still playing
                val heard = e.listenedMs
                val before = twin.listenedMs
                if (heard != null && before != null && heard > before && twin.origin == null && e.origin == null && twin !in fresh)
                    longer += twin to twin.copy(listenedMs = heard)
                continue
            }
            if (overlaps.has(e)) { same++; continue }
            note(e)
            fresh += e
            add += e
        }
        val room = (max - here.size).coerceAtLeast(0)
        val fit = add.sortedByDescending { it.timestamp }.take(room)
        return HistoryAdditions(fit, longer, same, add.size - fit.size)
    }
}
