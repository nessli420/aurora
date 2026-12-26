package com.aurora.music.explore

import com.aurora.music.data.PlayEvent
import com.aurora.music.foryou.MixClock
import com.aurora.music.model.Album
import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ExploreEngineTest {
    private val now = 1_795_032_000_000L
    private val clock = MixClock(now, 0)

    private fun song(artist: String, title: String, id: String = "$artist/$title", genre: String = "") = Song(id, title, artist, "", "", 200, genre = genre)
    private fun play(song: Song, daysAgo: Int, album: String = "", listened: Long? = null) =
        PlayEvent(song.id, song.title, song.artist, album, if (album.isEmpty()) "" else "album-$album", "", "", song.durationSec, now - daysAgo * MixClock.DAY, listened)

    private fun album(id: String, title: String, artist: String, year: Int = 0, playCount: Int = 0) = Album(id, title, artist, "", year, 9, playCount = playCount)

    private fun often(vararg artists: Pair<String, Int>) = artists.flatMap { (artist, times) -> (1..times).map { play(song(artist, "Hit ${it % 4}"), it % 20 + 1) } }
    private fun taste(events: List<PlayEvent>, liked: List<Song> = emptyList()) = ExploreEngine.Taste(events, clock, liked = liked)

    @Test fun someoneNextToSeveralOfYourArtistsIsCloserThanSomeoneNextToOne() {
        val taste = taste(often("Ava" to 20, "Bo" to 15, "Cy" to 10))
        val anchors = taste.anchors()
        assertEquals(listOf("Ava", "Bo", "Cy"), anchors.map { it.name })
        val shared = listOf("Dee", "Eli", "Fay").map { song(it, "One") }
        val map = ExploreEngine.neighbours(anchors, listOf(
            Echo("ava", "yt", 1.0, listOf(song("Gus", "Solo")) + shared),
            Echo("bo", "yt", 1.0, shared + song("Hal", "Solo")),
        ), taste)
        assertEquals(setOf("Dee", "Eli", "Fay"), map.filter { it.ring == 1 }.map { it.name }.toSet())
        assertEquals(setOf("Gus", "Hal"), map.filter { it.ring == 2 }.map { it.name }.toSet())
        assertEquals("the one you play more leads", listOf("ava", "bo"), map.first { it.name == "Dee" }.near.sorted())
        assertEquals(1f, map.maxOf { it.strength }, 0.001f)
    }

    @Test fun whatYouKnowHidOrDroppedIsNoDiscovery() {
        val events = often("Ava" to 20, "Bo" to 15) + play(song("Dee", "Heard once"), 3) + play(song("Skipped", "Left early"), 2, listened = 4_000)
        val taste = taste(events)
        val anchors = taste.anchors()
        val radio = listOf(song("Bo", "New from Bo"), song("Dee", "Heard once"), song("Dee", "Unheard"), song("Skipped", "Left early"), song("Gone", "Song"), song("Blocked", "Song"))
        val map = ExploreEngine.neighbours(anchors.take(1), listOf(Echo("ava", "yt", 1.0, radio)), taste, dismissed = setOf("gone"), hidden = { it.artist == "Blocked" })
        assertEquals("someone you play often is not next door", setOf("Dee"), map.map { it.name }.toSet())
        assertEquals(listOf("Unheard"), map.single().songs.map { it.title })
    }

    @Test fun duetsAndDoubtfulUploadsIntroduceNobody() {
        val taste = taste(often("Ava" to 20, "Bo" to 15))
        val radio = listOf(song("Dee & Ava", "Duet"), song("Eli", "Hit (Slowed + Reverb)"), song("Fay", "Slowed Down"), song("Gus, Ava & Hal", "Together").copy(artistId = "ava-page"),
            song("Ivy, Jon", "Both").copy(artistId = "jon-page"), song("Ivy", "Alone").copy(artistId = "ivy-page"),
            song("Kit", "Lou Reed - Hit (lyrics)"), song("Max", "Max - Hit (Official Video)"), song("Nia", "Hit - Radio Edit"))
        val map = ExploreEngine.neighbours(taste.anchors(), listOf(Echo("ava", "yt", 1.0, radio)), taste)
        assertEquals(setOf("Fay", "Gus", "Ivy", "Max", "Nia"), map.map { it.name }.toSet())
        assertEquals("a shared song says nothing about whose page it opens", "", map.first { it.name == "Gus" }.artistId)
        assertEquals("ivy-page", map.first { it.name == "Ivy" }.artistId)
        assertEquals("nor a second place in the middle", listOf("Ava", "Bo & Cy"), taste(often("Ava" to 20, "Bo & Cy" to 8, "Ava & Bo" to 5)).anchors().map { it.name })
    }

    @Test fun aServersGuessesWeighLessThanWhatCataloguesAgreeOn() {
        val taste = taste(often("Ava" to 20))
        val map = ExploreEngine.neighbours(taste.anchors(), listOf(
            Echo("ava", "server", 0.25, listOf(song("Random", "A"))), Echo("ava", "yt", 1.0, listOf(song("Dee", "A"))), Echo("ava", "sp", 1.0, listOf(song("Dee", "B"))),
        ), taste)
        assertEquals(listOf("Dee", "Random"), map.map { it.name })
        assertEquals(2, map.first().songs.size)
        assertTrue(map.first().strength > map.last().strength * 4)
    }

    @Test fun theArtistsYouPlayMostStayAndTheOthersTurnOver() {
        val taste = taste(often(*(1..30).map { "Artist ${'A' + it % 26}$it" to 40 - it }.toTypedArray()))
        val today = taste.anchors(0)
        val again = taste.anchors(1)
        assertEquals(ExploreEngine.ANCHORS, today.size)
        assertEquals(today.take(5).map { it.key }, again.take(5).map { it.key })
        assertFalse(today.map { it.key } == again.map { it.key })
        assertEquals("the same day is the same page", today.map { it.key }, taste.anchors(0).map { it.key })
        assertEquals(1.0, today.first().love, 0.0001)
        assertFalse(taste.anchors(0, dismissed = setOf(today.first().key)).any { it.key == today.first().key })
    }

    @Test fun withoutPlaysTheLikesStandInAndWithoutThoseThereIsNothing() {
        val liked = taste(emptyList(), listOf(song("Ava", "One"), song("Ava", "Two"), song("Bo", "One")))
        assertEquals(ExploreBasis.LIKES, liked.basis)
        assertEquals("Ava", liked.anchors().first().name)
        assertTrue(liked.knows("ava"))
        assertEquals(ExploreBasis.NOTHING, taste(emptyList()).basis)
        assertTrue(taste(emptyList()).anchors().isEmpty())
    }

    @Test fun anAlbumIsStartedUntilMostOfItWasHeard() {
        val tracks = (1..10).map { song("Ava", "Track $it") }
        val events = tracks.take(3).map { play(it, 2, album = "First") } + play(tracks[3], 1, album = "First", listened = 3_000)
        val taste = taste(events)
        val open = ExploreEngine.openAlbums(taste, 5).single()
        val started = ExploreEngine.started(open, tracks, taste)!!
        assertEquals("a skip is heard too, there is no going back to it", 4 to 10, started.heard to started.total)
        assertEquals("Track 5", started.rest.first().title)
        assertNull("too short", ExploreEngine.started(open, tracks.take(4), taste))
        assertNull("as good as heard", ExploreEngine.started(open, tracks.take(5), taste))
    }

    @Test fun releasesAreThisYearsAndNotTheOnesYouPlayed() {
        val taste = taste(often("Ava" to 9) + play(song("Ava", "Song"), 1, album = "Played"))
        val albums = listOf(album("1", "Old", "Ava", 2019), album("2", "New", "", 2026), album("3", "Played (Deluxe Edition)", "Ava", 2026), album("4", "Undated", "Ava"))
        val pages = mapOf("ava" to ExploreEngine.ArtistPage("a", "", emptyList(), albums))
        val found = ExploreEngine.releases(taste.anchors(), pages, taste, 2026, 6)
        assertEquals(listOf("New" to "Ava"), found.map { it.album.title to it.album.artist })
        assertEquals("december is still new in january", 1, ExploreEngine.releases(taste.anchors(), pages, taste, 2027, 1).size)
        assertTrue(ExploreEngine.releases(taste.anchors(), pages, taste, 2027, 6).isEmpty())
    }

    @Test fun waitingAlbumsStartWithTheArtistsAroundYou() {
        val taste = taste(often("Ava" to 9))
        val map = ExploreEngine.home(taste.anchors(), taste = taste) + MapArtist("dee", "Dee", 1, 0.9f, listOf("ava"))
        val library = listOf(album("1", "Else", "Zed"), album("2", "Near", "Dee"), album("3", "Yours", "Ava"), album("4", "Known", "Ava", playCount = 3),
            album("5", "Yours 2", "Ava"), album("6", "Yours 3", "Ava"))
        val waiting = ExploreEngine.waiting(library, map, taste, 1, 10)
        assertEquals("two of an artist at most, what was played not at all", listOf("Ava", "Ava", "Dee", "Zed"), waiting.map { it.artist })
    }

    @Test fun aTrailLeavesTheArtistsItStartedWith() {
        val taste = taste(often("Ava" to 9))
        val radio = listOf(song("Ava", "New"), song("Near", "Song"), song("Far", "Song"), song("Gone", "Song"))
        assertEquals("Far", ExploreEngine.nextStep(radio, setOf("ava"), setOf("near"), taste)?.artist)
        assertEquals("a known name is better than an end", "Near", ExploreEngine.nextStep(radio.take(2), setOf("ava"), setOf("near"), taste)?.artist)
        assertNull(ExploreEngine.nextStep(radio, setOf("ava", "near", "far"), emptySet(), taste, dismissed = setOf("gone")))
    }

    private val wide: List<MapArtist> = (1..10).map { MapArtist("home$it", "Home $it", 0, 1f - it * 0.08f) } +
        (1..14).map { MapArtist("near$it", "Near $it", 1, 1f - it * 0.06f, listOf("home${it % 10 + 1}", "home${(it + 1) % 10 + 1}")) } +
        (1..20).map { MapArtist("one$it", "One $it", 2, 0.9f - it * 0.04f, listOf("home${it % 10 + 1}")) } +
        (1..12).map { MapArtist("far$it", "Far $it", 3, 1f - it * 0.05f, listOf("one${it % 20 + 1}")) }

    @Test fun everyoneOnTheMapHasSomeoneWhoLeadsThere() {
        for (reach in Reach.entries) for (count in listOf(8, 14, 26)) {
            val shown = ExploreEngine.shown(wide, reach, count)
            val keys = shown.mapTo(HashSet()) { it.key }
            assertTrue("$reach $count: ${shown.size}", shown.size in count / 2..count)
            assertEquals(shown.size, keys.size)
            assertTrue("$reach has you in it", shown.any { it.ring == 0 })
            shown.filter { it.ring > 0 }.forEach { a -> assertTrue("$reach $count: ${a.name} leads nowhere", a.near.any { it in keys }) }
            assertTrue("$reach $count shows its farthest ring", shown.any { it.ring == reach.rings.last })
        }
    }

    @Test fun nobodyOnTheMapIsCoveredOrCutOff() {
        for ((width, height) in listOf(343f to 420f, 780f to 440f, 1100f to 480f)) for (reach in Reach.entries) {
            val cellW = if (width < 400) 84f else 104f
            val cellH = if (width < 400) 82f else 96f
            val count = ExploreMapLayout.capacity(width, height, cellW, cellH)
            val shown = ExploreEngine.shown(wide, reach, count)
            val spots = ExploreMapLayout.place(shown, reach, width, height, cellW, cellH)
            assertTrue("$width $reach: ${spots.size} of ${shown.size}", spots.size >= shown.size - 1)
            spots.values.forEach { assertTrue(it.x >= cellW / 2 - 0.1f && it.x <= width - cellW / 2 + 0.1f && it.y >= cellH / 2 - 0.1f && it.y <= height - cellH / 2 + 0.1f) }
            val all = spots.values.toList()
            for (i in all.indices) for (j in 0 until i) assertTrue(abs(all[i].x - all[j].x) >= cellW - 0.5f || abs(all[i].y - all[j].y) >= cellH - 0.5f)
            assertEquals("the same map every time", spots, ExploreMapLayout.place(shown, reach, width, height, cellW, cellH))
        }
        assertTrue(ExploreMapLayout.place(wide, Reach.NEAR, 50f, 50f, 84f, 82f).isEmpty())
    }

    @Test fun firstListensTakeTurnsBetweenArtists() {
        val map = listOf(MapArtist("ava", "Ava", 0, 1f), MapArtist("dee", "Dee", 1, 0.9f, listOf("ava"), songs = (1..4).map { song("Dee", "$it") }),
            MapArtist("eli", "Eli", 2, 0.5f, listOf("ava"), songs = (1..4).map { song("Eli", "$it") }))
        val page = ExplorePage("a", 1, map = map, listens = ExploreEngine.listens(map, setOf(Explore.songMark(song("Dee", "1")))))
        assertEquals(listOf("Dee 2", "Eli 1", "Dee 3", "Eli 2"), page.listens(Reach.FURTHER).map { "${it.song.artist} ${it.song.title}" })
        assertEquals(listOf("Dee", "Dee"), page.listens(Reach.NEAR).map { it.song.artist })
        assertEquals(listOf("Ava"), page.listens.first().near)
        assertEquals(listOf("Ava"), page.leading(map[1]))
    }

    @Test fun genresComeFromWhatIsTagged() {
        val taste = taste(often("Ava" to 9))
        val genres = ExploreEngine.genres(taste.anchors(), listOf(song("Ava", "x", genre = "Shoegaze; Dream pop")), listOf(Echo("ava", "sv", 0.2, listOf(song("Dee", "y", genre = "shoegaze")))), 5)
        assertEquals("Shoegaze", genres.first().name)
        assertEquals(2, genres.size)
    }
}
