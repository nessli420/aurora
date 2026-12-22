package com.aurora.music.mix

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckClockTest {
    private class Track(startSec: Float, override val from: Double, override var started: Boolean = true) : ClockedDeck {
        override val clip = MixClip(song = Song("song", "Song", "Artist", "Album", "", 200), startSec = startSec)
        var sec = from
        var step = 0.0
        override val playingSec: Double get() = sec.also { sec += step }
    }

    private val clock = DeckClock<Track>()
    private fun look(position: Float, vararg tracks: Track): Track? {
        val leader = clock.leader(tracks.asList())
        clock.look(tracks.asList(), tracks.asList(), position)
        return leader
    }

    @Test fun theSongThatGivesTheClockIsNeverLate() {
        // the phone moves the track on right after each look
        val song = Track(0f, 0.0).apply { step = 0.02 }
        repeat(50) {
            assertSame(song, look(song.sec.toFloat(), song))
            assertEquals(0.0, clock.late(song), 0.0)
        }
    }

    @Test fun theNextSongIsTimedByTheOneThatPlays() {
        val song = Track(0f, 0.0).apply { sec = 100.0 }
        val next = Track(100f, 100.05, started = false)
        look(99.93f, song, next)
        assertEquals(100.02, clock.ahead, 1e-9)
        assertFalse("its first sample is not due yet", clock.due(next))
        song.sec = 100.04
        look(99.97f, song, next)
        assertTrue(clock.due(next))
        next.started = true
        song.sec = 100.1
        next.sec = 100.07
        assertSame(song, look(100.03f, song, next))
        assertEquals(0.03, clock.late(next), 1e-9)
        // so far apart they are not brought together any more
        next.sec = 99.8
        look(100.03f, song, next)
        assertEquals(0.0, clock.late(next), 0.0)
    }

    @Test fun afterASkipTheSongThatCanBeginFirstLeads() {
        val outgoing = Track(0f, 100.09, started = false)
        val incoming = Track(95f, 100.01, started = false)
        assertNull(look(100f, outgoing, incoming))
        assertTrue(clock.due(incoming))
        assertFalse("it would start ahead of the other one", clock.due(outgoing))
        incoming.started = true
        assertSame(incoming, look(100f, outgoing, incoming))
        assertFalse(clock.due(outgoing))
        incoming.sec = 100.08
        look(100f, outgoing, incoming)
        assertTrue(clock.due(outgoing))
        outgoing.started = true
        // what is heard already keeps its pace, the song that came later adapts
        assertSame(incoming, look(100.01f, outgoing, incoming))
        assertEquals(-0.01, clock.late(outgoing), 1e-9)
    }

    @Test fun songsLaidOverEachOtherBeginTogether() {
        val vocals = Track(0f, 0.0, started = false)
        val backing = Track(0f, 0.01, started = false)
        look(0f, vocals, backing)
        assertTrue(clock.due(vocals) && clock.due(backing))
    }

    @Test fun withoutAnExactClockTheSongsBeginAtTheirPlace() {
        val next = Track(10f, 10.0, started = false)
        for (position in listOf(9.99f, 10f)) {
            assertNull(clock.leader(emptyList()))
            clock.look(listOf(next), emptyList(), position)
            assertEquals(position == 10f, clock.due(next))
        }
    }
}
