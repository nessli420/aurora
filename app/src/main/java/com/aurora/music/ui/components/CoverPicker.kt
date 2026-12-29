package com.aurora.music.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.aurora.music.data.CoverImage
import com.aurora.music.data.readPicture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Opens the system's picker for a picture. [onPicked] gets what reads it, which can fail with a message to show. */
@Composable
internal fun rememberCoverPicker(onPicked: (suspend () -> CoverImage) -> Unit): () -> Unit {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) onPicked { readCover(context, uri) } }
    return { picker.launchOrTell(context, "image/*") }
}

internal fun CoverImage.preview(): ImageBitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size).asImageBitmap()

internal suspend fun readCover(context: Context, uri: Uri): CoverImage = withContext(Dispatchers.IO) {
    val picture = readPicture(context, uri, CoverImage::sample)
    try {
        val side = minOf(picture.width, picture.height)
        val left = (picture.width - side) / 2
        val top = (picture.height - side) / 2
        CoverImage.fitting(side) { edge, quality ->
            val square = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
            try {
                // a jpeg has no see-through parts
                Canvas(square).run {
                    drawColor(Color.WHITE)
                    drawBitmap(picture, Rect(left, top, left + side, top + side), Rect(0, 0, edge, edge), Paint(Paint.FILTER_BITMAP_FLAG))
                }
                ByteArrayOutputStream().also { check(square.compress(Bitmap.CompressFormat.JPEG, quality, it)) }.toByteArray()
            } finally { square.recycle() }
        }
    } finally { picture.recycle() }
}
