package com.aurora.music.data.remote

import com.aurora.music.model.Song
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

fun JsonObject.string(key: String): String = get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
fun JsonObject.obj(key: String): JsonObject = get(key)?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
fun JsonObject.array(key: String): JsonArray = get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
fun json(vararg values: Pair<String, String>) = JsonObject().apply { values.forEach { addProperty(it.first, it.second) } }

fun JsonElement.objects(key: String): List<JsonObject> = buildList {
    fun visit(node: JsonElement) {
        if (node.isJsonObject) node.asJsonObject.entrySet().forEach { (name, value) ->
            if (name == key && value.isJsonObject) add(value.asJsonObject) else visit(value)
        } else if (node.isJsonArray) node.asJsonArray.forEach(::visit)
    }
    visit(this@objects)
}

fun JsonObject.label(): String = string("simpleText").ifBlank {
    array("runs").joinToString("") { if (it.isJsonObject) it.asJsonObject.string("text") else "" }
}

fun interface YouTubeMusicTransport {
    suspend fun request(endpoint: String, body: JsonObject): JsonObject

    suspend fun trackPlayback(url: String, parameters: Map<String, String>) {
        throw IOException("YouTube Music playback reporting is unavailable.")
    }

    // uploads a jpeg and answers with the key an edit names it by
    suspend fun picture(jpeg: ByteArray): String = throw IOException("Sign in to YouTube Music to do this.")

    // the account's comment pages and comment actions, which live on youtube's own web api
    suspend fun youtube(endpoint: String, body: JsonObject): JsonObject = throw IOException("Sign in to YouTube Music to do this.")
}

// how well known songs and artists are, whatever source they came from
interface MusicIndex {
    class Related(val id: String, val name: String, val audience: Long)
    class Page(val songs: List<Pair<Song, Long>>, val related: List<Related>)

    // its songs with how often each was played
    suspend fun album(id: String): List<Pair<Song, Long>>
    suspend fun artist(id: String): Page
    // other versions of a song, the original first; only videos say how often they were played
    suspend fun versions(id: String): List<Pair<Song, Long>>
}

// reads pages only: a search for every song soon gets the listener's own searches refused
class YouTubeMusicIndex(private val api: YouTubeMusicTransport) : MusicIndex {
    override suspend fun album(id: String) = YouTubeMusicParser.counted(YouTubeMusicParser.trackShelf(page(id)))
    override suspend fun artist(id: String) = YouTubeMusicParser.artistPage(page(id))
    override suspend fun versions(id: String) = YouTubeMusicParser.relatedBrowseId(api.request("next", json("videoId" to id)))?.let { YouTubeMusicParser.versions(page(it)) }.orEmpty()
    private suspend fun page(id: String) = api.request("browse", json("browseId" to id))
}

// a null session is a signed-out guest on the public web api
class YouTubeMusicClient(
    private val session: (() -> YouTubeMusicWebSession)?,
    http: OkHttpClient = AuroraHttp.base,
    // the cookies an answer came with
    private val onCookies: (List<Cookie>) -> Unit = {},
) : YouTubeMusicTransport {
    private val http = http.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(30, TimeUnit.SECONDS).build()

    override suspend fun request(endpoint: String, body: JsonObject): JsonObject {
        require(endpoint.matches(Regex("[a-zA-Z_/]+")))
        val auth = session?.invoke()?.validate()
        suspend fun ask(named: Boolean) = call(ORIGIN, "WEB_REMIX", "67", musicVersion(auth), "en", auth, endpoint, body, named)
        return try { ask(true) } catch (refused: BadRequest) {
            // youtube turns down a playlist edit that names an ordinary account; nothing was changed yet
            if (endpoint != "browse/edit_playlist" || auth == null || !auth.pageId.isNullOrBlank() || auth.dataSyncId.isBlank()) throw refused
            ask(false)
        }
    }

    private fun musicVersion(auth: YouTubeMusicWebSession?) = auth?.clientVersion.orEmpty().ifBlank {
        "1.${LocalDate.now(ZoneOffset.UTC).format(DateTimeFormatter.BASIC_ISO_DATE)}.01.00"
    }

    // google's resumable upload, as the web player's cover editor does it: ask for a place, then send everything at once
    override suspend fun picture(jpeg: ByteArray): String = withContext(Dispatchers.IO) {
        val auth = session?.invoke()?.validate() ?: throw IOException("Sign in to YouTube Music to do this.")
        fun step(address: okhttp3.HttpUrl, command: String, body: ByteArray) = authenticated(auth, musicVersion(auth)).url(address)
            .header("X-Goog-Upload-Command", command).post(body.toRequestBody("application/x-www-form-urlencoded;charset=utf-8".toMediaType()))
        val start = step(UPLOAD.toHttpUrl(), "start", ByteArray(0)).header("X-Goog-Upload-Protocol", "resumable")
            .header("X-Goog-Upload-Header-Content-Length", jpeg.size.toString()).build()
        val id = execute(start) { answer ->
            answer.header("X-Goog-Upload-URL")?.toHttpUrlOrNull()?.queryParameter("upload_id") ?: answer.header("X-GUploader-UploadID")
        }?.takeIf { it.isNotBlank() } ?: throw IOException("YouTube Music did not take the picture.")
        // built here, so the account's cookies only ever go to youtube
        val place = UPLOAD.toHttpUrl().newBuilder().addQueryParameter("upload_id", id).addQueryParameter("upload_protocol", "resumable").build()
        execute(step(place, "upload, finalize", jpeg).header("X-Goog-Upload-Offset", "0").build()) { answer ->
            runCatching { JsonParser.parseReader(answer.body?.charStream()).asJsonObject.string("encryptedBlobId") }.getOrDefault("")
        }.ifBlank { throw IOException("YouTube Music did not take the picture.") }
    }

    // only the comment calls go to youtube.com, with the same google account
    override suspend fun youtube(endpoint: String, body: JsonObject): JsonObject {
        require(endpoint in YOUTUBE_ENDPOINTS)
        val auth = session?.invoke()?.validate() ?: throw IOException("Sign in to YouTube Music to do this.")
        val version = "2.${LocalDate.now(ZoneOffset.UTC).minusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE)}.00.00"
        return call(YOUTUBE, "WEB", "1", version, java.util.Locale.getDefault().language.ifBlank { "en" }, auth, endpoint, body)
    }

    private suspend fun call(origin: String, client: String, clientId: String, version: String, language: String,
        auth: YouTubeMusicWebSession?, endpoint: String, body: JsonObject, named: Boolean = true): JsonObject = withContext(Dispatchers.IO) {
        val payload = body.deepCopy().apply {
            add("context", JsonObject().apply {
                add("client", json("clientName" to client, "clientVersion" to version, "hl" to language).apply {
                    auth?.let { addProperty("visitorData", it.visitorData) }
                })
                add("user", JsonObject().apply {
                    addProperty("lockedSafetyMode", false)
                    (auth?.pageId ?: auth?.dataSyncId)?.takeIf { named && it.isNotBlank() }?.let { addProperty("onBehalfOfUser", it) }
                })
            })
        }
        val request = authenticated(auth, version, origin, clientId).url("$origin/youtubei/v1/$endpoint?prettyPrint=false")
            .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        execute(request) { response ->
            val result = runCatching { JsonParser.parseReader(response.body?.charStream()).asJsonObject }
                .getOrElse { throw IOException("YouTube Music returned an unreadable response.") }
            if (result.has("error")) throw IOException("YouTube Music could not complete this request.")
            if (auth != null && endpoint == "browse" && isLibrary(body.string("browseId")) && isSignedOut(result))
                throw com.aurora.music.data.MediaAccountExpiredException()
            result
        }
    }

    override suspend fun trackPlayback(url: String, parameters: Map<String, String>) = withContext(Dispatchers.IO) {
        val target = validatedTrackingUrl(url)
        val auth = session?.invoke()?.validate() ?: throw IOException("YouTube Music playback reporting needs an account.")
        val request = authenticated(auth, auth.clientVersion).url(
            target.newBuilder().apply {
                parameters.forEach { (key, value) -> setQueryParameter(key, value) }
            }.build(),
        ).get().build()
        execute(request) { Unit }
    }

    private fun authenticated(auth: YouTubeMusicWebSession?, version: String, origin: String = ORIGIN, clientId: String = "67") = Request.Builder()
        .header("Origin", origin).header("X-Origin", origin).header("Referer", "$origin/")
        .header("User-Agent", auth?.userAgent.orEmpty().ifBlank { USER_AGENT })
        .header("X-YouTube-Client-Name", clientId).header("X-YouTube-Client-Version", version)
        .apply {
            if (auth == null) return@apply
            header("Cookie", auth.cookie).header("Authorization", auth.authorization(System.currentTimeMillis() / 1000, origin))
            header("X-Goog-AuthUser", auth.authUser).header("X-Goog-Visitor-Id", auth.visitorData)
            auth.pageId?.takeIf { it.isNotBlank() }?.let { header("X-Goog-PageId", it) }
        }

    private class BadRequest : IOException("YouTube Music request failed (400). Try again later.")

    private suspend fun <T> execute(request: Request, read: (Response) -> T): T {
        currentCoroutineContext().ensureActive()
        return suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(
                        IOException("Could not connect to YouTube Music. Please retry."),
                    )
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use {
                            if (it.code == 401 && session != null) throw com.aurora.music.data.MediaAccountExpiredException()
                            if (it.code == 401) throw IOException("Sign in to YouTube Music to do this.")
                            if (it.code == 403) throw IOException("YouTube Music did not allow this request. Please try again.")
                            if (it.code == 400) throw BadRequest()
                            if (!it.isSuccessful) throw IOException("YouTube Music request failed (${it.code}). Try again later.")
                            read(it).also { _ ->
                                if (session != null) Cookie.parseAll(it.request.url, it.headers).takeIf { found -> found.isNotEmpty() }?.let(onCookies)
                            }
                        }
                        if (continuation.isActive) continuation.resume(result)
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }
                }
            })
        }
    }

    companion object {
        const val ORIGIN = "https://music.youtube.com"
        private const val YOUTUBE = "https://www.youtube.com"
        private const val UPLOAD = "$ORIGIN/playlist_image_upload/playlist_custom_thumbnail"
        private val YOUTUBE_ENDPOINTS = setOf("next", "comment/create_comment", "comment/perform_comment_action")
        const val USER_AGENT = "Aurora/1.0 (Android)"

        private fun isLibrary(browseId: String) =
            browseId == "VLLM" || browseId.startsWith("FEmusic_liked_") || browseId.startsWith("FEmusic_library_")

        // an expired login gets a normal answer meant for a guest, with a sign-in button where the library would be
        private fun isSignedOut(result: JsonObject): Boolean =
            result.obj("responseContext").array("serviceTrackingParams").filterIsInstance<JsonObject>().flatMap { it.array("params") }
                .filterIsInstance<JsonObject>().any { it.string("key") == "logged_in" && it.string("value") == "0" } &&
                result.objects("signInEndpoint").isNotEmpty()

        fun validatedTrackingUrl(value: String): okhttp3.HttpUrl {
            val target = value.toHttpUrlOrNull()
            require(target != null && target.scheme == "https" && target.port == 443 &&
                target.host in setOf("music.youtube.com", "www.youtube.com", "s.youtube.com") &&
                target.username.isEmpty() && target.password.isEmpty() && target.fragment == null &&
                target.encodedPath in setOf("/api/stats/playback", "/api/stats/watchtime")) {
                "YouTube Music returned an invalid playback reporting address."
            }
            // keep account cookies on the music origin
            return ORIGIN.toHttpUrl().newBuilder().encodedPath(target.encodedPath)
                .encodedQuery(target.encodedQuery).build()
        }
    }
}
