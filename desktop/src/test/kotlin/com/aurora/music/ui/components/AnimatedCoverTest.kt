package com.aurora.music.ui.components

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.Data
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.IdentityHashMap
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadataNode

class AnimatedCoverTest {
    private val colors = listOf(0xff0000, 0x00ff00, 0x0000ff, 0xffff00, 0xff00ff, 0x00ffff, 0xffffff, 0x808080, 0x800000, 0x008000)

    // 100 ms frames of solid colour, all of them whole or, as most covers have it, small changes to the first
    private fun gif(changes: Boolean = false, count: Int = 10, size: Int = 64, disposal: (Int) -> String = { "none" }): ByteArray {
        val bytes = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("gif").next()
        ImageIO.createImageOutputStream(bytes).use { out ->
            writer.output = out
            writer.prepareWriteSequence(null)
            repeat(count) { i ->
                val part = if (changes && i > 0) size / 4 else size
                val image = BufferedImage(part, part, BufferedImage.TYPE_INT_RGB).apply { for (x in 0 until part) for (y in 0 until part) setRGB(x, y, colors[i % colors.size]) }
                val metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), null)
                val root = metadata.getAsTree(metadata.nativeMetadataFormatName) as IIOMetadataNode
                fun node(name: String) = (0 until root.length).map { root.item(it) as IIOMetadataNode }.firstOrNull { it.nodeName == name }
                    ?: IIOMetadataNode(name).also { root.appendChild(it) }
                if (part < size) node("ImageDescriptor").run { setAttribute("imageLeftPosition", "${i * 5 % (size - part)}"); setAttribute("imageTopPosition", "${i * 3 % (size - part)}") }
                node("GraphicControlExtension").run {
                    setAttribute("disposalMethod", disposal(i)); setAttribute("userInputFlag", "FALSE")
                    setAttribute("transparentColorFlag", "FALSE"); setAttribute("delayTime", "10"); setAttribute("transparentColorIndex", "0")
                }
                metadata.setFromTree(metadata.nativeMetadataFormatName, root)
                writer.writeToSequence(IIOImage(image, null, metadata), null)
            }
            writer.endWriteSequence()
        }
        return bytes.toByteArray()
    }

    private fun ByteArray.cut(percent: Int) = copyOf(size * percent / 100)
    private fun ImageBitmap.color() = asSkiaBitmap().getColor(32, 32) and 0xffffff

    // the whole chain behind a frame, decoded into an empty bitmap
    private fun Codec.fromScratch(frame: Int): Bitmap = Bitmap().also { it.allocPixels(imageInfo.withColorAlphaType(ColorAlphaType.PREMUL)); readPixels(it, frame) }

    @Test fun framesLookTheSameAsDecodedFromScratch() {
        val covers = mapOf(
            "whole" to gif(), "changes" to gif(changes = true),
            // skia refuses to put these see-through frames where the opaque first one was
            "background" to gif(changes = true) { if (it % 2 == 0 && it > 0) "restoreToBackgroundColor" else "none" },
            "previous" to gif(changes = true) { if (it % 2 == 0 && it > 0) "restoreToPrevious" else "none" },
        )
        for ((name, bytes) in covers) {
            val expected = Codec.makeFromData(Data.makeFromBytes(bytes))
            CoverFrames(bytes).use { frames ->
                repeat(25) { i ->
                    val frame = frames.next()!!
                    assertEquals(100, frame.millis)
                    assertArrayEquals("$name $i", expected.fromScratch(i % 10).readPixels(), frame.image.asSkiaBitmap().readPixels())
                }
            }
        }
    }

    @Test fun aFrameBuildsOnTheOneBefore() {
        val bytes = gif(changes = true, count = 100, size = 200)
        fun nanos(block: () -> Unit) = System.nanoTime().let { start -> block(); System.nanoTime() - start }
        val codec = Codec.makeFromData(Data.makeFromBytes(bytes))
        val scratch = nanos { repeat(100) { codec.fromScratch(it).close() } }
        val built = CoverFrames(bytes).use { frames -> (1..3).minOf { nanos { repeat(100) { frames.next()!! } } } }
        assertTrue("$built ns instead of $scratch ns", built < scratch / 3)
    }

    @Test fun anEndlessLoopNeedsThreeBitmaps() {
        CoverFrames(gif()).use { frames ->
            val bitmaps = Collections.newSetFromMap(IdentityHashMap<Bitmap, Boolean>())
            repeat(35) { bitmaps += frames.next()!!.image.asSkiaBitmap() }
            assertEquals(3, bitmaps.size)
        }
    }

    @Test fun aFileCutShortPlaysItsWholeFrames() {
        CoverFrames(gif().cut(60)).use { frames ->
            val seen = List(12) { frames.next()!!.image.color() }
            assertEquals(List(12) { colors[it % 5] }, seen)
            assertFalse(frames.still)
        }
        CoverFrames(gif().cut(20)).use { frames ->
            assertEquals(listOf(colors[0], colors[0]), List(2) { frames.next()!!.image.color() })
            assertTrue("one frame left is a picture", frames.still)
        }
        CoverFrames(gif().cut(10)).use { assertNull(it.next()) }
        CoverFrames(gif(count = 1)).use { assertTrue(it.next() != null && it.still) }
    }
}
