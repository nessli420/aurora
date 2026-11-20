package com.aurora.music.data

import java.time.*
import java.time.temporal.TemporalAdjusters
import java.util.Locale

enum class RecapPeriod { DAY, WEEK, MONTH, YEAR, ALL }

data class RecapWindow(val period: RecapPeriod, val start: LocalDate, val end: LocalDate) {
    val key: String get() = "${period.name}:$start"
    fun move(amount: Long): RecapWindow = containing(period, when (period) {
        RecapPeriod.DAY -> start.plusDays(amount)
        RecapPeriod.WEEK -> start.plusWeeks(amount)
        RecapPeriod.MONTH -> start.plusMonths(amount)
        RecapPeriod.YEAR -> start.plusYears(amount)
        RecapPeriod.ALL -> start
    })
    companion object {
        fun containing(period: RecapPeriod, date: LocalDate): RecapWindow {
            val start = when (period) {
                RecapPeriod.DAY -> date
                RecapPeriod.WEEK -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                RecapPeriod.MONTH -> date.withDayOfMonth(1)
                RecapPeriod.YEAR -> date.withDayOfYear(1)
                RecapPeriod.ALL -> LocalDate.of(1970, 1, 1)
            }
            val end = when (period) {
                RecapPeriod.DAY -> start.plusDays(1)
                RecapPeriod.WEEK -> start.plusWeeks(1)
                RecapPeriod.MONTH -> start.plusMonths(1)
                RecapPeriod.YEAR -> start.plusYears(1)
                RecapPeriod.ALL -> LocalDate.now().plusDays(1)
            }
            return RecapWindow(period, start, end)
        }
    }
}

data class RecapRank(val id: String, val name: String, val artist: String, val artwork: String, val plays: Int, val millis: Long)
data class ListeningRecap(val window: RecapWindow, val plays: Int, val millis: Long,
    val artists: List<RecapRank>, val songs: List<RecapRank>, val albums: List<RecapRank>,
    val activeDays: Int, val busiestDay: LocalDate?, val hourly: List<Long>, val estimated: Boolean,
    val dailyMillis: Map<LocalDate, Long>, val unknownTime: Int = 0) {
    val minutes: Long get() = millis / 60_000
}

object ListeningRecaps {
    internal fun norm(s: String) = s.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    fun build(history: List<PlayEvent>, window: RecapWindow, zone: ZoneId = ZoneId.systemDefault()): ListeningRecap {
        val start = window.start.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = window.end.atStartOfDay(zone).toInstant().toEpochMilli()
        val events = history.filter { it.timestamp >= start && it.timestamp < end }
        fun rank(kind: Int): List<RecapRank> = events.filter { (kind != 2 || it.album.isNotBlank()) && (kind != 0 || it.artist.isNotBlank()) }.groupBy {
            when (kind) { 0 -> norm(it.artist); 1 -> norm(it.artist) + "|" + norm(it.title); else -> norm(it.artist) + "|" + norm(it.album) }
        }.values.map { list ->
            val e = list.firstOrNull { !isImportedSongId(it.songId) } ?: list.first()
            RecapRank(when (kind) { 0 -> e.artistId; 1 -> e.songId.takeUnless(::isImportedSongId).orEmpty(); else -> e.albumId },
                when (kind) { 0 -> e.artist; 1 -> e.title; else -> e.album }, e.artist, e.artworkUrl,
                list.count { it.qualifiesAsPlay }, list.sumOf { it.listeningMillis })
        }.sortedWith(compareByDescending<RecapRank> { it.plays }.thenByDescending { it.millis }.thenBy { it.name })
        val days = events.groupBy { Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate() }
        val hourly = MutableList(24) { 0L }
        events.forEach { hourly[Instant.ofEpochMilli(it.timestamp).atZone(zone).hour] += it.listeningMillis }
        return ListeningRecap(window, events.count { it.qualifiesAsPlay }, events.sumOf { it.listeningMillis }, rank(0), rank(1), rank(2),
            days.size, days.maxByOrNull { it.value.sumOf { e -> e.listeningMillis } }?.key, hourly, events.any { it.listenedMs == null && it.origin == null },
            days.mapValues { it.value.sumOf { e -> e.listeningMillis } }, events.count { it.timeUnknown })
    }

    // hours and minutes typed for listening from before aurora, null when invalid
    fun historicalMillis(hours: String, minutes: String): Long? {
        val h = hours.trim().ifEmpty { "0" }.toLongOrNull()?.takeIf { it in 0..1_000_000 } ?: return null
        val m = minutes.trim().ifEmpty { "0" }.toLongOrNull()?.takeIf { it in 0..59 } ?: return null
        return (h * 60 + m) * 60_000
    }

    // periods only imported plays fill are listed but never arrive as new recaps
    fun importedOnly(history: List<PlayEvent>, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): Set<String> =
        if (history.none { it.origin != null }) emptySet()
        else available(history, today, zone).mapTo(HashSet()) { it.key } - available(history.filter { it.origin == null }, today, zone).mapTo(HashSet()) { it.key }

    fun available(history: List<PlayEvent>, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): List<RecapWindow> =
        history.map { Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate() }.distinct()
            .flatMap { date -> RecapPeriod.entries.filter { it != RecapPeriod.ALL }.map { RecapWindow.containing(it, date) } }
            .distinctBy { it.key }.filter { !it.end.isAfter(today) || RecapStories.isOpen(it, today) }.sortedWith(compareByDescending<RecapWindow> { it.end }.thenByDescending { it.period.ordinal })
}

// an imported play whose export states no play time adds no minutes instead of a guessed track length
val PlayEvent.listeningMillis: Long get() = listenedMs?.coerceAtLeast(0) ?: if (origin != null) 0L else durationSec.coerceAtLeast(0) * 1000L
val PlayEvent.timeUnknown: Boolean get() = listenedMs == null && origin != null
val PlayEvent.qualifiesAsPlay: Boolean get() = listenedMs == null || listeningMillis >= minOf(30_000L, (durationSec.takeIf { it > 0 } ?: 60) * 500L)
