package com.aurora.music.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.LocalDate

class HistoryMarkTest {
    private val monday = LocalDate.of(2026, 11, 30)
    private fun play(id: String, at: Long, listenedMs: Long? = null) = PlayEvent(id, id, "artist", "album", "", "", "", 200, at, listenedMs)

    @Test fun theSecondsOfTheRunningPlayDontMoveItButAMinuteDoes() {
        val before = historyMark(listOf(play("b", 2_000, 5_000), play("a", 1_000)), monday)
        assertEquals(before, historyMark(listOf(play("b", 2_000, 10_000), play("a", 1_000)), monday))
        assertNotEquals(before, historyMark(listOf(play("b", 2_000, 60_000), play("a", 1_000)), monday))
    }

    @Test fun aNewPlayAClearedHistoryAndMidnightMoveIt() {
        val history = listOf(play("a", 1_000))
        val before = historyMark(history, monday)
        assertNotEquals(before, historyMark(listOf(play("b", 2_000)) + history, monday))
        // a full history keeps its length
        assertNotEquals(before, historyMark(listOf(play("b", 2_000)), monday))
        assertNotEquals(before, historyMark(emptyList(), monday))
        assertNotEquals(before, historyMark(history, monday.plusDays(1)))
    }

    @Test fun aPageThatStaysOpenHearsOfPlaysAndOfTheNextDay() = runBlocking {
        val history = MutableStateFlow(emptyList<PlayEvent>())
        val today = MutableStateFlow(monday)
        val seen = ArrayList<HistoryMark>()
        val page = launch { history.marks(today).collect { seen += it } }
        suspend fun awaitMark(count: Int) = withTimeout(5_000) { while (seen.size < count) delay(1) }
        awaitMark(1)
        history.value = listOf(play("a", 1_000, 5_000)); awaitMark(2)
        history.value = listOf(play("a", 1_000, 10_000)); delay(20)
        today.value = monday.plusDays(1); awaitMark(3)
        page.cancel()
        assertEquals(listOf(HistoryMark(0, null, 0, monday), HistoryMark(1, 1_000, 0, monday), HistoryMark(1, 1_000, 0, monday.plusDays(1))), seen)
    }
}
