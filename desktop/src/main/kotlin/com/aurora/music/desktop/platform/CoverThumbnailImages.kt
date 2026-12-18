package com.aurora.music.desktop.platform

import coil3.BitmapImage
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.intercept.Interceptor
import coil3.key.Keyer
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.pxOrElse
import com.aurora.music.data.artwork.CoverThumbnails
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

/** A cover asked for at a list or grid size; it has its own memory cache key, apart from the full-size art. */
data class CoverThumbnail(val data: String, val bucket: Int)

private const val SOURCE = "aurora.thumbnailSource"

/** Sends small requests for covers to the saved thumbnails; the players ask for more than the biggest bucket and pass through. */
object CoverThumbnailInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val data = request.data as? String
        if (data == null || request.memoryCacheKeyExtras.containsKey(SOURCE) || !CoverThumbnails.eligible(data)) return chain.proceed()
        val bucket = CoverThumbnails.bucket(chain.size.width.pxOrElse { 0 }, chain.size.height.pxOrElse { 0 }) ?: return chain.proceed()
        return chain.withRequest(request.newBuilder().data(CoverThumbnail(data, bucket)).build()).proceed()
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
        key?.let(store::cached)?.let { return SourceFetchResult(ImageSource(it.toOkioPath(), FileSystem.SYSTEM), null, DataSource.DISK) }
        // the first time decodes the full art through the usual fetchers once, later loads read the small copy
        val result = loader.execute(
            ImageRequest.Builder(options.context).data(thumbnail.data)
                .size(thumbnail.bucket).scale(Scale.FILL).precision(Precision.INEXACT)
                .memoryCachePolicy(CachePolicy.DISABLED).memoryCacheKeyExtra(SOURCE, "1")
                .build()
        )
        if (result is ErrorResult) throw result.throwable
        result as SuccessResult
        if (key != null) encodeThumbnail(result.image)?.let { store.save(key, it) }
        return ImageFetchResult(result.image, isSampled = true, dataSource = result.dataSource)
    }

    class Factory(private val store: CoverThumbnails) : Fetcher.Factory<CoverThumbnail> {
        override fun create(data: CoverThumbnail, options: Options, imageLoader: ImageLoader): Fetcher =
            CoverThumbnailFetcher(data, options, imageLoader, store)
    }
}

internal fun encodeThumbnail(image: coil3.Image): ByteArray? {
    val bitmap = (image as? BitmapImage)?.bitmap ?: return null
    // covers with transparent parts keep them
    val format = if (bitmap.computeIsOpaque()) EncodedImageFormat.JPEG else EncodedImageFormat.PNG
    return runCatching { Image.makeFromBitmap(bitmap).use { it.encodeToData(format, THUMBNAIL_QUALITY)?.bytes } }.getOrNull()
}

private const val THUMBNAIL_QUALITY = 90
