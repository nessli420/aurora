package com.aurora.music.data.remote

import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.util.AppLog
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

// refresh token stashed in session salt
class SpotifyClient(
    val session: Session,
    // asked for at each renewal, the app may still be reading it when it builds a merged library
    private val clientId: () -> String,
    private val http: OkHttpClient = AuroraHttp.base,
    private val onRenewed: suspend (accessToken: String, refreshToken: String) -> Unit = { _, _ -> },
) {
    private class Login(val accessToken: String, val refreshToken: String)
    @Volatile private var login = Login(session.token, session.salt)

    // back off for the retry-after window so we dont extend the throttle
    @Volatile private var blockedUntilMs: Long = 0L
    private val rateLimitInterceptor = Interceptor { chain ->
        if (System.currentTimeMillis() < blockedUntilMs) {
            return@Interceptor Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(429).message("rate-limited (cooldown)")
                .body("".toResponseBody(null)).build()
        }
        val resp = chain.proceed(chain.request())
        if (resp.code == 429) {
            val header = resp.header("Retry-After")
            val retry = (header?.toIntOrNull() ?: 8).coerceIn(1, 3600)
            AppLog.d("SpotifyRL", "429 on ${chain.request().url.encodedPath} Retry-After=$header → cooldown ${retry}s")
            blockedUntilMs = System.currentTimeMillis() + retry * 1000L
        }
        resp
    }

    private val authInterceptor = Interceptor { chain ->
        fun send(token: String) = chain.proceed(chain.request().newBuilder().header("Authorization", "Bearer $token").build())
        val sent = login.accessToken
        val resp = send(sent)
        val renewed = if (resp.code == 401) renew(sent) else null
        if (renewed == null) resp else { resp.close(); send(renewed) }
    }

    // spotify answers with a new refresh token and retires the old one, so requests refused together share one renewal
    @Synchronized private fun renew(refused: String): String? {
        val old = login
        if (old.accessToken != refused) return old.accessToken
        val id = clientId()
        if (old.refreshToken.isBlank() || id.isBlank()) return null
        return runBlocking {
            val answer = SpotifyAuth.refresh(id, old.refreshToken, http)
            val token = answer?.accessToken?.takeIf { it.isNotBlank() } ?: return@runBlocking null
            val next = Login(token, answer.refreshToken?.takeIf { it.isNotBlank() } ?: old.refreshToken).also { login = it }
            // saved before anything else goes on, a lost refresh token would mean signing in again
            runCatching { onRenewed(next.accessToken, next.refreshToken) }
                .onFailure { AppLog.w("SpotifyOAuth", "the renewed login could not be saved", it) }
            token
        }
    }

    private val okhttp: OkHttpClient = http.newBuilder()
        .addInterceptor(rateLimitInterceptor)
        .addInterceptor(authInterceptor)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    val api: SpotifyApi = buildApi(okhttp)

    companion object {
        const val API_BASE = "https://api.spotify.com"

        private fun buildApi(client: OkHttpClient): SpotifyApi = Retrofit.Builder()
            .baseUrl("$API_BASE/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(SpotifyApi::class.java)

        private fun apiFor(token: String): SpotifyApi {
            val ok = AuroraHttp.base.newBuilder()
                .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("Authorization", "Bearer $token").build()) }
                .build()
            return buildApi(ok)
        }

        suspend fun login(clientId: String, code: String, verifier: String): Session? {
            val tok = SpotifyAuth.exchangeCode(clientId, code, verifier)
            if (tok == null) { AppLog.d("SpotifyOAuth", "login: token exchange failed"); return null }
            val access = tok.accessToken ?: return null
            val me = runCatching { apiFor(access).me() }.getOrElse { e ->
                val c = (e as? retrofit2.HttpException)?.code()
                AppLog.d("SpotifyOAuth", "login: me() failed code=$c ${e.message}"); null
            } ?: return null
            val id = me.id ?: return null
            AppLog.d("SpotifyOAuth", "login: SUCCESS user ${AppLog.name(id)}")
            return Session(
                server = API_BASE,
                username = me.displayName ?: id,
                salt = tok.refreshToken ?: "",
                token = access,
                type = ServerType.SPOTIFY,
                userId = id,
                imageUrl = me.images?.firstOrNull()?.url ?: "",
            )
        }
    }
}
