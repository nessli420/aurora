package com.aurora.music.desktop.video

import androidx.compose.ui.graphics.toAwtImage
import com.aurora.music.desktop.platform.desktopFileUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadataNode

class VideoPlayerTest {
    @get:Rule val temp = TemporaryFolder()
    private val colors = listOf(0xff0000, 0x00ff00, 0x0000ff, 0xffff00, 0xff00ff, 0x00ffff, 0xffffff, 0x808080, 0x800000, 0x008000)

    // ten 100 ms frames of solid colour
    private fun gif(): File {
        val file = temp.newFile("clip.gif")
        val writer = ImageIO.getImageWritersByFormatName("gif").next()
        ImageIO.createImageOutputStream(file).use { out ->
            writer.output = out
            writer.prepareWriteSequence(null)
            colors.forEach { color ->
                val image = BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB).apply { for (x in 0 until 64) for (y in 0 until 48) setRGB(x, y, color) }
                val metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), null)
                val root = metadata.getAsTree(metadata.nativeMetadataFormatName) as IIOMetadataNode
                val control = (0 until root.length).map { root.item(it) as IIOMetadataNode }.firstOrNull { it.nodeName == "GraphicControlExtension" }
                    ?: IIOMetadataNode("GraphicControlExtension").also { root.appendChild(it) }
                control.setAttribute("disposalMethod", "none"); control.setAttribute("userInputFlag", "FALSE")
                control.setAttribute("transparentColorFlag", "FALSE"); control.setAttribute("delayTime", "10"); control.setAttribute("transparentColorIndex", "0")
                metadata.setFromTree(metadata.nativeMetadataFormatName, root)
                writer.writeToSequence(IIOImage(image, null, metadata), null)
            }
            writer.endWriteSequence()
        }
        return file
    }

    private fun await(timeout: Long = 20_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeout
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        return condition()
    }

    private fun VideoPlayer.color(x: Int = 32, y: Int = 24): Int {
        var color = -1
        withFrame { color = it.toAwtImage().getRGB(x, y) and 0xffffff }
        return color
    }

    private fun photo(width: Int, height: Int, color: Int): File = temp.newFile("photo.mjpeg").also { file ->
        ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).apply { for (x in 0 until width) for (y in 0 until height) setRGB(x, y, color) }, "jpg", file)
    }

    @Test fun idleCompanionCanFollowPlaybackWithoutNetworkClients() = runBlocking {
        val video = CompanionVideo(
            resolver = { error("Idle playback initialized YouTube") },
            canvasFor = { error("Idle playback requested a canvas") },
            sourceFor = { error("Idle playback requested an audio source") },
            http = { error("Idle playback initialized HTTP") },
            canvasDir = temp.root,
        )
        video.clearIfSongChanged("current")
        video.sync(audioMs = 500, playing = true, speed = 1f)
        assertEquals(CompanionVideoState(), video.state.first())
    }

    @Test fun decodesPacesAndSeeksFrames() {
        VideoPlayer(desktopFileUri(gif().path)).use { player ->
            assertTrue("ready", await { player.ready.value })
            assertFalse(player.failed.value)
            assertEquals(64, player.width)
            assertEquals(48, player.height)
            assertEquals("first %06x".format(player.color()), 0xff0000, player.color())
            player.play()
            val seen = mutableSetOf<Int>()
            await(3_000) { seen += player.color(); seen.size >= 4 }
            assertTrue("seen $seen", seen.size >= 4)
            player.pause()
            player.seek(650)
            assertTrue("after seek %06x".format(player.color()), await { player.color() == colors[6] })
        }
    }

    @Test fun latestPausedSeekWinsDuringFramePresentation() = runBlocking {
        VideoPlayer(desktopFileUri(gif().path)).use { player ->
            assertTrue("initial frame", await { player.ready.value })
            // An unconfined observer receives the next frame on the decoder thread during publication.
            val seek = launch(Dispatchers.Unconfined) {
                player.frame.drop(1).first()
                player.pause()
                player.seek(250)
                player.seek(650)
            }
            player.play()
            withTimeout(5_000) { seek.join() }
            assertTrue("paused preview at 650 ms", await { player.color() == colors[6] })
            assertEquals(650L, player.positionMs)
        }
    }

    @Test fun loopsOnOneRunningClock() {
        VideoPlayer(desktopFileUri(gif().path), loop = true).use { player ->
            assertTrue("ready", await { player.ready.value })
            player.play()
            // a busy computer misses a frame now and then, so any pass will do
            val seen = mutableListOf<Int>()
            val wrapped = await { player.color().let { if (seen.lastOrNull() != it) seen += it }; seen.takeLast(3) == listOf(colors[9], colors[0], colors[1]) }
            assertTrue("seen ${seen.map { "%06x".format(it) }}", wrapped)
            assertTrue("clock ${player.positionMs}", player.positionMs > 1_100)
        }
    }

    // the player reports the speed with every step of the song
    @Test fun theClockKeepsTimeHoweverOftenTheSongReportsIn() {
        VideoPlayer(desktopFileUri(gif().path), loop = true).use { player ->
            player.play()
            val start = System.nanoTime()
            repeat(500) { player.play(); player.setSpeed(1f); Thread.sleep(1) }
            val elapsed = (System.nanoTime() - start) / 1_000_000
            val position = player.positionMs
            assertTrue("$position ms after $elapsed ms", position >= elapsed)
        }
    }

    @Test fun aFrameWaitsForItsTimeHoweverOftenTheSongReportsIn() = runBlocking {
        VideoPlayer(desktopFileUri(gif().path), loop = true).use { player ->
            assertTrue("ready", await { player.ready.value })
            val shown = CopyOnWriteArrayList<Long>()
            val watch = launch(Dispatchers.Unconfined) { player.frame.drop(1).collect { shown += player.positionMs } }
            player.play()
            assertTrue("frames", await { player.play(); player.setSpeed(1f); shown.size >= 5 })
            watch.cancel()
            assertTrue("$shown", shown.withIndex().all { (index, at) -> at >= (index + 1) * 100 - 5 })
        }
    }

    @Test fun aPauseHoldsBackTheFrameThatIsUpNext() {
        VideoPlayer(desktopFileUri(gif().path), loop = true).use { player ->
            assertTrue("ready", await { player.ready.value })
            player.play()
            assertTrue("plays", await { player.color() != colors[0] })
            player.pause()
            Thread.sleep(700)
            val shown = colors.indexOf(player.color())
            assertTrue("frame $shown at ${player.positionMs} ms", shown * 100 <= player.positionMs)
            player.play()
            assertTrue("goes on", await { player.color() != colors[shown] })
        }
    }

    @Test fun aPictureStaysAsItIsWhileItIsDrawn() {
        VideoPlayer(desktopFileUri(gif().path), loop = true).use { player ->
            assertTrue("ready", await { player.ready.value })
            player.play()
            repeat(3) {
                player.withFrame { picture ->
                    val before = picture.toAwtImage().getRGB(32, 24)
                    Thread.sleep(450)
                    assertEquals(before, picture.toAwtImage().getRGB(32, 24))
                }
                val held = player.color()
                assertTrue("goes on", await { player.color() != held })
            }
        }
    }

    @Test fun musicVideosArePaintedInTheirOwnSizeUpToTheScreens() {
        assertEquals(listOf(640, 854, 1280, 1920, 2560, 3840), listOf(360, 480, 720, 1080, 1440, 2160).map { paintedWidth(it, 3840) })
        assertEquals(listOf(1280, 1920, 1920, 1920), listOf(720, 1080, 2160, null).map { paintedWidth(it, 1920) })
        VideoPlayer(desktopFileUri(photo(1920, 1080, 0x808080).path), maxWidth = paintedWidth(1080, 3840)).use { player ->
            assertTrue("ready", await { player.ready.value })
            assertEquals(1920 to 1080, player.width to player.height)
        }
    }

    @Test fun everyColumnIsPainted() {
        VideoPlayer(desktopFileUri(photo(854, 480, 0xffffff).path)).use { player ->
            assertTrue("ready", await { player.ready.value })
            assertEquals(854, player.width)
            for ((x, y) in listOf(0 to 0, 846 to 240, 848 to 240, 853 to 0, 853 to 479)) assertTrue("$x $y", player.color(x, y) and 0xff > 200)
        }
    }

    @Test fun reportsSourcesWithoutVideo() {
        val wav = temp.newFile("silence.wav")
        wav.writeBytes(com.aurora.music.desktop.audio.decode.wavBytes(8_000, 1, 16, 8_000) { _, _ -> 0 })
        VideoPlayer(desktopFileUri(wav.path)).use { player ->
            assertTrue(await { player.failed.value })
        }
    }
}
