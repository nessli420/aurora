package com.aurora.music.data.cache

import com.aurora.music.playback.StreamFailover
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamFileTest {
    private fun youtube(lookup: Int, format: Int, length: Int?, encoded: Long = 1_700_000_000_000_000) =
        "https://rr$lookup---sn-4g5e6nz7.googlevideo.com/videoplayback?expire=$lookup&ei=e$lookup&id=o-A$lookup&itag=$format" +
            length?.let { "&clen=$it" }.orEmpty() + "&dur=180.021&lmt=$encoded&sig=s$lookup"

    @Test fun everyLookupOfASongNamesTheSameFile() {
        assertEquals(StreamFile.of(youtube(1, 251, 3_000_000)), StreamFile.of(youtube(2, 251, 3_000_000)))
        assertEquals("a video with sound comes without a length", StreamFile.of(youtube(1, 18, null)), StreamFile.of(youtube(2, 18, null)))
        assertEquals("audius serves a file from many hosts", StreamFile.of("https://one.example/tracks/cidstream/Qm1?signature=a"), StreamFile.of("https://two.example/tracks/cidstream/Qm1?signature=b"))
        assertEquals(StreamFile.of("https://music.example/rest/stream.view?id=1&s=a"), StreamFile.of("https://music.example/rest/stream.view?id=1&s=b"))
    }

    @Test fun anotherFormatOrVideoIsAnotherFile() {
        val file = StreamFile.of(youtube(1, 251, 3_000_000))
        for (other in listOf(youtube(1, 140, 3_000_000), youtube(1, 251, 3_000_001), youtube(1, 18, null), "https://cf-media.sndcdn.com/a.128.mp3?Policy=x"))
            assertNotEquals(other, file, StreamFile.of(other))
        assertNotEquals(StreamFile.of(youtube(1, 18, null)), StreamFile.of(youtube(1, 18, null, encoded = 1_600_000_000_000_000)))
        assertNotEquals(StreamFile.of("https://cf-media.sndcdn.com/a.128.mp3"), StreamFile.of("https://cf-media.sndcdn.com/b.128.mp3"))
    }

    @Test fun whatTheLinkDoesNotTellStaysOpen() {
        assertNull(StreamFile.of("https://rr1---sn-4g5e6nz7.googlevideo.com/videoplayback?expire=1&itag=18"))
        assertNull(StreamFile.of("https://rr1---sn-4g5e6nz7.googlevideo.com/videoplayback?expire=1"))
        assertNull(StreamFile.of("aurora-yt://song?title=x"))
    }

    @Test fun aCachedPartPicksItsOwnFileAmongTheStreamsOfTheSong() {
        val streams = StreamFailover()
        val (opus, aac) = youtube(2, 251, 3_000_000) to youtube(2, 140, 3_300_000)
        val url = streams.offer(listOf(opus, aac))
        val cached = StreamFile.of(youtube(1, 140, 3_300_000))
        assertTrue(streams.prefer(url) { StreamFile.of(it) == cached })
        assertEquals(aac, streams.open(url, { true }, resumed = true) { it })
        assertFalse(streams.prefer(url) { StreamFile.of(it) == StreamFile.of(youtube(1, 140, 2_000_000)) })
    }
}
