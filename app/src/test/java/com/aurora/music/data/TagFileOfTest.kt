package com.aurora.music.data

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TagFileOfTest {
    private fun song(streamUrl: String, id: String = "12345") = Song(id, "Title", "Artist", "Album", "", 180, streamUrl = streamUrl)

    @Test fun aServersNumberNeverPicksAFileOnThePhone() {
        // id 12345 of a plex or ampache song is somebody else's row in the phone's media store
        assertEquals("content://media/external/audio/media/77", tagFileOf(song("content://media/external/audio/media/77")))
        assertNull(tagFileOf(song("https://plex.example/library/parts/12345/file.flac")))
        assertNull(tagFileOf(song("")))
    }

    @Test fun songsOnACardCanBeEditedToo() {
        assertEquals("content://media/1a2b-3c4d/audio/media/9", tagFileOf(song("content://media/1a2b-3c4d/audio/media/9")))
    }

    @Test fun typesWhoseTagsCanNotBeWrittenHaveNoFile() {
        val address = "content://media/external/audio/media/77"
        for (type in listOf("ape", "WV", "tta")) assertNull(type, tagFileOf(song(address).copy(suffix = type)))
        for (type in listOf("aiff", "flac")) assertEquals(address, tagFileOf(song(address).copy(suffix = type)))
    }

    @Test fun songsAndroidGivesNoWriteAccessToHaveNoFile() {
        assertNull(tagFileOf(song("content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2Fa.mp3")))
        assertNull(tagFileOf(song("content://media/external/file/42")))
        assertNull(tagFileOf(song(CueClip("content://media/external/audio/media/77", 0, 5_000).url)))
        assertNull(tagFileOf(song("file:///storage/emulated/0/Music/a.mp3")))
    }
}
