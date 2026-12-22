package com.aurora.music.util

import org.junit.Assert.assertEquals
import org.junit.Test

class LetterIndexTest {
    private val playlists = listOf("Liked songs", "Bach", "lounge", " Lullabies", "Zen")

    @Test fun likedSongsOnTopAreNotPartOfTheAlphabet() {
        assertEquals(2, letterIndex(playlists, 'L', fixed = 1))
        // a letter without a playlist goes on to the next one
        assertEquals(1, letterIndex(playlists, 'A', fixed = 1))
        assertEquals(2, letterIndex(playlists, 'C', fixed = 1))
        assertEquals(4, letterIndex(playlists, 'M', fixed = 1))
        assertEquals(null, letterIndex(listOf("Liked songs"), 'L', fixed = 1))
    }

    @Test fun otherListsAreSearchedFromTheTop() {
        assertEquals(0, letterIndex(listOf("Liked songs", "Lounge"), 'L'))
        assertEquals(null, letterIndex(listOf("Bach"), 'C'))
        assertEquals(null, letterIndex(emptyList(), 'A'))
        assertEquals(0, letterIndex(listOf("1999", "Bach"), '#'))
        assertEquals(null, letterIndex(listOf("Bach"), '#'))
    }
}
