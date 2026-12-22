package com.aurora.music.data

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

class RecapStoryTest {
    private val utc = ZoneOffset.UTC
    private val today = LocalDate.of(2027, 1, 15)
    private val june = RecapWindow.containing(RecapPeriod.MONTH, LocalDate.of(2026, 6, 1))
    private val year = RecapWindow.containing(RecapPeriod.YEAR, LocalDate.of(2026, 1, 1))

    private fun at(month: Int, day: Int, hour: Int = 21) = LocalDateTime.of(2026, month, day, hour, 0).toInstant(utc).toEpochMilli()
    private fun play(month: Int, day: Int, title: String = "Song", artist: String = "Artist", hour: Int = 21, ms: Long? = 180_000,
        origin: String? = null, id: String = "id-$title") =
        PlayEvent(id, title, artist, "Album $artist", "album", "artist", "", 200, at(month, day, hour), ms, origin)

    private fun detailed(vararg zones: String?): InsightsReport {
        val plays = zones.mapIndexed { i, z ->
            val start = at(3, 1 + i)
            DetailedPlay("p$i", start, start + 180_000, 180_000, PlayedTrack("s$i", "Song", "Artist", "Album", "al", "ar", 200),
                PlayContext(genre = if (i % 2 == 0) "Ambient" else "Jazz", shuffle = i % 2 == 0, zone = z), PlayEnding.COMPLETED)
        }
        return Insights.build(plays, emptyMap(), at(1, 1, 0), utc)
    }

    private inline fun <reified T : StorySlide> List<StorySlide>.one(): T = filterIsInstance<T>().single()

    @Test fun emptyMonthAndUnsupportedPeriodsHaveNoStory() {
        val history = listOf(play(5, 3), play(7, 9))
        assertTrue(RecapStories.build(history, june, today = today, zone = utc).isEmpty())
        assertTrue(RecapStories.build(emptyList(), year, today = today, zone = utc).isEmpty())
        assertTrue(RecapStories.build(history, RecapWindow.containing(RecapPeriod.WEEK, LocalDate.of(2026, 5, 3)), today = today, zone = utc).isEmpty())
    }

    @Test fun monthlyStoryIsShortAndComparesWithTheMonthBefore() {
        val history = listOf(play(5, 20, "Old")) + (1..3).map { play(6, 4, "Loop") } + listOf(play(6, 9, "Other", "Second"))
        val slides = RecapStories.build(history, june, today = today, zone = utc)
        assertEquals(listOf(StorySlide.Intro::class, StorySlide.Minutes::class, StorySlide.TopSong::class, StorySlide.TopArtist::class,
            StorySlide.Facts::class, StorySlide.Outro::class), slides.map { it::class })
        val minutes = slides.one<StorySlide.Minutes>()
        assertEquals(12L, minutes.minutes); assertEquals(4, minutes.plays); assertEquals(2, minutes.activeDays); assertEquals(3L, minutes.previousMinutes)
        assertEquals("Loop", slides.one<StorySlide.TopSong>().song.name)
        assertEquals(75, slides.one<StorySlide.TopArtist>().percent)
        val fact = slides.one<StorySlide.Facts>().facts.single() as FunFact.OnRepeat
        assertEquals(3, fact.plays); assertEquals(LocalDate.of(2026, 6, 4), fact.day)
        assertFalse(slides.one<StorySlide.Intro>().inProgress)
        assertTrue(RecapStories.build(history, june, today = LocalDate.of(2026, 6, 28), zone = utc).isEmpty())
        assertTrue(RecapStories.build(history, june, today = LocalDate.of(2026, 6, 29), zone = utc).one<StorySlide.Intro>().inProgress)
    }

    @Test fun eachSlidePlaysItsSubjectsMostPlayedSongsFirst() {
        val history = (1..4).map { play(3, it, "Hit", "Star") } + (1..2).map { play(3, 10 + it, "Deep cut", "Star") } +
            (1..3).map { play(4, it, "Solo", "Other") } + (1..6).map { play(5, it, "Ghost", "Other", id = "${IMPORTED_SONG_PREFIX}other|ghost", origin = "spotify@1") } +
            (1..9).map { play(7, it, "Nameless", "", id = "${IMPORTED_SONG_PREFIX}|nameless", origin = "apple@1") }
        fun detailedPlay(i: Int, title: String, genre: String) = at(6, i).let {
            DetailedPlay("g$i", it, it + 180_000, 180_000, PlayedTrack("id-$title", title, "Star", "Album Star", "al", "ar", 200), PlayContext(genre = genre), PlayEnding.COMPLETED)
        }
        val detailed = (1..3).map { detailedPlay(it, "Deep cut", "Jazz") } + detailedPlay(4, "Hit", "Pop")
        val slides = RecapStories.build(history, year, Insights.build(detailed, emptyMap(), at(1, 1, 0), utc), today = today, zone = utc)
        val tracks = RecapStories.soundtrack(history, year, slides, detailed, utc)
        fun titlesOf(test: (StorySlide) -> Boolean) = tracks[slides.indexOfFirst(test)].map { it.title }
        assertEquals(listOf("Nameless", "Ghost"), slides.filterIsInstance<StorySlide.Top>().first { it.kind == StoryTop.SONGS }.items.take(2).map { it.name })
        // the imported ghost is looked up by name on the active source; the play naming no artist never is
        assertEquals(listOf("Ghost", "Hit"), titlesOf { it is StorySlide.Top && it.kind == StoryTop.SONGS })
        assertEquals(listOf("Ghost", "Solo", "Hit"), titlesOf { it is StorySlide.Top && it.kind == StoryTop.ARTISTS })
        // the top album belongs to the nameless plays, so the album slide falls back to the period's songs
        assertEquals(listOf("Ghost", "Hit"), titlesOf { it is StorySlide.Top && it.kind == StoryTop.ALBUMS })
        assertEquals(listOf("Deep cut", "Ghost", "Hit"), titlesOf { it is StorySlide.Genres })
        assertEquals(listOf("Ghost", "Hit"), titlesOf { it is StorySlide.Intro })
        assertEquals("id-Hit", tracks[slides.indexOfFirst { it is StorySlide.Outro }][1].songId)
        assertEquals(slides.size, tracks.size)
        assertTrue(tracks.all { list -> list.isNotEmpty() && list.none { it.artist.isBlank() } })
    }

    @Test fun storiesOpenOnTheSecondLastDayOfAMonthAndOn14December() {
        assertEquals(LocalDate.of(2024, 2, 28), RecapStories.opensOn(RecapWindow.containing(RecapPeriod.MONTH, LocalDate.of(2024, 2, 1))))
        assertEquals(LocalDate.of(2025, 2, 27), RecapStories.opensOn(RecapWindow.containing(RecapPeriod.MONTH, LocalDate.of(2025, 2, 1))))
        assertEquals(LocalDate.of(2026, 11, 29), RecapStories.opensOn(RecapWindow.containing(RecapPeriod.MONTH, LocalDate.of(2026, 11, 5))))
        assertEquals(LocalDate.of(2026, 12, 30), RecapStories.opensOn(RecapWindow.containing(RecapPeriod.MONTH, LocalDate.of(2026, 12, 5))))
        val year = RecapWindow.containing(RecapPeriod.YEAR, LocalDate.of(2026, 3, 1))
        assertFalse(RecapStories.isOpen(year, LocalDate.of(2026, 12, 13)))
        assertTrue(RecapStories.isOpen(year, LocalDate.of(2026, 12, 14)))
        assertFalse(RecapStories.isOpen(RecapWindow.containing(RecapPeriod.WEEK, LocalDate.of(2026, 3, 1)), LocalDate.of(2027, 1, 1)))
        val history = listOf(PlayEvent("s", "Song", "Artist", "", "", "", "", 200, LocalDateTime.of(2026, 11, 5, 20, 0).toInstant(utc).toEpochMilli(), 180_000))
        fun inbox(today: LocalDate) = ListeningRecaps.available(history, today, utc).map { it.key }.toSet()
        assertFalse("MONTH:2026-11-01" in inbox(LocalDate.of(2026, 11, 28)))
        assertTrue("MONTH:2026-11-01" in inbox(LocalDate.of(2026, 11, 29)))
        assertFalse("YEAR:2026-01-01" in inbox(LocalDate.of(2026, 12, 13)))
        assertTrue("YEAR:2026-01-01" in inbox(LocalDate.of(2026, 12, 14)))
        assertTrue(RecapStories.build(history, year, today = LocalDate.of(2026, 12, 13), zone = utc).isEmpty())
        assertTrue(RecapStories.build(history, year, today = LocalDate.of(2026, 12, 14), zone = utc).isNotEmpty())
    }

    @Test fun yearlyStoryLeavesOutDetailedAndPlaceSlidesWhileThoseAreOff() {
        val history = listOf(play(2, 1, "A"), play(2, 2, "A"), play(2, 3, "B", hour = 8), play(5, 1, "C", "Other"))
        val off = RecapStories.build(history, year, today = today, zone = utc)
        assertTrue(off.none { it is StorySlide.Genres || it is StorySlide.Habits || it is StorySlide.Places })
        assertNull(off.one<StorySlide.Outro>().genre)
        assertEquals(listOf("A", "B", "C"), off.filterIsInstance<StorySlide.Top>().first { it.kind == StoryTop.SONGS }.items.map { it.name })
        assertEquals(1, off.one<StorySlide.Months>().best)
        val streak = off.one<StorySlide.Streak>()
        assertEquals(3, streak.days); assertEquals(LocalDate.of(2026, 2, 1), streak.from); assertEquals(LocalDate.of(2026, 2, 3), streak.to)
        val clock = off.one<StorySlide.Clock>()
        assertEquals(21, clock.peakHour); assertEquals(PartOfDay.EVENING, clock.part); assertEquals(75, clock.percent)

        val report = detailed(PlaceZones.HOME, PlaceZones.WORK, null)
        val noPlaces = RecapStories.build(history, year, report, places = false, today = today, zone = utc)
        assertEquals(listOf("Ambient", "Jazz"), noPlaces.one<StorySlide.Genres>().genres.map { it.label })
        assertEquals(67, noPlaces.one<StorySlide.Habits>().shuffled)
        assertEquals(100, noPlaces.one<StorySlide.Habits>().finished)
        assertTrue(noPlaces.none { it is StorySlide.Places })
        assertEquals("Ambient", noPlaces.one<StorySlide.Outro>().genre)
        val withPlaces = RecapStories.build(history, year, report, places = true, today = today, zone = utc)
        assertEquals(setOf(PlaceZones.HOME, PlaceZones.WORK), withPlaces.one<StorySlide.Places>().zones.map { it.zone }.toSet())
        val unplaced = RecapStories.build(history, year, detailed(null, null), places = true, today = today, zone = utc)
        assertTrue(unplaced.none { it is StorySlide.Places })
    }

    @Test fun importedPlaysCountButAddNoGuessedMinutesOrBlankArtists() {
        val origin = "youtube@1"
        val history = listOf(
            play(6, 2, "Imported", "", ms = 200_000, origin = "apple@1", id = "${IMPORTED_SONG_PREFIX}|imported"),
            play(6, 3, "No time", "Somebody", ms = null, origin = origin, id = "${IMPORTED_SONG_PREFIX}somebody|no time"),
            play(6, 3, "No time", "Somebody", ms = null, origin = origin, id = "${IMPORTED_SONG_PREFIX}somebody|no time"),
        )
        val slides = RecapStories.build(history, june, today = today, zone = utc)
        val minutes = slides.one<StorySlide.Minutes>()
        assertEquals(3L, minutes.minutes); assertEquals(3, minutes.plays); assertEquals(2, minutes.unknownTime)
        val artist = slides.one<StorySlide.TopArtist>()
        assertEquals("Somebody", artist.artist.name); assertEquals(0, artist.percent)
        assertEquals("", slides.one<StorySlide.TopSong>().song.id)
        assertTrue(RecapStories.build(history.drop(1), june, today = today, zone = utc).one<StorySlide.Minutes>().minutes == 0L)
    }

    @Test fun discoveriesNeedEarlierHistoryAndCountOnlyNewNames() {
        val firstYear = listOf(play(3, 1, "A", "Known"), play(3, 2, "B", "Fresh"))
        assertTrue(RecapStories.build(firstYear, year, today = today, zone = utc).none { it is StorySlide.Discoveries })
        val history = firstYear + PlayEvent("old", "A", "Known", "", "", "", "", 200, LocalDateTime.of(2025, 4, 1, 12, 0).toInstant(utc).toEpochMilli(), 180_000)
        val found = RecapStories.build(history, year, today = today, zone = utc).one<StorySlide.Discoveries>()
        assertEquals(1, found.artists); assertEquals(1, found.songs); assertEquals("Fresh", found.top.single().name)
    }

    @Test fun aSongKnownUnderAnotherArtistTextIsNoDiscovery() {
        val before = play(3, 1, "A", "Known, Guest").copy(timestamp = LocalDateTime.of(2025, 4, 1, 12, 0).toInstant(utc).toEpochMilli())
        val history = listOf(before, play(3, 1, "A", "Known"), play(3, 2, "B", "Known"))
        assertEquals(1, RecapStories.build(history, year, today = today, zone = utc).one<StorySlide.Discoveries>().songs)
    }

    @Test fun anAlbumWithGuestsPlaysAllItsSongs() {
        fun PlayEvent.onRecord() = copy(album = "Record", albumId = "record")
        val history = (1..2).map { play(3, it, "One", "Star").onRecord() } + (1..3).map { play(4, it, "Two", "Star, Guest").onRecord() } +
            (1..4).map { play(5, it, "Solo", "Other") }
        val slides = RecapStories.build(history, year, today = today, zone = utc)
        val albums = slides.indexOfFirst { it is StorySlide.Top && it.kind == StoryTop.ALBUMS }
        assertEquals("Record", (slides[albums] as StorySlide.Top).items.first().name)
        assertEquals(listOf("Two", "One", "Solo"), RecapStories.soundtrack(history, year, slides, emptyList(), utc)[albums].map { it.title })
    }

    @Test fun yearlyFactsComeOnlyFromRecordedPlays() {
        val history = (1..10).map { play(1, it, "Day $it", ms = 3 * 3_600_000) }
        val facts = RecapStories.build(history, year, today = today, zone = utc).one<StorySlide.Facts>().facts
        assertEquals(FunFact.FirstPlay("Day 1", "Artist", "", LocalDate.of(2026, 1, 1)), facts[0])
        assertTrue(facts[1] is FunFact.BusiestDay)
        assertEquals(FunFact.WholeDays(1), facts[2])
        assertTrue(facts.none { it is FunFact.OnRepeat })
    }
}
