package com.aurora.music.search

import com.aurora.music.data.SearchResults
import com.aurora.music.model.Album
import com.aurora.music.model.Song

// the filters picked beside the search field; the same can be typed as year:, length: and lyrics:
data class SearchFilters(val years: IntRange? = null, val seconds: IntRange? = null, val lyrics: Boolean = false) {
    val active: Boolean get() = years != null || seconds != null || lyrics
    // lyrics only says where the words are looked for, so without words there is nothing to show
    val narrows: Boolean get() = years != null || seconds != null

    // as text, for the list of recent searches
    fun with(text: String): String = listOfNotNull(
        years?.let { "year:${SearchQuery.yearText(it)}" }, seconds?.let { "length:${SearchQuery.lengthText(it)}" },
        (if (lyrics) "lyrics:${text.trim()}" else text.trim()).takeIf { it.isNotEmpty() },
    ).joinToString(" ")
}

// one typed piece; the words must all be in a song, or its year or length can answer instead
internal class SearchTerm(val words: List<String>, val years: IntRange? = null, val seconds: IntRange? = null, val optional: Boolean = false)

class SearchQuery private constructor(
    val text: String,
    val lyrics: String?,
    val years: IntRange?,
    val seconds: IntRange?,
    internal val terms: List<SearchTerm>,
) {
    val narrows: Boolean get() = years != null || seconds != null
    val isBlank: Boolean get() = terms.isEmpty() && lyrics.isNullOrBlank() && !narrows
    val key: String get() = "$text|$lyrics|$years|$seconds"
    // as a name is filed, so one typed the way it is written counts as exact
    internal val typed: String = SearchText.words(text).joinToString(" ")

    // unknown is stored as 0, which is no year before 1950 and no length under three minutes
    fun fits(song: Song, year: Int = song.year): Boolean = inYears(year) && (seconds == null || song.durationSec > 0 && song.durationSec in seconds)
    // albums have no length to go by
    fun fits(album: Album): Boolean = seconds == null && inYears(album.year)
    private fun inYears(year: Int) = years == null || year > 0 && year in years

    // drops what is outside the year and length asked for; an unknown one can't be vouched for, so it goes too unless [trustYears]
    fun narrow(r: SearchResults, trustYears: Boolean = false): SearchResults = if (!narrows) r else SearchResults(
        songs = r.songs.filter { fits(it, if (trustYears && it.year == 0) years?.last ?: 0 else it.year) },
        albums = r.albums.filter { fits(if (trustYears && it.year == 0) it.copy(year = years?.last ?: 0) else it) },
        lyricLines = r.lyricLines,
    )

    companion object {
        private val FILTER = Regex("(years?|length|duration|lyrics?)[:=](.*)", RegexOption.IGNORE_CASE)
        private val YEAR = Regex("(?:19|20)\\d\\d")
        private val DECADE = Regex("(?:(19|20)?(\\d)0)'?s", RegexOption.IGNORE_CASE)
        private val CLOCK = Regex("(?:(\\d{1,2}):)?(\\d{1,3}):(\\d{2})")
        private val SMALL_WORDS = setOf("the", "a", "an", "and", "by", "feat", "ft", "featuring")
        private const val LAST_YEAR = 2999
        private const val LONGEST = 24 * 3600
        private const val LENGTH_SLACK = 2

        fun parse(typed: String, picked: SearchFilters = SearchFilters()): SearchQuery {
            var years = picked.years
            var seconds = picked.seconds
            val words = ArrayList<String>()
            var lyrics: ArrayList<String>? = if (picked.lyrics) ArrayList() else null
            val pieces = typed.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            var i = 0
            while (i < pieces.size) {
                val piece = pieces[i++]
                val match = FILTER.matchEntire(piece)
                if (match == null) { (lyrics ?: words).add(piece); continue }
                val name = match.groupValues[1].lowercase()
                var value = match.groupValues[2]
                if (name.startsWith("lyric")) {
                    if (lyrics == null) lyrics = ArrayList()
                    if (value.isNotEmpty()) lyrics.add(value)
                    continue
                }
                val read: (String) -> IntRange? = if (name.startsWith("year")) ::years else ::seconds
                if (value.isEmpty() && i < pieces.size && read(pieces[i]) != null) value = pieces[i++]
                val range = read(value)
                when {
                    range != null && name.startsWith("year") -> years = range
                    range != null -> seconds = range
                    // a value still being typed is not a word to look for
                    value.any(Char::isLetter) -> (lyrics ?: words).add(piece)
                }
            }
            val text = words.joinToString(" ")
            return SearchQuery(text, lyrics?.joinToString(" ")?.trim('"', '“', '”'), years, seconds, terms(words))
        }

        private fun terms(pieces: List<String>): List<SearchTerm> {
            val terms = pieces.flatMap { piece -> SearchText.chunks(piece).map { parts ->
                // "r.e.m." and "a.c.d.c" are filed as one word
                SearchTerm(if (parts.size > 1 && parts.all { it.length == 1 }) listOf(parts.joinToString("")) else parts, looseYears(piece), looseSeconds(piece))
            } }
            // a dash or an "and" may be missing from the name, unless there is nothing better to go by
            val most = terms.maxOfOrNull { weight(it.words) }
            return terms.map { SearchTerm(it.words, it.years, it.seconds, optional = weight(it.words) != most) }
        }

        private fun weight(words: List<String>): Int = when {
            words.size > 1 -> 2
            SearchText.isSign(words[0]) -> 0
            words[0] in SMALL_WORDS -> 1
            else -> 2
        }

        // a bare number is a word first; it only also counts as a year or length where it can't be much else
        private fun looseYears(piece: String): IntRange? = if (YEAR.matches(piece)) piece.toInt().let { it..it } else decade(piece)
        private fun looseSeconds(piece: String): IntRange? = clock(piece)?.let { around(it) }

        private fun decade(value: String): IntRange? {
            val match = DECADE.matchEntire(value) ?: return null
            val digit = match.groupValues[2].toInt()
            val century = match.groupValues[1].toIntOrNull() ?: if (digit < 3) 20 else 19
            val first = century * 100 + digit * 10
            return first..first + 9
        }

        private fun clock(value: String): Int? = CLOCK.matchEntire(value)?.let { m ->
            val rest = m.groupValues[3].toInt()
            if (rest > 59) null else (m.groupValues[1].toIntOrNull() ?: 0) * 3600 + m.groupValues[2].toInt() * 60 + rest
        }

        private fun around(sec: Int) = maxOf(0, sec - LENGTH_SLACK)..sec + LENGTH_SLACK

        // the slack around an exact length is for finding it, not for comparing with it
        private fun exact(part: IntRange) = if (part.last - part.first == LENGTH_SLACK * 2) (part.first + LENGTH_SLACK).let { it..it } else part

        // 1994, 90s, 1990-1999, >2000, <1980, 1994- and, while it is being typed, 199
        internal fun years(value: String): IntRange? = range(value, 0, LAST_YEAR) { part ->
            decade(part) ?: part.takeIf { it.length in 1..4 && it.all(Char::isDigit) && it[0] in '1'..'2' }
                ?.let { it.padEnd(4, '0').toInt()..it.padEnd(4, '9').toInt() }
        }

        // 3:45, 3 (its whole minute), 3-5, <3, >10:00, 3:00-4:30 and 90s
        internal fun seconds(value: String): IntRange? {
            range(value, 0, LONGEST) { part -> length(part) }?.let { found ->
                // "3-5" means up to five minutes, not the whole of the fifth
                val dash = value.indexOfAny(charArrayOf('-', '–'))
                val end = if (dash > 0) value.substring(dash + 1).toIntOrNull() else null
                return if (end != null && end * 60 >= found.first) found.first..end * 60 else found
            }
            return null
        }

        private fun length(part: String): IntRange? {
            clock(part)?.let { return around(it) }
            val number = part.takeWhile(Char::isDigit).toIntOrNull()?.takeIf { it <= LONGEST / 60 } ?: return null
            val rest = part.dropWhile(Char::isDigit).lowercase()
            return when {
                rest.isEmpty() || rest == ":" || rest == "m" || rest == "min" -> number * 60..number * 60 + 59
                rest == "s" || rest == "sec" -> around(number)
                rest.length == 2 && rest[0] == ':' && rest[1] in '0'..'5' -> (number * 60 + (rest[1] - '0') * 10).let { it..it + 9 }
                else -> null
            }
        }

        private fun range(value: String, least: Int, most: Int, read: (String) -> IntRange?): IntRange? {
            if (value.isEmpty()) return null
            val edge = value[0]
            if (edge == '<' || edge == '>') {
                val inclusive = value.getOrNull(1) == '='
                val part = read(value.drop(if (inclusive) 2 else 1)) ?: return null
                val point = exact(part)
                return when {
                    edge == '<' && inclusive -> least..point.last
                    edge == '<' -> least..point.first - 1
                    inclusive -> point.first..most
                    // "over 10" starts at 10:01 for a length and at the next year for a year
                    else -> (if (point.last - point.first == 59) point.first + 1 else point.last + 1)..most
                }.takeIf { !it.isEmpty() }
            }
            val dash = value.indexOfAny(charArrayOf('-', '–'))
            if (dash < 0) return read(value)
            val from = value.substring(0, dash).let { if (it.isEmpty()) least else exact(read(it) ?: return null).first }
            val to = value.substring(dash + 1).let { if (it.isEmpty()) most else exact(read(it) ?: return null).last }
            return (from..to).takeIf { !it.isEmpty() && value.length > 1 }
        }

        internal fun yearText(r: IntRange) = when {
            r.first == r.last -> "${r.first}"
            r.first <= 0 -> "-${r.last}"
            r.last >= LAST_YEAR -> "${r.first}-"
            else -> "${r.first}-${r.last}"
        }

        internal fun lengthText(r: IntRange) = when {
            r.first <= 0 -> "<${time(r.last + 1)}"
            r.last >= LONGEST -> ">${time(r.first - 1)}"
            else -> "${time(r.first)}-${time(r.last)}"
        }

        fun time(sec: Int) = "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
    }
}
