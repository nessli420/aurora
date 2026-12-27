package com.aurora.music.data.remote

import com.aurora.music.data.BestCopy
import com.aurora.music.data.CommentPage
import com.aurora.music.data.YouTubeAudioOption
import com.aurora.music.data.YouTubeLookupChoice
import com.aurora.music.data.YouTubeSearchMatch
import com.aurora.music.data.YouTubeTrackTags
import com.aurora.music.data.recordingTitle
import com.aurora.music.model.Song
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10

/**
 * Everything Aurora asks YouTube without an account's api: songs, videos, their streams and comments. Every call blocks on
 * the network. An [IOException] can go away on another try, anything else thrown is YouTube's answer about that video.
 */
interface YouTubeLookup {
    class Found(val videoId: String, val title: String, val artist: String, val durationSec: Int, val artworkUrl: String = "", val plays: Long = 0)
    class Audio(val url: String, val kbps: Int)
    class Video(val url: String, val height: Int, val fps: Int, val h264: Boolean)

    /**
     * [audio] and [video] are best first. [withSound] has the videos that carry their sound, smallest first, and [playlist]
     * is what a live stream or one without files plays from.
     */
    class Streams(val audio: List<Audio>, val video: List<Video> = emptyList(), val withSound: List<String> = emptyList(),
        val playlist: Playlist? = null, val live: Boolean = false)
    class Playlist(val url: String, val mimeType: String)
    class Download(val tags: YouTubeTrackTags, val thumbnailUrl: String, val options: List<YouTubeAudioOption>)
    class Unavailable(message: String, cause: Throwable) : Exception(message, cause)

    /** What this lookup's links are kept under, as the other one's can stop working at another time. */
    val key: String

    fun search(query: String, source: YouTubeSearchMatch.Source): List<Found>
    fun streams(videoId: String): Streams
    fun download(videoId: String): Download
    /** The page at [next], or the first one; null when the video has its comments turned off. */
    fun comments(videoId: String, next: Any?): CommentPage?
    fun signatureTimestamp(videoId: String): Int?
    /** A link of this video was turned away, so its next lookup has to start afresh. */
    fun refused(videoId: String) {}

    companion object {
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
        const val HLS = "application/x-mpegURL"
        const val DASH = "application/dash+xml"
    }
}

/** Both lookups, and the one the settings name. Neither steps in for the other. */
class YouTubeLookups(val tonearm: YouTubeLookup, val newPipe: NewPipeLookup, private val choice: () -> YouTubeLookupChoice) {
    constructor(http: OkHttpClient, choice: () -> YouTubeLookupChoice) : this(TonearmLookup(http), NewPipeLookup(http), choice)

    val chosen: YouTubeLookup get() = if (choice() == YouTubeLookupChoice.NEWPIPE) newPipe else tonearm

    fun named(key: String): YouTubeLookup = if (key == newPipe.key) newPipe else tonearm

    fun songs(query: String): List<YouTubeLookup.Found> = chosen.let { lookup ->
        lookup.search(query, YouTubeSearchMatch.Source.SONGS).ifEmpty { lookup.search(query, YouTubeSearchMatch.Source.VIDEOS) }
            .filter { it.durationSec > 0 }.distinctBy { it.videoId }
    }

    /** The videos of this very recording, by its own artist. */
    fun recordings(song: Song): List<String> = chosen.search("${recordingTitle(song.title)} ${song.artist}", YouTubeSearchMatch.Source.SONGS)
        .filter { BestCopy.isRecording(song, Song(it.videoId, it.title, it.artist, "", "", it.durationSec)) }.map { it.videoId }

    fun candidates(query: String, source: YouTubeSearchMatch.Source): List<YouTubeSearchMatch.Candidate> =
        chosen.search(query, source).map { YouTubeSearchMatch.Candidate(it.videoId, it.title, it.artist, it.durationSec) }

    /** The picture of a video up to [maxHeight], or its smallest one when all are larger. */
    fun picture(http: OkHttpClient, videoId: String, maxHeight: Int?, userAgent: String): String? {
        if (!videoId.matches(YouTubeLookup.VIDEO_ID)) return null
        val lookup = chosen
        val known = lookup.streams(videoId).video.filter { it.height > 0 }
        val fitting = known.filter { it.height in 144..(maxHeight ?: Int.MAX_VALUE) }.ifEmpty { listOfNotNull(known.minByOrNull { it.height }) }
        val urls = fitting.sortedWith(compareByDescending<YouTubeLookup.Video> { it.height }.thenByDescending { it.h264 }.thenByDescending { it.fps })
            .map { it.url }.distinct().take(12)
        return YouTubeServers.firstOpen(http, urls, userAgent).also { if (it == null && urls.isNotEmpty()) lookup.refused(videoId) }
    }

    /** The music video of a song: the first of the best matches that [open] gives something for. */
    fun <T : Any> musicVideo(artist: String, title: String, durationSec: Int, open: (String) -> T?): T? {
        val artistName = artist.substringBefore(',').substringBefore(" feat.").trim()
        val titleKey = plain(title.substringBefore(" ("))
        val sourceTitle = plain(title)
        val artistKey = plain(artistName)
        val titleWords = titleKey.split(' ').filter { it.length > 1 }.toSet()
        if (artist.isBlank() || titleWords.isEmpty()) return null
        class Candidate(val id: String, val score: Double, val preferred: Boolean, val artistUploaded: Boolean, val exactTitle: Boolean)
        val lookup = chosen
        val found = LinkedHashMap<String, Candidate>()
        for (query in listOf("$artistName $title official music video", "$artistName $title visualizer", "$artistName $title")) {
            lookup.search(query, YouTubeSearchMatch.Source.VIDEOS).take(25).forEach { item ->
                val name = plain(item.title)
                val uploader = plain(item.artist)
                val overlap = titleWords.count { it in name.split(' ') }.toDouble() / titleWords.size
                if (overlap < 0.7 || !names(name, artistKey) && !names(uploader, artistKey) || item.durationSec <= 0) return@forEach
                val gap = if (durationSec > 0) abs(item.durationSec - durationSec).toDouble() else 0.0
                if (gap > maxOf(120.0, durationSec * 0.6)) return@forEach
                if (OTHER_TAKES.any { names(name, it) && !names(sourceTitle, it) }) return@forEach
                val exactTitle = names(name, titleKey)
                val artistUploaded = uploader == artistKey || uploader == "$artistKey vevo" || uploader == "$artistKey official"
                val score = overlap * 100 + (if (exactTitle) 25 else 0) + (if (artistUploaded) 20 else 0) + log10(item.plays.coerceAtLeast(0) + 1.0) * 5 - gap / 12
                found[item.videoId] = Candidate(item.videoId, score, VIDEO_NAMES.any { it in name }, artistUploaded, exactTitle)
            }
        }
        return found.values.sortedWith(compareByDescending<Candidate> { it.artistUploaded && it.preferred }
            .thenByDescending { it.artistUploaded && it.exactTitle }.thenByDescending { it.preferred }.thenByDescending { it.score })
            .take(5).firstNotNullOfOrNull { runCatching { open(it.id) }.getOrNull() }
    }

    private fun plain(value: String) = value.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    private fun names(value: String, phrase: String) = phrase.isNotBlank() && " $phrase " in " $value "

    private companion object {
        val VIDEO_NAMES = listOf("music video", "official video", "musikvideo", "visualizer", "visualiser")
        val OTHER_TAKES = listOf("cover", "reaction", "tutorial", "karaoke", "sped up", "slowed", "nightcore", "remaster", "remastered", "live", "version")
    }
}
