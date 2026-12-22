package com.aurora.music.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoplayTriesTest {
    private val tries = AutoplayTries()

    // a player asks whether it may on every tick
    private fun ask(song: String, nowMs: Long, ended: Boolean = false, finds: Boolean = false): Boolean {
        if (!tries.due(song, ended, nowMs)) return false
        tries.begin(song, ended)
        if (!finds) tries.foundNothing(nowMs)
        return true
    }

    @Test fun aSongWithoutPicksIsAskedForLessAndLessOften() {
        val asked = (0L..600_000L step 250).filter { ask("last", it) }
        assertEquals(listOf(0L, 30_000L, 90_000L, 210_000L, 450_000L), asked)
    }

    @Test fun theEndOfTheSongIsOneMoreChance() {
        assertTrue(ask("last", 0))
        assertFalse(ask("last", 20_000))
        assertTrue(ask("last", 21_000, ended = true))
        assertFalse(ask("last", 21_250, ended = true))
        assertFalse(ask("last", 40_000, ended = true))
    }

    @Test fun songsThatWereFoundAreNotAskedForAgain() {
        assertTrue(ask("last", 0, finds = true))
        assertFalse(ask("last", 3_600_000))
        assertFalse(ask("last", 3_600_000, ended = true))
        assertTrue(ask("next", 3_600_000, finds = true))
        tries.reset()
        assertTrue(ask("next", 3_600_000, finds = true))
    }

    @Test fun nothingIsAskedTwiceAtATime() {
        tries.begin("last", ended = false)
        assertFalse(tries.due("last", ended = false, nowMs = 60_000))
        assertFalse(tries.due("last", ended = true, nowMs = 60_000))
    }
}
