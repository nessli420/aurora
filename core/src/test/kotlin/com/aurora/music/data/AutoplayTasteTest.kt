package com.aurora.music.data

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoplayTasteTest {
    private val now = 1_800_000_000_000L
    private val dayMs = 86_400_000L
    private val heard = Song("local:1", "Afterglow", "Slow Room", "", "", 240)
    private val discovery = heard.copy(id = "other", artist = "Clouds", title = "New Shape")

    private fun event(song: Song, daysAgo: Int = 0, listened: Long? = 210_000, ending: PlayEnding? = null) =
        PlayEvent(song.id, song.title, song.artist, "", "", "", "", song.durationSec,
            now - daysAgo * dayMs, listenedMs = listened, ending = ending)

    @Test fun recentRecordingCoolsDownAcrossSourcesAndRemastersThenRecovers() {
        val copy = heard.copy(id = "sp:2", artist = "SLOW ROOM", title = "Afterglow (2020 Remaster)")
        val recent = AutoplayTaste(listOf(event(heard)), setOf(copy.id), now)
        val old = AutoplayTaste(listOf(event(heard, daysAgo = 20)), setOf(copy.id), now)
        assertTrue(recent.score(copy) < recent.score(discovery))
        assertTrue(old.score(copy) > recent.score(copy))
    }

    @Test fun unheardSongByAnEnjoyedArtistGetsASmallNudge() {
        val taste = AutoplayTaste(listOf(event(heard)), emptySet(), now)
        val neighbor = heard.copy(id = "local:3", title = "Silver")
        assertTrue(taste.score(neighbor) > taste.score(discovery))
        assertTrue(taste.score(neighbor) > taste.score(heard))
    }

    @Test fun explicitSkipsDiscourageOnlyThatRecordingAndAccumulate() {
        val skip = event(heard, listened = 4_000, ending = PlayEnding.SKIPPED)
        val once = AutoplayTaste(listOf(skip), emptySet(), now)
        val twice = AutoplayTaste(listOf(skip, skip.copy(timestamp = now - dayMs)), emptySet(), now)
        val neighbor = heard.copy(id = "local:3", title = "Silver")
        assertTrue(once.score(heard) < once.score(discovery))
        assertTrue(twice.score(heard) < once.score(heard))
        assertEquals(twice.score(discovery), twice.score(neighbor), 0.0)
    }

    @Test fun aBriefPlayWithNoEndingProvidesNoFeedback() {
        val taste = AutoplayTaste(listOf(event(heard, listened = 3_000)), emptySet(), now)
        assertEquals(taste.score(discovery), taste.score(heard), 0.0)
    }

    @Test fun explicitlyLikedCandidatesWinATie() {
        val taste = AutoplayTaste(emptyList(), setOf(heard.id), now)
        assertTrue(taste.score(heard) > taste.score(discovery))
    }

    @Test fun enoughHistoryGivesANewArtistAnEdgeOverEvenALikedFamiliarTrack() {
        val familiar = listOf(event(heard, daysAgo = 15), event(heard, daysAgo = 18))
        val taste = AutoplayTaste(familiar, setOf(heard.id), now)
        assertTrue(taste.score(discovery) > taste.score(heard))
        assertEquals(0.0, AutoplayTaste(emptyList(), emptySet(), now).score(discovery), 0.0)
    }

    @Test fun missingArtistInfoDoesNotLinkUnrelatedRecordingsWithTheSameTitle() {
        val unlabeled = heard.copy(artist = "Unknown Artist")
        val taste = AutoplayTaste(listOf(event(unlabeled)), emptySet(), now)
        val other = unlabeled.copy(id = "different-track")
        assertTrue(taste.score(unlabeled) < taste.score(other))
        assertEquals(taste.score(discovery), taste.score(other), 0.0)
    }
}
