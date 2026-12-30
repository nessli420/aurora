package com.aurora.music.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LaunchTurnTest {
    @Test fun theNoticeComesFirstAndNobodyLosesTheirTurn() {
        var notice = true
        var tour = true
        var star = true
        val shown = generateSequence {
            launchTurn(notice, tour, star)?.also {
                when (it) { LaunchTurn.NOTICE -> notice = false; LaunchTurn.TOUR -> tour = false; LaunchTurn.STAR -> star = false }
            }
        }.toList()
        assertEquals(listOf(LaunchTurn.NOTICE, LaunchTurn.TOUR, LaunchTurn.STAR), shown)
    }

    @Test fun anAnsweredNoticeChangesNothingForTheRest() {
        assertEquals(LaunchTurn.TOUR, launchTurn(false, tour = true, star = false))
        assertEquals(LaunchTurn.STAR, launchTurn(false, tour = false, star = true))
        assertNull(launchTurn(false, tour = false, star = false))
    }
}
