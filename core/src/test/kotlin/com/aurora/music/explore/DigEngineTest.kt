package com.aurora.music.explore

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DigEngineTest {
    private fun song(artist: String, title: String = "Song of $artist", genre: String = "") = Song("$artist/$title", title, artist, "", "", 200, genre = genre)
    private val seed = song("Seed")
    // two crowds around the seed that never play each other
    private val warm = (1..12).map { song("Warm $it") }
    private val cold = (1..12).map { song("Cold $it") }

    private val DigEngine.origin get() = origins.first()
    private fun DigEngine.find(song: Song) = finds.getValue(ExploreEngine.trackKey(song))
    private fun DigEngine.play(from: Song, songs: List<Song>) = hear(if (from === seed) origin else find(from), songs, "yt", 1.0)
    private fun DigEngine.put(song: Song) = find(song).also(::show)
    private fun DigEngine.count(song: Song, plays: Long?) = find(song).let { it.plays = plays; it.counted = true }
    private fun mixed() = DigEngine(seed).apply {
        dials = DigDials(similarity = 60, popularity = null)
        play(seed, warm.zip(cold) { a, b -> listOf(a, b) }.flatten())
        warm.forEach { from -> play(from, warm.filter { it != from }) }
        cold.forEach { from -> play(from, cold.filter { it != from }) }
    }
    private fun List<DigEngine.Ranked>.share(of: List<Song>) = count { r -> of.any { it.artist == r.find.song.artist } } / size.toDouble()

    @Test fun aNoTurnsAwayFromEverythingLikeIt() {
        val engine = mixed()
        assertEquals("both crowds are in play at first", 0.5, engine.best(12).share(warm), 0.35)
        engine.judge(engine.put(warm[0]), liked = false)
        assertEquals("the other crowd leads", 1.0, engine.best(6).share(cold), 0.0)
    }

    @Test fun aYesGoesOnThatWay() {
        val engine = mixed()
        engine.judge(engine.put(warm[0]), liked = true)
        assertTrue(engine.best(6).share(warm) > 0.8)
        engine.judge(engine.put(warm[1]), liked = true)
        assertEquals(1.0, engine.best(6).share(warm), 0.0)
        assertEquals("the closest song of yours is named", 1, engine.cameFrom(engine.find(warm[5])).second)
    }

    @Test fun aPlaylistIsLookedAtFromMoreOfItsSongsAsItGoesOn() {
        val had = (1..8).map { song("Had $it") }
        val engine = DigEngine(had).apply { dials = DigDials(similarity = 60, popularity = null) }
        assertEquals("a few to begin with", had.take(4), engine.plan().radios.map { it.song })
        engine.hear(engine.origins[0], warm.take(6) + song("Had 1", "Another"), "yt", 1.0)
        engine.hear(engine.origins[1], cold.take(6) + had[5], "yt", 1.0)
        val best = engine.best(20).map { it.find.song }
        assertTrue("what it has is no find", best.none(had::contains))
        assertTrue("one of its artists can come back", best.any { it.title == "Another" })
        assertEquals("each find goes back to the song it was next to", had[1], engine.cameFrom(engine.find(cold[2])).first)
        repeat(2) { engine.judge(engine.put(warm[it]), liked = true) }
        assertTrue(engine.plan().radios.any { it.song == had[4] })
    }

    @Test fun anAlbumLeadsAwayFromWhoeverItIsBy() {
        val had = (1..4).map { song("Had", "Track $it") }
        val engine = DigEngine(had, lead = ExploreEngine.artistKey("Had")).apply { dials = DigDials(similarity = 60, popularity = null) }
        engine.hear(engine.origins[0], warm.take(4) + song("Had", "Another"), "yt", 1.0)
        val best = engine.best(20).map { it.find.song }
        assertTrue(warm.take(4).all(best::contains))
        assertTrue(best.none { it.artist == "Had" })
    }

    @Test fun takingAnAnswerBackLeavesNoTrace() {
        val engine = mixed()
        val before = engine.best(10).map { it.find.key }
        engine.judge(engine.put(warm[0]), liked = false)
        assertNotEquals(before, engine.best(10).map { it.find.key })
        assertEquals(warm[0], engine.takeBack()?.find?.song)
        assertEquals(before, engine.best(10).map { it.find.key })
    }

    @Test fun whatComesNextIsKnownBeforeTheAnswer() {
        val engine = mixed()
        engine.put(warm[0])
        val yes = engine.after(true).single().find
        val no = engine.after(false).single().find
        assertNotEquals(yes.key, no.key)
        assertEquals("looking ahead changes nothing", warm[0], engine.shown?.song)
        engine.judge(engine.find(warm[0]), liked = false)
        assertEquals(no.key, engine.best().single().find.key)
    }

    @Test fun thePopularityDialFindsTheUnknown() {
        val engine = DigEngine(seed)
        engine.dials = DigDials(similarity = 70, popularity = 10)
        engine.play(seed, warm.take(6))
        warm.take(6).forEachIndexed { i, s -> engine.count(s, listOf(900_000_000L, 40_000_000L, 2_000_000L, 90_000L, 4_000L, 700L)[i]) }
        assertEquals(setOf(warm[4], warm[5]), engine.best(2).map { it.find.song }.toSet())
        engine.dials = DigDials(similarity = 70, popularity = 95)
        assertEquals(warm[0], engine.best().single().find.song)
    }

    @Test fun aSongNobodyCountsIsNoUnknownSong() {
        val engine = DigEngine(seed)
        engine.dials = DigDials(similarity = 70, popularity = 10)
        engine.play(seed, warm.take(2))
        engine.count(warm[0], null)
        engine.count(warm[1], 90_000)
        assertEquals(listOf(warm[1]), engine.best(5).map { it.find.song })
        assertFalse("not until it was compared", engine.ready(engine.find(warm[1])))
        engine.countless = true
        assertEquals("with nobody to ask it is as good as any", 2, engine.best(5).size)
    }

    @Test fun whatAHitsRadioPlaysIsTakenForAHit() {
        val engine = DigEngine(seed)
        engine.dials = DigDials(similarity = 70, popularity = 10)
        engine.origin.plays = 900_000_000
        engine.play(seed, warm.take(6))
        engine.count(warm[5], 60_000)
        assertEquals("counted and not too far off", warm[5], engine.best().single().find.song)
        assertEquals(warm[5], engine.plan().versions.single().song)
        assertEquals("the way down", warm[5], engine.plan().let { it.radios.drop(it.must) }.first().song)
    }

    @Test fun nothingIsOfferedTwiceNorTheSameArtistInARow() {
        val engine = DigEngine(seed)
        engine.dials = DigDials(popularity = null)
        val more = (1..3).map { song("Warm 1", "Other $it") }
        engine.play(seed, listOf(warm[0]) + more + warm.drop(1).take(6))
        engine.judge(engine.put(warm[0]), liked = true)
        val next = engine.best(20).map { it.find.song }
        assertFalse(warm[0] in next)
        assertTrue(next.none { it.artist == "Warm 1" })
        assertTrue("a song by the artist you started from is no find", engine.apply { play(warm[1], listOf(song("Seed", "Another"))) }.best(30).none { it.find.song.artist == "Seed" })
    }

    @Test fun songsYouKnowStillLeadToOthers() {
        val engine = DigEngine(seed, leaveOut = { it.song.artist == "Warm 1" })
        engine.dials = DigDials(similarity = 50, popularity = null)
        engine.play(seed, listOf(warm[0]))
        engine.play(warm[0], listOf(cold[0]))
        assertEquals(listOf(cold[0]), engine.best(5).map { it.find.song })
        assertEquals(seed to 2, engine.cameFrom(engine.find(cold[0])))
    }

    @Test fun similarityFallsWithEveryStep() {
        val engine = DigEngine(seed)
        engine.play(seed, listOf(warm[0]))
        engine.play(warm[0], listOf(warm[1]))
        engine.play(warm[1], listOf(warm[2]))
        val along = warm.take(3).map { engine.similarity(engine.find(it)) }
        assertEquals(along.sortedDescending(), along)
        assertTrue("$along", along[0] - along[2] > 10)
        engine.dials = DigDials(similarity = 95, popularity = null)
        assertEquals(warm[0], engine.best().single().find.song)
        engine.dials = DigDials(similarity = 5, popularity = null)
        assertEquals(warm[2], engine.best().single().find.song)
    }

    @Test fun theSoundDialsWantWhatTheyAskFor() {
        val engine = DigEngine(seed)
        engine.play(seed, warm.take(4))
        val print = FloatArray(51)
        listOf(20 to 5, 80 to 5, 20 to 90, 80 to 90).forEachIndexed { i, (energy, vocals) -> engine.find(warm[i]).let { it.sound = SoundTraits(energy, vocals, 90 + i * 20, print); it.heard = true } }
        engine.dials = DigDials(popularity = null, energy = 20, vocals = 5)
        assertEquals(warm[0], engine.best().single().find.song)
        engine.dials = DigDials(popularity = null, energy = 80, vocals = 90)
        assertEquals(warm[3], engine.best().single().find.song)
        engine.dials = DigDials(popularity = null, tempo = DigScale.tempo(110))
        assertEquals(warm[1], engine.best().single().find.song)
        assertFalse("a song nobody listened to yet waits", engine.ready(engine.find(warm[0]).also { it.heard = false }))
        assertTrue(engine.apply { deaf = true }.ready(engine.find(warm[0])))
    }

    @Test fun whatWasAnsweredBeforeStaysAway() {
        val past = DigPast(songs = setOf(ExploreEngine.trackKey(warm[0])), disliked = mapOf(ExploreEngine.artistKey("Warm 2") to 3))
        val engine = DigEngine(seed, past = past)
        engine.dials = DigDials(popularity = null)
        engine.play(seed, warm.take(5))
        val order = engine.best(5).map { it.find.song }
        assertFalse(warm[0] in order)
        assertEquals("an artist you keep turning down comes last", warm[1], order.last())
    }

    @Test fun theRadiosOfTheSeedAndTheLikedAreAskedFirst() {
        val engine = DigEngine(seed)
        assertEquals(listOf(engine.origin), engine.plan().radios)
        engine.play(seed, warm)
        engine.judge(engine.put(warm[3]), liked = true)
        val plan = engine.plan()
        assertEquals(warm[3], plan.radios.first().song)
        assertEquals(1, plan.must)
        assertTrue(plan.counts.isNotEmpty())
        assertTrue(engine.ask(engine.origin, "yt"))
        assertFalse(engine.ask(engine.origin, "yt"))
    }

    @Test fun playsAndTempoLandOnTheirDials() {
        assertEquals(1, DigScale.popularity(300))
        assertEquals(100, DigScale.popularity(3_000_000_000))
        assertTrue(DigScale.popularity(1_000_000) in 45..55)
        assertEquals("3.1K", DigScale.plays(3_100))
        assertEquals("2.1B", DigScale.plays(2_100_000_000))
        for (bpm in listOf(60, 95, 128, 180)) assertEquals(bpm.toDouble(), DigScale.bpm(DigScale.tempo(bpm)).toDouble(), 1.0)
        assertEquals(DigDials(), DigDials().with(DigDial.SIMILARITY, null))
        assertEquals(100, DigDials().with(DigDial.ENERGY, 400).energy)
    }
}
