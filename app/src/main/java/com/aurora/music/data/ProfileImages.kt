package com.aurora.music.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.aurora.music.R
import com.aurora.music.localization.appString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/** A picked picture the way it is meant to be seen. [sample] says by how much to shrink one of a width and height while reading it. */
internal fun readPicture(context: Context, uri: Uri, sample: (Int, Int) -> Int): Bitmap {
    val bytes = requireNotNull(context.contentResolver.openInputStream(uri)) { appString(R.string.text_cannot_read_this_image_9a45ce) }.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= 20 * 1024 * 1024) { appString(R.string.text_choose_an_image_smaller_than_20_mb_cc7669) }
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 100_000_000) {
        appString(R.string.text_choose_a_supported_image_under_100_megapixels_af6c16)
    }
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample(bounds.outWidth, bounds.outHeight) })) { appString(R.string.text_cannot_read_this_image_9a45ce) }
    val orientation = runCatching { bytes.inputStream().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } }.getOrDefault(1)
    val matrix = Matrix().apply {
        when (orientation) {
            2 -> setScale(-1f, 1f)
            3 -> setRotate(180f)
            4 -> setScale(1f, -1f)
            5 -> { setRotate(90f); postScale(-1f, 1f) }
            6 -> setRotate(90f)
            7 -> { setRotate(-90f); postScale(-1f, 1f) }
            8 -> setRotate(-90f)
        }
    }
    if (matrix.isIdentity) return bitmap
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also { if (it !== bitmap) bitmap.recycle() }
}

class ProfileImages(private val context: Context) {
    suspend fun import(uri: Uri, banner: Boolean): String = withContext(Dispatchers.IO) {
        val edge = if (banner) 1280 else 512
        var bitmap = readPicture(context, uri) { width, height ->
            var sample = 1
            while (maxOf(width, height) / sample > edge * 2) sample *= 2
            sample
        }
        try {
            var target = edge
            while (target >= 64) {
                val scale = target.toDouble() / maxOf(bitmap.width, bitmap.height)
                if (scale < 1) {
                    val scaled = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
                        (bitmap.height * scale).toInt().coerceAtLeast(1), true)
                    if (scaled !== bitmap) { bitmap.recycle(); bitmap = scaled }
                }
                val output = ByteArrayOutputStream()
                check(bitmap.compress(if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 88, output))
                if (output.size() <= LocalProfileCodec.MAX_IMAGE_BYTES) return@withContext Base64.getEncoder().encodeToString(output.toByteArray())
                target = (target * .75).toInt()
            }
            error("Cannot resize this image.")
        } finally { bitmap.recycle() }
    }

    fun appearance(profile: LocalProfile): ProfileAppearance = ProfileAppearance(
        profile.name.orEmpty().ifBlank { "Local Library" }, imageUrl(profile.avatar), imageUrl(profile.banner),
    )

    fun imageUrl(encoded: String?): String {
        if (encoded.isNullOrEmpty()) return ""
        return runCatching {
            val bytes = Base64.getDecoder().decode(encoded)
            require(bytes.size <= LocalProfileCodec.MAX_IMAGE_BYTES)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outWidth in 1..1280 && bounds.outHeight in 1..1280)
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val directory = File(context.cacheDir, "local-profile").apply { mkdirs() }
            val image = File(directory, "$hash.img")
            if (!image.isFile) persistBackupFileAtomically(image, bytes)
            image.toURI().toString()
        }.getOrDefault("")
    }
}
