package com.aurora.music.data

import org.junit.Test

class RecordingTitleTest {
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
