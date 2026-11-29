package com.aurora.music.data

import com.aurora.music.foryou.MIX_KIND
import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QueueOriginTest {
    private fun song(id: String) = Song(id, "Song", "Artist", "", "", 150)

    @Test fun findUsesTheCollectionThatMadeTheQueueAndKeepsNamespacedIds() {
        assertEquals("playlist" to "2:library/one", QueueOrigin.collection("playlist:2:library/one"))
        assertEquals("folder" to "", QueueOrigin.collection("folder:"))
        assertNull(QueueOrigin.collection(null))
        assertNull(QueueOrigin.collection("playlist:"))
        assertNull(QueueOrigin.collection("invalid"))
    }

    @Test fun findLocatesTheSameOccurrenceInCollectionOrder() {
        val a = song("1:same")
        val b = song("2:same")
        val queue = listOf(a, b, a)
        val focus = SongFocus.fromQueue(a, queue, 2)
        assertEquals(3, focus.indexIn(listOf(b, a, b, a)))
        assertEquals(-1, focus.indexIn(listOf(b, a)))
        assertEquals(-1, focus.indexIn(listOf(b, b)))
    }
    @Test fun onlyThePageThatStartedTheQueueMatches() {
        val playing = QueueOrigin.of("playlist", "1:evening")
        assertEquals(playing, QueueOrigin.of("playlist", "1:evening"))
        assertNotEquals(playing, QueueOrigin.of("album", "1:evening"))
        assertNotEquals(playing, QueueOrigin.of("playlist", "2:evening"))
    }

    @Test fun aMixQueueKeepsItsOriginOnTheNextEdition() {
        val today = QueueOrigin.of(MIX_KIND, "daily-1@20410")
        assertEquals(QueueOrigin.of(MIX_KIND, "time-evening@20410"), QueueOrigin.followed(today, "daily-1@20410", "time-evening@20410"))
        assertEquals(today, QueueOrigin.followed(today, "daily-2@20410", "daily-2@20411"))
        assertEquals("playlist:p", QueueOrigin.followed("playlist:p", "daily-1@20410", "daily-1@20411"))
        assertNull(QueueOrigin.followed(null, "daily-1@20410", "daily-1@20411"))
    }
}
