package com.aurora.music.data.remote

import com.aurora.music.util.AppLog
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Asks YouTube for a video's streams in one request, where NewPipe also loads page details that playback never uses.
 * It asks as an early YouTube app for Apple's headset: that one still gets plain links, and they open more reliably than
 * those of the newer version NewPipe asks as. YouTube can end that any day, and it never gets live or restricted videos,
 * so whatever this answers null to is left to NewPipe. Every call blocks on the network.
 */
class YouTubeDirect(http: OkHttpClient, private val api: String = API, private val now: () -> Long = System::currentTimeMillis) {
    class Stream(val url: String, val kbps: Int, val height: Int, val fps: Int)
    /** Both best first; the video streams have no sound. */
    class Streams(val audio: List<Stream>, val video: List<Stream>)

    // NewPipe comes after this, so a slow answer isn't waited for
    private val http = http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
    @Volatile private var visitor: String? = null
    private val refused = ConcurrentHashMap<String, Long>()

    fun streams(videoId: String): Streams? {
        refused[videoId]?.let { if (now() - it < REFUSED_MS) return null else refused.remove(videoId) }
        return try {
            // some visitor ids never get an answer, so one that doesn't is replaced once
            val answer = ask(videoId) ?: run { visitor = null; ask(videoId) }
            answer?.let { read(videoId, it) }.also { if (it == null) AppLog.d(TAG, "No direct streams for ${AppLog.name(videoId)}") }
        } catch (e: IOException) {
            AppLog.w(TAG, "Direct lookup failed for ${AppLog.name(videoId)}: ${e.javaClass.simpleName}")
            null
        }
    }

    /** A link of this video was refused: its next lookups are left to NewPipe for a while, and the others ask as a new visitor. */
    fun refuse(videoId: String) {
        if (refused.size >= 256) refused.clear()
        refused[videoId] = now()
        visitor = null
    }

    private fun ask(videoId: String): JsonObject? {
        val id = visitor ?: synchronized(this) {
            visitor ?: post("visitor_id", null, null)?.obj("responseContext")?.string("visitorData")?.ifBlank { null }?.also { visitor = it }
        } ?: return null
        return post("player", id, videoId)?.takeIf { it.has("playabilityStatus") }
    }

    private fun post(endpoint: String, visitor: String?, videoId: String?): JsonObject? {
        val client = json("clientName" to "VISIONOS", "clientVersion" to VERSION, "deviceMake" to "Apple", "deviceModel" to "RealityDevice14,1",
            "osName" to "VISION_OS", "osVersion" to "1.3", "platform" to "MOBILE", "hl" to "en-GB", "gl" to "GB")
        client.addProperty("utcOffsetMinutes", 0)
        visitor?.let { client.addProperty("visitorData", it) }
        val body = JsonObject().apply {
            add("context", JsonObject().apply { add("client", client) })
            if (videoId != null) {
                addProperty("videoId", videoId)
                addProperty("contentCheckOk", true)
                addProperty("racyCheckOk", true)
            }
        }
        val request = Request.Builder().url("$api/$endpoint?prettyPrint=false").header("User-Agent", USER_AGENT)
            .header("X-YouTube-Client-Name", "101").header("X-YouTube-Client-Version", VERSION)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        return http.newCall(request).execute().use { response ->
            val text = response.body?.string()
            if (response.isSuccessful) runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() else null
        }
    }

    private fun read(videoId: String, answer: JsonObject): Streams? {
        val status = answer.obj("playabilityStatus").string("status")
        // youtube takes this visitor for a bot, or wants an account
        if (status == "LOGIN_REQUIRED") visitor = null
        val details = answer.obj("videoDetails")
        // a client youtube turned away gets another video that says so
        if (status != "OK" || details.string("videoId") != videoId || details.get("isLive")?.asBoolean == true) return null
        val formats = answer.obj("streamingData").array("adaptiveFormats").mapNotNull { it as? JsonObject }.filter(::playable)
        val audio = formats.filter { it.string("mimeType").startsWith("audio/") }
        if (audio.isEmpty()) return null
        return Streams(
            // dubbed tracks come after the original
            audio.sortedWith(compareBy<JsonObject> { it.obj("audioTrack").get("audioIsDefault")?.asBoolean == false }.thenByDescending(::kbps)).map(::stream),
            formats.filter { it.string("mimeType").startsWith("video/") }.map(::stream)
                .sortedWith(compareByDescending<Stream> { it.height }.thenByDescending { it.fps }))
    }

    private fun playable(format: JsonObject): Boolean {
        val url = format.string("url").toHttpUrlOrNull() ?: return false
        // a link with an n has to be solved with the site's own script first, and a segmented one isn't a file
        return url.isHttps && url.queryParameter("n") == null && format.string("type") != "FORMAT_STREAM_TYPE_OTF" && format.get("isDrc")?.asBoolean != true
    }

    private fun stream(format: JsonObject) = Stream(format.string("url"), kbps(format), number(format, "height"), number(format, "fps"))

    private fun kbps(format: JsonObject): Int = NOMINAL_KBPS[number(format, "itag")]
        ?: ((number(format, "averageBitrate").takeIf { it > 0 } ?: number(format, "bitrate")) / 1000)

    private fun number(format: JsonObject, key: String): Int = format.string(key).toIntOrNull() ?: 0

    companion object {
        private const val TAG = "YtDirect"
        private const val API = "https://youtubei.googleapis.com/youtubei/v1"
        private const val VERSION = "0.1"
        private const val USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_6) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15"
        private const val REFUSED_MS = 10 * 60_000L
        // what NewPipe calls these formats, so both ways pick the same stream and show the same number
        private val NOMINAL_KBPS = mapOf(139 to 48, 140 to 128, 141 to 256, 249 to 50, 250 to 70, 251 to 160)
    }
}
