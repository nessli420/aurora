package com.aurora.music.data

import com.aurora.music.model.Song
import com.aurora.music.util.TrackMatch
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

data class LyricWord(val startMs: Long, val endMs: Long, val text: String)

data class LyricLine(
    val timeSec: Int,
    val text: String,
    val startMs: Long = timeSec * 1000L,
    val words: List<LyricWord> = emptyList(),
) {
    val displayText: String get() = if (words.isEmpty()) text else words.joinToString("") { it.text }

    fun sooner(ms: Long): LyricLine {
        fun moved(at: Long) = (at - ms).coerceAtLeast(0)
        val start = moved(startMs)
        return copy(timeSec = (start / 1000).toInt(), startMs = start,
            words = words.map { it.copy(startMs = moved(it.startMs), endMs = if (it.endMs < 0) -1 else moved(it.endMs)) })
    }
}

data class Lyrics(val lines: List<LyricLine>, val synced: Boolean, val source: String)

class LyricsRepository(
    private val backendProvider: () -> MediaBackend?,
    private val lrclibEnabledProvider: () -> Boolean,
    private val separatorsProvider: suspend () -> ArtistSeparators = { ArtistSeparators() },
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build(),
    private val orderProvider: suspend () -> List<String> = { DEFAULT_LYRICS_SOURCES },
    // whether spotify may supply lyrics for songs of this kind of source, its own songs included
    private val spotifyAllowed: suspend (ServerType?) -> Boolean = { true },
    private val clock: () -> Long = System::currentTimeMillis,
    private val appleAllowed: suspend (ServerType?) -> Boolean = { true },
    private val onFound: (Song, Lyrics) -> Unit = { _, _ -> },
) {
    private val gson = Gson()
    private val cache = object : LinkedHashMap<List<Any?>, CachedLyrics>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<Any?>, CachedLyrics>?) = size > 32
    }
    private var cacheBackend: MediaBackend? = null
    private val saving = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // the first save after a start reads every lyric saved so far, so nobody waits for it
    suspend fun lyricsFor(song: Song): Lyrics? = withContext(Dispatchers.IO) { lookup(song) }
        ?.also { found -> saving.launch { runCatching { onFound(song, found) } } }

    // sources are asked in the chosen order; synced lyrics win over an earlier plain result
    private suspend fun lookup(song: Song): Lyrics? {
        if (song.id.startsWith(com.aurora.music.ai.DJ_SPEECH_PREFIX)) return null
        // a file's own lyrics beat every lookup
        attempt { withContext(Dispatchers.IO) { FileLyrics.of(song) } }?.let { return it }
        val backend = backendProvider()
        val type = backend?.sourceType(song)
        val spotify = spotifyAllowed(type)
        val apple = appleAllowed(type)
        val order = orderProvider()
        val lrclib = lrclibEnabledProvider()
        val key: List<Any?> = listOf(song.id, song.playbackSource?.providerId, order, lrclib, spotify, apple)
        synchronized(cache) {
            if (cacheBackend !== backend) { cache.clear(); cacheBackend = backend }
            cache[key]?.takeIf { it.lasting || clock() - it.at < MISS_TTL_MS }
        }?.let { return it.lyrics }
        var failed = false
        val onError: (Exception) -> Unit = { failed = true }
        var result: Lyrics? = null
        // servers swallow errors, so a result after an empty source expires like a miss
        var emptied = false
        for (source in order) {
            val found = when (source) {
                "server" -> if (type == ServerType.SPOTIFY && !spotify || type == ServerType.APPLE_MUSIC && !apple) null else attempt(onError) { backend?.serverLyrics(song) }
                "spotify" -> if (spotify) attempt(onError) { backend?.catalogueLyrics(song) } else null
                "apple" -> if (apple) attempt(onError) { backend?.catalogueLyrics(song, ServerType.APPLE_MUSIC) } else null
                "lrclib" -> if (lrclib) fetchLrcLib(song, onError) else null
                else -> null
            }
            if (found == null) { emptied = true; continue }
            if (found.synced) { result = found; break }
            if (result == null) result = found
        }
        // some backends swallow cancellation, which would look like a miss
        currentCoroutineContext().ensureActive()
        if (!failed) synchronized(cache) { if (cacheBackend === backend) cache[key] = CachedLyrics(result, clock(), result != null && !emptied) }
        return result
    }

    // an upload often names the artist in its title, but every reading costs more requests, so they wait until the plain one finds nothing
    private suspend fun fetchLrcLib(song: Song, onError: (Exception) -> Unit): Lyrics? {
        var dead = false
        for (reading in listOf(song) + recordingVariants(song.copy(title = plainTitle(song.title))).drop(1)) {
            askLrcLib(reading) { dead = dead || it is IOException; onError(it) }?.let { return it }
            if (dead) break
        }
        return null
    }

    private suspend fun askLrcLib(song: Song, onError: (Exception) -> Unit): Lyrics? = withContext(Dispatchers.IO) {
        val cTitle = plainTitle(song.title)
        val separators = separatorsProvider()
        val artists = artistNames(song.artist, separators)
        val credits = (listOf(song.artist.trim()) + artists).distinctBy(::artistNameKey)
        val titles = listOf(song.title, cTitle).distinct()
        var plain: Lyrics? = null
        val stopOnIo: (Exception) -> Unit = { e -> onError(e); if (e is IOException) throw e }

        // Exhaust the full credit first, then each artist in credited order.
        try {
            for (artist in credits) {
                currentCoroutineContext().ensureActive()
                val candidates = linkedSetOf<LrcLibDto>()
                for (title in titles) {
                    attempt(stopOnIo) { lrcGet(artist, title, song.album, song.durationSec) }?.let { dto ->
                        if (plausible(dto, song, cTitle, artists, separators)) {
                            syncedFrom(dto, song)?.let { return@withContext it }
                            candidates += dto
                        }
                    }
                }
                for (title in titles) {
                    attempt(stopOnIo) { lrcSearch(title, artist) }?.let { candidates += it }
                }
                attempt(stopOnIo) { lrcSearchQ("$artist $cTitle") }?.let { candidates += it }
                val plausible = candidates.filter { plausible(it, song, cTitle, artists, separators) }
                    .sortedByDescending { score(it, song) }
                plausible.firstNotNullOfOrNull { syncedFrom(it, song) }?.let { return@withContext it }
                if (plain == null) plain = plausible.firstNotNullOfOrNull(::plainFrom)
            }
        } catch (_: IOException) {
            // a dead host would stall every remaining call
        }
        plain
    }

    private suspend fun <T> attempt(onError: (Exception) -> Unit = {}, block: suspend () -> T): T? {
        currentCoroutineContext().ensureActive()
        return try { block() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { onError(e); null }
    }

    private fun artistNames(credit: String, separators: ArtistSeparators): List<String> {
        if (credit.isBlank()) return emptyList()
        val rules = separators.rules.orEmpty()
        val extras = listOf(
            ArtistSeparator("feat", SeparatorMatch.WORD), ArtistSeparator("ft", SeparatorMatch.WORD),
            ArtistSeparator("featuring", SeparatorMatch.WORD), ArtistSeparator("x", SeparatorMatch.SPACED),
            ArtistSeparator("×", SeparatorMatch.SPACED), ArtistSeparator("+", SeparatorMatch.SPACED),
            ArtistSeparator("|", SeparatorMatch.ANYWHERE),
        ).filter { extra -> rules.none {
            it.text.equals(extra.text, ignoreCase = true) ||
                (it.match == SeparatorMatch.OFF && it.text?.trimEnd('.').equals(extra.text, ignoreCase = true))
        } }
        val names = ArtistSeparators(rules + extras).split(credit)
        return (if (names.size > 1) names.map { it.trim(' ', '(', ')', '[', ']') } else names)
            .filter(String::isNotBlank).distinctBy(::artistNameKey)
    }

    private fun plausible(dto: LrcLibDto, song: Song, cTitle: String, artists: List<String>, separators: ArtistSeparators): Boolean {
        val title = matchKey(dto.trackName ?: return false)
        if (title.isBlank() || title !in setOf(matchKey(song.title), matchKey(cTitle))) return false
        val artist = dto.artistName.orEmpty()
        if (artist.isBlank() || song.artist.isBlank()) return true
        if (matchKey(artist) == matchKey(song.artist)) return true
        val credited = artists.map(::matchKey).filter(String::isNotBlank).toSet()
        return artistNames(artist, separators).any { matchKey(it) in credited }
    }

    private fun matchKey(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKD)
        .replace(MARKS, "").lowercase(Locale.ROOT)
        .replace(NON_WORD, " ").trim()

    // another take of the song has the right words at the wrong times
    private fun fits(dto: LrcLibDto, song: Song): Boolean {
        val length = dto.duration?.takeIf { it > 0 } ?: return true
        return song.durationSec <= 0 || abs(length - song.durationSec) <= SAME_TAKE_SEC
    }

    private fun score(dto: LrcLibDto, song: Song): Int {
        var s = 0
        if (!dto.syncedLyrics.isNullOrBlank() && fits(dto, song)) s += 1000
        val dur = dto.duration?.toInt()
        if (dur != null && song.durationSec > 0) {
            val d = abs(dur - song.durationSec)
            s += if (d <= TrackMatch.DURATION_TOLERANCE_SEC) 100 else -d
        }
        if (matchKey(dto.trackName ?: "") == matchKey(song.title)) s += 10
        return s
    }

    // anybody can upload there, so an entry that breaks the parser is only skipped
    private fun timed(dto: LrcLibDto): List<LyricLine>? = dto.syncedLyrics?.takeIf { it.isNotBlank() }
        ?.let { runCatching { parseLrc(it) }.getOrNull() }?.takeIf { lines -> lines.any { it.text.isNotBlank() } }

    private fun syncedFrom(dto: LrcLibDto, song: Song): Lyrics? = if (fits(dto, song)) timed(dto)?.let { Lyrics(it, true, "LRCLIB") } else null

    private fun plainFrom(dto: LrcLibDto): Lyrics? = (dto.plainLyrics?.takeIf { it.isNotBlank() }?.lines() ?: timed(dto)?.map { it.text })
        ?.let { Lyrics(it.map { l -> LyricLine(-1, l) }, false, "LRCLIB") }

    private fun lrcGet(artist: String, title: String, album: String, durationSec: Int): LrcLibDto? {
        val url = buildString {
            append("https://lrclib.net/api/get")
            append("?artist_name=").append(enc(artist))
            append("&track_name=").append(enc(title))
            if (album.isNotBlank()) append("&album_name=").append(enc(album))
            if (durationSec > 0) append("&duration=").append(durationSec)
        }
        http.newCall(req(url)).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string() ?: return null
            return runCatching { gson.fromJson(body, LrcLibDto::class.java) }.getOrNull()
        }
    }

    private fun lrcSearch(track: String, artist: String): List<LrcLibDto> {
        val url = "https://lrclib.net/api/search?track_name=${enc(track)}&artist_name=${enc(artist)}"
        return searchUrl(url)
    }

    private fun lrcSearchQ(q: String): List<LrcLibDto> =
        searchUrl("https://lrclib.net/api/search?q=${enc(q)}")

    private fun searchUrl(url: String): List<LrcLibDto> {
        http.newCall(req(url)).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string() ?: return emptyList()
            return runCatching { gson.fromJson(body, Array<LrcLibDto>::class.java).toList() }.getOrDefault(emptyList())
        }
    }

    private fun req(url: String): Request =
        Request.Builder().url(url).header("User-Agent", "Aurora Music (Navidrome client)").build()

    private data class LrcLibDto(
        val id: Long? = null,
        val trackName: String? = null,
        val artistName: String? = null,
        val albumName: String? = null,
        val duration: Double? = null,
        val syncedLyrics: String? = null,
        val plainLyrics: String? = null,
    )

    private class CachedLyrics(val lyrics: Lyrics?, val at: Long, val lasting: Boolean)

    companion object {
        private const val MISS_TTL_MS = 10 * 60_000L
        private const val SAME_TAKE_SEC = 8
        // a chorus line can carry a time for every repeat, but not thousands of them
        private const val MOST_STARTS = 200
        private const val MOST_COPIES = 50_000
        private val MARKS = Regex("""\p{M}+""")
        private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")

        private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

        private val TAG = Regex("""\[(\d+):(\d{1,2})(?:[.:](\d{1,3}))?]""")
        // possessive, because backtracking through a long row of tags overflows the stack
        private val LEADING_TAGS = Regex("""^(?:\s*+\[\d++:\d{1,2}+(?:[.:]\d{1,3}+)?])++""")
        // positive means sooner
        private val OFFSET_TAG = Regex("""^\s*\[offset:\s*([+-]?\d{1,6})\s*]""", RegexOption.IGNORE_CASE)
        private val WORD_TAG = Regex("""[<\[](\d+):(\d{1,2})(?:[.:](\d{1,3}))?[>\]]""")

        private fun tagMs(m: MatchResult): Long {
            val min = m.groupValues[1].toLongOrNull() ?: 0L
            val sec = m.groupValues[2].toLongOrNull() ?: 0L
            val frac = m.groupValues[3]
            val ms = (frac.toLongOrNull() ?: 0L) * when (frac.length) { 1 -> 100; 2 -> 10; else -> 1 }
            return min * 60_000 + sec * 1000 + ms
        }

        fun parseLrc(lrc: String): List<LyricLine> {
            val out = mutableListOf<LyricLine>()
            var offset = 0L
            var copies = 0
            lrc.lineSequence().forEach { raw ->
                OFFSET_TAG.find(raw)?.let { offset = it.groupValues[1].toLong(); return@forEach }
                val lead = LEADING_TAGS.find(raw) ?: return@forEach
                val body = raw.substring(lead.range.last + 1)
                val starts = TAG.findAll(lead.value).map(::tagMs).take(MOST_STARTS).toList()
                val first = timedLine(starts.first(), body)
                out += first
                for (ms in starts.drop(1)) {
                    copies += first.words.size + 1
                    if (copies > MOST_COPIES) break
                    out += first.sooner(first.startMs - ms)
                }
            }
            return (if (offset == 0L) out else out.map { it.sooner(offset) }).sortedBy { it.startMs }
        }

        // enhanced lrc: <mm:ss.xx> (or inline [mm:ss.xx]) before each word
        fun timedLine(startMs: Long, body: String): LyricLine {
            val tags = WORD_TAG.findAll(body).toList()
            if (tags.isEmpty()) return LyricLine((startMs / 1000).toInt(), body.trim(), startMs)
            val segments = mutableListOf<Pair<Long, String>>()
            var at = startMs
            var from = 0
            for (m in tags) {
                segments += at to body.substring(from, m.range.first)
                at = tagMs(m)
                from = m.range.last + 1
            }
            segments += at to body.substring(from)
            val words = segments.mapIndexedNotNull { i, (time, text) ->
                if (text.isEmpty()) null else LyricWord(time, segments.getOrNull(i + 1)?.first ?: -1, text)
            }
            return trimmedLine(startMs, words)
        }

        fun trimmedLine(startMs: Long, timed: List<LyricWord>): LyricLine {
            val words = timed.toMutableList()
            while (words.firstOrNull()?.text?.isBlank() == true) words.removeAt(0)
            while (words.lastOrNull()?.text?.isBlank() == true) words.removeAt(words.lastIndex)
            if (words.isNotEmpty()) {
                words[0] = words[0].copy(text = words[0].text.trimStart())
                words[words.lastIndex] = words.last().copy(text = words.last().text.trimEnd())
            }
            return LyricLine((startMs / 1000).toInt(), words.joinToString("") { it.text }, startMs, words)
        }
    }
}
