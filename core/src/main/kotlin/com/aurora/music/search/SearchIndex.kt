package com.aurora.music.search

import com.aurora.music.data.GenreText
import com.aurora.music.data.SearchResults
import com.aurora.music.data.plainTitle
import com.aurora.music.data.recordingKey
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song

// names split into words, so a keystroke looks at each distinct word once instead of at every song
internal class WordIndex(private val size: Int, private val weights: FloatArray, text: (item: Int, field: Int) -> String) {
    private val fields = weights.size
    private val words: Array<String>
    private val letters: IntArray
    // item * fields + field, for every place a word is in
    private val places: Array<IntArray>
    private val names = arrayOfNulls<String>(size * fields)
    private val lengths = IntArray(size)

    init {
        val ids = HashMap<String, Int>(size * 2)
        val lists = ArrayList<IntList>(size * 2)
        // artists, albums and genres come back many times over
        val read = HashMap<String, List<List<String>>>()
        for (item in 0 until size) for (field in 0 until fields) {
            val chunks = text(item, field).let { if (field == 0) SearchText.chunks(it) else read.getOrPut(it) { SearchText.chunks(it) } }
            // an exact name only counts in the first two
            if (field < 2) names[item * fields + field] = chunks.joinToString(" ") { it.joinToString(" ") }
            if (field == 0) lengths[item] = chunks.sumOf { it.size }
            fun add(word: String) = lists[ids.getOrPut(word) { lists += IntList(); lists.size - 1 }].add(item * fields + field)
            for (parts in chunks) {
                parts.forEach(::add)
                // "ac/dc" is also found as "acdc"
                if (parts.size > 1) add(parts.joinToString(""))
            }
            // and "Y M C A" as "ymca"
            var from = 0
            while (from < chunks.size) {
                var to = from
                while (to < chunks.size && chunks[to].all { it.length == 1 }) to++
                if (to - from > 1) add(chunks.subList(from, to).joinToString("") { it.joinToString("") })
                from = to + 1
            }
        }
        words = Array(lists.size) { "" }
        for ((word, id) in ids) words[id] = word
        letters = IntArray(words.size) { letters(words[it]) }
        places = Array(lists.size) { lists[it].toArray() }
    }

    // [accepts] leaves out what the year and length rule out; [answers] is a term met by something other than its words
    fun search(terms: List<SearchTerm>, typed: String, accepts: (Int) -> Boolean, answers: (Int, SearchTerm) -> Boolean, enough: Int): List<Hit> {
        if (size == 0 || terms.isEmpty()) return emptyList()
        val sure = rank(terms, typed, accepts, answers, guess = false)
        // a guess at a misspelling is only worth showing where there is little else
        return if (sure.size >= enough || terms.none { t -> t.words.any(::guessable) }) sure else rank(terms, typed, accepts, answers, guess = true)
    }

    private fun rank(terms: List<SearchTerm>, typed: String, accepts: (Int) -> Boolean, answers: (Int, SearchTerm) -> Boolean, guess: Boolean): List<Hit> {
        val total = FloatArray(size)
        val worst = ByteArray(size) { SURE }
        val inTitle = IntArray(size)
        val out = BooleanArray(size)
        val wordCount = terms.sumOf { it.words.size }
        for (term in terms) {
            // each word of the term on its own, so all of them must be there
            val sum = FloatArray(size)
            val least = ByteArray(size) { SURE }
            val met = IntArray(size)
            for (word in term.words) {
                val best = FloatArray(size)
                for (id in words.indices) {
                    val quality = quality(word, id, guess)
                    if (quality <= 0f) continue
                    val level = level(quality)
                    for (place in places[id]) {
                        val item = place / fields
                        val field = place % fields
                        // the level leads, so a weak hit in the title never hides a full one in the artist
                        val value = level * LEVEL + quality * weights[field]
                        if (value > best[item]) best[item] = value
                        if (field == 0 && quality >= EXACT) inTitle[item]++
                    }
                }
                for (item in 0 until size) if (best[item] > 0f) {
                    val level = (best[item] / LEVEL).toInt()
                    met[item]++
                    sum[item] += best[item] - level * LEVEL
                    if (level < least[item]) least[item] = level.toByte()
                }
            }
            for (item in 0 until size) if (!out[item]) when {
                met[item] == term.words.size && least[item] == SURE -> total[item] += sum[item]
                (term.years != null || term.seconds != null) && answers(item, term) -> total[item] += BY_NUMBER * term.words.size
                met[item] == term.words.size -> { total[item] += sum[item]; if (least[item] < worst[item]) worst[item] = least[item] }
                term.optional -> total[item] -= MISSING
                else -> out[item] = true
            }
        }
        val hits = ArrayList<Hit>()
        for (item in 0 until size) {
            if (out[item] || !accepts(item)) continue
            var score = total[item] / wordCount
            if (worst[item] >= INSIDE) {
                val name = names[item * fields].orEmpty()
                score += when {
                    name == typed -> 120f
                    name.startsWith("$typed ") -> 40f
                    name.startsWith(typed) -> 30f
                    " $name".contains(" $typed") -> 20f
                    fields > 1 && names[item * fields + 1] == typed -> 25f
                    else -> 0f
                }
                // of two names that start alike the shorter is closer to what was typed
                if (name.startsWith(typed)) score += 10f * typed.length / name.length
                // "queen bohemian rhapsody" covers that whole title, and only part of a live version's
                if (lengths[item] > 0) score += 40f * minOf(1f, inTitle[item].toFloat() / lengths[item])
            }
            hits += Hit(item, score + worst[item] * LEVEL)
        }
        hits.sortWith { a, b -> b.score.compareTo(a.score).let { if (it != 0) it else a.item - b.item } }
        return hits
    }

    private fun quality(typed: String, id: Int, guess: Boolean): Float {
        val word = words[id]
        if (word.length >= typed.length) {
            if (word.startsWith(typed)) return if (word.length == typed.length) EXACT else 75f + 15f * typed.length / word.length
            if ((typed.length > 1 || typed[0].code >= 0x2E80) && word.contains(typed)) return 45f + 10f * typed.length / word.length
        }
        if (!guess || !guessable(typed)) return 0f
        val limit = if (typed.length >= 7) 2 else 1
        // a cheap no: too many letters of one are nowhere in the other
        if (Integer.bitCount(letters(typed) and letters[id].inv()) > limit) return 0f
        if (word.length >= typed.length - limit && word.length <= typed.length + limit) {
            val off = SearchText.distance(typed, word, limit)
            if (off == 1 || off <= limit && typed[0] == word[0]) return if (off == 1) 38f else 28f
        }
        // the end may simply not be typed yet
        if (typed.length >= 5 && word.length > typed.length && typed[0] == word[0]) {
            val off = SearchText.distance(typed, word, limit, start = true)
            if (off <= limit) return if (off == 1) 33f else 23f
        }
        return 0f
    }

    // 1998 is not a misspelt 1999, and one letter of a korean syllable makes another word
    private fun guessable(word: String) = word.length >= 4 && word.none(Char::isDigit) && word[0].code < 0x2E80 && word[0].code !in 0x1100..0x11FF

    private fun letters(word: String): Int {
        var mask = 0
        for (c in word) mask = mask or (1 shl (c.code and 31))
        return mask
    }

    private fun level(quality: Float): Float = when { quality >= 60f -> 3f; quality >= 45f -> 2f; else -> 1f }

    class Hit(val item: Int, val score: Float)

    private class IntList {
        private var items = IntArray(2)
        private var size = 0
        fun add(value: Int) {
            if (size > 0 && items[size - 1] == value) return
            if (size == items.size) items = items.copyOf(size * 2)
            items[size++] = value
        }
        fun toArray(): IntArray = items.copyOf(size)
    }

    companion object {
        const val LEVEL = 1_000f
        const val SURE: Byte = 3
        const val INSIDE: Byte = 2
        const val EXACT = 100f
        const val BY_NUMBER = 40f
        const val MISSING = 5f
        const val ENOUGH = 20
    }
}

// what a song is found by, the closest first
internal fun indexSongs(songs: List<Song>) = WordIndex(songs.size, floatArrayOf(1f, 0.95f, 0.8f, 0.5f)) { i, field ->
    songs[i].let { when (field) { 0 -> it.title; 1 -> it.artist; 2 -> it.album; else -> GenreText.split(it.genre).joinToString(" ") } }
}

// everything one library holds, searched in memory; both apps match and rank through here
class SearchIndex(val songs: List<Song>, val albums: List<Album>, val artists: List<Artist> = emptyList(), val playlists: List<Playlist> = emptyList(),
                  albumYears: Map<String, Int> = emptyMap()) {
    private val years: IntArray = run {
        val known = albums.filter { it.year > 0 }.associate { it.id to it.year }
        // servers that give a song no year of its own still give its album one
        IntArray(songs.size) { i -> songs[i].year.takeIf { it > 0 } ?: known[songs[i].albumId] ?: albumYears[songs[i].albumId] ?: 0 }
    }
    private val songWords = indexSongs(songs)
    private val albumWords = WordIndex(albums.size, floatArrayOf(1f, 0.9f)) { i, f -> albums[i].let { if (f == 0) it.title else it.artist } }
    private val artistWords = WordIndex(artists.size, floatArrayOf(1f)) { i, _ -> artists[i].name }
    private val playlistWords = WordIndex(playlists.size, floatArrayOf(1f)) { i, _ -> playlists[i].title }
    private val ids: Set<String> by lazy { songs.mapTo(HashSet()) { it.id } }
    private val recordings: Map<String, List<Int>> by lazy { songs.indices.groupBy { recordingKey(songs[it].title) } }
    private val versions: Map<String, List<Int>> by lazy { songs.indices.groupBy { recordingKey(plainTitle(songs[it].title)) } }

    private class Ranked<T>(val item: T, val score: Float)

    // [found] is what a server answered itself: anything the index doesn't have yet is ranked among the rest.
    // of two that fit equally well the one in [shown] goes first, so a list on screen only moves for a better match
    fun search(query: SearchQuery, found: SearchResults? = null, typos: Boolean = true, shown: SearchResults? = null): SearchResults {
        if (query.lyrics != null || query.isBlank) return SearchResults()
        val enough = if (typos) WordIndex.ENOUGH else 0
        val fresh = found?.let { r ->
            val albumIds = albums.mapTo(HashSet()) { it.id }; val artistIds = artists.mapTo(HashSet()) { it.id }; val playlistIds = playlists.mapTo(HashSet()) { it.id }
            SearchIndex(r.songs.filter { it.id !in ids }.distinctBy { it.id }, r.albums.filter { it.id !in albumIds }.distinctBy { it.id },
                r.artists.filter { it.id !in artistIds }.distinctBy { it.id }, r.playlists.filter { it.id !in playlistIds }.distinctBy { it.id },
                albums.filter { it.year > 0 }.associate { it.id to it.year })
        }
        val answered = found?.let { query.narrow(it) }
        fun <T> merged(most: Int, id: (T) -> String, pick: SearchIndex.() -> List<Ranked<T>>, all: SearchResults.() -> List<T>): List<T> {
            // a year or length on its own lists everything it fits, in the library's order
            val limit = if (query.terms.isEmpty()) Int.MAX_VALUE else most
            val own = pick()
            val more = fresh?.pick().orEmpty()
            val places = shown?.all().orEmpty().withIndex().associate { (place, item) -> id(item) to place }
            val ranked = (if (more.isEmpty() && places.isEmpty()) own
                else (own + more).sortedWith(compareByDescending<Ranked<T>> { it.score }.thenBy { places[id(it.item)] ?: Int.MAX_VALUE })).take(limit).map { it.item }
            if (answered == null || ranked.size == limit) return ranked
            // the server had its reasons for one that doesn't match here, such as a composer, so it still shows, last
            val listed = ranked.mapTo(HashSet(), id)
            return (ranked + answered.all().filter { listed.add(id(it)) }).take(limit)
        }
        return SearchResults(
            songs = merged(SONGS, { it.id }, { rankedSongs(query, enough) }, { songs }),
            albums = if (query.seconds != null) emptyList() else merged(ALBUMS, { it.id }, { rankedAlbums(query, enough) }, { albums }),
            artists = if (query.narrows) emptyList() else merged(ARTISTS, { it.id }, { artistWords.search(query.terms, query.typed, { true }, { _, _ -> false }, enough).map { Ranked(artists[it.item], it.score) } }, { artists }),
            playlists = if (query.narrows) emptyList() else merged(PLAYLISTS, { it.id }, { playlistWords.search(query.terms, query.typed, { true }, { _, _ -> false }, enough).map { Ranked(playlists[it.item], it.score) } }, { playlists }),
        )
    }

    private fun rankedSongs(query: SearchQuery, enough: Int): List<Ranked<Song>> =
        if (query.terms.isEmpty()) songs.indices.filter { query.fits(songs[it], years[it]) }.map { Ranked(songs[it], 0f) }
        else songHits(query, enough).map { Ranked(songs[it.item], it.score) }

    private fun songHits(query: SearchQuery, enough: Int): List<WordIndex.Hit> = songWords.search(query.terms, query.typed, { query.fits(songs[it], years[it]) }, { i, term ->
        term.years?.contains(years[i]) == true || term.seconds?.contains(songs[i].durationSec) == true
    }, enough)

    private fun rankedAlbums(query: SearchQuery, enough: Int): List<Ranked<Album>> {
        val accepts = { i: Int -> query.fits(albums[i]) }
        if (query.terms.isEmpty()) return albums.indices.filter(accepts).map { Ranked(albums[it], 0f) }
        return albumWords.search(query.terms, query.typed, accepts, { i, term -> term.years?.contains(albums[i].year) == true }, enough)
            .map { Ranked(albums[it.item], it.score) }
    }

    // songs whose lyrics were found somewhere, in the order given, each with the line that matched
    fun withLyrics(query: SearchQuery, matches: List<LyricMatch>): SearchResults {
        val lines = LinkedHashMap<Int, String>()
        for (match in matches) {
            fun own(found: List<Int>?) = found.orEmpty().filter { query.fits(songs[it], years[it]) && sameArtist(songs[it].artist, match.artist) }
            // a remaster or a live take has the same words, so it stands in for a song that isn't here itself
            val same = own(recordings[recordingKey(match.title)])
            val own = same.filter { songs[it].title.equals(match.title, ignoreCase = true) }.ifEmpty { same }.ifEmpty { own(versions[recordingKey(plainTitle(match.title))]) }
            own.forEach { lines.putIfAbsent(it, match.line) }
        }
        // words typed beside the line are found in a song the way they are without one
        val named = if (query.terms.isEmpty() || lines.isEmpty()) lines.keys else songHits(query, WordIndex.ENOUGH).mapTo(HashSet()) { it.item }
        val kept = lines.entries.filter { it.key in named }.take(SONGS)
        return SearchResults(songs = kept.map { songs[it.key] }, lyricLines = kept.associate { songs[it.key].id to it.value })
    }

    private fun sameArtist(own: String, other: String): Boolean {
        val a = SearchText.words(own).toSet()
        val b = SearchText.words(other).toSet()
        return a.isEmpty() || b.isEmpty() || a.containsAll(b) || b.containsAll(a)
    }

    companion object {
        const val SONGS = 200
        const val ALBUMS = 60
        const val ARTISTS = 30
        const val PLAYLISTS = 30
    }
}
