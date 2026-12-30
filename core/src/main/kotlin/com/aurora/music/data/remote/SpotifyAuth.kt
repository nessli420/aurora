package com.aurora.music.data.remote

import com.aurora.music.util.AppLog
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

// oauth pkce no client secret for mobile
object SpotifyAuth {
    const val REDIRECT = "aurora://spotify"
    const val AUTH_HOST = "https://accounts.spotify.com"

    val SCOPES = listOf(
        "user-read-private", "user-read-email",
        "user-library-read", "user-library-modify",
        "playlist-read-private", "playlist-read-collaborative",
        "playlist-modify-private", "playlist-modify-public", "ugc-image-upload",
        "user-follow-read", "user-follow-modify",
        "user-top-read", "user-read-recently-played",
    ).joinToString(" ")

    private val gson = Gson()
    private val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

    fun newVerifier(): String {
        val rnd = SecureRandom()
        return (1..96).map { UNRESERVED[rnd.nextInt(UNRESERVED.length)] }.joinToString("")
    }

    fun challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    fun authorizeUrl(clientId: String, verifier: String, state: String): String =
        "$AUTH_HOST/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("redirect_uri", REDIRECT)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("code_challenge", challenge(verifier))
            .addQueryParameter("scope", SCOPES)
            .addQueryParameter("state", state)
            .build().toString()

    suspend fun exchangeCode(clientId: String, code: String, verifier: String): TokenResp? = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("redirect_uri", REDIRECT)
            .add("client_id", clientId)
            .add("code_verifier", verifier)
            .build()
        post(form, AuroraHttp.base)
    }

    suspend fun refresh(clientId: String, refreshToken: String, http: OkHttpClient = AuroraHttp.base): TokenResp? = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .add("client_id", clientId)
            .build()
        post(form, http)
    }

    private fun post(form: FormBody, http: OkHttpClient): TokenResp? = runCatching {
        val req = Request.Builder().url("$AUTH_HOST/api/token").post(form).build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                AppLog.d("SpotifyOAuth", "token exchange HTTP ${resp.code}: ${resp.body?.string()?.take(200)}")
                return null
            }
            gson.fromJson(resp.body?.string(), TokenResp::class.java)
        }
    }.getOrNull()

    data class TokenResp(
        @SerializedName("access_token") val accessToken: String? = null,
        @SerializedName("refresh_token") val refreshToken: String? = null,
        @SerializedName("expires_in") val expiresIn: Int = 0,
        @SerializedName("token_type") val tokenType: String? = null,
    )
}
