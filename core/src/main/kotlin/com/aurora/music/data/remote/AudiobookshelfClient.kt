package com.aurora.music.data.remote

import com.aurora.music.data.Session
import com.aurora.music.data.mergeNamespace
import com.google.gson.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

internal data class ShelfItemIds(val libraryItemIds: List<String>)

internal interface AudiobookshelfApi {
    @POST("api/authorize")
    suspend fun authorize(): JsonObject

    @GET("api/me")
    suspend fun me(): JsonObject

    @GET("api/libraries")
    suspend fun libraries(): JsonObject

    @GET("api/libraries/{id}/items")
    suspend fun items(@Path("id") id: String, @Query("page") page: Int, @Query("limit") limit: Int,
                      @Query("minified") minified: Int = 1, @Query("sort") sort: String = "media.metadata.title"): JsonObject

    @GET("api/libraries/{id}/search")
    suspend fun search(@Path("id") id: String, @Query("q") query: String, @Query("limit") limit: Int = 30): JsonObject

    @GET("api/items/{id}")
    suspend fun item(@Path("id") id: String, @Query("expanded") expanded: Int = 1,
                     @Query("include") include: String = "progress"): JsonObject

    @POST("api/items/batch/get")
    suspend fun expand(@Body request: ShelfItemIds): JsonObject

    @PATCH("api/me/progress/{item}")
    suspend fun bookProgress(@Path("item") item: String, @Body progress: JsonObject): Response<Unit>

    @PATCH("api/me/progress/{item}/{episode}")
    suspend fun episodeProgress(@Path("item") item: String, @Path("episode") episode: String,
                                @Body progress: JsonObject): Response<Unit>
}

class AudiobookshelfClient(session: Session) {
    private val base = (session.server.trimEnd('/') + "/").toHttpUrl()
    val account = mergeNamespace(session)
    internal val api = api(base, session.token)

    internal companion object {
        fun api(base: HttpUrl, key: String): AudiobookshelfApi {
            val http = AuroraHttp.base.newBuilder().followRedirects(false).addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("Authorization", "Bearer $key").build())
            }.build()
            return Retrofit.Builder().baseUrl(base).client(http).addConverterFactory(GsonConverterFactory.create())
                .build().create(AudiobookshelfApi::class.java)
        }
    }

    suspend fun me(): JsonObject = api.me()

    // The account marker lets the media transport authorize a request without persisting a credential in the URL.
    fun mediaUrl(item: String, file: String? = null): String {
        if (item.isBlank()) return ""
        val url = base.newBuilder().addPathSegments("api/items").addPathSegment(item)
        if (file == null) url.addPathSegment("cover") else url.addPathSegment("file").addPathSegment(file)
        return url.addQueryParameter(AudiobookshelfMediaAccess.MARKER, account).build().toString()
    }
}
