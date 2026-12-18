package com.aurora.music.desktop.platform

import coil3.BitmapImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import com.aurora.music.data.ArtistSeparators
import com.aurora.music.data.artwork.ArtworkRepository
import com.aurora.music.data.artwork.CoverThumbnails
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class CoverThumbnailImagesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun picture(file: File, side: Int, rgb: Int, alpha: Boolean = false): File = file.apply {
        val image = BufferedImage(side, side, if (alpha) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB)
        for (y in 0 until side) for (x in 0 until side) {
            val detail = if ((x / 7 + y / 5) % 2 == 0) 0x202020 else 0
            image.setRGB(x, y, if (alpha && x < side / 2) 0 else (0xff shl 24) or (rgb xor detail))
        }
        ImageIO.write(image, if (alpha) "png" else "jpg", this)
    }

    private fun loader(thumbnails: CoverThumbnails?): ImageLoader {
        val repository = ArtworkRepository(temp.newFolder(), ::openDesktopUri, SkiaArtworkImages, offline = { true },
            enabled = { false }, separators = { ArtistSeparators() })
        return desktopImageLoader(temp.newFolder(), OkHttpClient(), repository, thumbnails)
    }

    // as compose draws them
    private suspend fun ImageLoader.result(uri: String, size: Int? = null): SuccessResult {
        val result = execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(uri).scale(Scale.FILL).precision(Precision.INEXACT).apply { if (size != null) size(size) }.build())
        assertTrue("$result", result is SuccessResult)
        return result as SuccessResult
    }

    private suspend fun ImageLoader.load(uri: String, size: Int? = null): BitmapImage = result(uri, size).image as BitmapImage

    private fun BitmapImage.red(): Int = (bitmap.getColor(width / 2, height / 2) shr 16) and 0xff

    private fun File.copies() = listFiles()!!.filter { it.name.endsWith(".thumb") }

    @Test fun aSmallCoverNeverStandsInForTheFullSizeOne() = runBlocking {
        val dir = temp.newFolder("thumbs")
        val thumbnails = CoverThumbnails(dir)
        val loader = loader(thumbnails)
        val uri = desktopFileUri(picture(File(temp.root, "cover.jpg"), 1200, 0x3366ff).path)
        try {
            assertEquals(50, loader.load(uri, 50).width)
            thumbnails.flush()
            assertEquals(1, dir.copies().size)
            // same image loader and memory cache: the player still gets sharp art, and so does a bigger card
            assertEquals(1000, loader.load(uri, 1000).width)
            assertEquals(1200, loader.load(uri).width)
            // coil rounds this one down a pixel, with or without the copies
            assertTrue(loader.load(uri, 220).width in 219..220)
            // scrolling back to the row is a memory hit
            val again = loader.result(uri, 50)
            assertEquals(DataSource.MEMORY_CACHE, again.dataSource)
            assertTrue(again.image.width >= 50)
        } finally { loader.shutdown() }
    }

    @Test fun theSavedCopyHasTheSamePixelsAsADirectDecode() = runBlocking {
        val thumbnails = CoverThumbnails(temp.newFolder("thumbs"))
        val uri = desktopFileUri(picture(File(temp.root, "cover.jpg"), 1500, 0x3366ff).path)
        val plain = loader(null)
        val first = loader(thumbnails)
        val second = loader(thumbnails)
        try {
            val direct = plain.load(uri, 137)
            first.load(uri, 137)
            thumbnails.flush()
            val saved = second.result(uri, 137)
            assertEquals(DataSource.DISK, saved.dataSource)
            val copy = saved.image as BitmapImage
            assertEquals(direct.width to direct.height, copy.width to copy.height)
            for (y in 0 until copy.height) for (x in 0 until copy.width) assertEquals(direct.bitmap.getColor(x, y), copy.bitmap.getColor(x, y))
        } finally { plain.shutdown(); first.shutdown(); second.shutdown() }
    }

    @Test fun laterLoadsReadTheSavedCopyUntilTheFileChanges() = runBlocking {
        val dir = temp.newFolder("thumbs")
        val cover = picture(File(temp.root, "cover.jpg"), 900, 0x2040ff)
        val uri = desktopFileUri(cover.path)
        val thumbnails = CoverThumbnails(dir)
        val first = loader(thumbnails)
        try { assertTrue(first.load(uri, 200).red() < 0x80); thumbnails.flush() } finally { first.shutdown() }
        // a red copy in its place shows a fresh loader reads the saved copy and not the original
        picture(dir.copies().single(), 200, 0xff0000)
        val second = loader(CoverThumbnails(dir))
        try {
            assertTrue(second.load(uri, 200).red() > 0xc0)
            assertEquals(DataSource.MEMORY_CACHE, second.result(uri, 200).dataSource)
        } finally { second.shutdown() }
        picture(cover, 900, 0x2040ff)
        cover.setLastModified(cover.lastModified() + 5000)
        val third = loader(CoverThumbnails(dir))
        try { assertTrue(third.load(uri, 200).red() < 0x80) } finally { third.shutdown() }
    }

    @Test fun requestsWithTheirOwnDecoderSkipTheCopies() = runBlocking {
        val dir = temp.newFolder("thumbs")
        val thumbnails = CoverThumbnails(dir)
        val loader = loader(thumbnails)
        val uri = desktopFileUri(picture(File(temp.root, "cover.jpg"), 600, 0x3366ff).path)
        try {
            val result = loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(uri).size(50)
                .decoderFactory(coil3.decode.SkiaImageDecoder.Factory()).build())
            assertTrue("$result", result is SuccessResult)
            thumbnails.flush()
            assertTrue(dir.copies().isEmpty())
        } finally { loader.shutdown() }
    }

    @Test fun transparentCoversKeepTheirTransparency() = runBlocking {
        val dir = temp.newFolder("thumbs")
        val thumbnails = CoverThumbnails(dir)
        val uri = desktopFileUri(picture(File(temp.root, "logo.png"), 600, 0xffffff, alpha = true).path)
        val first = loader(thumbnails)
        try { first.load(uri, 100); thumbnails.flush() } finally { first.shutdown() }
        val second = loader(thumbnails)
        try {
            val copy = second.result(uri, 100)
            assertEquals(DataSource.DISK, copy.dataSource)
            val bitmap = (copy.image as BitmapImage).bitmap
            assertEquals(0, bitmap.getColor(10, 50) ushr 24)
            assertEquals(0xff, bitmap.getColor(90, 50) ushr 24)
        } finally { second.shutdown() }
    }
}
