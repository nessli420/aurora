package com.aurora.music.data.remote

import com.aurora.music.data.CandidateRelease
import com.aurora.music.data.RatingCandidate
import com.aurora.music.data.RatingKind
import com.aurora.music.data.artwork.CoverArtClient
import com.aurora.music.data.artwork.CoverSearchRateLimit
import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

// nullable per gson null trap
private data class MbGroupResult(@SerializedName("release-groups") val groups: List<MbReleaseGroup>? = emptyList())
private data class MbLinks(val urls: List<MbLink>? = null, val relations: List<MbLinkRelation>? = null)
private data class MbLink(val relations: List<MbLinkRelation>? = emptyList())
private data class MbLinkRelation(val recording: MbRecording? = null)

// all of it throws when musicbrainz can't be asked, which says nothing about the song
class RatingLookup(
    base: OkHttpClient = OkHttpClient(),
    private val server: HttpUrl = "https://musicbrainz.org/".toHttpUrl(),
    // most answers can be "busy" for a while, and it asks for a second in between
    private val waitsMs: List<Long> = listOf(1000, 1000, 1500, 1500, 2000, 2000, 3000, 3000, 4000),
    private val beforeRequest: suspend () -> Unit = { CoverSearchRateLimit.awaitTurn(urgent = true) },
) {
    private val http = base.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
    private val gson = Gson()

    internal suspend fun byId(kind: RatingKind, id: String): RatingCandidate? = when (kind) {
        RatingKind.SONG -> ask<MbRecording>("recording/$id", "inc" to "artist-credits releases release-groups")?.candidate()
        RatingKind.ALBUM -> ask<MbReleaseGroup>("release-group/$id", "inc" to "artist-credits releases")?.candidate()
    }

    // youtube and youtube music links are kept apart there; the answer names no artist
    internal suspend fun byVideo(videoId: String): List<RatingCandidate> {
        val found = ask<MbLinks>("url", "resource" to "https://www.youtube.com/watch?v=$videoId", "resource" to "https://music.youtube.com/watch?v=$videoId", "inc" to "recording-rels")
        val relations = found?.relations.orEmpty() + found?.urls.orEmpty().flatMap { it.relations.orEmpty() }
        return relations.mapNotNull { it.recording?.candidate() }.distinctBy { it.mbid }
    }

    internal suspend fun search(kind: RatingKind, query: String): List<RatingCandidate> = if (query.isBlank()) emptyList() else when (kind) {
        RatingKind.SONG -> ask<MbRecordingResult>("recording", "query" to query, "limit" to "$MOST")?.recordings.orEmpty().mapNotNull { it.candidate() }
        RatingKind.ALBUM -> ask<MbGroupResult>("release-group", "query" to query, "limit" to "$MOST")?.groups.orEmpty().mapNotNull { it.candidate() }
    }

    private suspend inline fun <reified T> ask(path: String, vararg query: Pair<String, String>): T? = answer(path, query.toList())?.let {
        try { gson.fromJson(it, T::class.java) } catch (e: JsonParseException) { throw IOException(e) } ?: throw IOException("Empty MusicBrainz answer")
    }

    // null when there is no such thing
    private suspend fun answer(path: String, query: List<Pair<String, String>>): String? {
        val url = server.newBuilder().addPathSegments("ws/2/$path").apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }
            .addQueryParameter("fmt", "json").build()
        val request = Request.Builder().url(url).header("User-Agent", CoverArtClient.USER_AGENT).build()
        for (wait in waitsMs + null) {
            beforeRequest()
            val (code, body) = runInterruptible(Dispatchers.IO) {
                try { http.newCall(request).execute().use { it.code to it.body?.string().orEmpty() } } catch (_: SocketTimeoutException) { 503 to "" }
            }
            when {
                code in 200..299 -> return body
                code == 400 || code == 404 -> return null
                code != 429 && code < 500 -> throw IOException("MusicBrainz HTTP $code")
            }
            delay(wait ?: break)
        }
        throw IOException("MusicBrainz is busy")
    }

    private fun MbRecording.candidate(): RatingCandidate? {
        if (id.isNullOrBlank() || title.isNullOrBlank()) return null
        val tracks = releases.orEmpty().flatMap { it.media.orEmpty() }.flatMap { it.track.orEmpty() }
        return RatingCandidate(RatingKind.SONG, id, title, credit(artistCredit), artistNames(artistCredit),
            names = tracks.mapNotNull { it.title }.distinct(), partIds = tracks.mapNotNull { it.id }.toSet(),
            note = disambiguation.orEmpty(), lengthSec = ((length ?: 0) / 1000).toInt(), year = year(firstReleaseDate), video = video == true,
            releases = releases.orEmpty().map { it.listed(it.releaseGroup) })
    }

    private fun MbReleaseGroup.candidate(): RatingCandidate? {
        if (id.isNullOrBlank() || title.isNullOrBlank()) return null
        val listed = releases.orEmpty().map { it.listed(this) }
        return RatingCandidate(RatingKind.ALBUM, id, title, credit(artistCredit), artistNames(artistCredit), names = listed.map { it.title }.distinct(),
            partIds = releases.orEmpty().mapNotNull { it.id }.toSet(),
            note = disambiguation.orEmpty(), year = year(firstReleaseDate), types = types(), releases = listed, releaseCount = maxOf(count ?: 0, listed.size))
    }

    private fun MbRelease.listed(group: MbReleaseGroup?) =
        CandidateRelease(title.orEmpty(), group?.types().orEmpty(), status.isNullOrBlank() || status.equals("official", ignoreCase = true), year(date))

    private fun MbReleaseGroup.types() = (listOfNotNull(primaryType) + secondaryTypes.orEmpty()).map { it.lowercase() }.toSet()

    private fun credit(credits: List<MbArtistCredit>?) = credits.orEmpty().joinToString("") { (it.name ?: it.artist?.name).orEmpty() + it.joinphrase.orEmpty() }.trim()

    private fun artistNames(credits: List<MbArtistCredit>?) =
        credits.orEmpty().flatMap { c -> listOf(c.name, c.artist?.name) + c.artist?.aliases.orEmpty().map { it.name } }.filterNotNull().distinct()

    private fun year(date: String?) = date?.take(4)?.toIntOrNull() ?: 0

    private companion object {
        // the most it gives at once; a well-known song can have ninety entries
        const val MOST = 100
    }
}
