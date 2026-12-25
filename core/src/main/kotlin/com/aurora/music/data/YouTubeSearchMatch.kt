package com.aurora.music.data

import com.aurora.music.util.markFreeKey
import java.text.Normalizer
import kotlin.math.abs

/**
 * Picks the YouTube upload a song without its own audio plays. YouTube refuses single videos now and then (age gate,
 * region block, bot check, a stream that won't open), so the best few results are tried in turn, songs first and
 * plain videos after, instead of failing the song on the first refusal.
 */
object YouTubeSearchMatch {
    data class Candidate(val videoId: String, val title: String, val uploader: String, val durationSec: Int)
    data class Match<T>(val candidate: Candidate, val stream: T)

    enum class Source(val filter: String) { SONGS("music_songs"), VIDEOS("videos") }

    const val TRIES_PER_SOURCE = 4

    private val UNWANTED = listOf("cover", "karaoke", "instrumental", "live", "remix", "sped up", "speed up", "slowed", "nightcore", "reaction", "8d",
        "loop", "looped", "hour", "hours", "extended", "bass boosted", "mashup", "parody", "tribute", "tutorial",
        "in the style of", "made famous by", "originally performed by")
    private val FEATURE_WORDS = setOf("feat", "ft", "featuring")
    // what a video says besides the song and its artists; "topic" ends the names of youtube's own artist channels
    private val VIDEO_WORDS = FEATURE_WORDS + setOf("official", "music", "video", "audio", "lyric", "lyrics", "visualizer", "visualiser", "hd", "hq", "4k", "mv", "topic")
    private val GUESTS = Regex("[\\[(](?:feat\\.?|ft\\.?|featuring|with)\\s+([^)\\]]*)[)\\]]", RegexOption.IGNORE_CASE)

    fun <T : Any> find(
        query: String,
        durationSec: Int,
        search: (Source) -> List<Candidate>,
        open: (String) -> T?,
        log: (String) -> Unit = {},
    ): Match<T>? {
        if (query.isBlank()) return null
        val tried = HashSet<String>()
        for (source in Source.entries) {
            val found = try { search(source) } catch (e: InterruptedException) { throw e } catch (e: Exception) {
                log("${source.filter} search failed: ${e.javaClass.simpleName}")
                continue
            }
            val ranked = rank(query, durationSec, found, source).filter { it.videoId !in tried }.take(TRIES_PER_SOURCE)
            for (candidate in ranked) {
                tried += candidate.videoId
                val stream = try { open(candidate.videoId) } catch (e: InterruptedException) { throw e } catch (_: Exception) { null }
                if (stream != null) return Match(candidate, stream)
                log("${source.filter} result ${com.aurora.music.util.AppLog.name(candidate.videoId)} did not open")
            }
        }
        return null
    }

    /**
     * Results naming every word of the query at the right length first, then by how much of the query they name,
     * then by length. A result whose length YouTube doesn't tell, such as a day-long live stream, never counts as the
     * right length. Song results are all kept, as a romanised query can name nothing of a song filed in its own
     * script. Plain videos must name the song at a length near its own: a different song that only shares the title
     * would otherwise play, where returning nothing lets the SoundCloud stand-in try.
     */
    fun rank(query: String, durationSec: Int, candidates: List<Candidate>, source: Source = Source.SONGS): List<Candidate> {
        val queryWords = words(query).toSet()
        val queryText = " ${words(query).joinToString(" ")} "
        // the services list further artists after a comma or an ampersand, and guests in brackets after the title
        val plain = PlaylistMatcher.stripTags(query)
        val credits = (listOf(plain.replace(GUESTS, " ")) + GUESTS.findAll(plain).map { it.groupValues[1] })
            .flatMap { it.split(',', '&') }.map { words(it) - FEATURE_WORDS }.filter { it.isNotEmpty() }
        val run = words(query).joinToString("")
        fun known(word: String) = word in queryWords || word in VIDEO_WORDS || word.endsWith("vevo") && word.removeSuffix("vevo") in run
        // a video may leave out a remaster note, and artists after the first as long as it brings in no other words
        fun namesSong(text: List<String>): Boolean {
            val missing = credits.filterNot(text::containsAll)
            return credits.isNotEmpty() && (missing.isEmpty() ||
                credits.first() !in missing && missing.none { it.any(text::contains) } && text.all(::known))
        }
        class Scored(val candidate: Candidate, val cover: Double, val gap: Int?, val unwanted: Boolean, val named: Boolean)
        val scored = candidates.distinctBy { it.videoId }.map { candidate ->
            val text = words("${candidate.title} ${candidate.uploader}")
            val have = text.toSet()
            val cover = if (queryWords.isEmpty()) 0.0 else queryWords.count { it in have }.toDouble() / queryWords.size
            val gap = when {
                durationSec <= 0 -> null
                candidate.durationSec > 0 -> abs(candidate.durationSec - durationSec)
                else -> Int.MAX_VALUE
            }
            val joined = " ${text.joinToString(" ")} "
            val unwanted = UNWANTED.any { " $it " in joined && " $it " !in queryText }
            Scored(candidate, cover, gap, unwanted, source == Source.SONGS || namesSong(text))
        }
        return scored
            .filter { source == Source.SONGS || it.named && (it.gap == null || it.gap <= maxOf(20, durationSec / 10)) }
            .sortedWith(compareByDescending<Scored> { !it.unwanted && it.cover >= 1.0 && lengthAgrees(it.gap, durationSec) }
                .thenByDescending { it.unwanted && it.cover >= 1.0 && it.gap != null && it.gap <= 2 && otherTake(it.candidate, queryText) }
                .thenBy { it.unwanted }
                .thenByDescending { (it.cover * 4).toInt() }
                // a long title fills most of the query by itself, so the one naming the artist too comes first
                .thenByDescending { if (lengthAgrees(it.gap, durationSec)) 1 + it.cover else 0.0 }
                .thenBy { it.gap ?: Int.MAX_VALUE })
            .map { it.candidate }
    }

    // a live or extended take as long as the song is that song, which a karaoke version never is
    private fun otherTake(candidate: Candidate, queryText: String): Boolean {
        val text = " ${words("${candidate.title} ${candidate.uploader}").joinToString(" ")} "
        return UNWANTED.all { it == "live" || it == "extended" || " $it " !in text || " $it " in queryText }
    }

    private fun lengthAgrees(gap: Int?, durationSec: Int) = gap == null || gap <= maxOf(5, durationSec / 20)

    private fun words(value: String): List<String> = markFreeKey(value, Normalizer.Form.NFD).split(' ').filter { it.isNotBlank() }
}
