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
private val CUTS = setOf("single", "album")
private val GUEST = Regex("""[(\[]\s*(?:feat|ft|featuring|with)\b([^)\]]*)|\s(?:feat|ft|featuring)\b(.*)$""", RegexOption.IGNORE_CASE)
private val JOINING = PLAIN_WORDS + setOf("", "feat", "ft", "featuring", "with", "x", "vs")
internal const val MIXED = "Various Artists"
internal fun byMany(artist: String) = artistKey(artist) == artistKey(MIXED)

// "hurt (live at reading) [remastered]" is the song "hurt" in the version live, reading
internal class VersionedTitle(title: String) {
    val full = recordingTitle(title)
    private val stem = EXTRA.replace(full, " ").trim()
    val name = stem.ifEmpty { full }
    private val extras = if (stem.isEmpty()) emptyList() else EXTRA.findAll(full).map { it.groupValues[1] + it.groupValues[2] }.filterNot(CREDIT::containsMatchIn).toList()
    val words: Set<String> = extras.flatMapTo(HashSet(), ::versionWords)
    // "single version" and "album version" are plain words that can still rule each other out
    val cuts: Set<String> = extras.flatMapTo(HashSet()) { recordingKey(it).split(' ') }.apply { retainAll(CUTS) }
    val key = titleKey(name)
    val fullKey = titleKey(full)
    // for an album: "greatest karaoke hits", "fearless (taylor's version)"
    val versions: Set<String> get() = ALBUM_VERSION.findAll(fullKey).flatMap { it.groupValues[1].ifEmpty { it.value }.split(' ') }.toSet() - PLAIN_WORDS
}

// "÷" has no letters to compare
private fun titleKey(title: String) = (wordsWithMarks(title) ?: recordingKey(title)).replace(" and ", " ").replace(PART, "part").ifBlank { title.lowercase() }

// marks of indic, thai, khmer and kana titles make another word, while accents are only left out
private val WORD_MARKS = Regex("""(?=\p{M})[\u0900-\u17ff\u3099\u309a]""")
private val ACCENTS = Regex("""[\u0300-\u036f]""")
private val SIGNS = Regex("""[^\p{L}\p{N}\p{M}]+""")

private fun wordsWithMarks(title: String) = if (title.all { it.code < 0x900 }) null else Normalizer.normalize(recordingTitle(title), Normalizer.Form.NFD)
    .takeIf(WORD_MARKS::containsMatchIn)?.replace(ACCENTS, "")?.lowercase()?.replace(SIGNS, " ")?.trim()

// everybody who is credited, in the artist or in the title
private fun creditWords(title: String, artist: String) =
    artistKey((listOf(artist) + GUEST.findAll(title).map { it.groupValues[1] + it.groupValues[2] }).joinToString(" ")).split(' ').toSet() - JOINING

// what makes another one although [RatingSubject.key] leaves it out: guests of a song, whoever else an album is by, and marks that make another word
internal fun versionKey(kind: RatingKind, title: String, artist: String): String {
    val guests = if (kind == RatingKind.SONG) creditWords(title, artist) - artistKey(leadCredit(artist)).split(' ').toSet() else credits(artist).drop(1).map(::artistKey).toSet()
    return wordsWithMarks(title).orEmpty() + "|" + guests.sorted().joinToString(" ")
}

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
// more than any number of releases can add
private const val ON_ALBUM = 15.0
// a remix says so in its title; in a note it is often the usual version, like "overdubbed remix 1965"
private val OTHER_VERSION = Regex("""\b(reprise|take \d+|demo|acoustic|instrumental|karaoke|a ?cappella|acapella|interview|rehearsal|outtake|alternate|alternative|sessions?|cover|dj|re ?record\w*)\b""")
// an album of only such versions seldom repeats it in the titles of its songs
private val ALBUM_VERSION = Regex("""\b(acoustic|instrumental|karaoke|demo|a ?cappella|remix)(?:s|es|ed)?\b|\b\w+ s version\b""")
private val LIVE_ALBUM = Regex("""\blive$|^live (at|in|from|on)\b""")
private val ODD_ALBUMS = setOf("live", "remix", "dj-mix", "interview", "demo", "spokenword", "audiobook", "audio drama", "field recording")
private val SHORT_RELEASE = Regex("""(?:\s[-\u2013]\s|[(\[])\s*(single|ep)\s*[)\]]?\s*$""", RegexOption.IGNORE_CASE)

// [placed] is on the album the song names, or an album where one is wanted; [guests] is 0 when they agree, 1 with one too many, 3 with one missing; [shared] is an album of that name by several artists
private class Judged(val candidate: RatingCandidate, val album: String, val points: Double, val sure: Boolean, val placed: Boolean, val guests: Int = 0, val shared: Boolean = false) {
    // two entries for the same thing, which nobody could tell apart
    fun twin(other: Judged) = candidate.note.isBlank() && other.candidate.note.isBlank() && candidate.lengthSec > 0 && other.candidate.lengthSec > 0 &&
        abs(candidate.lengthSec - other.candidate.lengthSec) <= TWIN_SEC && creditWords(candidate.title, candidate.artist) == creditWords(other.candidate.title, other.candidate.artist)

    fun rivals(best: Judged) = placed && !best.placed || sure && (fit > best.fit || best.points - points < CLEAR_LEAD && !best.twin(this) || sameKind(best))

    private val fit get() = (if (placed) 2 else 0) - guests
    // the number of releases only says something between an album and a single, not between two albums
    private fun sameKind(best: Judged) = candidate.kind == RatingKind.ALBUM && candidate.types == best.candidate.types && !candidate.bootleg
}

// missing when none of them is this song or album at all
internal fun rankRatings(subject: RatingSubject, candidates: List<RatingCandidate>): RatingMatch {
    val wanted = VersionedTitle(subject.title)
    val album = VersionedTitle(subject.album).takeIf { subject.album.isNotBlank() }
    val named = candidates.flatMap { c -> c.releases.filter { it.official && album != null && it.isNamed(album) } }
    val live = "live" in wanted.words ||
        if (named.isNotEmpty()) named.all { "live" in it.types } else album != null && ("live" in album.words || LIVE_ALBUM.containsMatchIn(album.key))
    val judged = candidates.distinctBy { it.mbid }
        .mapNotNull { if (it.kind == RatingKind.SONG) judgeSong(subject, wanted, album, live, it) else judgeAlbum(subject, wanted, it) }
        .sortedWith(compareByDescending<Judged> { it.sure }.thenByDescending { it.points })
    val best = judged.firstOrNull() ?: return RatingMatch.Missing
    val clear = best.sure && judged.drop(1).none { it.rivals(best) || subject.ofSong && it.shared }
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
    val ofAlbum = album?.versions.orEmpty()
    val asked = wanted.words + album?.words.orEmpty() + ofAlbum
    val otherVersion = OTHER_VERSION.findAll(note).any { (it.value.split(' ') - PLAIN_WORDS - asked).isNotEmpty() } || c.isAll("dj-mix") && "mixed" !in wanted.words
    val missing = (if (home == null) wanted.words + ofAlbum else wanted.words) - name.words - said - "live"
    val cuts = name.cuts + said.intersect(CUTS)
    val guests = c.guestsUnlike(subject)
    val unlike = listOf(!sameArtist, !sameLength, c.video, c.bootleg, otherVersion, live != (c.isAll("live") || "live" in said || "live" in name.words),
        (name.words - asked - "live").isNotEmpty(), missing.isNotEmpty() && !c.isReleasedAs(missing, album, live),
        wanted.cuts.isNotEmpty() && cuts.isNotEmpty() && wanted.cuts.intersect(cuts).isEmpty(), guests > 1 && home == null).count { it }
    var points = log2(1.0 + c.releaseCount) - unlike * WRONG
    if (home != null) points += ON_ALBUM
    if (guests > 0) points -= if (guests > 1) WRONG else 3.0
    points -= if (subject.durationSec > 0 && off == null) 2.0 else (off ?: 0).coerceAtMost(LENGTH_SLACK_SEC) / 4.0
    // "radio edit" matters less once the length agrees
    if ((said - PLAIN_NOTE - asked).isNotEmpty() && !live) points -= if ("edit" in said && off != null && off <= CLOSE_SEC) 1.0 else 3.0
    return Judged(c, home?.title.orEmpty(), points, unlike == 0, home != null && sameArtist && sameLength, guests)
}

private fun judgeAlbum(subject: RatingSubject, wanted: VersionedTitle, c: RatingCandidate): Judged? {
    val name = c.nameLike(wanted) ?: return null
    val sameArtist = c.isBy(subject.artist)
    // a song only knows its own artist, not that it is on a soundtrack
    if (!sameArtist && subject.artist.isNotBlank() && !c.isBy(MIXED)) return null
    val said = recordingKey(c.note).split(' ').toSet()
    val short = SHORT_RELEASE.find(subject.title)?.groupValues?.get(1)?.lowercase()
    val otherwise = listOf((name.words - wanted.words).isNotEmpty(), (wanted.words - name.words - said - c.types).isNotEmpty(), short != null && short !in c.types).count { it }
    val odd = c.types.any { it in ODD_ALBUMS && it !in wanted.words }
    var points = log2(1.0 + c.releaseCount) - (if (sameArtist) otherwise else otherwise + 1) * WRONG
    points += if (short != null) 0.0 else if ("album" in c.types) 6.0 else if ("ep" in c.types) 3.0 else 0.0
    if (odd) points -= WRONG
    if ("compilation" in c.types) points -= 2
    if (c.bootleg) points -= 5
    return Judged(c, "", points, sameArtist && otherwise == 0, short == null && "album" in c.types && !odd && otherwise == 0,
        shared = !sameArtist && otherwise == 0 && "album" in c.types && !c.bootleg)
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
    val own = VersionedTitle(title)
    // its own title says which version it is, and a single release can call it anything
    val titles = if (own.key == wanted.key) listOf(own) else listOf(own) + names.distinct().map(::VersionedTitle)
    // "theme - main title" and "theme: main title" are the same words
    if (titles.any { it.fullKey == wanted.fullKey }) return wanted
    return titles.filter { it.key == wanted.key }.minByOrNull { (it.words - wanted.words).size + (wanted.words - it.words).size }
}

private fun RatingCandidate.guestsUnlike(subject: RatingSubject): Int {
    if (subject.artist.isBlank()) return 0
    val mine = creditWords(subject.title, subject.artist)
    val theirs = creditWords(title, artist)
    return when {
        (mine - creditWords("", (artists + artist + title).joinToString(" "))).isNotEmpty() -> 3
        // nothing in common is a name in another script
        theirs.any { it in mine } && (theirs - creditWords("", "${subject.artist} ${subject.title}")).isNotEmpty() -> 1
        else -> 0
    }
}

// other names only count whole, as "simon, paul" is not simon & garfunkel
private fun RatingCandidate.isBy(wanted: String): Boolean {
    val keys = setOf(artistKey(wanted), artistKey(leadCredit(wanted))) - ""
    return artistsMatch(wanted, artist) || (artists + artist).any { artistKey(it) in keys }
}

private fun RatingCandidate.isAll(type: String) = releases.isNotEmpty() && releases.all { type in it.types }

private val RatingCandidate.bootleg get() = releases.isNotEmpty() && releases.none { it.official }

// the words are on the album of the song, or name the place on one live record; a compilation called "pop mix" says nothing
private fun RatingCandidate.isReleasedAs(words: Set<String>, album: VersionedTitle?, live: Boolean) =
    releases.any { (live && "live" in it.types || album != null && it.isNamed(album)) && recordingKey(it.title).split(' ').containsAll(words) }

// "greatest hits (live)" is also filed as "greatest hits live", or without saying so
private fun CandidateRelease.isNamed(album: VersionedTitle) = VersionedTitle(title).let {
    it.key == album.key && it.words == album.words ||
        "live" in album.words && "live" in types && it.key.removeSuffix(" live") == album.key.removeSuffix(" live") && it.words - "live" == album.words - "live"
}

// [album] only counts where musicbrainz lists it, so a wrong match can be told
internal fun RatingCandidate.target(album: String = ""): RatingTarget {
    val wanted = VersionedTitle(album).takeIf { album.isNotBlank() }
    // else the plain album it came out on first, before compilations and live records
    val home = releases.minWithOrNull(compareBy({ wanted == null || !it.isNamed(wanted) }, { !it.official }, { it.types != setOf("album") }, { if (it.year > 0) it.year else Int.MAX_VALUE }))
        .takeIf { kind == RatingKind.SONG }
    val kinds = if (kind == RatingKind.ALBUM) types - "album" else listOf("live", "remix", "dj-mix").filter(::isAll)
    return RatingTarget(kind, mbid, title, artist, home?.title.orEmpty(), if (home != null) home.year else year, lengthSec,
        note.ifBlank { if (video) "video" else kinds.joinToString(", ") }, if (kind == RatingKind.ALBUM) partIds else emptySet())
}
