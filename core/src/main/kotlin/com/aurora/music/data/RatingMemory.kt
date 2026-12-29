package com.aurora.music.data

// one song or album of a server with its match, and all it is recognized by
data class Matched(
    val target: RatingTarget,
    // by the person, who can also have said that none is right
    val picked: Boolean = false,
    // the musicbrainz ids its server or file has for it
    val ids: Set<String> = emptySet(),
    // "server id", or its name when only that is known
    val place: String? = null,
    // for sources that only have its name
    val names: Set<String> = emptySet(),
) {
    internal val nameOnly get() = place != null && serverIn(place).let { it == PAGE || it == OF_SONG }

    // true for the same one, false for another one, null when that can't be told
    internal fun byId(ids: Set<String>): Boolean? = if (this.ids.isEmpty() || ids.isEmpty()) null else ids.any(this.ids::contains)
    internal fun byPlace(place: String?): Boolean? = if (this.place == null || place == null || serverIn(this.place) != serverIn(place)) null else this.place == place

    // one of the two says so and the other doesn't object
    internal fun isSame(ids: Set<String>, place: String?) = byId(ids) == true && byPlace(place) != false || byPlace(place) == true && byId(ids) != false
}

// what the person said has no match, in place of an id
internal const val NO_MATCH = "none"

private const val PAGE = "page"
private const val OF_SONG = "of"
// the page of whoever made the album that a song led to
private const val MADE_BY = "by"

// the server of the files on this device
internal const val ON_DEVICE = "device"

private fun serverIn(place: String) = place.substringBefore(' ')

// a song or album the way one source has it; [server] is null when it can't be told
internal class Seen(private val subject: RatingSubject, server: String? = null, private val device: LocalCatalog? = null) {
    // all of one title are kept together
    val title = "${subject.kind}|${recordingKey(subject.title).ifBlank { subject.title.trim().lowercase() }}"
    val ids: Set<String> = listOf(subject.mbid, subject.partId).map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    private val name = named(if (subject.ofSong) OF_SONG else PAGE)
    private val onServer = server != null && subject.itemId.isNotEmpty()
    val nameOnly = !onServer && ids.isEmpty()
    val place: String? = if (onServer) "$server ${stripMergeNamespace(subject.itemId)}" else name.takeIf { nameOnly }
    // some servers leave the ids out of their lists
    val canTellMore = onServer && server != ON_DEVICE && ids.isEmpty() && subject.kind == RatingKind.SONG
    // an album that only a song names can be by somebody else, so it doesn't take that of a page
    val sharedBy = if (subject.ofSong) setOf(name) else setOf(name, named(MADE_BY))

    private fun named(what: String, artist: String = subject.artist) = subject.copy(artist = artist).run { "$what $key|${versionKey(kind, title, artist)}" }

    // an artist in another script is still the one of the song where musicbrainz [offered] it
    fun names(target: RatingTarget, offered: Boolean): Set<String> = if (!subject.ofSong || target.mbid == NO_MATCH) setOf(name) else setOfNotNull(
        name, named(MADE_BY, target.artist.ifBlank { subject.artist }),
        named(MADE_BY).takeIf { offered && !byMany(target.artist) && !artistsMatch(target.artist, subject.artist) },
    )

    // a file has another number once it is moved or on another device, where the old one can be another file's
    fun isGone(one: Matched): Boolean {
        if (one.place == null || serverIn(one.place) != ON_DEVICE || device?.isLoaded == false) return false
        val id = one.place.substringAfter(' ')
        val there = if (subject.kind == RatingKind.SONG) device?.song(id)?.ratingSubject() else device?.albums?.firstOrNull { it.id == id }?.ratingSubject()
        return there == null || Seen(there).title != title
    }

    // servers know the release group of an album or one release of it
    fun isExactly(target: RatingTarget, ids: Set<String>) = target.kind == subject.kind && (target.mbid.lowercase() in ids || ids.any(target.releases::contains))
}

internal typealias Matches = Map<String, List<Matched>>

private fun List<Matched>.own(seen: Seen) = lastOrNull { it.place == seen.place && it.isSame(seen.ids, seen.place) }

// what counts for [seen], surest first; [asked] once its server and musicbrainz had no more to tell than its name
internal fun Matches.known(seen: Seen, asked: Boolean = false): Matched? {
    val alike = this[seen.title].orEmpty()
    val own = alike.own(seen)
    // a list without ids can go by those that a page has told
    val ids = seen.ids + own?.ids.orEmpty()
    alike.lastOrNull { it.picked && it.byPlace(seen.place) == true }?.let { return it }
    alike.lastOrNull { it.picked && it.byId(ids) == true }?.let { return it }
    alike.lastOrNull { it.byId(ids) == true }?.let { return it }
    if (ids.isNotEmpty()) values.asSequence().flatten().lastOrNull { seen.isExactly(it.target, ids) }?.let { return it }
    // from here on it is a guess by name
    if (!asked && (ids.isNotEmpty() || own == null && seen.canTellMore)) return null
    val shared = alike.shared(seen)
    return shared?.takeIf { it.picked } ?: own?.takeIf { it.isMeantFor(seen) } ?: shared
}

// a guess for the album of one song can be another album of that name, by the artist of that song
private fun Matched.isMeantFor(seen: Seen) = ids.isNotEmpty() || names.any { serverIn(it) == PAGE || it in seen.sharedBy }

// what others of that name have, while nothing tells two of them apart
private fun List<Matched>.shared(seen: Seen): Matched? {
    val named = filter { it.names.any(seen.sharedBy::contains) }
    if (named.any { it.byPlace(seen.place) == false && !seen.isGone(it) || it.byId(seen.ids) == false }) return null
    // what was picked for a file before it moved says more than what other sources have
    val sure = named.filter { it.picked && it.byPlace(seen.place) == false }.ifEmpty { named.filter { it.picked || it.ids.isNotEmpty() } }.ifEmpty { named }
    return if (sure.distinctBy { it.target.mbid }.size == 1) sure.maxBy { it.picked } else null
}

// [target] counts for [seen] and wherever the same one is, and for no other of that name
internal fun Matches.with(seen: Seen, target: RatingTarget, picked: Boolean, offered: Boolean): Matches {
    val alike = this[seen.title].orEmpty()
    val own = alike.own(seen)
    val ids = seen.ids + own?.ids.orEmpty()
    val shown = known(seen)?.target?.mbid
    // a mere name or a file that is gone can only mean the ones that show the same
    val same = alike.filter { it.isSame(ids, seen.place) || (seen.nameOnly || it.nameOnly || it.byPlace(seen.place) == false && seen.isGone(it)) && it.target.mbid == shown && it.names.any(seen.sharedBy::contains) }
    val sure = picked || same.any { it.picked }
    // who made it goes with the match
    fun Matched?.names() = this?.names.orEmpty().filterTo(HashSet()) { serverIn(it) != MADE_BY }
    val rest = alike.filter { it !== own }.map { if (it in same && (picked || !it.picked)) it.copy(target = target, picked = sure, names = it.names()) else it }
    return this - seen.title + (seen.title to rest + Matched(target, sure, ids, seen.place, seen.names(target, offered) + own.names()))
}

// what was [rated] here is newer than the backup, and a pick is worth more than what was only found
internal fun Matches.restored(backup: Matches, rated: (RatingTarget) -> Boolean): Matches = this + backup.mapValues { (title, theirs) ->
    val stay = this[title].orEmpty().filter { one -> rated(one.target) || theirs.none { it.isSame(one.ids, one.place) && (it.picked || !one.picked) } }
    theirs.filter { one -> stay.none { it.isSame(one.ids, one.place) } } + stay
}
