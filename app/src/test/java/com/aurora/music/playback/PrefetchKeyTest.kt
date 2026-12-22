package com.aurora.music.playback

import com.aurora.music.data.MatchChoice
import com.aurora.music.data.TrackChoices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrefetchKeyTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun aStreamFoundAheadIsForgottenWithAnotherPick() {
        val choices = TrackChoices(temp.root) { _, _ -> }
        val uri = "aurora-yt://song?q=Somebody%20Song&dur=200"
        val key = checkNotNull(TrackChoices.matchKey(uri))
        fun current() = prefetchKey("song", uri, choices)
        val found = current()
        assertEquals("nothing changed", found, current())
        choices.setMatch(key, MatchChoice(videoId = "right"))
        val picked = current()
        assertNotEquals(found, picked)
        assertNotEquals("a different song", picked, prefetchKey("other", uri, choices))
        choices.setMatch(key, null)
        assertEquals("back to the match Aurora found", found, current())
    }

    @Test fun aPlainVideoHasNoMatchToPick() {
        val uri = "aurora-yt://video/abc"
        assertEquals(prefetchKey("abc", uri, null), prefetchKey("abc", uri, TrackChoices(temp.root) { _, _ -> }))
    }
}
