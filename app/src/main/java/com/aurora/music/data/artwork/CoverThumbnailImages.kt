package com.aurora.music.data.artwork

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.intercept.Interceptor
import coil.key.Keyer
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.Options
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.pxOrElse
import java.io.ByteArrayOutputStream
import java.io.File

/** A cover asked for at a row or grid size; it has its own memory cache key, apart from the full-size art. */
data class CoverThumbnail(val data: String)

private const val SOURCE = "aurora.thumbnailSource"

/** Sends covers drawn at list and grid sizes to the saved copies; the players draw bigger and pass through. */
object CoverThumbnailInterceptor : Interceptor {
    // runs on the main thread, so only looks at the request
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val data = request.data as? String
        if (data == null || request.parameters.value<Any>(SOURCE) != null || !CoverThumbnails.eligible(data)) return chain.proceed(request)
        // a request with its own decoder (animated covers) or fetcher keeps it, a copy would be a still frame
        if (request.decoderFactory != null || request.fetcherFactory != null) return chain.proceed(request)
        if (!CoverThumbnails.fits(chain.size.width.pxOrElse { 0 }, chain.size.height.pxOrElse { 0 })) return chain.proceed(request)
        return chain.proceed(request.newBuilder().data(CoverThumbnail(data)).build())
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
        val key = store.stamp(thumbnail.data)?.let { CoverThumbnails.key(thumbnail.data, width, height, "${options.scale}/${options.allowInexactSize}", it) }
        // sampled: a bigger box for the same cover decodes again instead of stretching this one
        key?.let(store::cached)?.let { file ->
            decodeThumbnail(file, options.config)?.let { return DrawableResult(BitmapDrawable(options.context.resources, it), isSampled = true, dataSource = DataSource.DISK) }
        }
        // the first time decodes the full art through the usual fetchers, exactly as before, and saves the result
        val result = loader.execute(
            ImageRequest.Builder(options.context).data(thumbnail.data)
                .size(width, height).scale(options.scale).precision(if (options.allowInexactSize) Precision.INEXACT else Precision.EXACT)
                .headers(options.headers).diskCachePolicy(options.diskCachePolicy).networkCachePolicy(options.networkCachePolicy)
                .allowHardware(false).memoryCachePolicy(CachePolicy.DISABLED)
                .setParameter(SOURCE, true, memoryCacheKey = null)
                .build()
        )
        if (result is ErrorResult) throw result.throwable
        result as SuccessResult
        val bitmap = (result.drawable as? BitmapDrawable)?.bitmap
        // animated covers stay animated and are not copied
        if (key != null && bitmap != null) store.saveLater(key, bitmap.allocationByteCount.toLong()) { encodeThumbnail(bitmap) }
        return DrawableResult(result.drawable, isSampled = true, dataSource = result.dataSource)
    }

    class Factory(private val store: () -> CoverThumbnails) : Fetcher.Factory<CoverThumbnail> {
        override fun create(data: CoverThumbnail, options: Options, imageLoader: ImageLoader): Fetcher =
            CoverThumbnailFetcher(data, options, imageLoader, store())
    }
}

// png keeps the very pixels coil drew, and transparency
internal fun encodeThumbnail(bitmap: Bitmap): ByteArray? {
    if (bitmap.isRecycled) return null
    val output = ByteArrayOutputStream()
    return if (runCatching { bitmap.compress(Bitmap.CompressFormat.PNG, 100, output) }.getOrDefault(false)) output.toByteArray() else null
}

private fun decodeThumbnail(file: File, config: Bitmap.Config): Bitmap? = runCatching {
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inPreferredConfig = config })
}.getOrNull()
