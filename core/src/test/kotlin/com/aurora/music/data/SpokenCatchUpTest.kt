package com.aurora.music.data

import com.aurora.music.model.SpokenPart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SpokenCatchUpTest {
    @get:Rule val folder = TemporaryFolder()
    private val part = SpokenPart("book", 60_000, 60_000, resumeMs = 70_000, resumeUpdatedAtMs = 100, totalDurationMs = 7_200_000)
    private val points by lazy { ResumePoints(folder.root).apply { recordSpoken(part, 12_000, now = 1_000) } }
    private val jumps = mutableListOf<Long>()
    // two hours in, heard on another device after this one stopped
    private var server: suspend () -> SpokenPart? = { delay(300); part.copy(resumeMs = 3_600_000, resumeUpdatedAtMs = 2_000) }

    private fun TestScope.catchUp() = SpokenCatchUp(this, points) { _, _ -> server() }
    private fun SpokenCatchUp.ask() = ask("song", part, 12_000) { jumps += it }

    @Test fun aBookHeardFurtherOnAnotherDeviceGoesOnThere() = runTest {
        val catchUp = catchUp()
        catchUp.ask()
        runCurrent()
        assertTrue("its place isn't told the server meanwhile", catchUp.asking)
        // what played since the question doesn't make this the newest place
        points.recordSpoken(part, 15_000, now = 5_000)
        advanceUntilIdle()
        assertEquals(listOf(3_600_000L), jumps)
        assertFalse(catchUp.asking)
    }

    @Test fun aPlaceTheListenerPickedMeanwhileCounts() = runTest {
        val catchUp = catchUp()
        catchUp.ask()
        runCurrent()
        catchUp.moved(playing = true)
        assertFalse(catchUp.asking)
        advanceUntilIdle()
        assertTrue(jumps.isEmpty())
    }

    @Test fun aServerThatCannotAnswerIsAskedAgainWithTheNextPlay() = runTest {
        val answers = listOf<suspend () -> SpokenPart?>({ throw IOException("offline") }, { null }, { delay(60_000); part })
        for (failing in answers) {
            val catchUp = catchUp()
            server = failing
            catchUp.moved(playing = false, nowMs = 100_000)
            catchUp.ask()
            runCurrent()
            testScheduler.advanceTimeBy(5_001)
            assertFalse("music doesn't stay unreported for long", catchUp.asking)
            assertTrue(catchUp.goesOn(playing = true, nowMs = 101_000))
        }
        assertTrue(jumps.isEmpty())
    }

    @Test fun onlyALongPauseIsWorthAskingAgain() = runTest {
        val catchUp = catchUp()
        assertFalse(catchUp.goesOn(playing = true, nowMs = 0))
        assertFalse(catchUp.goesOn(playing = false, nowMs = 10_000))
        assertFalse(catchUp.goesOn(playing = false, nowMs = 30_000))
        assertFalse("half a minute", catchUp.goesOn(playing = true, nowMs = 40_000))
        catchUp.goesOn(playing = false, nowMs = 100_000)
        // still paused, told every second
        catchUp.goesOn(playing = false, nowMs = 150_000)
        assertTrue(catchUp.goesOn(playing = true, nowMs = 160_000))
        assertFalse("only once", catchUp.goesOn(playing = true, nowMs = 161_000))
        catchUp.goesOn(playing = false, nowMs = 200_000)
        // another chapter picked while paused is where to go on
        catchUp.moved(playing = false, nowMs = 900_000)
        assertFalse(catchUp.goesOn(playing = true, nowMs = 901_000))
    }
}
