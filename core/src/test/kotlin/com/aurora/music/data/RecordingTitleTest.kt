package com.aurora.music.data

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingTitleTest {
    private fun song(title: String) = Song(title, title, "David Bowie", "", "", 200)

    @Test fun aRemasterIsTheSameRecordingAndALiveTakeIsNot() {
        for (title in listOf("Heroes - 2017 Remaster", "Heroes - Remastered 2011", "Heroes (Remastered)", "Heroes [2009 Digital Remaster]", "Heroes \u2013 Remastered Version")) {
            assertEquals(title, "Heroes", recordingTitle(title))
            assertTrue(title, recordingMatches(song("Heroes"), song(title)))
        }
        for (title in listOf("Heroes - Live", "Heroes (Remix)", "Heroes - Live Remaster Session", "Remastered", "(Remastered)")) {
            assertEquals(title, title, recordingTitle(title))
            assertFalse(title, recordingMatches(song("Heroes"), song(title)))
        }
    }

    // a tag can hold any amount of text, and playback waits for these
    @Test(timeout = 10_000) fun aVeryLongTitleTakesNoLongerThanAnyOther() {
        for (long in listOf(" ".repeat(300_000) + "feat", "( ft. ".repeat(60_000), " - remaster".repeat(40_000), "(live ".repeat(60_000))) {
            recordingTitle(long)
            plainTitle(long)
            PlaylistMatcher.stripTags(long)
            GeniusMeanings.coreTitle(long)
        }
    }
}
