package com.aurora.music.data.remote

import com.aurora.music.data.SubmitResult
import com.google.gson.JsonParseException
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

data class LbTrackMeta(
    val artist_name: String,
    val track_name: String,
    val release_name: String? = null,
)
data class LbListen(val listened_at: Long? = null, val track_metadata: LbTrackMeta)
data class LbSubmit(val listen_type: String, val payload: List<LbListen>)
data class LbAnswer(val status: String? = null)
data class LbValidate(val valid: Boolean = false, val user_name: String? = null)
data class LbFeedback(val recording_mbid: String? = null, val score: Int? = null)
data class LbFeedbackList(val feedback: List<LbFeedback>? = null)

interface ListenBrainzApi {
    @GET("1/validate-token")
    suspend fun validate(@Header("Authorization") auth: String): LbValidate

    @POST("1/submit-listens")
    suspend fun submit(@Header("Authorization") auth: String, @Body body: LbSubmit): Response<LbAnswer>

    @POST("1/feedback/recording-feedback")
    suspend fun feedback(@Header("Authorization") auth: String, @Body body: LbFeedback): Response<LbAnswer>

    @GET("1/feedback/user/{user}/get-feedback-for-recordings")
    suspend fun feedbackOf(@Path("user") user: String, @Query("recording_mbids") mbids: String): LbFeedbackList
}

class ListenBrainzClient(http: OkHttpClient? = null) {
    private val api: ListenBrainzApi by lazy {
        Retrofit.Builder()
            .baseUrl("https://api.listenbrainz.org/")
            .client((http ?: AuroraHttp.base).newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                // it never redirects, so the page behind one is from something in between
                .followRedirects(false)
                .build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ListenBrainzApi::class.java)
    }

    private fun auth(token: String) = "Token $token"

    suspend fun validate(token: String): String? =
        runCatching { api.validate(auth(token)).takeIf { it.valid }?.user_name }.getOrNull()

    suspend fun playingNow(token: String, artist: String, track: String, release: String?) {
        runCatching { api.submit(auth(token), LbSubmit("playing_now", listOf(LbListen(track_metadata = LbTrackMeta(artist, track, release))))) }
    }

    suspend fun listen(token: String, artist: String, track: String, release: String?, listenedAtSec: Long): SubmitResult =
        submitted { api.submit(auth(token), LbSubmit("single", listOf(LbListen(listenedAtSec, LbTrackMeta(artist, track, release))))) }

    // [score] is 1 love, -1 hate and 0 neither
    suspend fun feedback(token: String, recordingMbid: String, score: Int): SubmitResult =
        submitted { api.feedback(auth(token), LbFeedback(recordingMbid, score)) }

    // null when it couldn't be asked
    suspend fun feedbackOf(user: String, recordingMbid: String): Int? = try {
        api.feedbackOf(user, recordingMbid).feedback?.let { list -> list.firstOrNull { it.recording_mbid.equals(recordingMbid, ignoreCase = true) }?.score ?: 0 }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun submitted(call: suspend () -> Response<LbAnswer>): SubmitResult = try {
        val r = call()
        when {
            r.body()?.status == "ok" -> SubmitResult.SENT
            r.code() < 400 || r.code() == 429 || r.code() >= 500 -> SubmitResult.RETRY
            r.code() == 401 -> SubmitResult.UNAUTHORIZED
            else -> SubmitResult.REJECTED
        }
    } catch (e: java.io.IOException) {
        SubmitResult.RETRY
    } catch (e: JsonParseException) {
        SubmitResult.RETRY
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        SubmitResult.REJECTED
    }
}
