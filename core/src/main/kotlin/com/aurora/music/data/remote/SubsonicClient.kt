package com.aurora.music.data.remote

import com.aurora.music.data.Session
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class SubsonicClient(val session: Session) {

    private val baseUrl: String = ServerLinks.base(session.server)

    // an older server is spoken to in its own version, see signIn; gson can leave the field null
    private val version: String = session.clientVersion.orEmpty().ifBlank { API_VERSION }

    private val authParams: Map<String, String> = mapOf(
        "u" to session.username,
        "t" to session.token,
        "s" to session.salt,
        "v" to version,
        "c" to CLIENT_NAME,
        "f" to "json",
    )

    private val authInterceptor = Interceptor { chain ->
        val original = chain.request()
        val builder = original.url.newBuilder()
        authParams.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        chain.proceed(original.newBuilder().url(builder.build()).build())
    }

    private val okhttp: OkHttpClient = AuroraHttp.base.newBuilder()
        .addInterceptor(authInterceptor)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    val api: SubsonicApi = Retrofit.Builder()
        .baseUrl("$baseUrl/")
        .client(okhttp)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(SubsonicApi::class.java)

    // lazy because gson can leave session fields null, and this must not throw in the constructor
    private val linkQuery: String by lazy { "${ServerLinks.account(session)}&v=$version&c=$CLIENT_NAME&f=json" }

    fun coverArtUrl(coverArt: String?, size: Int = 600): String {
        if (coverArt.isNullOrBlank()) return ""
        return "$baseUrl/rest/getCoverArt.view?id=${enc(coverArt)}&size=$size&$linkQuery"
    }

    // format "raw" serves the original untouched file true lossless
    fun streamUrl(songId: String, maxBitrate: Int = 0, format: String? = null): String {
        val params = buildList {
            if (maxBitrate > 0) add("maxBitRate=$maxBitrate")
            if (!format.isNullOrBlank()) add("format=$format")
        }.joinToString("") { "&$it" }
        return "$baseUrl/rest/stream.view?id=${enc(songId)}$params&$linkQuery"
    }

    suspend fun songInfo(songId: String): SongDto? = runCatching {
        api.getSong(songId).response.song
    }.getOrNull()

    companion object {
        const val API_VERSION = "1.16.1"
        const val CLIENT_NAME = "Aurora"
        private const val SERVER_TOO_OLD = 30

        private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

        private fun md5(input: String): String {
            val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray())
            return bytes.joinToString("") { "%02x".format(it) }
        }

        // password is never stored
        fun buildSession(server: String, username: String, password: String): Session {
            val salt = (1..16).map { "0123456789abcdef".random() }.joinToString("")
            val token = md5(password + salt)
            val normalized = normalizeServer(server)
            return Session(normalized, username.trim(), salt, token)
        }

        // the session with the server's answer to it; an older server refuses a client that claims a newer version, so it is asked again in its own
        suspend fun signIn(server: String, username: String, password: String): Pair<Session, SubsonicResponse> {
            val session = buildSession(server, username, password)
            val answer = SubsonicClient(session).api.ping().response
            if (answer.error?.code != SERVER_TOO_OLD || !takesTokens(answer.version.orEmpty())) return session to answer
            val older = session.copy(clientVersion = answer.version)
            return older to SubsonicClient(older).api.ping().response
        }

        // signing in without the password itself came with 1.13.0
        private fun takesTokens(version: String): Boolean {
            val (major, minor) = version.split('.').map { it.toIntOrNull() ?: return false }.takeIf { it.size >= 2 } ?: return false
            return major == 1 && minor >= 13
        }

        fun normalizeServer(raw: String): String = ServerAddress.of(raw).url
    }
}
