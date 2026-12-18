package com.aurora.music.data.artwork

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.intercept.Interceptor
import coil.key.Keyer
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.Options
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Scale
import coil.size.pxOrElse
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.io.ByteArrayOutputStream

/** A cover asked for at a list or grid size; it has its own memory cache key, apart from the full-size art. */
data class CoverThumbnail(val data: String, val bucket: Int)

private const val SOURCE = "aurora.thumbnailSource"

/** Sends small requests for covers to the saved thumbnails; the players ask for more than the biggest bucket and pass through. */
object CoverThumbnailInterceptor : Interceptor {
    // runs on the main thread, so only looks at the request
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val data = request.data as? String
        if (data == null || request.parameters.value<Any>(SOURCE) != null || !CoverThumbnails.eligible(data)) return chain.proceed(request)
        val bucket = CoverThumbnails.bucket(chain.size.width.pxOrElse { 0 }, chain.size.height.pxOrElse { 0 }) ?: return chain.proceed(request)
        return chain.proceed(request.newBuilder().data(CoverThumbnail(data, bucket)).build())
    }
}

object CoverThumbnailKeyer : Keyer<CoverThumbnail> {
    override fun key(data: CoverThumbnail, options: Options): String = CoverThumbnails.memoryKey(data.data, data.bucket)
}

class CoverThumbnailFetcher(
    private val thumbnail: CoverThumbnail,
    private val options: Options,
    private val loader: ImageLoader,
    private val store: CoverThumbnails,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val key = store.stamp(thumbnail.data)?.let { CoverThumbnails.key(thumbnail.data, thumbnail.bucket, it) }
        key?.let(store::cached)?.let { return SourceResult(ImageSource(it.toOkioPath(), FileSystem.SYSTEM), null, DataSource.DISK) }
        // the first time decodes the full art through the usual fetchers once, later loads read the small copy
        val result = loader.execute(
            ImageRequest.Builder(options.context).data(thumbnail.data)
                .size(thumbnail.bucket).scale(Scale.FILL).precision(Precision.INEXACT)
                .allowHardware(false).memoryCachePolicy(CachePolicy.DISABLED)
                .setParameter(SOURCE, true, memoryCacheKey = null)
                .build()
        )
        if (result is ErrorResult) throw result.throwable
        result as SuccessResult
        val bitmap = (result.drawable as? BitmapDrawable)?.bitmap
        // animated covers stay animated and are not copied
        if (key != null && bitmap != null) encodeThumbnail(bitmap)?.let { store.save(key, it) }
        return DrawableResult(result.drawable, isSampled = true, dataSource = result.dataSource)
    }

    class Factory(private val store: () -> CoverThumbnails) : Fetcher.Factory<CoverThumbnail> {
        override fun create(data: CoverThumbnail, options: Options, imageLoader: ImageLoader): Fetcher =
            CoverThumbnailFetcher(data, options, imageLoader, store())
    }
}

internal fun encodeThumbnail(bitmap: Bitmap): ByteArray? {
    // covers with transparent parts keep them
    val format = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
    val output = ByteArrayOutputStream()
    return if (runCatching { bitmap.compress(format, THUMBNAIL_QUALITY, output) }.getOrDefault(false)) output.toByteArray() else null
}

private const val THUMBNAIL_QUALITY = 90
