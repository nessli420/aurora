package com.aurora.music.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import java.time.LocalDate

/** Where the history stands, for a page that adds it up: the running play moves it once a minute, not with every few seconds it gains. */
data class HistoryMark(val plays: Int, val newest: Long?, val minutes: Long, val today: LocalDate)

fun historyMark(history: List<PlayEvent>, today: LocalDate = LocalDate.now()): HistoryMark {
    val newest = history.firstOrNull()
    return HistoryMark(history.size, newest?.timestamp, (newest?.listenedMs ?: 0L) / 60_000, today)
}

fun Flow<List<PlayEvent>>.marks(days: Flow<LocalDate> = days()): Flow<HistoryMark> =
    combine(days) { history, today -> historyMark(history, today) }.distinctUntilChanged()

private fun days(): Flow<LocalDate> = flow { while (true) { emit(LocalDate.now()); delay(60_000) } }
