package com.aurora.music.playback.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReceiverQueueTest {
    @Test fun theNextSongFollowsTheRepeatMode() {
        assertEquals(1, followingIndex(0, 3, repeatMode = 0))
        assertNull(followingIndex(2, 3, repeatMode = 0))
        assertEquals(2, followingIndex(2, 3, repeatMode = 1))
        assertEquals(0, followingIndex(2, 3, repeatMode = 2))
        assertEquals(0, followingIndex(0, 1, repeatMode = 2))
        assertNull(followingIndex(0, 0, repeatMode = 2))
    }

    @Test fun aQueueThatIsTooLongIsCutAroundTheSongThatStarts() {
        assertEquals(0..99, queueWindow(100, 40, 100))
        assertEquals(0..2, queueWindow(3, 2, 100))
        assertEquals(40..139, queueWindow(300, 40, 100))
        assertEquals("the end of the queue still fills it", 200..299, queueWindow(300, 290, 100))
        assertEquals(0..99, queueWindow(300, -1, 100))
        assertEquals(0, queueWindow(0, 0, 100).count())
    }

    @Test fun songsOnTheirWayKeepTheirPlaceInTheReceiversQueue() {
        val local = listOf("a", "new1", "new2", "b", "c", "new3")
        val waiting = setOf("new1", "new2", "new3")
        assertEquals(local, withWaiting(listOf("a", "b", "c"), local, waiting))
        assertEquals("the receiver's own order wins", listOf("c", "new3", "b", "a", "new1", "new2"),
            withWaiting(listOf("c", "b", "a"), local, waiting))
        assertEquals("one that has just arrived doesn't jump to the end", local,
            withWaiting(listOf("a", "b", "c", "new1"), local, waiting))
        assertEquals("the song before it was removed over there", listOf("new1", "new2", "b", "c", "new3"),
            withWaiting(listOf("b", "c"), local, waiting))
        assertEquals(listOf("b", "a"), withWaiting(listOf("b", "a"), local, emptySet()))
    }
}
