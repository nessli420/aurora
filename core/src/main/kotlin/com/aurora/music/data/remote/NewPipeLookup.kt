package com.aurora.music.data.remote

import com.aurora.music.data.CommentPage
import com.aurora.music.data.YouTubeAudioOption
import com.aurora.music.data.YouTubeDownloadFormat
import com.aurora.music.data.YouTubeDownloads
import com.aurora.music.data.YouTubeSearchMatch
import com.aurora.music.model.TrackComment
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import java.util.Locale

/** NewPipe's extractor, the way Aurora looked up YouTube before it had its own. The app brings the library along. */
class NewPipeLookup(private val http: OkHttpClient) : YouTubeLookup {
    // links kept from before there was a choice have no name in front
    override val key = ""
    private val youtube by lazy { NewPipe.init(Fetcher(http)); ServiceList.YouTube }

    override fun search(query: String, source: YouTubeSearchMatch.Source): List<YouTubeLookup.Found> =
        youtube.getSearchExtractor(query, listOf(source.filter), "").apply { fetchPage() }.initialPage.items.filterIsInstance<StreamInfoItem>().mapNotNull { item ->
            val id = item.url.substringAfter("v=", "").take(11)
            if (!id.matches(YouTubeLookup.VIDEO_ID)) null
            else YouTubeLookup.Found(id, item.name.orEmpty(), item.uploaderName.orEmpty(), item.duration.toInt(), item.thumbnails.maxByOrNull { it.height }?.url.orEmpty(), item.viewCount)
        }

    override fun streams(videoId: String): YouTubeLookup.Streams {
        val info = info(videoId)
        fun height(stream: VideoStream) = stream.resolution.orEmpty().takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        val playlist = info.hlsUrl.orEmpty().ifBlank { null }?.let { YouTubeLookup.Playlist(it, YouTubeLookup.HLS) }
            ?: info.dashMpdUrl.orEmpty().ifBlank { null }?.let { YouTubeLookup.Playlist(it, YouTubeLookup.DASH) }
        return YouTubeLookup.Streams(
            files(info.audioStreams).sortedByDescending { it.averageBitrate }.map { YouTubeLookup.Audio(it.content, it.averageBitrate) },
            files(info.videoOnlyStreams + info.videoStreams).sortedWith(compareByDescending(::height).thenByDescending { it.fps })
                .map { YouTubeLookup.Video(it.content, height(it), it.fps, H264.any { name -> name in it.codec.orEmpty().lowercase(Locale.ROOT) }) },
            files(info.videoStreams).sortedBy { height(it).takeIf { size -> size > 0 } ?: Int.MAX_VALUE }.map { it.content },
            playlist, info.streamType in setOf(StreamType.LIVE_STREAM, StreamType.AUDIO_LIVE_STREAM))
    }

    override fun download(videoId: String): YouTubeLookup.Download = download(videoId, null)

    /** With an [account], YouTube's own site is asked as that account; nothing else gets its cookies. */
    fun download(videoId: String, account: YouTubeMusicWebSession?): YouTubeLookup.Download {
        Fetcher.account.set(account)
        val info = try { info(videoId) } finally { Fetcher.account.remove() }
        val options = files(info.audioStreams).mapNotNull { stream ->
            option(stream)?.let { YouTubeAudioOption(stream.content, it, stream.averageBitrate) }
        }
        val year = runCatching { info.uploadDate?.offsetDateTime()?.year }.getOrNull()
        return YouTubeLookup.Download(YouTubeDownloads.tags(info.name.orEmpty(), info.uploaderName.orEmpty(), text(info.description), year),
            info.thumbnails.maxByOrNull { it.height }?.url.orEmpty(), options)
    }

    override fun signatureTimestamp(videoId: String): Int? {
        youtube
        return runCatching { YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId) }.getOrNull()
    }

    private class Cursor(val url: String, val page: Page)

    override fun comments(videoId: String, next: Any?): CommentPage? {
        val cursor = next as? Cursor
        val url = cursor?.url ?: watch(videoId)
        // youtube words the ages in the app's language
        val extractor = youtube.getCommentsExtractor(url).apply { forceLocalization(Localization.fromLocale(Locale.getDefault())) }
        if (cursor != null) return extractor.getPage(cursor.page).let { page(url, it.items, it.nextPage) }
        val info = CommentsInfo.getInfo(extractor)
        if (info.isCommentsDisabled) return null
        return page(url, info.relatedItems, info.nextPage)
    }

    private fun page(url: String, items: List<CommentsInfoItem>, next: Page?) =
        CommentPage(items.mapNotNull(::comment), next?.takeIf { Page.isValid(it) }?.let { Cursor(url, it) })

    private fun watch(videoId: String): String {
        require(videoId.matches(YouTubeLookup.VIDEO_ID))
        return "https://www.youtube.com/watch?v=$videoId"
    }

    private fun info(videoId: String): StreamInfo = StreamInfo.getInfo(youtube, watch(videoId))

    private fun <T : Stream> files(streams: List<T>): List<T> =
        streams.filter { it.isUrl && it.content.isNotBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }.distinctBy { it.content }

    private fun option(stream: AudioStream): YouTubeDownloadFormat? = when {
        stream.format == MediaFormat.M4A -> YouTubeDownloadFormat.M4A
        stream.format == MediaFormat.WEBMA_OPUS || stream.format == MediaFormat.OPUS || stream.codec.orEmpty().contains("opus", ignoreCase = true) -> YouTubeDownloadFormat.OPUS
        else -> null
    }

    private class Fetcher(private val client: OkHttpClient) : Downloader() {
        override fun execute(request: Request): Response {
            val builder = okhttp3.Request.Builder().url(request.url())
            request.headers().forEach { (name, values) ->
                builder.removeHeader(name)
                values.forEach { builder.addHeader(name, it) }
            }
            if (request.headers()["User-Agent"].isNullOrEmpty()) builder.header("User-Agent", USER_AGENT)
            val session = account.get()
            val url = builder.build().url
            if (session != null && url.isHttps && url.host == "www.youtube.com") {
                builder.header("Cookie", session.cookie)
                    .header("Authorization", session.authorization(System.currentTimeMillis() / 1000, "https://www.youtube.com"))
                    .header("X-Goog-AuthUser", session.authUser)
            }
            val data = request.dataToSend()
            builder.method(request.httpMethod(), data?.toRequestBody(null, 0, data.size))
            return client.newCall(builder.build()).execute().use {
                Response(it.code, it.message, it.headers.toMultimap(), it.body?.string(), it.request.url.toString())
            }
        }

        companion object {
            val account = ThreadLocal<YouTubeMusicWebSession?>()
        }
    }

    companion object {
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        private val H264 = listOf("avc", "h264")
        private val BREAK = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
        private val TAG = Regex("<[^>]+>")
        private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);")

        fun comment(item: CommentsInfoItem): TrackComment? {
            val body = text(item.commentText)
            if (item.commentId.isNullOrBlank() || body.isBlank()) return null
            // the smallest avatar youtube offers is still 88px, plenty for the row
            val avatar = item.uploaderAvatars.minByOrNull { it.height }?.url.orEmpty()
            return TrackComment(item.commentId, body, -1, item.uploaderName.orEmpty(), avatar,
                item.likeCount.coerceAtLeast(0), item.textualUploadDate.orEmpty())
        }

        fun text(d: Description?): String {
            val content = d?.content().orEmpty()
            if (d?.type() != Description.Type.HTML) return content.trim()
            return content.replace(BREAK, "\n").replace(TAG, "").replace(ENTITY) { match ->
                when (val name = match.groupValues[1]) {
                    "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
                    else -> runCatching { String(Character.toChars(if (name.startsWith("#x")) name.drop(2).toInt(16) else name.drop(1).toInt())) }
                        .getOrDefault(match.value)
                }
            }.trim()
        }
    }
}
