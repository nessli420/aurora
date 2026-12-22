package com.aurora.music.ui.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aurora.music.data.AnimatedCovers
import com.aurora.music.data.SettingsStore
import com.aurora.music.desktop.ui.LocalWindowShown
import com.aurora.music.desktop.video.VideoPlayer
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.testing.edt
import com.aurora.music.ui.testing.pixel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.Data
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadataNode

class AnimatedCoverTest {
    @get:Rule val temp = TemporaryFolder()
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

    @Test fun aDamagedCoverStillMovesAndRestsWhileTheWindowIsHidden() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "aurora_settings.preferences_pb") }, temp.root, temp.root)
        val covers = AnimatedCovers(store, scope)
        runBlocking { covers.config.first { it.enabled } }
        val album = temp.newFolder("Album")
        File(album, "cover.gif").writeBytes(gif().cut(60))
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        }
        var shown by mutableStateOf(true)
        EdtScene(64, 64) {
            CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalAnimatedCovers provides covers, LocalWindowShown provides shown) {
                AnimatedCoverLayer(CoverKey("Album", "Artist", File(album, "01.flac").path), Modifier.fillMaxSize())
            }
        }.use { scene ->
            fun seen(millis: Long): Set<Int> {
                val until = System.currentTimeMillis() + millis
                val found = LinkedHashSet<Int>()
                while (System.currentTimeMillis() < until) { Thread.sleep(15); found += scene.frame(30).use { it.pixel(32, 32) and 0xffffff } }
                return found
            }
            fun awaitColors(enough: (Set<Int>) -> Boolean) {
                val until = System.currentTimeMillis() + 20_000
                val found = HashSet<Int>()
                while (!enough(found)) { found += seen(100); assertTrue("saw ${found.map { "%06x".format(it) }}", System.currentTimeMillis() < until) }
            }
            awaitColors { it.containsAll(colors.take(5)) }

            edt { shown = false }
            seen(1_000)
            assertEquals(1, seen(700).size)
            edt { shown = true }
            awaitColors { it.size > 1 }
        }
        scope.cancel()
    }

    @Test fun aVideoCoverRestsWhileNothingIsDrawn() = runBlocking {
        val file = temp.newFile("cover.gif").apply { writeBytes(gif()) }
        VideoPlayer(file.absolutePath, loop = true).use { player ->
            val clock = BroadcastFrameClock()
            suspend fun draw(times: Int) = repeat(times) { clock.sendFrame(System.nanoTime()); delay(10) }
            val cover = launch(clock) { player.playWhileDrawn(patienceMs = 400) }
            delay(200)
            assertEquals("nothing was drawn yet", 0L, player.positionMs)
            draw(60)
            assertTrue(player.positionMs > 0)
            delay(1_500)
            val rested = player.positionMs
            delay(300)
            assertEquals(rested, player.positionMs)
            draw(60)
            assertTrue(player.positionMs > rested)
            cover.cancelAndJoin()
            val left = player.positionMs
            delay(100)
            assertEquals(left, player.positionMs)
        }
    }
}
