package com.aurora.music.desktop.platform

import coil3.BitmapImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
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
        for (y in 0 until side) for (x in 0 until side) image.setRGB(x, y, if (alpha && x < side / 2) 0 else (0xff shl 24) or rgb)
        ImageIO.write(image, if (alpha) "png" else "jpg", this)
    }

    private fun loader(thumbnails: CoverThumbnails): ImageLoader {
        val repository = ArtworkRepository(temp.newFolder(), ::openDesktopUri, SkiaArtworkImages, offline = { true },
            enabled = { false }, separators = { ArtistSeparators() })
        return desktopImageLoader(temp.newFolder(), OkHttpClient(), repository, thumbnails)
    }

    private suspend fun ImageLoader.load(uri: String, size: Int? = null): BitmapImage {
        val result = execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(uri).apply { if (size != null) size(size) }.build())
        assertTrue("$result", result is SuccessResult)
        return (result as SuccessResult).image as BitmapImage
    }

    private fun BitmapImage.red(): Int = (bitmap.getColor(width / 2, height / 2) shr 16) and 0xff

    @Test fun aSmallCoverNeverStandsInForTheFullSizeOne() = runBlocking {
        val dir = temp.newFolder("thumbs")
        val loader = loader(CoverThumbnails(dir))
        val uri = desktopFileUri(picture(File(temp.root, "cover.jpg"), 1200, 0x3366ff).path)
        try {
            val row = loader.load(uri, 50)
            assertTrue("row ${row.width}", row.width in 50..64)
            assertEquals(1, dir.listFiles()!!.count { it.name.endsWith(".thumb") })
            // same image loader and memory cache: the player still gets sharp art
            assertTrue(loader.load(uri, 1000).width >= 1000)
            assertEquals(1200, loader.load(uri).width)
            assertTrue(loader.load(uri, 50).width <= 64)
        } finally { loader.shutdown() }
    }

    @Test fun laterLoadsReadTheSavedCopyUntilTheFileChanges() = runBlocking {
        val dir = temp.newFolder("thumbs")
        val cover = picture(File(temp.root, "cover.jpg"), 900, 0x2040ff)
        val uri = desktopFileUri(cover.path)
        val first = loader(CoverThumbnails(dir))
        try { assertTrue(first.load(uri, 200).red() < 0x80) } finally { first.shutdown() }
        val saved = dir.listFiles()!!.single { it.name.endsWith(".thumb") }
        // a red copy in its place shows a fresh loader reads the saved copy and not the original
        picture(saved, 256, 0xff0000)
        val second = loader(CoverThumbnails(dir))
        try { assertTrue(second.load(uri, 200).red() > 0xc0) } finally { second.shutdown() }
        picture(cover, 900, 0x2040ff)
        cover.setLastModified(cover.lastModified() + 5000)
        val third = loader(CoverThumbnails(dir))
        try { assertTrue(third.load(uri, 200).red() < 0x80) } finally { third.shutdown() }
    }

    @Test fun transparentCoversKeepTheirTransparency() = runBlocking {
        val dir = temp.newFolder("thumbs")
        val loader = loader(CoverThumbnails(dir))
        val uri = desktopFileUri(picture(File(temp.root, "logo.png"), 600, 0xffffff, alpha = true).path)
        try { loader.load(uri, 100) } finally { loader.shutdown() }
        val saved = dir.listFiles()!!.single { it.name.endsWith(".thumb") }.readBytes()
        assertEquals(0x89.toByte(), saved[0])
        assertEquals('P'.code.toByte(), saved[1])
    }
}
