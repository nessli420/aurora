package com.aurora.music.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryPagesTest {
    private fun play(date: String, id: String = "1", ms: Long? = 60_000) =
        PlayEvent(id, "Song $id", "Artist", "", "", "", "", 200, ZonedDateTime.parse(date).toInstant().toEpochMilli(), ms)

    @Test fun theSameDayOfTwoYearsIsShownTwiceAndTheOldOneSaysWhichYear() {
        val history = listOf(play("2025-03-14T21:00:00+01:00", "d"), play("2025-03-14T00:00:00+01:00", "c"),
            play("2025-03-13T23:59:59+01:00", "b"), play("2014-03-14T12:00:00+01:00", "a"))
        val days = listeningDays(history, ZoneId.of("Europe/Berlin"))
        assertEquals(listOf(LocalDate.of(2025, 3, 14), LocalDate.of(2025, 3, 13), LocalDate.of(2014, 3, 14)), days.map { it.date })
        assertEquals(listOf(listOf("d", "c"), listOf("b"), listOf("a")), days.map { day -> day.plays.map { it.songId } })
        val today = LocalDate.of(2025, 6, 1)
        assertEquals("Friday, Mar 14", dayHeading(days.first().date, today, Locale.US))
        assertEquals("Friday, March 14, 2014", dayHeading(days.last().date, today, Locale.US))
        assertEquals("Freitag, 14. März 2014", dayHeading(days.last().date, today, Locale.GERMANY))
    }

    @Test fun datesAndHoursFollowTheLanguage() {
        fun clock(hour: Int, minute: Int, locale: Locale) = clockText(hour, minute, locale).replace('\u202f', ' ').replace('\u00a0', ' ')
        assertEquals(listOf("00:00", "18:00", "23:59"), listOf(clock(0, 0, Locale.GERMANY), clock(18, 0, Locale.GERMANY), clock(23, 59, Locale.GERMANY)))
        assertEquals(listOf("12 AM", "6 PM", "11:59 PM"), listOf(clock(0, 0, Locale.US), clock(18, 0, Locale.US), clock(23, 59, Locale.US)))
        assertEquals("오후 6:00", clock(18, 0, Locale.KOREA))
        val december = LocalDate.of(2025, 12, 1)
        assertEquals("Dec 1, 2025", dayText(december, Locale.US))
        assertEquals("01.12.2025", dayText(december, Locale.GERMANY))
        assertEquals("Dec", monthText(december, Locale.US))
        assertTrue(monthText(december, Locale.GERMANY).startsWith("Dez"))
    }

    @Test fun theRunningSongIsCountedOnceAMinuteAndANewOneAtOnce() = runTest {
        fun running(ms: Long) = play("2025-03-14T21:00:00+01:00", "running", ms)
        val history = MutableStateFlow(listOf(running(0)))
        val counted = ArrayList<List<PlayEvent>>()
        backgroundScope.launch { history.paced(60_000) { testScheduler.currentTime }.collect { counted += it } }
        runCurrent()
        assertEquals(1, counted.size)
        repeat(11) { delay(5_000); history.value = listOf(running((it + 1) * 5_000L)) }
        runCurrent()
        assertEquals(1, counted.size)
        delay(5_000)
        runCurrent()
        assertEquals(listOf(0L, 55_000L), counted.map { it.single().listenedMs })

        history.value = listOf(play("2025-03-14T21:04:00+01:00", "next", 0)) + history.value
        runCurrent()
        assertEquals(3, counted.size)
        // the music stops after this one
        history.value = listOf(play("2025-03-14T21:04:00+01:00", "next", 5_000)) + history.value.drop(1)
        delay(60_000)
        runCurrent()
        assertEquals(5_000L, counted.last().first().listenedMs)
        assertEquals(4, counted.size)
    }
}
