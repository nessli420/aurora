package com.aurora.music.data

import com.aurora.music.data.remote.RatingLookup
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

// finds what musicbrainz has for a song or album, most certain way first
class RatingMatcher(private val lookup: RatingLookup = RatingLookup()) {
    suspend fun find(subject: RatingSubject): RatingMatch =
        subject.named().let { if (it.title.isBlank()) RatingMatch.Missing else asked { byId(it) ?: byVideo(it) } ?: RatingMatch.Unreachable }

    // null when musicbrainz can't be asked
    suspend fun search(kind: RatingKind, text: String): List<RatingTarget>? {
        if (text.isBlank()) return emptyList()
        return asked { sortForSearch(text, lookup.search(kind, typedQuery(kind, text)).ifEmpty { lookup.search(kind, looseQuery(kind, text)) }) }
    }

    private suspend fun <T : Any> asked(block: suspend () -> T): T? = try { withTimeoutOrNull(PATIENCE_MS) { block() } } catch (_: IOException) {
        // a request that was cancelled fails the same way
        currentCoroutineContext().ensureActive()
        null
    }

    private suspend fun byId(subject: RatingSubject): RatingMatch? =
        if (subject.hasId) lookup.byId(subject.kind, subject.mbid)?.takeIf { !it.video }?.let { RatingMatch.Found(it.target(subject.album)) } else null

    private suspend fun byVideo(subject: RatingSubject): RatingMatch {
        val linked = if (subject.kind == RatingKind.SONG && subject.videoId.isNotBlank()) lookup.byVideo(subject.videoId).map { it.copy(artist = subject.artist) } else emptyList()
        // the link often belongs to the music video, which has an entry of its own
        val songs = linked.filter { !it.video }
        songs.singleOrNull()?.let { return RatingMatch.Found(it.target(subject.album)) }
        rankRatings(subject, songs).let { if (it is RatingMatch.Found) return it }
        val searched = bySearch(subject)
        return if (searched == RatingMatch.Missing && linked.isNotEmpty()) RatingMatch.Unclear(linked.map { it.target(subject.album) }) else searched
    }

    private suspend fun bySearch(subject: RatingSubject): RatingMatch {
        // uploads often carry "artist - title" in the title, and so do files without tags
        val parts = subject.title.split(" - ", " \u2013 ", limit = 2)
        val upload = if (parts.size == 2 && subject.kind == RatingKind.SONG) subject.copy(artist = parts[0], title = parts[1]) else null
        val song = if (upload != null && (subject.artist.isBlank() || artistsMatch(upload.artist, subject.artist))) upload.copy(artist = subject.artist.ifBlank { upload.artist }) else subject
        // only the search knows the id of a track or of one release, which some servers send as the song's own
        val id = listOf(song.partId, song.mbid).firstOrNull(MBID::matches)?.lowercase()
        val part = if (id != null) "${if (song.kind == RatingKind.SONG) "tid" else "reid"}:$id" else null
        val found = lookup.search(song.kind, narrowQuery(song).let { if (part != null) "$part OR ($it)" else it })
        found.firstOrNull { id != null && id in it.partIds }?.let { return RatingMatch.Found(it.target(song.album)) }
        rankRatings(song, found).let { if (it != RatingMatch.Missing) return it }
        rankRatings(song, lookup.search(song.kind, wideQuery(song))).let { if (it != RatingMatch.Missing) return it }
        val other = (if (song == subject) upload else subject.takeIf { it.artist != song.artist }) ?: return RatingMatch.Missing
        return rankRatings(other, lookup.search(other.kind, narrowQuery(other)))
    }

    private companion object {
        const val PATIENCE_MS = 25_000L
    }
}

// without the words that stand in for a missing name
fun RatingSubject.named(): RatingSubject {
    fun known(name: String) = name.takeUnless { it in StandIn.UNKNOWN || it == "Unknown Album" }.orEmpty()
    return copy(artist = known(artist), album = known(album), title = if (kind == RatingKind.ALBUM) known(title) else title)
}

private val MBID = Regex("[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")
private val RatingSubject.hasId get() = MBID.matches(mbid)

private fun quoted(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// a recording can be filed under any one of them, such as only the orchestra
private fun creditedTo(artist: String) = credits(artist).take(MOST_NAMES).map { "artist:${quoted(if (it.startsWith("the ", ignoreCase = true)) it.drop(4) else it)}" }

private fun around(durationSec: Int) = "dur:[${(durationSec - 8).coerceAtLeast(0) * 1000} TO ${(durationSec + 8) * 1000}]"

// a name like "÷" leaves nothing to search for, so there the ranking compares it
private fun releaseNamed(album: String) = VersionedTitle(album).name.takeIf { recordingKey(it).isNotBlank() }?.let { "release:${quoted(it)}" }

private const val NO_LIVE = "NOT comment:live"
private const val MOST_NAMES = 5

private val PART = Regex("""\bPt\.?(?=\s)""", RegexOption.IGNORE_CASE)

private fun either(clauses: List<String>) = if (clauses.size < 2) clauses.firstOrNull() else clauses.joinToString(" OR ", "(", ")")

// the full title only moves its own version to the front, the plain one finds the song; "pt. 2" is filed as "part 2"
private fun titled(field: String, title: VersionedTitle) = if (recordingKey(title.name).isBlank()) emptyList() else
    listOf(title.name, title.full).flatMap { listOf(it, it.replace(PART, "Part")) }.distinct().map { "$field:${quoted(it)}" }

// live versions and dj mixes fill the first pages of a well-known song, so the query itself leaves them out
internal fun narrowQuery(subject: RatingSubject): String {
    val title = VersionedTitle(subject.title)
    val artists = creditedTo(subject.artist)
    val by = either(artists)
    if (subject.kind == RatingKind.ALBUM) {
        val named = either(titled("releasegroup", title) + listOfNotNull(releaseNamed(subject.title))) ?: return listOfNotNull("primarytype:album", by).joinToString(" AND ")
        // the artist of a song on a soundtrack isn't the artist of the soundtrack
        return listOfNotNull(named, if (by == null) null else either((artists + "artist:${quoted(MIXED)}").distinct())).joinToString(" AND ")
    }
    val length = if (subject.durationSec > 0) around(subject.durationSec) else null
    val album = releaseNamed(subject.album)
    val which = when {
        "live" in title.words || "live" in VersionedTitle(subject.album).words -> listOfNotNull("(recording:live OR comment:live OR secondarytype:live)", either(listOfNotNull(length, album)))
        // two of the three have to fit: the length, the album, not live
        length != null && album != null -> listOf("(($length AND $album) OR (($length OR $album) AND $NO_LIVE))")
        length != null -> listOf(length, NO_LIVE)
        else -> listOf(album ?: "status:official AND $NO_LIVE")
    }
    return (listOfNotNull(either(titled("recording", title)), by) + which + "NOT video:true").joinToString(" AND ")
}

internal fun wideQuery(subject: RatingSubject): String {
    val title = VersionedTitle(subject.title)
    if (subject.kind == RatingKind.ALBUM) return either(titled("releasegroup", title)).orEmpty()
    // the artist can be listed under a name in another script
    val by = creditedTo(subject.artist) + listOfNotNull(if (subject.durationSec > 0) releaseNamed(subject.album)?.let { "(${around(subject.durationSec)} AND $it)" } else null)
    return listOfNotNull(either(titled("recording", title)), either(by), "NOT video:true").joinToString(" AND ")
}

// every word has to be in the title or the artist, but a live version mostly says so beside its title
internal fun typedQuery(kind: RatingKind, text: String): String {
    val field = if (kind == RatingKind.SONG) "recording" else "releasegroup"
    val words = text.trim().split(Regex("\\s+")).let { all -> all.filter { recordingKey(it).isNotBlank() }.ifEmpty { all } }
    fun live(word: String) = kind == RatingKind.SONG && word.equals("live", ignoreCase = true)
    val found = words.joinToString(" AND ") { "($field:${quoted(it)} OR artist:${quoted(it)}${if (live(it)) " OR comment:live OR secondarytype:live" else ""})" }
    return if (kind == RatingKind.ALBUM) found else "$found AND NOT video:true" + if (words.any(::live)) "" else " AND $NO_LIVE"
}

internal fun looseQuery(kind: RatingKind, text: String): String {
    val field = if (kind == RatingKind.SONG) "recording" else "releasegroup"
    return text.trim().split(Regex("\\s+")).joinToString(" OR ") { "$field:${quoted(it)} OR artist:${quoted(it)}" }
}
