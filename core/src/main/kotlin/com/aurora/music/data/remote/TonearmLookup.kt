package com.aurora.music.data.remote

import com.aurora.music.data.CommentPage
import com.aurora.music.data.YouTubeAudioOption
import com.aurora.music.data.YouTubeDownloadFormat
import com.aurora.music.data.YouTubeDownloads
import com.aurora.music.data.YouTubeSearchMatch
import com.aurora.music.model.TrackComment
import com.aurora.music.util.AppLog
import io.github.nessli420.tonearm.Codec
import io.github.nessli420.tonearm.Delivery
import io.github.nessli420.tonearm.Details
import io.github.nessli420.tonearm.LookupException
import io.github.nessli420.tonearm.Reason
import io.github.nessli420.tonearm.Track
import io.github.nessli420.tonearm.YouTube
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.Locale

/** Aurora's own library, which gets a song's links in one request. It has no accounts. */
class TonearmLookup(http: OkHttpClient) : YouTubeLookup {
    private val youtube = YouTube(http)
    override val key = "tonearm"

    override fun search(query: String, source: YouTubeSearchMatch.Source): List<YouTubeLookup.Found> = asked {
        if (source == YouTubeSearchMatch.Source.SONGS) youtube.search(query) else youtube.videos(query, 25)
    }.map { YouTubeLookup.Found(it.id, it.title, it.artist, it.durationSec ?: 0, it.artworkUrl.orEmpty(), it.plays ?: 0) }

    override fun streams(videoId: String): YouTubeLookup.Streams = asked {
        val streams = youtube.streams(videoId)
        val (files, playlists) = streams.audio.partition { it.delivery == Delivery.FILE }
        YouTubeLookup.Streams(files.map { YouTubeLookup.Audio(it.url, it.kbps ?: 0) },
            streams.video.map { YouTubeLookup.Video(it.url, it.height, it.fps, "avc" in it.mimeType) },
            playlist = playlists.firstOrNull()?.let { YouTubeLookup.Playlist(it.url, YouTubeLookup.HLS) }, live = streams.live)
    }

    override fun download(videoId: String): YouTubeLookup.Download = asked {
        val options = youtube.streams(videoId).audio.filter { it.delivery == Delivery.FILE }.mapNotNull { stream ->
            val format = when (stream.codec) {
                Codec.OPUS -> YouTubeDownloadFormat.OPUS
                Codec.AAC -> YouTubeDownloadFormat.M4A
                else -> null
            }
            format?.let { YouTubeAudioOption(stream.url, it, stream.kbps ?: 0) }
        }
        val track: Track = youtube.track("https://www.youtube.com/watch?v=$videoId".toHttpUrl())
        // a song without its album and year is still worth having
        val details = try { youtube.details(videoId) } catch (e: IOException) {
            AppLog.w(TAG, "No details for ${AppLog.name(videoId)}: ${e.message}")
            Details("", null, null)
        }
        YouTubeLookup.Download(YouTubeDownloads.tags(track.title, track.artist, details.description, details.published?.take(4)?.toIntOrNull()),
            details.artworkUrl ?: track.artworkUrl.orEmpty(), options)
    }

    override fun comments(videoId: String, next: Any?): CommentPage? = asked {
        youtube.comments(videoId, next as? String, language(Locale.getDefault()))?.let { page ->
            CommentPage(page.comments.filter { it.text.isNotBlank() }.map {
                TrackComment(it.id, it.text, -1, it.author, it.avatarUrl.orEmpty(), (it.likes ?: 0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), it.age)
            }, page.next)
        }
    }

    override fun signatureTimestamp(videoId: String): Int? = try { youtube.signatureTimestamp() } catch (e: IOException) {
        AppLog.w(TAG, "No player number: ${e.message}")
        null
    }

    override fun refused(videoId: String) = youtube.refused(videoId)

    private inline fun <T> asked(ask: () -> T): T = try { ask() } catch (e: LookupException) {
        // these can pass, the rest is about the video itself
        if (e.reason == Reason.REFUSED || e.reason == Reason.UNREADABLE) throw e
        throw YouTubeLookup.Unavailable("${e.reason}: ${e.message}", e)
    }

    internal companion object {
        private const val TAG = "Tonearm"

        /** The app's language the way YouTube names it, for the words of a comment's age. */
        fun language(locale: Locale): String = when {
            locale.language != "zh" -> locale.toLanguageTag().substringBefore('-').ifEmpty { "en" }
            locale.script == "Hant" || locale.script.isEmpty() && locale.country in setOf("TW", "HK", "MO") -> "zh-TW"
            else -> "zh-CN"
        }
    }
}
