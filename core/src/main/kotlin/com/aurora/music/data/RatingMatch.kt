package com.aurora.music.data

import com.aurora.music.util.markFreeKey
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.log2

// a recording or release group as musicbrainz lists it; [names] are its titles on releases, [partIds] the ids of its tracks or releases
internal data class RatingCandidate(
    val kind: RatingKind,
    val mbid: String,
    val title: String,
    val artist: String,
    val artists: List<String> = emptyList(),
    val names: List<String> = emptyList(),
    val partIds: Set<String> = emptySet(),
    val note: String = "",
    val lengthSec: Int = 0,
    val year: Int = 0,
    val video: Boolean = false,
    val types: Set<String> = emptySet(),
    val releases: List<CandidateRelease> = emptyList(),
    val releaseCount: Int = releases.count { it.official },
)

internal data class CandidateRelease(val title: String, val types: Set<String> = emptySet(), val official: Boolean = true, val year: Int = 0)

private val EXTRA = Regex("""[(\[]([^)\]]*)[)\]]|\s[-\u2013]\s(.*)$""")
// "(with somebody)" and "(from a film)" say nothing about the version
private val CREDIT = Regex("""^\s*(with|from|prod)\b""", RegexOption.IGNORE_CASE)
private val EDITION = Regex("""\b(remaster(ed)?|anniversary|edition|deluxe|expanded|reissue)\b""", RegexOption.IGNORE_CASE)
private val YEAR_OR_ORDINAL = Regex("""\d{4}|\d+(st|nd|rd|th)""")
private val PART = Regex("""\bpt\b""")
private val PLAIN_WORDS = ("a an the at in on of and to for by version album single ep original stereo explicit remaster remastered deluxe expanded edition " +
    "anniversary reissue bonus track tracks super special limited official lyric lyrics music video visualizer visualiser audio hd hq 4k mv").split(' ').toSet()
private val PLAIN_NOTE = PLAIN_WORDS + setOf("", "studio", "mix")

// "hurt (live at reading) [remastered]" is the song "hurt" in the version live, reading
internal class VersionedTitle(title: String) {
    val full = recordingTitle(title)
    private val stem = EXTRA.replace(full, " ").trim()
    val name = stem.ifEmpty { full }
    val words: Set<String> = if (stem.isEmpty()) emptySet() else EXTRA.findAll(full)
        .map { it.groupValues[1] + it.groupValues[2] }.filterNot(CREDIT::containsMatchIn).flatMapTo(HashSet(), ::versionWords)
    val key = titleKey(name)
    val fullKey = titleKey(full)
}

// "÷" has no letters to compare
private fun titleKey(title: String) = recordingKey(title).replace(" and ", " ").replace(PART, "part").ifBlank { title.lowercase() }

private fun versionWords(text: String): Set<String> {
    val words = recordingKey(text).split(' ').filter { it.isNotBlank() && it !in PLAIN_WORDS }
    return (if (EDITION.containsMatchIn(text)) words.filterNot(YEAR_OR_ORDINAL::matches) else words).toSet()
}

private const val LENGTH_SLACK_SEC = 8
private const val TWIN_SEC = 3
private const val CLOSE_SEC = 2
private const val CLEAR_LEAD = 1.5
private const val MOST_OPTIONS = 8
private const val WRONG = 10.0
// a remix says so in its title; in a note it is often the usual version, like "overdubbed remix 1965"
private val OTHER_VERSION = Regex("""\b(reprise|take \d+|demo|acoustic|instrumental|karaoke|a ?cappella|acapella|interview|rehearsal|outtake|alternate|alternative|sessions?|cover|dj|re ?record\w*)\b""")
private val ODD_ALBUMS = setOf("live", "remix", "dj-mix", "interview", "demo", "spokenword", "audiobook", "audio drama", "field recording")
private val SHORT_RELEASE = Regex("""\s[-\u2013]\s(single|ep)\s*$""", RegexOption.IGNORE_CASE)

private class Judged(val candidate: RatingCandidate, val album: String, val points: Double, val sure: Boolean) {
    // two entries for the same thing, which nobody could tell apart
    fun twin(other: Judged) = candidate.note.isBlank() && other.candidate.note.isBlank() && candidate.lengthSec > 0 && other.candidate.lengthSec > 0 &&
        abs(candidate.lengthSec - other.candidate.lengthSec) <= TWIN_SEC
}

// missing when none of them is this song or album at all
internal fun rankRatings(subject: RatingSubject, candidates: List<RatingCandidate>): RatingMatch {
    val wanted = VersionedTitle(subject.title)
    val album = VersionedTitle(subject.album).takeIf { subject.album.isNotBlank() }
    val named = candidates.flatMap { c -> c.releases.filter { it.official && album != null && it.isNamed(album) } }
    val live = "live" in wanted.words || named.isNotEmpty() && named.all { "live" in it.types }
    val judged = candidates.distinctBy { it.mbid }
        .mapNotNull { if (it.kind == RatingKind.SONG) judgeSong(subject, wanted, album, live, it) else judgeAlbum(subject, wanted, it) }
        .sortedWith(compareByDescending<Judged> { it.sure }.thenByDescending { it.points })
    val best = judged.firstOrNull() ?: return RatingMatch.Missing
    val clear = best.sure && judged.drop(1).none { it.sure && best.points - it.points < CLEAR_LEAD && !best.twin(it) }
    return if (clear) RatingMatch.Found(best.candidate.target(best.album)) else RatingMatch.Unclear(judged.take(MOST_OPTIONS).map { it.candidate.target(it.album) })
}

private fun judgeSong(subject: RatingSubject, wanted: VersionedTitle, album: VersionedTitle?, live: Boolean, c: RatingCandidate): Judged? {
    val name = c.nameLike(wanted) ?: return null
    val home = album?.let { a -> c.releases.filter { it.isNamed(a) }.maxByOrNull { it.official } }
    val off = if (subject.durationSec > 0 && c.lengthSec > 0) abs(subject.durationSec - c.lengthSec) else null
    val sameLength = off == null || off <= LENGTH_SLACK_SEC
    // an artist spelled in another way still counts when the album and the length agree
    val sameArtist = c.isBy(subject.artist)
    if (!sameArtist && subject.artist.isNotBlank() && (home == null || off == null || !sameLength)) return null
    val note = recordingKey(c.note)
    val said = note.split(' ').toSet()
    val otherVersion = OTHER_VERSION.findAll(note).any { it.value !in wanted.words } || c.isAll("dj-mix") && "mixed" !in wanted.words
    val bootleg = c.releases.isNotEmpty() && c.releaseCount == 0
    val unlike = listOf(!sameArtist, !sameLength, c.video, bootleg, otherVersion, live != (c.isAll("live") || "live" in said || "live" in name.words),
        (name.words - wanted.words - "live").isNotEmpty(), (wanted.words - name.words - said - c.releaseWords() - "live").isNotEmpty()).count { it }
    var points = log2(1.0 + c.releaseCount) - unlike * WRONG
    if (home != null) points += 5
    points -= if (subject.durationSec > 0 && off == null) 2.0 else (off ?: 0).coerceAtMost(LENGTH_SLACK_SEC) / 4.0
    // "radio edit" matters less once the length agrees
    if ((said - PLAIN_NOTE - wanted.words).isNotEmpty() && !live) points -= if ("edit" in said && off != null && off <= CLOSE_SEC) 1.0 else 3.0
    return Judged(c, home?.title.orEmpty(), points, unlike == 0)
}

private fun judgeAlbum(subject: RatingSubject, wanted: VersionedTitle, c: RatingCandidate): Judged? {
    val name = c.nameLike(wanted) ?: return null
    val sameArtist = c.isBy(subject.artist)
    if (!sameArtist && subject.artist.isNotBlank()) return null
    val said = recordingKey(c.note).split(' ').toSet()
    val unlike = listOf(!sameArtist, (name.words - wanted.words).isNotEmpty(), (wanted.words - name.words - said - c.types).isNotEmpty()).count { it }
    val short = SHORT_RELEASE.find(subject.title)?.groupValues?.get(1)?.lowercase()
    var points = log2(1.0 + c.releaseCount) - unlike * WRONG
    points += if (short != null) (if (short in c.types) WRONG else 0.0) else if ("album" in c.types) 6.0 else if ("ep" in c.types) 3.0 else 0.0
    if (c.types.any { it in ODD_ALBUMS && it !in wanted.words }) points -= WRONG
    if ("compilation" in c.types) points -= 2
    if (c.releases.isNotEmpty() && c.releases.none { it.official }) points -= 5
    return Judged(c, "", points, unlike == 0)
}

// for a search by hand, where [text] can hold the title and the artist in any order
internal fun sortForSearch(text: String, candidates: List<RatingCandidate>): List<RatingTarget> {
    fun words(text: String) = markFreeKey(text, Normalizer.Form.NFD).split(' ').toSet()
    val typed = words(text)
    fun points(c: RatingCandidate): Double {
        val odd = OTHER_VERSION.findAll(recordingKey(c.note)).any { it.value !in typed } || (ODD_ALBUMS - typed).any { c.isAll(it) || it in c.types } || c.video
        val unlike = (words(recordingTitle(c.title)) - typed).size + (typed - words((c.artists + c.artist + c.title).joinToString(" "))).size
        return log2(1.0 + c.releaseCount) - 3.0 * unlike - (if (odd) WRONG else 0.0) + (if ("album" in c.types) 3 else 0)
    }
    return candidates.distinctBy { it.mbid }.sortedByDescending(::points).map { it.target() }
}

private fun RatingCandidate.nameLike(wanted: VersionedTitle): VersionedTitle? {
    val titles = (listOf(title) + names).distinct().map(::VersionedTitle)
    // "theme - main title" and "theme: main title" are the same words
    if (titles.any { it.fullKey == wanted.fullKey }) return wanted
    return titles.filter { it.key == wanted.key }.minByOrNull { (it.words - wanted.words).size + (wanted.words - it.words).size }
}

// other names only count whole, as "simon, paul" is not simon & garfunkel
private fun RatingCandidate.isBy(wanted: String): Boolean {
    val keys = setOf(artistKey(wanted), artistKey(leadCredit(wanted))) - ""
    return artistsMatch(wanted, artist) || (artists + artist).any { artistKey(it) in keys }
}

private fun RatingCandidate.isAll(type: String) = releases.isNotEmpty() && releases.all { type in it.types }

private fun RatingCandidate.releaseWords() = releases.flatMapTo(HashSet()) { recordingKey(it.title).split(' ') }

private fun CandidateRelease.isNamed(album: VersionedTitle) = VersionedTitle(title).let { it.key == album.key && it.words == album.words }

internal fun RatingCandidate.target(album: String = ""): RatingTarget {
    // the plain album it came out on first, before compilations and live records
    val home = releases.minWithOrNull(compareBy({ !it.official }, { it.types != setOf("album") }, { if (it.year > 0) it.year else Int.MAX_VALUE }))
    val kinds = if (kind == RatingKind.ALBUM) types - "album" else listOf("live", "remix", "dj-mix").filter(::isAll)
    return RatingTarget(kind, mbid, title, artist, if (kind == RatingKind.ALBUM) "" else album.ifBlank { home?.title.orEmpty() }, year, lengthSec,
        note.ifBlank { if (video) "video" else kinds.joinToString(", ") })
}
