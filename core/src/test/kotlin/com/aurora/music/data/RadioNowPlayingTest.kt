package com.aurora.music.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RadioNowPlayingTest {
    @Test fun splitsArtistAndTitleOnTheFirstDash() {
        assertEquals(RadioNowPlaying("Another Track (Live)", "Second Artist"), RadioNowPlaying.parse("Second Artist - Another Track (Live)"))
        assertEquals(RadioNowPlaying("Song - Radio Edit", "Band"), RadioNowPlaying.parse("Band - Song - Radio Edit"))
        assertEquals(RadioNowPlaying("Título", "Artista"), RadioNowPlaying.parse("  'Artista – Título'  "))
    }

    @Test fun keepsAWholeTitleWithoutASeparator() {
        assertEquals(RadioNowPlaying("Morning Show with Sam"), RadioNowPlaying.parse("Morning Show with Sam"))
        assertEquals(RadioNowPlaying("Jay-Z"), RadioNowPlaying.parse("Jay-Z"))
        assertEquals(RadioNowPlaying("- Untitled"), RadioNowPlaying.parse("- Untitled"))
    }

    @Test fun separateTagsWin() {
        assertEquals(RadioNowPlaying("Blue - Remix", "Artist"), RadioNowPlaying.parse("Blue - Remix", "Artist"))
    }

    @Test fun nothingWorthShowingGoesBackToTheStation() {
        assertNull(RadioNowPlaying.parse(null))
        assertNull(RadioNowPlaying.parse("   "))
        assertNull(RadioNowPlaying.parse(" - "))
        assertNull(RadioNowPlaying.parse("Aurora Test Radio", station = "aurora test radio"))
        assertNull(RadioNowPlaying.parse("\u0000\u0000"))
    }

    @Test fun searchQueryNamesArtistThenTitle() {
        assertEquals("Band Song", RadioNowPlaying("Song", "Band").query)
        assertEquals("Song", RadioNowPlaying("Song").query)
    }
}
