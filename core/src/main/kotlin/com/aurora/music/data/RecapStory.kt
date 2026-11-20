package com.aurora.music.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

enum class PartOfDay { MORNING, AFTERNOON, EVENING, NIGHT }

enum class StoryTop { SONGS, ARTISTS, ALBUMS }

sealed interface FunFact {
    data class FirstPlay(val title: String, val artist: String, val artwork: String, val day: LocalDate) : FunFact
    data class OnRepeat(val title: String, val artist: String, val artwork: String, val plays: Int, val day: LocalDate) : FunFact
    data class BusiestDay(val day: LocalDate, val minutes: Long) : FunFact
    data class WholeDays(val days: Long) : FunFact
}

sealed interface StorySlide {
    data class Intro(val window: RecapWindow, val inProgress: Boolean) : StorySlide
    data class Minutes(val minutes: Long, val plays: Int, val activeDays: Int, val previousMinutes: Long?, val unknownTime: Int) : StorySlide
    data class TopSong(val song: RecapRank) : StorySlide
    data class TopArtist(val artist: RecapRank, val percent: Int) : StorySlide
    data class Top(val kind: StoryTop, val items: List<RecapRank>) : StorySlide
    data class Months(val millis: List<Long>, val best: Int) : StorySlide
    data class Genres(val genres: List<Share>) : StorySlide
    data class Clock(val hourly: List<Long>, val peakHour: Int, val part: PartOfDay, val percent: Int) : StorySlide
    data class Streak(val days: Int, val from: LocalDate, val to: LocalDate) : StorySlide
    data class Discoveries(val artists: Int, val songs: Int, val top: List<RecapRank>) : StorySlide
    data class Habits(val finished: Int?, val skipped: Int?, val shuffled: Int?, val sessions: Int, val longestSessionMinutes: Int, val badges: List<Badge>) : StorySlide
    data class Places(val zones: List<ZoneSummary>) : StorySlide
    data class Facts(val facts: List<FunFact>) : StorySlide
    data class Outro(val window: RecapWindow, val minutes: Long, val plays: Int, val artist: RecapRank?, val song: RecapRank?, val genre: String?) : StorySlide
}

object RecapStories {
    // a year's story opens on 14 December, a month's on its second-last day; days and weeks have none
    fun opensOn(window: RecapWindow): LocalDate? = when (window.period) {
        RecapPeriod.MONTH -> window.end.minusDays(2)
        RecapPeriod.YEAR -> window.start.withMonth(12).withDayOfMonth(14)
        else -> null
    }

    fun isOpen(window: RecapWindow, today: LocalDate = LocalDate.now()): Boolean = opensOn(window)?.let { !today.isBefore(it) } ?: false

    // detailed is passed only while detailed statistics are on, places only while places are on; a slide without recorded data is left out
    fun build(history: List<PlayEvent>, window: RecapWindow, detailed: InsightsReport? = null, places: Boolean = false,
              today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): List<StorySlide> {
        if (!isOpen(window, today)) return emptyList()
        val recap = ListeningRecaps.build(history, window, zone)
        if (recap.plays == 0 && recap.millis == 0L) return emptyList()
        val yearly = window.period == RecapPeriod.YEAR
        val report = detailed?.takeUnless { it.empty }
        val start = window.start.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = window.end.atStartOfDay(zone).toInstant().toEpochMilli()
        val counted = history.filter { it.timestamp in start until end && it.qualifiesAsPlay }
        fun day(e: PlayEvent) = Instant.ofEpochMilli(e.timestamp).atZone(zone).toLocalDate()
        val songs = recap.songs.filter { it.plays > 0 }
        val artists = recap.artists.filter { it.plays > 0 }
        val albums = recap.albums.filter { it.plays > 0 }
        val previous = ListeningRecaps.build(history, window.move(-1), zone).minutes.takeIf { it > 0 }

        val first = counted.minByOrNull { it.timestamp }?.let { FunFact.FirstPlay(it.title, it.artist, it.artworkUrl, day(it)) }
        val repeat = counted.groupBy { day(it) to ListeningRecaps.norm(it.artist) + "|" + ListeningRecaps.norm(it.title) }
            .maxByOrNull { it.value.size }?.takeIf { it.value.size >= 3 }
            ?.let { (key, plays) -> plays.first().let { FunFact.OnRepeat(it.title, it.artist, it.artworkUrl, plays.size, key.first) } }
        val busiest = recap.busiestDay?.takeIf { recap.activeDays >= 2 }
            ?.let { d -> (recap.dailyMillis[d] ?: 0L).div(60_000).takeIf { it > 0 }?.let { FunFact.BusiestDay(d, it) } }
        val facts = if (yearly) listOfNotNull(first, repeat, busiest, (recap.minutes / 1_440).takeIf { it > 0 }?.let(FunFact::WholeDays)).take(3)
            else listOfNotNull(repeat ?: busiest ?: first)

        return buildList {
            add(StorySlide.Intro(window, window.end.isAfter(today)))
            add(StorySlide.Minutes(recap.minutes, recap.plays, recap.activeDays, previous, recap.unknownTime))
            if (!yearly) {
                songs.firstOrNull()?.let { add(StorySlide.TopSong(it)) }
                artists.firstOrNull()?.let { add(StorySlide.TopArtist(it, percent(it.millis, recap.millis))) }
            } else {
                months(recap)?.let(::add)
                if (songs.isNotEmpty()) add(StorySlide.Top(StoryTop.SONGS, songs.take(5)))
                if (artists.isNotEmpty()) add(StorySlide.Top(StoryTop.ARTISTS, artists.take(5)))
                if (albums.isNotEmpty()) add(StorySlide.Top(StoryTop.ALBUMS, albums.take(5)))
                report?.genres?.take(5)?.takeIf { it.isNotEmpty() }?.let { add(StorySlide.Genres(it)) }
                clock(recap)?.let(::add)
                streak(recap.dailyMillis.keys)?.let(::add)
                discoveries(history, start, artists, songs)?.let(::add)
                report?.let { add(StorySlide.Habits(it.completion?.let(::pct), it.skips?.let(::pct), it.shuffle?.let(::pct), it.sessions, it.longestSessionMinutes, it.badges)) }
                if (places) report?.zones?.takeIf { it.isNotEmpty() }?.let { add(StorySlide.Places(it)) }
            }
            if (facts.isNotEmpty()) add(StorySlide.Facts(facts))
            add(StorySlide.Outro(window, recap.minutes, recap.plays, artists.firstOrNull(), songs.firstOrNull(), report?.genres?.firstOrNull()?.label))
        }
    }

    fun partOf(hour: Int): PartOfDay = when (hour) {
        in 5..11 -> PartOfDay.MORNING
        in 12..16 -> PartOfDay.AFTERNOON
        in 17..21 -> PartOfDay.EVENING
        else -> PartOfDay.NIGHT
    }

    // songs each slide may play, best first: its own song's, artist's, album's or genre's most played, then the period's;
    // the player takes the first it finds on the active source, so a play naming no artist is never a candidate
    fun soundtrack(history: List<PlayEvent>, window: RecapWindow, slides: List<StorySlide>, detailed: List<DetailedPlay> = emptyList(),
                   zone: ZoneId = ZoneId.systemDefault()): List<List<PlayEvent>> {
        val start = window.start.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = window.end.atStartOfDay(zone).toInstant().toEpochMilli()
        val heard = history.filter { it.timestamp in start until end && it.qualifiesAsPlay && it.songId.isNotBlank() && it.artist.isNotBlank() }
        fun artist(name: String) = ListeningRecaps.norm(name)
        fun song(artist: String, title: String) = artist(artist) + "|" + ListeningRecaps.norm(title)
        // the copy played most, preferring one with a real id over an import
        fun pick(group: List<PlayEvent>) = group.filterNot { isImportedSongId(it.songId) }.ifEmpty { group }.groupBy { it.songId }.maxBy { it.value.size }.value.first()
        fun ranked(plays: List<PlayEvent>) = plays.groupBy { song(it.artist, it.title) }.values.sortedByDescending { it.size }.take(2).map(::pick)
        fun top(test: (PlayEvent) -> Boolean) = ranked(heard.filter(test))
        val overall = ranked(heard)
        return slides.map { slide ->
            val own = when (slide) {
                is StorySlide.TopSong -> top { song(it.artist, it.title) == song(slide.song.artist, slide.song.name) }
                is StorySlide.TopArtist -> top { artist(it.artist) == artist(slide.artist.name) }
                is StorySlide.Top -> slide.items.first().let { lead ->
                    when (slide.kind) {
                        StoryTop.SONGS -> top { song(it.artist, it.title) == song(lead.artist, lead.name) }
                        StoryTop.ARTISTS -> top { artist(it.artist) == artist(lead.name) }
                        StoryTop.ALBUMS -> top { artist(it.artist) == artist(lead.artist) && ListeningRecaps.norm(it.album) == ListeningRecaps.norm(lead.name) }
                    }
                }
                is StorySlide.Discoveries -> slide.top.firstOrNull()?.let { lead -> top { artist(it.artist) == artist(lead.name) } }.orEmpty()
                is StorySlide.Genres -> ranked(detailed.filter { it.startedAt in start until end && Insights.counts(it) && it.track.artist.isNotBlank() &&
                    it.track.songId.isNotBlank() && Insights.genreOf(it).equals(slide.genres.first().label, ignoreCase = true) }
                    .map { PlayEvent(it.track.songId, it.track.title, it.track.artist, it.track.album, it.track.albumId, it.track.artistId, "", it.track.durationSec, it.startedAt, it.listenedMs) })
                else -> emptyList()
            }
            (own + overall).distinctBy { song(it.artist, it.title) }
        }
    }

    private fun pct(value: Float) = (value * 100).roundToInt()
    private fun percent(part: Long, total: Long) = if (total <= 0) 0 else (part * 100 / total).toInt()

    private fun months(recap: ListeningRecap): StorySlide.Months? {
        val millis = (1..12).map { m -> recap.dailyMillis.filterKeys { it.monthValue == m }.values.sum() }
        if (millis.count { it > 0 } < 2) return null
        return StorySlide.Months(millis, millis.indices.maxBy { millis[it] })
    }

    private fun clock(recap: ListeningRecap): StorySlide.Clock? {
        val total = recap.hourly.sum().takeIf { it > 0 } ?: return null
        val peak = recap.hourly.indices.maxBy { recap.hourly[it] }
        val byPart = recap.hourly.withIndex().groupBy({ partOf(it.index) }, { it.value }).mapValues { it.value.sum() }
        val part = byPart.maxBy { it.value }
        return StorySlide.Clock(recap.hourly, peak, part.key, percent(part.value, total))
    }

    private fun streak(days: Set<LocalDate>): StorySlide.Streak? {
        var best = 0
        var bestEnd: LocalDate? = null
        var run = 0
        var previous: LocalDate? = null
        days.sorted().forEach { d ->
            run = if (previous?.plusDays(1) == d) run + 1 else 1
            previous = d
            if (run > best) { best = run; bestEnd = d }
        }
        return bestEnd?.takeIf { best >= 2 }?.let { StorySlide.Streak(best, it.minusDays(best - 1L), it) }
    }

    // with no history before the period every artist would look new, so the slide waits for an earlier play
    private fun discoveries(history: List<PlayEvent>, start: Long, artists: List<RecapRank>, songs: List<RecapRank>): StorySlide.Discoveries? {
        if (history.none { it.timestamp < start }) return null
        val earlierArtists = HashSet<String>()
        val earlierSongs = HashSet<String>()
        history.forEach { e ->
            if (e.timestamp < start) {
                earlierArtists += ListeningRecaps.norm(e.artist)
                earlierSongs += ListeningRecaps.norm(e.artist) + "|" + ListeningRecaps.norm(e.title)
            }
        }
        val newArtists = artists.filter { ListeningRecaps.norm(it.name) !in earlierArtists }
        val newSongs = songs.count { ListeningRecaps.norm(it.artist) + "|" + ListeningRecaps.norm(it.name) !in earlierSongs }
        if (newArtists.isEmpty() && newSongs == 0) return null
        return StorySlide.Discoveries(newArtists.size, newSongs, newArtists.take(3))
    }
}
