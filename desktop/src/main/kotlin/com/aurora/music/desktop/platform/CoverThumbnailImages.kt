package com.aurora.music.desktop.platform

import coil3.BitmapImage
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.intercept.Interceptor
import coil3.key.Keyer
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.size.pxOrElse
import com.aurora.music.data.artwork.CoverThumbnails
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

/** A cover asked for at a row or grid size; it has its own memory cache key, apart from the full-size art. */
data class CoverThumbnail(val data: String)

private const val SOURCE = "aurora.thumbnailSource"

/** Sends covers drawn at list and grid sizes to the saved copies; the players draw bigger and pass through. */
object CoverThumbnailInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val data = request.data as? String
        if (data == null || request.memoryCacheKeyExtras.containsKey(SOURCE) || !CoverThumbnails.eligible(data)) return chain.proceed()
        // a request with its own decoder (animated covers) or fetcher keeps it, a copy would be a still frame
        if (request.decoderFactory != null || request.fetcherFactory != null) return chain.proceed()
        if (!CoverThumbnails.fits(chain.size.width.pxOrElse { 0 }, chain.size.height.pxOrElse { 0 })) return chain.proceed()
        return chain.withRequest(request.newBuilder().data(CoverThumbnail(data)).build()).proceed()
    }
}

object CoverThumbnailKeyer : Keyer<CoverThumbnail> {
    override fun key(data: CoverThumbnail, options: Options): String = CoverThumbnails.memoryKey(data.data)
}

class CoverThumbnailFetcher(
    private val thumbnail: CoverThumbnail,
    private val options: Options,
    private val loader: ImageLoader,
    private val store: CoverThumbnails,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val width = options.size.width.pxOrElse { 0 }
        val height = options.size.height.pxOrElse { 0 }
        val key = store.stamp(thumbnail.data)?.let { CoverThumbnails.key(thumbnail.data, width, height, "${options.scale}/${options.precision}", it) }
        // sampled: a bigger box for the same cover decodes again instead of stretching this one
        key?.let(store::cached)?.let { file -> decodeThumbnail(file.readBytes())?.let { return ImageFetchResult(it, isSampled = true, dataSource = DataSource.DISK) } }
        // the first time decodes the full art through the usual fetchers, exactly as before, and saves the result
        val result = loader.execute(
            ImageRequest.Builder(options.context).data(thumbnail.data)
                .size(width, height).scale(options.scale).precision(options.precision)
                .diskCachePolicy(options.diskCachePolicy).networkCachePolicy(options.networkCachePolicy)
                .memoryCachePolicy(CachePolicy.DISABLED).memoryCacheKeyExtra(SOURCE, "1")
                .build()
        )
        if (result is ErrorResult) throw result.throwable
        result as SuccessResult
        if (key != null) store.saveLater(key, result.image.size) { encodeThumbnail(result.image) }
        return ImageFetchResult(result.image, isSampled = true, dataSource = result.dataSource)
    }

    class Factory(private val store: CoverThumbnails) : Fetcher.Factory<CoverThumbnail> {
        override fun create(data: CoverThumbnail, options: Options, imageLoader: ImageLoader): Fetcher =
            CoverThumbnailFetcher(data, options, imageLoader, store)
    }
}

// png keeps the very pixels coil drew, and transparency
internal fun encodeThumbnail(image: coil3.Image): ByteArray? {
    val bitmap = (image as? BitmapImage)?.bitmap ?: return null
    return runCatching { Image.makeFromBitmap(bitmap).use { it.encodeToData(EncodedImageFormat.PNG)?.bytes } }.getOrNull()
}

private fun decodeThumbnail(bytes: ByteArray): coil3.Image? = runCatching {
    Image.makeFromEncoded(bytes).use { Bitmap.makeFromImage(it) }.apply { setImmutable() }.asImage()
}.getOrNull()
