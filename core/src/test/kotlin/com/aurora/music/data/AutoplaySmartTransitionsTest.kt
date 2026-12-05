package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoplaySmartTransitionsTest {
    private fun track(id: String, artist: String = id) = Song(id, id, artist, "", "", 180)

    @Test fun eachPickFollowsTheSecondSongInItsPair() {
        val upcoming = (1..7).map { track("Track $it") }
        assertEquals(listOf(upcoming[1], upcoming[3], upcoming[5]), Autoplay.smartPredecessors(upcoming))
    }

    @Test fun capsPredecessorsAtThirtyAndHandlesAnEmptyQueue() {
        val upcoming = (1..100).map { track("Track $it") }
        assertEquals((2..60 step 2).map { upcoming[it - 1] }, Autoplay.smartPredecessors(upcoming))
        assertEquals(emptyList<Song>(), Autoplay.smartPredecessors(emptyList()))
    }

    @Test fun artistSpacingUsesEachSlotsQueuedSongInsteadOfThePreviousPick() = runBlocking {
        val playing = track("Playing")
        val upcoming = (1..4).map { track("Queued $it", if (it % 2 == 0) "North" else "South") }
        val radio = listOf(track("First", "North"), track("Second", "West"), track("Third", "West"))

        val picks = Autoplay.next(listOf(playing), listOf(playing) + upcoming, radio = { radio }, limit = 2,
            transitionsFrom = Autoplay.smartPredecessors(upcoming))

        // Both recommendations follow North in the real queue, with two user tracks between them.
        assertEquals(listOf(radio[1], radio[2]), picks)
    }
}
