package com.aurora.music.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DjKeywordsTest {
    private val library = DjVocabulary(listOf("Trip Hop", "Rock", "Ambient"), listOf("Massive Attack", "Boards of Canada", "Air"))

    @Test fun chillSetThatBuildsWithoutVocals() {
        val p = DjKeywords.parse("chill late-night set, no vocals, build energy at the end", library)
        val i = p.intent
        assertEquals(DjVocals.NONE, i.vocals)
        assertTrue(i.energyEnd - i.energyStart >= 4)
        assertTrue(i.energyStart <= 3)
        assertTrue("chill" in i.moods)
        assertTrue(i.genres.isEmpty())
        assertEquals(listOf("late night chill"), i.search)
        assertTrue(p.found.containsAll(listOf("vocals", "energy", "moods")))
    }

    @Test fun decadesGenresAndLength() {
        val i = DjKeywords.parse("80s and 90s rock for an hour", library).intent
        assertEquals(listOf(1980, 1990), i.decades)
        assertEquals("Rock", i.genres.first())
        assertEquals(15, i.count)
        assertEquals(listOf(2000), DjKeywords.parse("2000's pop", library).intent.decades)
        assertEquals(20, DjKeywords.parse("20 songs of nineties hip-hop", library).intent.count)
        assertEquals(listOf(1990), DjKeywords.parse("20 songs of nineties hip-hop", library).intent.decades)
        assertTrue("hip hop" in DjKeywords.parse("20 songs of nineties hip-hop", library).intent.genres)
    }

    @Test fun partsOfAnHourCount() {
        for ((request, count) in listOf("1.5 hours of rock" to 22, "2,5 hours" to 37, "1.75 hours" to 26, "a 2-hour set" to 30, "2 hours" to 30, "3h of jazz" to 45))
            assertEquals(request, count, DjKeywords.parse(request, library).intent.count)
    }

    @Test fun libraryArtistsAndOutsideArtistsBecomeSearches() {
        val i = DjKeywords.parse("something like Massive Attack and Portishead", library).intent
        assertEquals(listOf("Massive Attack"), i.artists)
        assertEquals(listOf("portishead"), i.search)
        assertEquals(listOf("bonobo"), DjKeywords.parse("something like bonobo but no jazz", library).intent.search)
        assertFalse(DjKeywords.parse("fresh air please", library).intent.artists.contains("Air"))
    }

    @Test fun avoidsWhatTheUserRulesOut() {
        val i = DjKeywords.parse("upbeat party mix, no rock, without Massive Attack", library).intent
        assertTrue("Rock" in i.avoid)
        assertTrue("Massive Attack" in i.avoid)
        assertFalse(i.genres.any { DjKeywords.norm(it) == "rock" })
        assertTrue(i.energyStart >= 7)
        assertEquals(DjFamiliarity.DISCOVER, DjKeywords.parse("discover something new", library).intent.familiarity)
        assertEquals(DjFamiliarity.FAVOURITES, DjKeywords.parse("my favourites", library).intent.familiarity)
    }

    @Test fun whatIsNotWantedIsNotPlayed() {
        fun ask(request: String) = DjKeywords.parse(request, library).intent
        for (request in listOf("party mix without any rap", "anything but rap", "don't play rap")) ask(request).let {
            assertEquals(request, listOf("rap"), it.avoid)
            assertTrue(request, it.genres.isEmpty() && it.search.none { s -> "rap" in s })
        }
        assertEquals(listOf("Rock", "metal"), ask("jazz, no rock or metal").avoid)
        ask("upbeat, no sad songs").let { assertEquals(listOf("upbeat"), it.moods); assertEquals(7, it.energyStart) }
        assertFalse(ask("no slow songs").tempo == DjTempo.SLOW)
        assertTrue(ask("not too chill").moods.isEmpty())
        assertEquals(DjVocals.NONE, ask("ambient without vocals").vocals)
    }

    @Test fun aNameIsNoGenreOrMood() {
        val known = library.copy(artists = library.artists + listOf("Daft Punk", "Sleep Token", "U2", "Tiësto", "Fresh"))
        DjKeywords.parse("songs like Daft Punk", known).intent.let { assertEquals(listOf("Daft Punk"), it.artists); assertTrue(it.genres.isEmpty() && it.search.isEmpty()) }
        DjKeywords.parse("play Sleep Token", known).intent.let { assertEquals(listOf("Sleep Token"), it.artists); assertTrue(it.moods.isEmpty()) }
        assertEquals(listOf("U2"), DjKeywords.parse("songs by U2", known).intent.artists)
        assertEquals(listOf("Tiësto"), DjKeywords.parse("something like Tiësto", known).intent.artists)
        assertTrue(DjKeywords.parse("2 fresh songs", known).intent.artists.isEmpty())
        // one the library doesn't have is looked for by its whole name
        assertEquals(listOf("björk"), DjKeywords.parse("more by Björk", library).intent.search)
        DjKeywords.parse("something like Daft Punk", library).intent.let { assertEquals(listOf("daft punk"), it.search); assertTrue(it.genres.isEmpty()) }
        assertEquals(listOf("christian rock"), DjKeywords.parse("christian rock", library).intent.search)
    }

    @Test fun onlyUnknownWordsAreLookedFor() {
        for (request in listOf("songs I love", "my favourites", "my most played songs", "something new I haven't heard", "80s and 90s rock for an hour", "slow songs"))
            assertEquals(request, emptyList<String>(), DjKeywords.parse(request, library).intent.search)
        assertEquals(listOf("christmas"), DjKeywords.parse("christmas songs I love", library).intent.search)
        assertEquals(listOf("happy birthday", "happy"), DjKeywords.parse("happy birthday songs", library).intent.search)
        val base = DjIntent("Night", 3, 3, genres = listOf("ambient"), vocals = DjVocals.NONE)
        for (request in listOf("more like this", "I like this song", "something similar", "more songs like this one"))
            assertEquals(request, base, DjKeywords.parse(request, library, base).intent)
        assertEquals(listOf("workout"), DjKeywords.parse("music to work out", library).intent.moods)
    }

    @Test fun steeringChangesOnlyWhatWasAsked() {
        val base = DjIntent("Study", 3, 3, listOf("calm"), listOf("ambient"), vocals = DjVocals.NONE, count = 15)
        val up = DjKeywords.parse("more upbeat", library, base).intent
        assertEquals(5, up.energyStart)
        assertEquals(5, up.energyEnd)
        assertEquals(DjVocals.NONE, up.vocals)
        assertEquals(listOf("ambient"), up.genres)
        val era = DjKeywords.parse("switch to 90s", library, base).intent
        assertEquals(listOf(1990), era.decades)
        assertEquals(3, era.energyEnd)
        val genre = DjKeywords.parse("switch to trip hop", library, base).intent
        assertEquals(listOf("Trip Hop"), genre.genres)
        val down = DjKeywords.parse("calmer please", library, up).intent
        assertEquals(3, down.energyEnd)
    }

    @Test fun explicitWordsOverrideTheModel() {
        val request = "chill late-night set, no vocals, build energy at the end, 90s"
        val model = DjIntent(title = "Late Night", energyStart = 5, energyEnd = 5, genres = listOf("pop", "rock"), vocals = DjVocals.ANY)
        val merged = DjKeywords.merge(model.copy(decades = listOf(1980), avoid = listOf("ambient"), count = 15), DjKeywords.parse(request, library), request)
        assertEquals("Late Night", merged.title)
        assertEquals(DjVocals.NONE, merged.vocals)
        assertTrue(merged.energyEnd > merged.energyStart)
        assertEquals(listOf(1990), merged.decades)
        assertTrue(merged.genres.containsAll(listOf("pop", "rock")))
        assertTrue(merged.avoid.isEmpty())
        assertEquals(DjIntent.DEFAULT_COUNT, merged.count)
        val avoid = DjKeywords.merge(DjIntent(genres = listOf("rock", "jazz")), DjKeywords.parse("jazz but no rock", library), "jazz but no rock")
        assertEquals(listOf("jazz"), avoid.genres.map { DjKeywords.norm(it) }.distinct())
        val base = DjIntent("Night", 3, 3, genres = listOf("ambient"))
        val steered = DjKeywords.merge(DjIntent(title = "90s Chill", energyStart = 9, energyEnd = 9, genres = listOf("ambient")), DjKeywords.parse("switch to 90s", library, base), "switch to 90s", steering = true)
        assertEquals(3, steered.energyEnd)
        assertEquals(listOf(1990), steered.decades)
        val party = DjIntent("90s Party", 7, 7, genres = listOf("Hip Hop"), decades = listOf(1990), search = listOf("90s hip hop party"))
        val chill = DjKeywords.merge(DjIntent(title = "90s Chill", genres = listOf("ambient", "electronic"), search = listOf("90s chill")),
            DjKeywords.parse("more chill", library, party), "more chill", steering = true)
        assertEquals(listOf("Hip Hop"), chill.genres)
        assertEquals(listOf("90s hip hop party"), chill.search)
        assertTrue(chill.energyEnd < 7)
        assertEquals(null, DjPrompt.scrub(DjIntent(title = "Brighter Study")))
        assertEquals(listOf("gym"), DjPrompt.scrub(DjIntent(title = "Gym", search = listOf("80s workout rock", "gym")))!!.search)
    }
}
