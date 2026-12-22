package com.aurora.music.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

// what the pages about listening share in both apps

class ListeningDay(val date: LocalDate, val plays: List<PlayEvent>)

fun listeningDays(history: List<PlayEvent>, zone: ZoneId = ZoneId.systemDefault()): List<ListeningDay> =
    history.groupBy { Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate() }.map { (date, plays) -> ListeningDay(date, plays) }

// a day of another year says which one, an import brings in many of them
fun dayHeading(date: LocalDate, today: LocalDate = LocalDate.now(), locale: Locale = Locale.getDefault()): String = date.format(
    if (date.year == today.year) DateTimeFormatter.ofPattern("EEEE, MMM d", locale)
    else DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))

/**
 * The history for a page that counts all of it: a new play passes at once, the growing time of the running one only once a minute.
 * What came last always arrives, also when the music stops.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun Flow<List<PlayEvent>>.paced(everyMs: Long = 60_000, now: () -> Long = { System.nanoTime() / 1_000_000 }): Flow<List<PlayEvent>> = flow {
    var plays: Pair<Int, Long?>? = null
    var passedAt = 0L
    emitAll(this@paced.transformLatest { history ->
        val current = history.size to history.firstOrNull()?.timestamp
        if (current == plays) delay(passedAt + everyMs - now())
        plays = current
        passedAt = now()
        emit(history)
    })
}
