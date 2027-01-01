package com.aurora.music.data

import com.aurora.music.playback.sacd.SacdDisc
import com.aurora.music.playback.sacd.SacdTrack
import org.junit.Assert.*
import org.junit.Test

class SacdSongsTest {
    @Test fun aLinkNamesTheImageAndItsTrack() {
        val link = SacdLink("file:///music/A%20disc%231.iso", 12)
        assertEquals("file:///music/A%20disc%231.iso#sacd=12", link.url)
        assertEquals(link, SacdLink.of(link.url))
        for (other in listOf("file:///music/a.iso", "file:///a.iso#sacd=", "file:///a.iso#sacd=1x", "file:///a.flac#t=1", "")) assertNull(SacdLink.of(other))
    }

    @Test fun partsOfAFileLeadBackToIt() {
        val cue = CueClip("file:///music/album.flac", 1_000, 2_000).url
        assertEquals("file:///music/album.flac", wholeFile(cue))
        assertEquals("file:///music/album.iso", wholeFile("file:///music/album.iso#sacd=3"))
        assertEquals("file:///music/album.iso", wholeFile("file:///music/album.iso"))
        assertTrue(isPartOfFile(cue) && isPartOfFile("file:///music/album.iso#sacd=3"))
        assertFalse(isPartOfFile("file:///music/album.iso"))
    }

    @Test fun aDiscIsAnAlbumOfItsTracks() {
        fun disc(album: String) = SacdDisc(album, "The band", 2048, 0, 600, 9000, 0,
            listOf(SacdTrack(1, "One", "", 600, 100, 0, 75 * 60), SacdTrack(2, "Two", "Guest", 700, 100, 4500, 76)))
        val songs = disc("Live").songs("disc", "file.iso") { "url$it" }
        assertEquals(listOf("disc-1", "disc-2"), songs.map { it.id })
        assertEquals(listOf("One", "Two"), songs.map { it.title })
        assertEquals(listOf("Unknown Artist", "Guest"), songs.map { it.artist })
        assertEquals(listOf(60, 2), songs.map { it.durationSec })
        assertEquals(listOf("url1", "url2"), songs.map { it.streamUrl })
        assertTrue(songs.all { it.album == "Live" && it.albumId == "disc" && it.suffix == "iso" && it.sampleRateHz == 2_822_400 && it.bitDepth == 1 })
        assertEquals("My disc", disc("").songs("disc", "My disc.iso") { "" }.first().album)
    }
}
