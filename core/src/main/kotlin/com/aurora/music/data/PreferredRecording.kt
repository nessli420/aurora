package com.aurora.music.data

import com.aurora.music.model.Song
import com.aurora.music.util.markFreeKey
import java.text.Normalizer
import java.util.Locale

fun recordingMatches(a: Song, b: Song): Boolean = a.artist.isNotBlank() && recordingTitlesMatch(a, b) && artistsMatch(a.artist, b.artist)

fun recordingTitlesMatch(a: Song, b: Song): Boolean =
    a.title.isNotBlank() && normalized(recordingTitle(a.title)) == normalized(recordingTitle(b.title))

private val BRACKETED_FEATURE = Regex("\\s*[\\[(](?:feat\\.?|ft\\.?|featuring)\\s+[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE)
private val TRAILING_FEATURE = Regex("\\s+(?:feat\\.?|ft\\.?|featuring)\\s+.*$", RegexOption.IGNORE_CASE)
private val REMASTER = Regex("\\s*(?:[-\u2013]\\s*|[(\\[]\\s*)(?:\\d{4}\\s+)?(?:digital(?:ly)?\\s+)?remaster(?:ed)?(?:\\s+(?:version|edition|\\d{4}))*\\s*[)\\]]?\\s*$", RegexOption.IGNORE_CASE)
private val CREDIT_SEPARATOR = Regex("\\s+(?:&|and)\\s+|\\s*[,;]\\s*")

// a tag can hold any amount of text, and the patterns take far longer than the length of it
private const val LONGEST_TITLE = 500
internal fun shortened(title: String): String = if (title.length > LONGEST_TITLE) title.take(LONGEST_TITLE) else title

fun recordingTitle(title: String): String {
    var s = shortened(title)
    // no pattern can match without its word
    if (s.contains("remaster", ignoreCase = true)) s = s.replace(REMASTER, "").ifBlank { s }
    if (s.contains("ft", ignoreCase = true) || s.contains("feat", ignoreCase = true)) s = s.replace(BRACKETED_FEATURE, "").replace(TRAILING_FEATURE, "")
    return s.trim()
}

// the title a recording is filed under, for finding it among another source's songs
fun recordingKey(title: String): String = normalized(recordingTitle(title))

private const val VERSIONS =
    "remaster(ed)?|deluxe|expanded|edition|version|mono|stereo|anniversary|bonus|" +
    "explicit|clean|radio edit|single version|album version|re-?recorded|re-?master|" +
    "remix|instrumental|acoustic|demo|live|mix|take \\d+"
private const val UPLOADS = "official|lyrics?|music video|visuali[sz]er|audio|hd|hq|4k"
// parenthetical/bracket version tags  e.g. "(Remastered 2011)" "[Deluxe Edition]" "(Official Video)"
private val PAREN_NOISE = Regex("""[(\[][^)\]]*\b($VERSIONS|$UPLOADS)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
// trailing dash suffix  e.g. "Song - 2011 Remaster"
private val DASH_NOISE = Regex("""\s[-\u2013]\s[^-\u2013]*\b($VERSIONS)\b.*$""", RegexOption.IGNORE_CASE)
// trailing un-bracketed feature credit  e.g. "Song feat. X"
private val TRAIL_FEAT = Regex("""[(\[]?\s*\b(feat|ft|featuring)\b\.?.*$""", RegexOption.IGNORE_CASE)
private val SPACES = Regex("\\s+")

// the title without version and feat noise; lyrics are listed once for all of a song's versions
internal fun plainTitle(title: String): String {
    var s = PAREN_NOISE.replace(shortened(title), " ")
    s = DASH_NOISE.replace(s, " ")
    s = TRAIL_FEAT.replace(s, " ")
    return s.replace(SPACES, " ").trim().ifBlank { title }
}

// a differently spelled artist still counts when the title and the length agree closely
fun sameLength(song: Song, copy: Song) = recordingTitlesMatch(song, copy) && song.durationSec > 0 && copy.durationSec > 0 &&
    kotlin.math.abs(song.durationSec - copy.durationSec) <= RELAXED_DURATION_SEC

// uploads often carry "artist - title" or "title - artist" in the title, posted by a label or fan account
fun recordingVariants(song: Song): List<Song> {
    val parts = song.title.split(" - ", " \u2013 ", limit = 2)
    return if (parts.size == 2) listOf(song, song.copy(artist = parts[0], title = parts[1]), song.copy(artist = parts[1], title = parts[0]))
        else listOf(song)
}

fun twinMatches(song: Song, candidate: Song): Boolean = recordingVariants(candidate).any { recordingMatches(song, it) || sameLength(song, it) }

private const val RELAXED_DURATION_SEC = 2

// services disagree on accents and on a leading "the", so "The Soft Walls" is still "Soft Walls"
private fun normalized(value: String) = markFreeKey(value, Normalizer.Form.NFD)

internal fun artistKey(name: String) = normalized(name).removePrefix("the ")

internal fun credits(artist: String) = recordingTitle(artist).split(CREDIT_SEPARATOR).filter { it.isNotBlank() }

// the artist named first in a credit such as "a, b & c"
internal fun leadCredit(artist: String) = credits(artist).firstOrNull().orEmpty()

internal fun artistsMatch(a: String, b: String): Boolean {
    fun credits(value: String) = recordingTitle(value).lowercase(Locale.ROOT)
        .split(CREDIT_SEPARATOR)
        .map(::artistKey).filter { it.isNotBlank() }.toSet()
    return credits(a).intersect(credits(b)).isNotEmpty()
}

/** Keep catalogue identity and queue context; copy only the playable recording's properties. */
fun Song.withPlaybackFrom(other: Song): Song = copy(
    durationSec = other.durationSec.takeIf { it > 0 } ?: durationSec,
    streamUrl = other.streamUrl, suffix = other.suffix, bitrateKbps = other.bitrateKbps,
    sampleRateHz = other.sampleRateHz, bitDepth = other.bitDepth,
    replayGainTrack = other.replayGainTrack, replayGainAlbum = other.replayGainAlbum,
    replayGainTrackPeak = other.replayGainTrackPeak, replayGainAlbumPeak = other.replayGainAlbumPeak,
    path = other.path, playbackSource = other.playbackSource?.copy(songId = other.playbackSource.songId ?: other.id),
)
