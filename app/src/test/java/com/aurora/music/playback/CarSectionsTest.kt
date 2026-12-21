package com.aurora.music.playback

import com.aurora.music.playback.CarSection.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarSectionsTest {
    private val music = CarSections.all(spokenOnly = false, audiobooks = true)

    @Test fun whatDoesNotFitAsATabIsInTheMoreFolder() {
        assertEquals(listOf(LIKED, PLAYLISTS, ALBUMS, MORE), CarSections.tabs(music, 4))
        assertEquals(listOf(ARTISTS, DOWNLOADS, AUDIOBOOKS, PODCASTS, RADIO), CarSections.more(music, 4))
        for (limit in 1..music.size) {
            val tabs = CarSections.tabs(music, limit)
            assertTrue("$limit tabs", tabs.size <= limit)
            assertEquals("nothing is lost with $limit tabs", music, tabs - MORE + CarSections.more(music, limit))
        }
    }

    @Test fun aClientWithRoomForEverythingGetsNoMoreFolder() {
        for (limit in listOf(0, music.size, music.size + 1)) {
            assertEquals(music, CarSections.tabs(music, limit))
            assertEquals(emptyList<CarSection>(), CarSections.more(music, limit))
        }
    }

    @Test fun aServerWithOnlyBooksAndShowsLeadsWithThem() {
        val spoken = CarSections.all(spokenOnly = true, audiobooks = true)
        assertEquals(listOf(AUDIOBOOKS, PODCASTS, DOWNLOADS, MORE), CarSections.tabs(spoken, 4))
        assertTrue("it has no albums or artists", ALBUMS !in spoken && ARTISTS !in spoken)
        assertTrue("a library without books doesn't offer them", AUDIOBOOKS !in CarSections.all(spokenOnly = false, audiobooks = false))
    }

    @Test fun theLimitTravelsInTheIds() {
        assertEquals("root", CarSections.rootId(0))
        assertEquals(0, CarSections.rootLimit("root"))
        assertEquals(4, CarSections.rootLimit(CarSections.rootId(4)))
        assertEquals(6, CarSections.moreLimit(CarSections.moreId(6)))
        assertNull(CarSections.rootLimit(CarSections.moreId(4)))
        for (id in listOf("root_", "root_0", "root_-1", "root_x", "roots", "cat_liked", "")) assertNull(id, CarSections.rootLimit(id))
        assertEquals(PODCASTS, CarSection.of("cat_podcasts"))
        assertNull(CarSection.of("alb_1"))
    }
}
