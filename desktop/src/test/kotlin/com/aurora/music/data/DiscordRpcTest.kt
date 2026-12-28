package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class DiscordRpcTest {
    private fun png(width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until width) for (y in 0 until height) image.setRGB(x, y, if (x < width / 2) 0xff2e7e else 0x2e7eff)
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    @Test fun artworkIsCroppedToASquareJpeg() = runBlocking {
        val jpeg = loadDiscordArtwork({ png(1280, 720) }, "https://example.com/wide.png")
        assertNotNull(jpeg)
        val decoded = ImageIO.read(jpeg!!.inputStream())
        assertEquals(512, decoded.width)
        assertEquals(512, decoded.height)
        assertEquals(0xff, (decoded.getRGB(5, 256) shr 16) and 0xff)
        assertEquals(0xff, decoded.getRGB(506, 256) and 0xff)
    }

    @Test fun unreadableArtworkIsSkipped() = runBlocking {
        assertNull(loadDiscordArtwork({ byteArrayOf(1, 2, 3) }, "x"))
        assertNull(loadDiscordArtwork({ null }, "x"))
    }

    @Test fun onlyPublicCdnCoversAreSentAsUrls() {
        assertTrue(isPublicArt("https://i.scdn.co/image/ab67616d0000b273"))
        assertTrue(isPublicArt("https://lh3.googleusercontent.com/abc=w544-h544"))
        assertTrue(isPublicArt("https://i1.sndcdn.com/artworks-abc-t500x500.jpg"))
        assertFalse(isPublicArt("https://jellyfin.example.com/Items/1/Images/Primary?api_key=secret"))
        assertFalse(isPublicArt("https://music.example.com/rest/getCoverArt?id=1&u=mara&t=abc&s=salt"))
        assertFalse(isPublicArt("http://i.scdn.co/image/x"))
        assertFalse(isPublicArt("https://i.scdn.co.evil.com/x"))
        assertFalse(isPublicArt("https://evil.com/?h=i.scdn.co"))
        assertFalse(isPublicArt("file:///C:/music/cover.jpg"))
    }

    @Test fun activityShowsTheTrackAndItsTimeline() {
        val song = Song("s", "Midnight Drive", "Aurora", "Afterglow", "", 238)
        val activity = discordActivity(song, showAlbum = true, activityName = "aurora", positionSec = 102f, now = 1_000_000L)
        assertEquals("Aurora", activity["name"].asString)
        assertEquals("Midnight Drive", activity["details"].asString)
        assertEquals("Aurora · Afterglow", activity["state"].asString)
        assertEquals(1_000_000L - 102_000L, activity["timestamps"].asJsonObject["start"].asLong)
        assertEquals(1_000_000L - 102_000L + 238_000L, activity["timestamps"].asJsonObject["end"].asLong)
        val byArtist = discordActivity(song, showAlbum = false, activityName = "artist", positionSec = 0f)
        assertEquals("Aurora", byArtist["name"].asString)
        assertEquals("Midnight Drive", byArtist["details"].asString)
    }

    // discord refuses the whole activity over a label longer than 32 bytes
    @Test fun theButtonFitsDiscord() {
        val button = getAuroraButton().single().asJsonObject
        assertTrue(button["label"].asString.toByteArray().size in 1..32)
        assertEquals("https://auroraplayer.lol", button["url"].asString)
    }

    @Test fun theTimelineFollowsThePlaybackSpeed() {
        val book = Song("s", "Chapter 1", "Author", "Book", "", 3_600)
        fun timeline(positionSec: Float, now: Long, speed: Float) = discordActivity(book, true, "aurora", positionSec, now, speed)["timestamps"]
            .asJsonObject.let { listOf(it["start"].asLong, it["end"].asLong) }
        assertEquals(listOf(8_200_000L, 11_800_000L), timeline(1_800f, 10_000_000L, 1f))
        // the half hour that is left takes twenty minutes, and the bar stands still in the middle
        assertEquals(listOf(8_800_000L, 11_200_000L), timeline(1_800f, 10_000_000L, 1.5f))
        assertEquals(listOf(8_800_000L, 11_200_000L), timeline(1_890f, 10_060_000L, 1.5f))
    }

    @Test fun textsOfASingleCharacterAreLongEnoughForDiscord() {
        for (name in listOf("aurora", "artist", "song")) for (showAlbum in listOf(true, false)) {
            val activity = discordActivity(Song("s", "?", "X", "÷", "", 100), showAlbum, name, positionSec = 0f)
            for (field in listOf("name", "details", "state")) assertTrue("$field of $name", activity[field].asString.length in 2..128)
            assertTrue(activity["details"].asString.startsWith("?"))
            assertTrue(activity["state"].asString.startsWith("X"))
        }
        assertNull(discordCoverText("÷"))
        assertNull(discordCoverText(" "))
        assertEquals("Afterglow", discordCoverText("Afterglow"))
    }
}
