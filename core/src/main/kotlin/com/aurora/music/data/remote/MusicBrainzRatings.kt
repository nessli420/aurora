package com.aurora.music.data.remote

import com.aurora.music.data.CommunityRating
import com.aurora.music.data.MusicBrainzLogin
import com.aurora.music.data.PendingRating
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.SubmitResult
import com.aurora.music.data.artwork.CoverArtClient
import com.aurora.music.data.artwork.CoverSearchRateLimit
import com.aurora.music.playback.network.DlnaClient.Companion.xmlEscape
import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

// [mine] is in stars, 0 when not rated and null when unknown; [mbid] is another one than asked for after a merge
data class RatingReading(val mine: Int?, val community: CommunityRating?, val mbid: String)

class MusicBrainzRatings(
    private val http: OkHttpClient = AuroraHttp.base.newBuilder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build(),
    private val login: MusicBrainzLogin,
    // it is often too busy for a moment
    private val waitsMs: List<Long> = listOf(1000, 1000, 1500, 1500, 2000),
    // what is read is on the screen, what is sent can wait
    private val beforeRequest: suspend (urgent: Boolean) -> Unit = { CoverSearchRateLimit.awaitTurn(it) },
) {
    private class Answer(val code: Int, val body: String)
    // both values are 0 to 5, null without a rating
    private class Votes(val value: Float?, @SerializedName("votes-count") val votes: Int?)
    private class Entity(val id: String?, val rating: Votes?, @SerializedName("user-rating") val userRating: Votes?, val error: String?)

    private val gson = Gson()
    // a redirect would drop the ratings on the way; a read follows it, since that is how a merged song is found
    private val sending = http.newBuilder().followRedirects(false).build()

    // musicbrainz takes all of them or none
    suspend fun send(ratings: List<PendingRating>): SubmitResult {
        if (ratings.isEmpty()) return SubmitResult.SENT
        val request = request(API.newBuilder().addPathSegment("rating").addQueryParameter("client", CLIENT).build())
            .post(xml(ratings).toRequestBody("application/xml; charset=utf-8".toMediaType()))
        return try {
            val answer = signedIn(request)
            when {
                answer == null -> SubmitResult.UNAUTHORIZED
                // any other page is from something in between, such as a sign-in to the network
                answer.code in 200..299 && "<message" in answer.body -> SubmitResult.SENT
                else -> notTaken(answer.code)
            }
        } catch (e: IOException) {
            SubmitResult.RETRY
        }
    }

    // null when musicbrainz can't be asked
    suspend fun read(target: RatingTarget): RatingReading? = try {
        val answer = signedIn(lookup(target, "ratings+user-ratings"))?.takeIf { it.code != 401 } ?: ask(lookup(target, "ratings"))
        val entity = gson.fromJson(answer.body, Entity::class.java)
        when {
            entity == null -> null
            answer.code in 200..299 -> reading(entity, target.mbid)
            // musicbrainz itself says that it is gone, and what was given to it with it
            answer.code == 404 && entity.error != null -> RatingReading(0, null, target.mbid)
            else -> null
        }
    } catch (e: IOException) {
        null
    } catch (e: JsonParseException) {
        null
    } catch (e: IllegalArgumentException) {
        // what gson and rounding throw for a value that is no number
        null
    }

    private fun reading(entity: Entity, asked: String) = RatingReading(
        // any points at all are at least one star, since 0 would mean not rated
        mine = entity.userRating?.let { val stars = it.value ?: 0f; if (stars == 0f) 0 else stars.roundToInt().coerceAtLeast(1) },
        community = entity.rating?.let { all -> all.value?.takeIf { it in 0f..5f }?.let { CommunityRating(it, all.votes ?: 0) } }?.takeIf { it.votes > 0 },
        mbid = entity.id?.takeUnless { it.equals(asked, ignoreCase = true) } ?: asked,
    )

    // null when there is no login to ask with
    private suspend fun signedIn(request: Request.Builder): Answer? {
        val token = login.token() ?: return null
        val answer = ask(request.header("Authorization", "Bearer $token"))
        if (answer.code != 401) return answer
        login.tokenRefused(token)
        return login.token()?.let { ask(request.header("Authorization", "Bearer $it")) }
    }

    private suspend fun ask(builder: Request.Builder): Answer {
        val request = builder.build()
        val reads = request.method == "GET"
        // the queue does the waiting for what is sent
        val waits = (if (reads) waitsMs else emptyList()).iterator()
        while (true) {
            beforeRequest(reads)
            val answer = withContext(Dispatchers.IO) { (if (reads) http else sending).answer(request) { Answer(it.code, it.body?.string().orEmpty()) } }
            if (answer.code != 429 && answer.code < 500 || !waits.hasNext()) return answer
            delay(waits.next())
        }
    }

    private fun lookup(target: RatingTarget, inc: String) = request(API.newBuilder().addPathSegment(target.kind.element).addPathSegment(target.mbid)
        .addEncodedQueryParameter("inc", inc).addQueryParameter("fmt", "json").build())

    private fun request(url: HttpUrl) = Request.Builder().url(url).header("User-Agent", CoverArtClient.USER_AGENT)

    private fun xml(ratings: List<PendingRating>) = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><metadata xmlns=\"http://musicbrainz.org/ns/mmd-2.0#\">")
        ratings.groupBy { it.kind.element }.toSortedMap().forEach { (element, group) ->
            append("<$element-list>")
            group.forEach { append("<$element id=\"${xmlEscape(it.mbid)}\"><user-rating>${it.value * 20}</user-rating></$element>") }
            append("</$element-list>")
        }
        append("</metadata>")
    }

    private val RatingKind.element get() = if (this == RatingKind.SONG) "recording" else "release-group"

    private companion object {
        val API = "https://musicbrainz.org/ws/2".toHttpUrl()
        const val CLIENT = "aurora-1.0"
    }
}
