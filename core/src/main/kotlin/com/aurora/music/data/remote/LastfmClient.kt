package com.aurora.music.data.remote

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.aurora.music.data.SubmitResult
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest

data class LastfmSession(val name: String, val key: String)

data class LastfmUser(val name: String, val imageUrl: String, val playcount: Long)

class LastfmException(val code: Int, message: String) : Exception(message)

// authenticated calls signed: api_sig = md5(params sorted by name as key+value + secret) excluding format
class LastfmClient(private val apiKey: String, private val secret: String, private val http: OkHttpClient = AuroraHttp.base) {
    private val gson = Gson()

    val configured: Boolean get() = apiKey.isNotBlank() && !apiKey.startsWith("YOUR_")

    suspend fun getToken(): Result<String> = withContext(Dispatchers.IO) {
        val params = sortedMapOf("api_key" to apiKey, "method" to "auth.getToken")
        runCatching {
            gson.fromJson(get(params), TokenResp::class.java)?.token ?: error("Last.fm returned no token")
        }
    }

    fun authorizeUrl(token: String): String = "https://www.last.fm/api/auth/?api_key=$apiKey&token=$token"

    suspend fun getSession(token: String): Result<LastfmSession> = withContext(Dispatchers.IO) {
        val params = sortedMapOf("api_key" to apiKey, "method" to "auth.getSession", "token" to token)
        runCatching {
            val s = gson.fromJson(get(params), SessionResp::class.java)?.session
            val name = s?.name
            val key = s?.key
            if (name == null || key == null) error("Last.fm returned no session")
            LastfmSession(name, key)
        }
    }

    suspend fun userInfo(name: String): LastfmUser? = withContext(Dispatchers.IO) {
        runCatching {
            // user.getInfo needs no signature only the api key
            val url = BASE.toHttpUrl().newBuilder()
                .addQueryParameter("method", "user.getInfo")
                .addQueryParameter("user", name)
                .addQueryParameter("api_key", apiKey)
                .addQueryParameter("format", "json")
                .build()
            val body = http.newCall(Request.Builder().url(url).build()).execute().use { it.body?.string() }
            val u = gson.fromJson(body, UserResp::class.java)?.user ?: return@runCatching null
            LastfmUser(
                name = u.name ?: name,
                imageUrl = u.image?.lastOrNull { !it.text.isNullOrBlank() }?.text ?: "",
                playcount = u.playcount?.toLongOrNull() ?: 0L,
            )
        }.getOrNull()
    }

    suspend fun updateNowPlaying(sk: String, artist: String, track: String, album: String?) {
        withContext(Dispatchers.IO) {
            runCatching {
                post("track.updateNowPlaying", buildMap {
                    put("artist", artist); put("track", track)
                    if (!album.isNullOrBlank()) put("album", album)
                    put("sk", sk)
                })
            }
        }
    }

    suspend fun scrobble(sk: String, artist: String, track: String, album: String?, timestampSec: Long): SubmitResult =
        withContext(Dispatchers.IO) {
            try {
                post("track.scrobble", buildMap {
                    put("artist", artist); put("track", track)
                    if (!album.isNullOrBlank()) put("album", album)
                    put("timestamp", timestampSec.toString())
                    put("sk", sk)
                })
            } catch (e: java.io.IOException) {
                SubmitResult.RETRY
            } catch (e: Exception) {
                SubmitResult.REJECTED
            }
        }

    private fun get(params: Map<String, String>): String? {
        val sig = sign(params)
        val builder = BASE.toHttpUrl().newBuilder()
        params.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        builder.addQueryParameter("api_sig", sig)
        builder.addQueryParameter("format", "json")
        val body = http.newCall(Request.Builder().url(builder.build()).build()).execute().use { it.body?.string() }
        gson.fromJson(body, ErrorResp::class.java)?.let { e -> e.error?.let { throw LastfmException(it, e.message.orEmpty()) } }
        return body
    }

    private fun post(method: String, extra: Map<String, String>): SubmitResult {
        val params = sortedMapOf<String, String>()
        params["method"] = method
        params["api_key"] = apiKey
        params.putAll(extra)
        val sig = sign(params)
        val form = FormBody.Builder()
        params.forEach { (k, v) -> form.add(k, v) }
        form.add("api_sig", sig)
        form.add("format", "json")
        return http.newCall(Request.Builder().url(BASE).post(form.build()).build()).execute().use { r ->
            val error = runCatching { gson.fromJson(r.body?.string(), ErrorResp::class.java)?.error }.getOrNull()
            when {
                r.code == 429 || r.code >= 500 -> SubmitResult.RETRY
                error in RETRYABLE_ERRORS -> SubmitResult.RETRY
                error in LOGIN_ERRORS -> SubmitResult.UNAUTHORIZED
                error != null || !r.isSuccessful -> SubmitResult.REJECTED
                else -> SubmitResult.SENT
            }
        }
    }

    private fun sign(params: Map<String, String>): String {
        val sb = StringBuilder()
        params.toSortedMap().forEach { (k, v) -> sb.append(k).append(v) }
        sb.append(secret)
        return md5(sb.toString())
    }

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private data class ErrorResp(val error: Int? = null, val message: String? = null)
    private data class TokenResp(val token: String? = null)
    private data class SessionResp(val session: Sess? = null)
    private data class Sess(val name: String? = null, val key: String? = null)
    private data class UserResp(val user: UserObj? = null)
    private data class UserObj(val name: String? = null, val playcount: String? = null, val image: List<Img>? = null)
    private data class Img(@SerializedName("#text") val text: String? = null, val size: String? = null)

    companion object {
        // operation failed, service offline, temporarily unavailable, rate limited
        private val RETRYABLE_ERRORS = setOf(8, 11, 16, 29)
        // no permission, invalid session, invalid api key, wrong secret, token not authorized, suspended api key
        private val LOGIN_ERRORS = setOf(4, 9, 10, 13, 14, 26)
        private const val BASE = "https://ws.audioscrobbler.com/2.0/"
        // where the api key and shared secret the connect screen asks for are made
        const val API_ACCOUNT_URL = "https://www.last.fm/api/account/create"
    }
}
