package com.aurora.music.data

import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

// the stars or the feeling a version had before the open rating sheet gave it others
data class Before(
    val kind: RatingKind,
    // in aurora, null for none
    val here: Int?,
    // on the website, null until that is read
    val there: Int?,
    // it got what was given to the version picked before it
    val moved: Boolean = false,
    // the last one given wasn't the one seen here, so taking it away says nothing about that
    val slip: Boolean = false,
) {
    fun given(value: Int) = if (value == 0) this else copy(slip = value != here)

    // with [now] nothing is left of what was given
    fun undone(now: Int): Boolean = now == if (moved) 0 else here ?: 0

    // what replaces [now] when that was meant for another version, null for nothing; taking away what was seen here was no mistake
    fun back(now: Int): Int? = there.takeIf { it != now && (now != 0 || moved || slip || it != (here ?: 0)) }
}

// what songs and albums are on musicbrainz, and how the listener rated them
class Ratings(dir: File, persist: (File, ByteArray) -> Unit = ::persistBackupFileAtomically) : BackupPart {
    // [matched] by title, the rest by mbid; 0 is a rating that was taken back
    data class Saved(
        val matched: Map<String, List<Matched>> = emptyMap(),
        val stars: Map<String, Int> = emptyMap(),
        val feelings: Map<String, Int> = emptyMap(),
        val community: Map<String, CommunityRating> = emptyMap(),
        // whose stars and feelings these are, null while nobody signed in
        val musicBrainz: String? = null,
        val listenBrainz: String? = null,
        // also there for a sheet that android opens again after it closed the app
        val starsBefore: Map<String, Before> = emptyMap(),
        val feelingsBefore: Map<String, Before> = emptyMap(),
    )

    // the same as gson reads it, where anything can be missing
    private class Read(val matched: Map<String, List<ReadMatched?>?>? = null, val stars: Map<String, Int?>? = null, val feelings: Map<String, Int?>? = null, val community: Map<String, CommunityRating?>? = null,
        val musicBrainz: String? = null, val listenBrainz: String? = null, val starsBefore: Map<String, ReadBefore?>? = null, val feelingsBefore: Map<String, ReadBefore?>? = null) {
        fun saved() = Saved(
            whole(matched) { all -> all.mapNotNull { it?.matched() }.ifEmpty { null } },
            whole(stars) { stars -> stars.takeIf { it in 0..5 } },
            whole(feelings) { feeling -> feeling.takeIf { it in -1..1 } },
            whole(community) { it },
            musicBrainz, listenBrainz,
            whole(starsBefore) { it.before() }, whole(feelingsBefore) { it.before() },
        )

        private fun <A : Any, B : Any> whole(read: Map<String, A?>?, value: (A) -> B?): Map<String, B> =
            read.orEmpty().entries.mapNotNull { (key, found) -> found?.let(value)?.let { key to it } }.toMap()
    }

    private class ReadBefore(val kind: RatingKind? = null, val here: Int? = null, val there: Int? = null, val moved: Boolean = false, val slip: Boolean = false) {
        fun before() = kind?.let { Before(it, here, there, moved, slip) }
    }

    private class ReadMatched(val target: ReadTarget? = null, val picked: Boolean = false, val ids: Set<String>? = null, val place: String? = null, val names: Set<String>? = null) {
        fun matched() = target?.target()?.let { Matched(it, picked, ids.orEmpty(), place, names.orEmpty()) }
    }

    private class ReadTarget(val kind: RatingKind? = null, val mbid: String? = null, val title: String? = null, val artist: String? = null,
        val album: String? = null, val year: Int = 0, val lengthSec: Int = 0, val note: String? = null, val releases: Set<String>? = null) {
        fun target() = if (kind == null || mbid.isNullOrBlank()) null
            else RatingTarget(kind, mbid, title.orEmpty(), artist.orEmpty(), album.orEmpty(), year, lengthSec, note.orEmpty(), releases.orEmpty())
    }

    private val file = File(dir, "ratings.json")
    private val writer = StoreWriter(file, persist) { json(_saved.value) }
    private val gson = Gson()
    private val lock = Any()
    private val _saved = MutableStateFlow(readStoreFile(file) { gson.fromJson(it.readText(), Read::class.java)?.saved() } ?: Saved())
    val saved: StateFlow<Saved> = _saved.asStateFlow()

    internal fun known(seen: Seen, asked: Boolean = false): Matched? = _saved.value.matched.known(seen, asked)

    internal fun setMatch(seen: Seen, target: RatingTarget, picked: Boolean = false, offered: Boolean = false) =
        change { it.copy(matched = it.matched.with(seen, target, picked, offered)).limited() }

    // 0 for none, null when nothing is known
    fun setStars(mbid: String, stars: Int?) = change { it.copy(stars = it.stars.withRating(mbid, stars)) }

    // 0 for neither, null when nothing is known
    fun setFeeling(mbid: String, feeling: Int?) = change { it.copy(feelings = it.feelings.withRating(mbid, feeling)) }

    fun setStarsBefore(mbid: String, before: Before?) = change { it.copy(starsBefore = it.starsBefore.with(mbid, before)) }

    fun setFeelingBefore(mbid: String, before: Before?) = change { it.copy(feelingsBefore = it.feelingsBefore.with(mbid, before)) }

    // null when nobody rated it
    fun setCommunity(mbid: String, rating: CommunityRating?) = change { it.copy(community = it.community.with(mbid, rating).newest()) }

    // musicbrainz has [from] as [to] now, which keeps a rating of its own
    fun move(from: String, to: String) = change { it.copy(
        matched = it.matched.mapValues { (_, all) -> all.map { one -> if (one.target.mbid == from) one.copy(target = one.target.copy(mbid = to)) else one } },
        stars = it.stars.moved(from, to), feelings = it.feelings.moved(from, to), community = it.community - from,
    ) }

    // [name] signed in, so stars that came from somebody else's backup go
    fun starsBelongTo(name: String) = change { (if (it.musicBrainz.allows(name)) it else it.withoutStars()).copy(musicBrainz = name) }

    fun feelingsBelongTo(name: String) = change { (if (it.listenBrainz.allows(name)) it else it.withoutFeelings()).copy(listenBrainz = name) }

    fun forgetStars() = change { it.withoutStars().copy(musicBrainz = null) }.also { forgetCopies() }

    fun forgetFeelings() = change { it.withoutFeelings().copy(listenBrainz = null) }.also { forgetCopies() }

    // what was put aside unread holds them too
    private fun forgetCopies() = unreadableCopies(file).forEach { it.delete() }

    fun flushNow(): Boolean = writer.flushNow()

    private fun change(next: (Saved) -> Saved) = synchronized(lock) {
        val changed = next(_saved.value)
        if (changed != _saved.value) {
            _saved.value = changed
            writer.changed()
        }
    }

    private fun json(saved: Saved) = gson.toJson(saved).toByteArray(Charsets.UTF_8)

    override val backupName = "ratings"

    override fun exportBackup(device: LocalCatalog?): String? =
        _saved.value.own().takeIf { it.copy(musicBrainz = null, listenBrainz = null) != Saved() }?.let { String(json(it), Charsets.UTF_8) }

    // what was rated or taken back here is newer than the backup, so it stays
    override fun restoreBackup(json: String): () -> Boolean = synchronized(lock) {
        val backup = requireNotNull(gson.fromJson(json, Read::class.java)).saved()
        val old = _saved.value
        val stars = takes(old.musicBrainz, old.stars, backup.musicBrainz)
        val feelings = takes(old.listenBrainz, old.feelings, backup.listenBrainz)
        val next = old.copy(
            matched = old.matched.restored(backup.matched) { old.rated(it) },
            stars = if (stars) backup.stars + old.stars else old.stars,
            feelings = if (feelings) backup.feelings + old.feelings else old.feelings,
            musicBrainz = if (stars) backup.musicBrainz else old.musicBrainz,
            listenBrainz = if (feelings) backup.listenBrainz else old.listenBrainz,
        ).limited()
        replace(next)
        return {
            synchronized(lock) {
                val now = _saved.value
                (now.own() == next.own()).also { if (it) replace(old.copy(community = now.community)) }
            }
        }
    }

    private fun replace(next: Saved) {
        writer.replace(json(next))
        _saved.value = next
    }

    private companion object {
        const val MAX_KEPT = 2000

        // without what everybody else thinks, which musicbrainz can tell again, and what only an open sheet needs
        fun Saved.own() = copy(community = emptyMap(), starsBefore = emptyMap(), feelingsBefore = emptyMap())

        // an average can still hold one of them, but nobody here knows it any more
        fun Saved.withoutStars() = copy(stars = emptyMap(), starsBefore = emptyMap(), community = community.mapValues { it.value.copy(mine = null) })

        fun Saved.withoutFeelings() = copy(feelings = emptyMap(), feelingsBefore = emptyMap())

        // the match of something rated stays, or its stars would be gone from the screen
        fun Saved.limited() = copy(matched = matched.newest { all -> all.any { rated(it.target) } })

        fun Saved.rated(target: RatingTarget) = target.mbid in stars || target.mbid in feelings

        // taking one back is remembered, or an older backup would bring it again
        fun Map<String, Int>.withRating(mbid: String, value: Int?) = with(mbid, value.takeIf { it != 0 || mbid in this })

        fun Map<String, Int>.moved(from: String, to: String): Map<String, Int> {
            val value = this[from] ?: return this
            return if ((this[to] ?: 0) != 0) this - from else this - from + (to to value)
        }

        fun String?.allows(name: String) = this == null || lowercase() == name.lowercase()

        // somebody else's stay out; while nobody is signed in here they wait for that name
        fun takes(owner: String?, here: Map<String, Int>, from: String?) = owner?.lowercase() == from?.lowercase() || owner == null && here.isEmpty()

        // a changed one counts as new
        fun <T : Any> Map<String, T>.with(key: String, value: T?): Map<String, T> = if (value == null) this - key else this - key + (key to value)

        fun <T> Map<String, T>.newest(always: (T) -> Boolean = { false }): Map<String, T> {
            val spare = filterValues { !always(it) }.keys
            return if (spare.size <= MAX_KEPT) this else this - spare.take(spare.size - MAX_KEPT).toSet()
        }
    }
}
