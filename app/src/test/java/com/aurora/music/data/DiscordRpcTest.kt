package com.aurora.music.data

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordRpcTest {
    @Test fun onlyPublicCdnCoversAreSentAsUrls() {
        assertTrue(isPublicArt("https://i.scdn.co/image/ab67616d0000b273"))
        assertTrue(isPublicArt("https://lh3.googleusercontent.com/abc=w544-h544"))
        assertTrue(isPublicArt("https://i1.sndcdn.com/artworks-abc-t500x500.jpg"))
        assertFalse(isPublicArt("https://jellyfin.example.com/Items/1/Images/Primary?api_key=secret"))
        assertFalse(isPublicArt("https://music.example.com/rest/getCoverArt?id=1&u=mara&t=abc&s=salt"))
        assertFalse(isPublicArt("https://plex.example.com/library/metadata/1/thumb?X-Plex-Token=secret"))
        assertFalse(isPublicArt("http://i.scdn.co/image/x"))
        assertFalse(isPublicArt("https://i.scdn.co.evil.com/x"))
        assertFalse(isPublicArt("https://evil.com/?h=i.scdn.co"))
        assertFalse(isPublicArt("https://user:pass@i.scdn.co/image/x"))
        assertFalse(isPublicArt("content://media/external/audio/albumart/1"))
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
}
