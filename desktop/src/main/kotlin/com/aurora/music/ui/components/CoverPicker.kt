package com.aurora.music.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.aurora.music.R
import com.aurora.music.data.CoverImage
import com.aurora.music.desktop.platform.decodeImage
import com.aurora.music.desktop.ui.FilePickers
import com.aurora.music.localization.appString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.io.File

internal val imageExtensions = listOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

/** Opens the system's picker for a picture. [onPicked] gets what reads it, which can fail with a message to show. */
@Composable
internal fun rememberCoverPicker(onPicked: (suspend () -> CoverImage) -> Unit): () -> Unit = {
    FilePickers.openFile(appString(R.string.playlist_cover_choose), imageExtensions)?.let { file -> onPicked { readCover(file) } }
}

internal fun CoverImage.preview(): ImageBitmap = checkNotNull(decodeImage(jpeg)).use { it.toComposeImageBitmap() }

internal suspend fun readCover(file: File): CoverImage = withContext(Dispatchers.IO) {
    require(file.length() <= 20L * 1024 * 1024) { appString(R.string.text_choose_an_image_smaller_than_20_mb_cc7669) }
    requireNotNull(decodeImage(file.readBytes())) { appString(R.string.text_cannot_read_this_image_9a45ce) }.use { picture ->
        require(picture.width.toLong() * picture.height <= 100_000_000) { appString(R.string.text_choose_a_supported_image_under_100_megapixels_af6c16) }
        val side = minOf(picture.width, picture.height)
        val square = Rect.makeXYWH((picture.width - side) / 2f, (picture.height - side) / 2f, side.toFloat(), side.toFloat())
        CoverImage.fitting(side) { edge, quality ->
            Surface.makeRasterN32Premul(edge, edge).use { surface ->
                // a jpeg has no see-through parts
                surface.canvas.clear(Color.WHITE)
                surface.canvas.drawImageRect(picture, square, Rect.makeWH(edge.toFloat(), edge.toFloat()), FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true)
                surface.makeImageSnapshot().use { checkNotNull(it.encodeToData(EncodedImageFormat.JPEG, quality)).bytes }
            }
        }
    }
}
