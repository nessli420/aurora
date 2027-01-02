package com.aurora.music.playback.loudness

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class ReplayGainFilesTest {
    private fun song(id: String, path: String) = Song(id, id, "Artist", "Album", "", 240, path = path)

    @Test fun theTracksOfACueSheetAreOneFileToMeasure() {
        val tracks = (1..12).map { song("album-cue-$it", "/music/album.flac") }
        val files = (tracks + song("bonus", "/music/bonus.flac")).byFile()
        assertEquals(listOf(12, 1), files.map { it.size })
        assertEquals(listOf("/music/album.flac", "/music/bonus.flac"), files.map { it.first().path })
    }
}
