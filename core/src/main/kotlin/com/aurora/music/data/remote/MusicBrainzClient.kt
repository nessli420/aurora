package com.aurora.music.data.remote

import com.aurora.music.data.artwork.CoverArtClient
import com.aurora.music.data.artwork.CoverSearchRateLimit
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

// nullable per gson null trap

data class MbRecordingResult(val recordings: List<MbRecording>? = emptyList())

data class MbRecording(
    val id: String? = "",
    val title: String? = "",
    val length: Long? = null,
    val score: Int? = 0,
    @SerializedName("artist-credit") val artistCredit: List<MbArtistCredit>? = emptyList(),
    val releases: List<MbRelease>? = emptyList(),
    val disambiguation: String? = "",
    val video: Boolean? = false,
    @SerializedName("first-release-date") val firstReleaseDate: String? = "",
)

data class MbArtistCredit(val name: String? = "", val joinphrase: String? = "", val artist: MbArtist? = null)
data class MbArtist(val id: String? = "", val name: String? = "", val aliases: List<MbArtistAlias>? = emptyList())
data class MbArtistAlias(val name: String? = "")

data class MbRelease(
    val id: String? = "",
    val title: String? = "",
    val date: String? = "",
    @SerializedName("release-group") val releaseGroup: MbReleaseGroup? = null,
    val media: List<MbMedia>? = emptyList(),
    val status: String? = "",
)

data class MbReleaseGroup(
    val id: String? = "",
    @SerializedName("primary-type") val primaryType: String? = "",
    @SerializedName("secondary-types") val secondaryTypes: List<String>? = emptyList(),
    val title: String? = "",
    val count: Int? = 0,
    val disambiguation: String? = "",
    @SerializedName("first-release-date") val firstReleaseDate: String? = "",
    @SerializedName("artist-credit") val artistCredit: List<MbArtistCredit>? = emptyList(),
    val releases: List<MbRelease>? = emptyList(),
)
data class MbMedia(val position: Int? = null, val track: List<MbTrack>? = emptyList())
data class MbTrack(val number: String? = "", val title: String? = "", val id: String? = "")

interface MusicBrainzApi {
    @GET("ws/2/recording")
    suspend fun searchRecording(
        @Query("query") query: String,
        @Query("fmt") fmt: String = "json",
        @Query("limit") limit: Int = 8,
    ): MbRecordingResult
}

data class MetadataMatch(
    val title: String,
    val artist: String,
    val album: String,
    val year: String,
    val trackNumber: String,
    val coverUrl: String,
    val score: Int,
    val source: String = "MusicBrainz",
)

// musicbrainz requires a descriptive user-agent and rate-limits ~1 req/s

class MusicBrainzClient(base: OkHttpClient = OkHttpClient()) {
    private val http = base.newBuilder()
        .addInterceptor { chain ->
            chain.proceed(
                chain.request().newBuilder()
                    .header("User-Agent", USER_AGENT)
                    .build()
            )
        }
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val api: MusicBrainzApi = Retrofit.Builder()
        .baseUrl("https://musicbrainz.org/")
        .client(http)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(MusicBrainzApi::class.java)

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

    // throws when musicbrainz can't be reached or is too busy, which is not the same as not knowing the song
    suspend fun search(title: String, artist: String, album: String = ""): List<MetadataMatch> {
        if (title.isBlank() && artist.isBlank()) return emptyList()
        val terms = buildList {
            if (title.isNotBlank()) add("recording:\"${esc(title)}\"")
            if (artist.isNotBlank()) add("artist:\"${esc(artist)}\"")
            if (album.isNotBlank()) add("release:\"${esc(album)}\"")
        }
        val query = terms.joinToString(" AND ")
        // shared with the cover search, as musicbrainz turns away whoever asks more than once a second
        CoverSearchRateLimit.awaitTurn()
        return api.searchRecording(query).recordings.orEmpty().mapNotNull { it.toMatch() }
    }

    suspend fun fetchImage(url: String): ByteArray? = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext null
        runCatching {
            http.newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).build()).execute().use {
                if (it.isSuccessful) it.body?.bytes() else null
            }
        }.getOrNull()
    }

    private fun MbRecording.toMatch(): MetadataMatch? {
        val t = title?.takeIf { it.isNotBlank() } ?: return null
        val artistName = artistCredit.orEmpty().joinToString("") { (it.name ?: it.artist?.name ?: "") + (it.joinphrase ?: "") }
            .ifBlank { artistCredit.orEmpty().firstOrNull()?.artist?.name ?: "" }
        // prefer an official album release over singles/compilations for album + track number
        val release = releases.orEmpty().firstOrNull { it.releaseGroup?.primaryType.equals("Album", true) }
            ?: releases.orEmpty().firstOrNull()
        val trackNo = release?.media.orEmpty().firstNotNullOfOrNull { m -> m.track.orEmpty().firstOrNull()?.number }
        val cover = release?.id?.takeIf { it.isNotBlank() }?.let { "https://coverartarchive.org/release/$it/front-500" } ?: ""
        return MetadataMatch(
            title = t,
            artist = artistName.trim(),
            album = release?.title ?: "",
            year = release?.date?.take(4) ?: "",
            trackNumber = trackNo ?: "",
            coverUrl = cover,
            score = score ?: 0,
        )
    }

    private companion object {
        // musicbrainz asks for a page that exists
        const val USER_AGENT = CoverArtClient.USER_AGENT
    }
}
