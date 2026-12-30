package com.aurora.music.data.copying

import com.aurora.music.data.HistoryImports
import com.aurora.music.data.LocalPlaylist
import com.aurora.music.data.PlayEvent
import com.aurora.music.data.SavedTrack
import com.aurora.music.data.SmartPlaylist
import com.aurora.music.data.SongEdits
import com.aurora.music.util.TrackMatch

/** What came of putting one list into another. [grown] are entries that were there and changed, by [grownSongs] more and [cutSongs] fewer songs; [renamed] and [described] got another name or description. */
internal class Merged<T>(val list: List<T>, val added: Int, val same: Int, val grown: Int = 0, val grownSongs: Int = 0, val cutSongs: Int = 0, val renamed: Int = 0, val described: Int = 0, val changed: Boolean = added > 0)

/** [incoming] entries whose key isn't there yet, behind what is there or in front of it. */
internal fun <T, K> union(here: List<T>, incoming: List<T>, infront: Boolean = false, key: (T) -> K): Merged<T> {
    val known = here.mapTo(HashSet(), key)
    val fresh = incoming.filter { known.add(key(it)) }
    return Merged(if (fresh.isEmpty()) here else if (infront) fresh + here else here + fresh, fresh.size, incoming.size - fresh.size)
}

/** What the listener wrote about a playlist, and when that was. */
internal class Written<P>(val text: (P) -> String, private val at: (P) -> Long?, private val change: (P, String, Long?) -> P) {
    fun later(there: P, here: P): Boolean = (at(there) ?: 0L) > (at(here) ?: 0L)
    fun unknown(there: P, here: P): Boolean = at(there) == null && at(here) == null
    fun put(to: P, from: P): P = change(to, text(from), at(from))
}

/**
 * Works the same for playlists of files and for those kept for a service, which store their songs differently. A playlist
 * that is on both devices has one id, and each song in it follows the device that changed it last. So what was added and
 * removed on either side since they were last copied is kept, whichever way the copy goes. The last name and description given to it count.
 */
internal class PlaylistMerge<P>(
    private val id: (P) -> String,
    private val songs: (P) -> List<String>,
    private val edited: (P) -> Map<String, Long>?,
    private val name: Written<P>,
    private val description: Written<P>,
    private val join: (mine: P, theirs: P, songs: List<String>, edited: Map<String, Long>?) -> P,
) {
    fun merge(here: List<P>, incoming: List<P>): Merged<P> {
        val out = ArrayList(here)
        val at = HashMap<String, Int>()
        here.forEachIndexed { i, p -> at.putIfAbsent(id(p), i) }
        var added = 0; var same = 0; var grown = 0; var grownSongs = 0; var cutSongs = 0; var renamed = 0; var described = 0
        for (p in incoming) {
            val ids = songs(p)
            val i = at[id(p)]
            if (i != null) {
                val mine = out[i]
                val before = songs(mine)
                val known = before.toSet()
                val theirs = ids.toSet()
                val kept = before.filter { it in theirs || !removed(it, edited(p), edited(mine)) }
                val more = theirs.filter { it !in known && !removed(it, edited(mine), edited(p)) }
                val now = kept + more
                out[i] = join(mine, p, now, SongEdits.trimmed(SongEdits.later(edited(mine), edited(p)), now.toSet()))
                val newer = name.text(p).isNotBlank() && name.later(p, mine)
                if (newer) out[i] = name.put(out[i], p)
                // one from before the times were kept only fills an empty place
                val fills = description.unknown(p, mine) && description.text(mine).isBlank() && description.text(p).isNotBlank()
                if (fills || description.later(p, mine)) out[i] = description.put(out[i], p)
                val otherName = name.text(out[i]) != name.text(mine)
                val otherText = description.text(out[i]) != description.text(mine)
                if (otherName) renamed++
                if (otherText) described++
                if (more.isNotEmpty() || kept.size != before.size) { grown++; grownSongs += more.size; cutSongs += before.size - kept.size }
                else if (!otherName && !otherText) same++
                continue
            }
            // made by hand on both devices, or imported on both
            val twin = ids.isNotEmpty() && here.any { name.text(it).trim().equals(name.text(p).trim(), ignoreCase = true) && songs(it).toSet().containsAll(ids) }
            if (twin) { same++; continue }
            at[id(p)] = out.size
            out += p
            added++
        }
        return Merged(out, added, same, grown, grownSongs, cutSongs, renamed, described, changed = out != here)
    }

    // without a time of its own it is a song that side never had
    private fun removed(song: String, there: Map<String, Long>?, here: Map<String, Long>?): Boolean = there?.get(song)?.let { it >= (here?.get(song) ?: 0L) } == true
}

internal val localPlaylistMerge = PlaylistMerge<LocalPlaylist>({ it.id }, { it.trackIds.orEmpty() }, { it.edited },
    Written({ it.title.orEmpty() }, { it.named }) { p, title, at -> p.copy(title = title, named = at) },
    Written({ it.subtitle.orEmpty() }, { it.described }) { p, text, at -> p.copy(subtitle = text, described = at) }) { mine, theirs, ids, edited ->
    val lent: List<SavedTrack> = (mine.foreign.orEmpty() + theirs.foreign.orEmpty()).distinctBy { it.id }
    val kept = ids.toSet()
    mine.copy(trackIds = ids, foreign = lent.filter { it.id in kept }.ifEmpty { if (mine.foreign == null) null else emptyList() }, edited = edited)
}

/** A smart playlist has rules instead of songs, so the version that was changed last counts as a whole. */
internal fun mergeSmart(here: List<SmartPlaylist>, incoming: List<SmartPlaylist>): Merged<SmartPlaylist> {
    val out = ArrayList(here)
    var added = 0; var same = 0; var renewed = 0
    for (p in incoming) {
        val i = out.indexOfFirst { it.id == p.id }
        if (i < 0) { out += p; added++; continue }
        val mine = out[i]
        val newer = (p.changedAt ?: 0L) > (mine.changedAt ?: 0L)
        if (newer) out[i] = p
        if (newer && !p.sameAs(mine)) renewed++ else same++
    }
    val changed = out != here
    return Merged(if (changed) out else here, added, same, grown = renewed, changed = changed)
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
