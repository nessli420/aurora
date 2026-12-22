package com.aurora.music.data

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrobbleTrackerTest {
    private val playing = mutableListOf<String>()
    private val scrobbled = mutableListOf<Pair<String, Long>>()
    private val tracker = ScrobbleTracker({ playing += it.id }, { song, startedAt -> scrobbled += song.id to startedAt })
    private var now = 1_000L

    private fun song(id: String) = Song(id, id, "Artist", "Album", "", 200)

    private fun sample(id: String?, isPlaying: Boolean = true, allowed: Boolean = true, newPlay: Boolean = false) =
        tracker.track(id?.let(::song), isPlaying, allowed, now, 1_700_000_000_000 + now, newPlay)

    private fun listen(id: String, seconds: Int, allowed: Boolean = true) {
        sample(id, allowed = allowed)
        repeat(seconds) { now += 1_000; sample(id, allowed = allowed) }
    }

    @Test fun aSongCountsOnceHalfAMinuteOfItWasHeard() {
        listen("a", 29)
        assertEquals(listOf("a"), playing)
        assertTrue(scrobbled.isEmpty())
        listen("a", 60)
        assertEquals(listOf("a" to 1_700_000_001_000), scrobbled)
        assertEquals(listOf("a"), playing)
    }

    @Test fun theLastSecondsBeforeTheNextSongStillCount() {
        listen("a", 29)
        now += 1_000
        sample("b")
        assertEquals(listOf("a"), scrobbled.map { it.first })
        assertEquals(listOf("a", "b"), playing)
    }

    @Test fun pausesAndGapsAreNotListening() {
        listen("a", 20)
        sample("a", isPlaying = false)
        now += 600_000
        listen("a", 7)
        // a phone that slept can't tell what was heard meanwhile
        now += 60_000
        sample("a")
        assertTrue(scrobbled.isEmpty())
        listen("a", 2)
        assertEquals(listOf("a"), scrobbled.map { it.first })
    }

    @Test fun aSongOnRepeatIsHeardAgain() {
        listen("a", 40)
        sample("a", newPlay = true)
        assertEquals(1, scrobbled.size)
        listen("a", 40)
        assertEquals(listOf("a", "a"), scrobbled.map { it.first })
        assertTrue(scrobbled[1].second > scrobbled[0].second)
        assertEquals(listOf("a", "a"), playing)
    }

    @Test fun aPrivateSessionSendsNothing() {
        listen("a", 60, allowed = false)
        assertTrue(playing.isEmpty() && scrobbled.isEmpty())
        // turned off again half way, only what follows counts
        listen("a", 20)
        assertEquals(listOf("a"), playing)
        assertTrue(scrobbled.isEmpty())
        listen("a", 60, allowed = false)
        assertTrue(scrobbled.isEmpty())
    }

    @Test fun stationsEpisodesMixesAndSongsOfOtherDevicesAreLeftOut() {
        listOf("", "radio:1", "podcast:1", "aurora-mix:1", "aurora-renderer:1").forEach { listen(it, 40) }
        sample(null)
        assertTrue(playing.isEmpty() && scrobbled.isEmpty())
    }
}
