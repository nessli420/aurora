package com.aurora.music.explore

import com.aurora.music.data.DetailData
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.EverySource
import com.aurora.music.data.HomeData
import com.aurora.music.data.LocalStore
import com.aurora.music.data.Lyrics
import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MergedBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlayEvent
import com.aurora.music.data.PlayHistoryStore
import com.aurora.music.data.SearchResults
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.heldFor
import com.aurora.music.data.remote.MusicIndex
import com.aurora.music.foryou.MIX_KIND
import com.aurora.music.foryou.MixClock
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DigTest {
    @get:Rule val temp = TemporaryFolder()
    private val time = 1_795_032_000_000L
    private val server = Session("https://home.invalid", "listener", "salt", "token", ServerType.SUBSONIC, "user")

    private fun song(id: String, artist: String, title: String) = Song(id, title, artist, "Album of $artist", "", 200, albumId = "al-$id")

    // two crowds, each playing only its own
    private val warm = (1..14).map { song("w$it", "Warm $it", "Tune w$it") }
    private val cold = (1..14).map { song("c$it", "Cold $it", "Tune c$it") }
    private val seed = song("seed", "Seed", "Start").copy(artistId = "ar-seed")

    private open inner class Source(override val session: Session, val songs: List<Song>) : MediaBackend {
        var down = false
        var editable = true
        val asked: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
        val hearts: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
        val lists = LinkedHashMap<String, MutableList<String>>()
        protected fun <T> say(what: String, value: T): T { asked += what; if (down) throw java.io.IOException("down"); return value }
        override val signedIn get() = !session.isGuest
        override val likesOnDevice get() = session.isGuest
        override fun likesLocally(id: String) = session.isGuest
        override suspend fun ping() = true
        override suspend fun home() = HomeData()
        override suspend fun allAlbums() = emptyList<Album>()
        override suspend fun allArtists() = emptyList<Artist>()
        override suspend fun allPlaylists() = lists.map { (id, tracks) -> Playlist(id, "List $id", "", "", tracks.size, 0) }
        override suspend fun allSongs() = songs
        override suspend fun starredSongs() = songs.filter { it.id in hearts }
        override suspend fun starredCount() = hearts.size
        override suspend fun starredIds() = hearts.toSet()
        override suspend fun likedSongIds(ids: List<String>) = ids.filterTo(HashSet()) { it in hearts }
        override suspend fun songFor(id: String) = songs.firstOrNull { it.id == id }
        override suspend fun search(query: String) = say("search $query", SearchResults(songs = songs.filter { query.contains(it.title.lowercase(), true) }))
        override suspend fun scrobble(id: String) = Unit
        override suspend fun radio(seedId: String): List<Song> = say("radio $seedId", emptyList())
        override suspend fun createPlaylist(name: String) = false
        override suspend fun addToPlaylist(playlistId: String, trackIds: List<String>) = lists[playlistId]?.addAll(trackIds) == true
        override suspend fun removeFromPlaylist(playlistId: String, trackIds: List<String>) = lists[playlistId]?.removeAll(trackIds.toSet()) == true
        override suspend fun updatePlaylist(id: String, name: String?, comment: String?) = false
        override suspend fun deletePlaylist(id: String) = false
        override suspend fun setStarred(id: String, starred: Boolean, kind: String) = if (starred) { hearts += id; true } else { hearts -= id; true }
        override suspend fun detail(kind: String, id: String): DetailData? = lists[id]?.let { ids -> DetailData(DetailInfo("List $id", "", "", 0, false, ids.size, kind, editable = editable), songs.filter { it.id in ids }) }
        override suspend fun serverLyrics(song: Song): Lyrics? = null
        override fun streamUrl(songId: String, maxBitrate: Int, lossless: Boolean) = "aurora-yt://$songId"
        override fun coverArtUrl(id: String, size: Int) = ""
    }

    private inner class Catalogue : Source(Session.guest(ServerType.YOUTUBE_MUSIC, "Guest"), listOf(seed) + warm + cold) {
        var quiet: (String) -> Boolean = { false }
        override suspend fun radio(seedId: String) = say("radio $seedId", if (quiet(seedId)) throw java.io.IOException("refused").also { asked += "radio $seedId" } else when (seedId.first()) {
            's' -> warm.zip(cold) { a, b -> listOf(a, b) }.flatten().take(12)
            'w' -> warm.filter { it.id != seedId }
            else -> cold.filter { it.id != seedId }
        })
    }

    // listeners' uploads, each with a count of its own
    private inner class Uploads(songs: Map<Song, Long>, val near: List<Song>, val elsewhere: Int = 1) : Source(Session.guest(ServerType.SOUNDCLOUD, "Guest"), songs.keys.toList()) {
        private val counts = songs.mapKeys { it.key.id }
        override fun plays(id: String) = counts[id]
        override fun reach(id: String) = counts[id]?.times(elsewhere)
        override suspend fun radio(seedId: String) = say("radio $seedId", if (seedId == "99") near else emptyList())
    }

    private inner class World(owned: List<Song> = listOf(song("mine-w1", "Warm 1", "Tune w1"), song("mine-x", "Mine", "Mine")), uploads: Uploads? = null, library: (Source) -> MediaBackend = { it }) {
        val dir: File = temp.newFolder()
        val own = Source(server, owned).also { it.lists["pl-1"] = ArrayList() }
        val open = Catalogue()
        val active = library(own)
        // called whenever the dig looks at the sources, and whenever it asks for the time
        var looked: () -> Unit = {}
        var asked: () -> Unit = {}
        val sources = EverySource({ active }, { looked(); listOf(server) }, { null }) { if (it.type == ServerType.YOUTUBE_MUSIC) open else uploads?.takeIf { up -> up.session.type == it.type } }
        val history = PlayHistoryStore(dir)
        val store = LocalStore(dir)
        val repository = MusicRepository({ active }, DownloadManager(dir, { "file://$it" }, { null }), mixes = { id -> own.detail(MIX_KIND, id) }, ownPlaylists = store, outside = { sources.outside(it) })
        var plays: (String) -> Long = { 2_000 }
        var ear: SongEar = Deaf
        var state = ExploreState()
        fun service() = Dig(repository, sources, history, File(dir, "dig.json"), object : SongEar {
            override fun open(asked: Boolean) = ear.open(asked)
            override suspend fun hear(song: Song) = ear.hear(song)
        }, object : MusicIndex {
            override suspend fun album(id: String) = (warm + cold + seed + elsewhere).filter { it.albumId == id }.map { it.copy(artist = "", albumId = "", artistId = "") to plays(it.id) }
            override suspend fun artist(id: String) = pages(id)
            override suspend fun versions(id: String) = others(id)
        }, { state }, now = { asked(); time })
        var elsewhere = emptyList<Song>()
        var others: (String) -> List<Pair<Song, Long>> = { emptyList() }
        var pages: (String) -> MusicIndex.Page = { MusicIndex.Page(emptyList(), emptyList()) }
        val dig = service()
        val start = there(seed)

        // a song of the catalogue as the rest of the app knows it
        fun there(song: Song) = sources.all().first { it.isCatalogue }.known(song)

        fun digging(dials: DigDials = DigDials(60, null), places: List<DigPlace> = emptyList()): DigState {
            dig.start(start)
            wait { it.places != null && !it.measuring }
            DigDial.entries.forEach { dig.set(it, dials[it]) }
            dig.choose(places)
            dig.dig()
            // there may be nothing to follow a no
            return wait { it.card != null }
        }

        fun wait(until: (DigState) -> Boolean): DigState = runBlocking { withTimeout(20_000) { dig.state.first(until) } }
        // once nothing changes on the table any more
        fun settled(): DigState = runBlocking { withTimeout(20_000) {
            var last = dig.state.value
            while (true) {
                kotlinx.coroutines.delay(300)
                val now = dig.state.value
                if (now === last) break
                last = now
            }
            last
        } }
        fun place(kind: DigPlace.Kind, source: ServerType) = dig.state.value.places!!.first { p -> p.kind == kind && sources.all().first { it.key == p.source }.type == source }
    }

    private object Deaf : SongEar {
        override fun open(asked: Boolean) = false
        override suspend fun hear(song: Song): SoundTraits? = null
    }

    private fun crowd(card: DigCard?) = card!!.song.artist.substringBefore(' ')

    @Test fun aNoGoesTheOtherWayAndAYesGoesOn() {
        val w = World()
        w.digging()
        w.wait { it.ifLiked != null && it.ifDisliked != null }
        val first = w.settled()
        assertFalse("something else is ready for a no", first.ifLiked!!.key == first.ifDisliked!!.key)
        assertNotEquals(crowd(first.card), crowd(first.ifDisliked))
        w.dig.answer(liked = false)
        assertEquals("what was shown behind it comes up at once", first.ifDisliked!!.key, w.dig.state.value.card!!.key)
        val second = w.wait { it.ifLiked != null }
        assertEquals(crowd(second.card), crowd(second.ifLiked))
        w.dig.answer(liked = true)
        val third = w.wait { it.answers.size == 2 && it.ifLiked != null }
        assertEquals(crowd(second.card), crowd(third.card))
        assertEquals(listOf(second.card!!.song), third.kept)
        assertEquals(3, (third.answers.map { it.card.key } + third.card!!.key).distinct().size)
    }

    @Test fun anAnswerCanBeTakenBack() {
        val w = World()
        w.digging()
        val first = w.wait { it.ifLiked != null && it.ifDisliked != null }
        w.dig.answer(liked = false)
        w.wait { it.ifLiked != null }
        w.dig.undo()
        assertEquals(first.card!!.key, w.dig.state.value.card!!.key)
        assertTrue(w.dig.state.value.answers.isEmpty())
        val again = w.wait { it.ifLiked != null && it.ifDisliked != null }
        assertEquals(crowd(first.ifDisliked), crowd(again.ifDisliked))
    }

    @Test fun likedSongsGoToEveryPlaceYouPicked() {
        val w = World()
        w.digging()
        val hearts = w.place(DigPlace.Kind.LIKED, ServerType.YOUTUBE_MUSIC)
        val theirs = w.place(DigPlace.Kind.LIKED, ServerType.SUBSONIC)
        val list = w.place(DigPlace.Kind.PLAYLIST, ServerType.SUBSONIC)
        w.dig.choose(listOf(hearts, theirs, list, DigPlace(DigPlace.Kind.NEW, title = "Found")))
        // on until the one your server has too, and one it hasn't
        while (w.dig.state.value.kept.none { it.title == "Tune w1" } || w.dig.state.value.kept.size < 2) {
            w.wait { it.card != null }
            w.dig.answer(liked = true)
            if (w.dig.state.value.answers.size > 20) break
        }
        val done = w.wait { s -> s.answers.filter { it.liked }.all { a -> a.saved.size == 4 && DigSaved.SAVING !in a.saved.values } }
        val made = done.chosen.single { it.source == SongKeeper.OURS }
        assertEquals("the new playlist is made once", DigPlace.Kind.PLAYLIST, made.kind)
        assertEquals(1, w.store.playlists().size)
        for (answer in done.answers.filter { it.liked }) {
            assertEquals(DigSaved.SAVED, answer.saved[hearts.key])
            assertEquals(DigSaved.SAVED, answer.saved[made.key])
            val there = if (answer.card.song.title == "Tune w1") DigSaved.SAVED else DigSaved.NOT_THERE
            assertEquals(there, answer.saved[theirs.key])
            assertEquals(there, answer.saved[list.key])
        }
        assertEquals(done.kept.size, w.open.hearts.size)
        if (done.kept.any { it.title == "Tune w1" }) { assertEquals(setOf("mine-w1"), w.own.hearts); assertEquals(listOf("mine-w1"), w.own.lists["pl-1"]) }
        val page = runBlocking { w.repository.detail("playlist", made.id)!! }
        assertEquals("songs of any source are in it", done.kept.map { it.title }, page.tracks.map { it.title })
    }

    @Test fun aSongGoesToThePlacesItsAnswerNames() {
        val w = World()
        w.digging()
        val hearts = w.place(DigPlace.Kind.LIKED, ServerType.YOUTUBE_MUSIC)
        w.dig.choose(listOf(hearts))
        // the places change while the answer is taken down, as they do when the new playlist gets made just then
        val here = Thread.currentThread()
        w.asked = { if (Thread.currentThread() === here) w.dig.choose(listOf(w.place(DigPlace.Kind.LIKED, ServerType.SUBSONIC))) }
        w.dig.answer(liked = true)
        assertEquals(mapOf(hearts.key to DigSaved.SAVED), w.wait { DigSaved.SAVING !in it.answers.single().saved.values }.answers.single().saved)
    }

    @Test fun theFirstDigEverPutsSongsWhereTheFirstOneIsFrom() {
        val w = World()
        // something else about the dig changes each time the usual place is worked out
        var changes = 0
        w.looked = { if (w.dig.state.value.places != null && changes < 20) w.dig.set(DigDial.SIMILARITY, 50 + changes++) }
        w.dig.start(w.start)
        w.wait { it.places != null && !it.measuring }
        assertEquals(listOf(w.place(DigPlace.Kind.LIKED, ServerType.YOUTUBE_MUSIC)), w.settled().chosen)
    }

    @Test fun takingALikeBackTakesTheSongOutAgain() {
        val w = World()
        w.digging()
        val hearts = w.place(DigPlace.Kind.LIKED, ServerType.YOUTUBE_MUSIC)
        w.dig.choose(listOf(hearts))
        w.dig.answer(liked = true)
        w.wait { it.answers.single().saved[hearts.key] == DigSaved.SAVED }
        assertEquals(1, w.open.hearts.size)
        w.dig.undo()
        runBlocking { withTimeout(5_000) { while (w.open.hearts.isNotEmpty()) kotlinx.coroutines.delay(20) } }
    }

    @Test fun aLikeThatWasThereAlreadyStays() = runBlocking {
        val w = World()
        val keeper = SongKeeper(w.repository, w.sources)
        val song = w.there(warm[2])
        val hearts = keeper.places(song).first { it.kind == DigPlace.Kind.LIKED && it.label.startsWith("YouTube") }
        w.repository.setStarred(song.id, true)
        assertEquals(DigSaved.SAVED, keeper.keep(song, emptyMap(), hearts).saved)
        assertTrue(keeper.drop(song, hearts))
        assertEquals(setOf("w3"), w.open.hearts)
    }

    @Test fun whatYouKnowIsNotOffered() {
        val w = World()
        runBlocking { w.history.restore(warm.take(6).map { PlayEvent(it.id, it.title, it.artist, it.album, "", "", "", 200, time - MixClock.DAY) }) }
        w.state = ExploreState(dismissed = setOf(Explore.ARTIST_MARK + ExploreEngine.artistKey("Cold 1")))
        w.digging()
        val met = ArrayList<String>()
        repeat(12) {
            val s = w.wait { it.card != null || it.end != null }
            s.card?.let { met += it.song.artist; w.dig.answer(liked = true) }
        }
        assertTrue("$met", met.isNotEmpty() && met.none { it in warm.take(6).map(Song::artist) || it == "Cold 1" })
    }

    @Test fun thePopularityDialAsksHowOftenASongWasPlayed() {
        val w = World()
        w.plays = { id -> if (id.last().digitToInt() % 2 == 0) 400_000_000 else 900 }
        val s = w.digging(DigDials(60, 5))
        val shown = ArrayList(listOf(s.card!!))
        repeat(3) { w.dig.answer(liked = it % 2 == 0); shown += w.wait { n -> n.card != null && n.answers.size == it + 1 }.card!! }
        assertTrue(shown.joinToString { "${it.song.id} ${it.traits.plays}" }, shown.all { it.traits.plays == 900L })
    }

    // the first cards of a dig that asks for little known songs
    private fun World.cards(count: Int, popularity: Int = 8): List<DigCard> {
        val shown = ArrayList(listOf(digging(DigDials(60, popularity)).card!!))
        repeat(count - 1) { dig.answer(liked = it % 2 == 0); shown += wait { n -> n.card != null && n.answers.size == it + 1 }.card!! }
        return shown
    }

    @Test fun aCoverIsNoFind() {
        val w = World()
        val asked = Collections.synchronizedList(ArrayList<String>())
        // half of what the radios play are covers of one hit after another
        w.others = { id -> asked += id; if (id.last().digitToInt() % 2 == 0) listOf(song("lost-$id", "Stars", "Tune $id") to 0L, song("clip-$id", "Fans", "Stars - Tune $id (lyrics)") to 90_000_000L) else listOf(song("home-$id", "Fans", "Tune $id (cover)") to 300L) }
        val shown = w.cards(4)
        assertTrue(shown.joinToString { it.song.id }, shown.all { it.song.id.last().digitToInt() % 2 == 1 && it.traits.plays == 2_000L })
        // the dig goes on asking meanwhile
        val sofar = asked.toList()
        assertEquals("nothing is looked up twice", sofar.distinct(), sofar)
    }

    @Test fun theOriginalIsCountedOnAnAlbumThatSaysSo() {
        val w = World()
        w.elsewhere = (warm + cold).flatMap { listOf(song("lost-${it.id}", "Stars", it.title), song("hit-${it.id}", "Stars", it.title)) }
        w.plays = { id -> if (id.startsWith("hit")) 90_000_000 else if (id.startsWith("lost")) 0 else 2_000 }
        w.others = { id -> if (id.last().digitToInt() % 2 == 0) w.elsewhere.filter { it.id.endsWith("-$id") }.map { it to 0L } else emptyList() }
        assertTrue(w.cards(4).all { it.song.id.last().digitToInt() % 2 == 1 })
    }

    @Test fun aSongWithoutACountIsNotPassedOffAsUnknown() {
        val w = World()
        w.plays = { id -> if (id.last().digitToInt() % 2 == 0) 0 else 2_000 }
        assertTrue(w.cards(4).all { it.song.id.last().digitToInt() % 2 == 1 })
    }

    @Test fun aSongIsAsKnownAsItsBestKnownRecording() {
        val w = World()
        w.others = { id -> if (id.last().digitToInt() % 2 == 0) listOf(song("first-$id", (warm + cold).first { it.id == id }.artist, "Tune $id") to 200_000_000L) else emptyList() }
        assertTrue(w.cards(4).all { it.song.id.last().digitToInt() % 2 == 1 })
    }

    @Test fun aLateCountDoesNotMakeAHitUnknownAgain() {
        val w = World()
        val late = CompletableFuture<Song>()
        val compared = CountDownLatch(1)
        // while the first song is counted a page brings its plays too, so it is compared before its own count is there
        w.plays = { id -> if (id != "seed" && late.complete((warm + cold).first { it.id == id })) { compared.await(5, TimeUnit.SECONDS); Thread.sleep(300) }; 2_000 }
        w.pages = { id ->
            if (id == "ar-seed") MusicIndex.Page(emptyList(), listOf(MusicIndex.Related("UCnear", "Near", 900)))
            else MusicIndex.Page(listOf(late.get(5, TimeUnit.SECONDS).copy(id = "page") to 700L), emptyList())
        }
        w.others = { id -> if (id == late.join().id) compared.countDown(); listOf(song("first-$id", (warm + cold).first { it.id == id }.artist, "Tune $id") to 200_000_000L) }
        w.dig.start(w.start)
        w.wait { it.places != null && !it.measuring }
        w.dig.set(DigDial.POPULARITY, 8)
        w.dig.dig()
        assertEquals("all of them are hits", null, w.wait { it.card != null || it.end != null }.card?.song?.title)
    }

    @Test fun aReuploadIsNoFind() {
        fun upload(id: String, by: String, title: String) = Song(id, title, by, "", "", 200)
        val copies = (1..6).map { upload("1$it", "listener$it", "Tune u$it") } + (7..9).map { upload("1$it", "listener$it", "Stars - Tune u$it") } + upload("20", "listener", "Tune u3 (live)")
        val finds = (1..6).map { upload("3$it", "Small $it", "Own $it") }
        val hits = (1..6).map { upload("4$it", "Stars", "Tune u$it") }
        val up = Uploads((copies + finds).associateWith { 50L } + hits.associateWith { 70_000_000L } + (upload("99", "Seed", "Start") to 900L), copies + finds)
        val w = World(uploads = up)
        w.open.quiet = { true }
        val shown = w.cards(4)
        assertTrue(shown.joinToString { it.song.artist + " " + it.song.title }, shown.all { it.song.artist.startsWith("Small") })
    }

    @Test fun whatSoundCloudSlipsInBetweenTheHitsIsNoFind() {
        fun upload(id: String, by: String) = Song(id, "Song $id", by, "", "", 200)
        val near = (1..8).map { upload("3$it", "Near $it") }
        val slipped = upload("50", "Nobody")
        val w = World(uploads = Uploads(near.associateWith { 150_000L } + (slipped to 90L) + (Song("99", "Start", "Seed", "", "", 200) to 900_000L), listOf(slipped) + near))
        w.open.quiet = { true }
        val shown = w.cards(5, popularity = 12)
        assertTrue(shown.joinToString { it.song.artist }, shown.all { it.song.artist.startsWith("Near") })
    }

    @Test fun soundCloudIsNotAskedAboutWhatALabelLeftThere() {
        fun asks(plays: Long, elsewhere: Int): Boolean {
            val near = (1..8).map { Song("3$it", "Song $it", "Near $it", "", "", 200) }
            val up = Uploads(near.associateWith { 2_000L } + (Song("99", "Start", "Seed", "", "", 200) to plays), near, elsewhere)
            World(uploads = up).apply { digging(); settled() }
            return "radio 99" in up.asked
        }
        assertFalse("hardly played there", asks(900, elsewhere = 30))
        assertTrue("played there", asks(9_000, elsewhere = 30))
        assertTrue("at home there", asks(900, elsewhere = 4))
    }

    @Test fun aServiceThatWontCompareIsLeftAlone() {
        val w = World()
        val tries = java.util.concurrent.atomic.AtomicInteger()
        w.others = { tries.incrementAndGet(); throw java.io.IOException("refused") }
        assertEquals(4, w.cards(4).size)
        assertTrue("${tries.get()}", tries.get() <= 12)
    }

    @Test fun theWayToTheUnknownIsThroughTheArtists() {
        val w = World()
        w.plays = { 90_000_000 }
        val asked = Collections.synchronizedList(ArrayList<String>())
        w.pages = { id ->
            asked += id
            when (id) {
                "ar-seed" -> MusicIndex.Page(emptyList(), listOf(MusicIndex.Related("UCbig", "Big", 40_000_000), MusicIndex.Related("UCsmall", "Small", 900), MusicIndex.Related("UCtiny", "Tiny", 120)))
                "UCsmall", "UCtiny" -> MusicIndex.Page((1..4).map { song("$id$it", id.drop(2), "$id song $it").copy(artistId = id) to 700L * it }, listOf(MusicIndex.Related("UCdeep", "Deep", 80)))
                "UCdeep" -> MusicIndex.Page((1..4).map { song("$id$it", "Deep", "$id song $it").copy(artistId = id) to 60L * it }, emptyList())
                else -> MusicIndex.Page(emptyList(), emptyList())
            }
        }
        val first = w.digging(DigDials(60, 8))
        assertTrue(crowd(first.card) in setOf("small", "tiny", "Deep"))
        assertTrue("the ids are the app's own", MERGE_NAMESPACE_SEP in first.card!!.song.id && MERGE_NAMESPACE_SEP in first.card!!.song.artistId)
        assertTrue(first.card!!.traits.plays!! < 3_000)
        w.dig.answer(liked = true)
        w.wait { it.answers.size == 1 && it.card != null }
        w.dig.answer(liked = true)
        w.wait { it.answers.size == 2 && it.card != null }
        assertFalse("nobody asks after the big one: $asked", "UCbig" in asked)
        assertTrue("$asked", "UCdeep" in asked)
    }

    @Test fun aSourceThatKeepsRefusingIsLeftAlone() {
        val w = World()
        w.open.quiet = { it != "seed" }
        w.dig.start(w.start)
        w.wait { !it.measuring }
        w.dig.set(DigDial.POPULARITY, null)
        w.dig.dig()
        repeat(3) { n -> w.wait { it.answers.size == n && (it.card != null || it.end != null) }.card ?: return@repeat; w.dig.answer(liked = true) }
        w.wait { it.end != null || it.card != null }
        assertTrue("${w.open.asked}", w.open.asked.count { it.startsWith("radio") && it != "radio seed" } <= 6)
    }

    @Test fun aServiceThatRefusesToCountIsLeftAlone() {
        val w = World()
        val tries = java.util.concurrent.atomic.AtomicInteger()
        w.plays = { tries.incrementAndGet(); throw java.io.IOException("refused") }
        val s = w.digging(DigDials(60, 5))
        assertEquals(null, s.card!!.traits.plays)
        repeat(4) { n -> w.wait { it.answers.size == n && it.card != null }; w.dig.answer(liked = true) }
        assertTrue("${tries.get()}", tries.get() <= 9)
    }

    @Test fun theDialsForSoundWaitForTheEar() {
        val w = World()
        w.ear = object : SongEar {
            override fun open(asked: Boolean) = true
            override suspend fun hear(song: Song) = SoundTraits(if (song.artist.startsWith("Warm")) 90 else 10, 50, 120, FloatArray(51) { it / 51f })
        }
        val s = w.digging(DigDials(60, null, energy = 5))
        assertEquals("Cold", crowd(s.card))
        assertEquals(10, s.card!!.traits.energy)
        w.ear = Deaf
        w.dig.retry()
        assertTrue("without it the rest goes on", w.wait { it.card != null && it.deaf }.deaf)
    }

    @Test fun silentSourcesAreToldFromAnEmptyRoad() {
        val w = World()
        w.dig.start(w.start)
        w.wait { !it.measuring }
        w.open.down = true
        w.own.down = true
        w.dig.dig()
        assertEquals(DigEnd.NO_ANSWER, w.wait { it.end != null }.end)
        w.open.down = false
        w.own.down = false
        w.dig.retry()
        assertNotNull(w.wait { it.card != null }.card)
    }

    @Test fun theNextDigRemembersTheDialsThePlacesAndTheAnswers() {
        val w = World()
        w.digging(DigDials(40, null, tempo = 30))
        w.dig.choose(listOf(DigPlace(DigPlace.Kind.NEW, title = "Found")))
        val turnedDown = w.dig.state.value.card!!.key
        w.dig.answer(liked = false)
        runBlocking { withTimeout(5_000) { while (turnedDown !in runCatching { File(w.dir, "dig.json").readText() }.getOrDefault("")) kotlinx.coroutines.delay(20) } }
        val again = w.service()
        again.start(w.start)
        runBlocking { withTimeout(10_000) { again.state.first { it.places != null } } }
        assertEquals(DigDials(40, null, tempo = 30), again.state.value.dials)
        assertEquals(listOf("Found"), again.state.value.chosen.map { it.title })
        again.dig()
        val met = ArrayList<String>()
        for (n in 0 until 6) {
            val s = runBlocking { withTimeout(20_000) { again.state.first { it.answers.size == n && (it.card != null || it.end != null) } } }
            met += s.card?.key ?: break
            again.answer(liked = false)
        }
        assertTrue(met.isNotEmpty())
        assertFalse(turnedDown in met)
    }

    @Test fun whatTheFileFillsIsSetUpBeforeItIsRead() {
        // in the order they are declared in, so anything after [loading] could be emptied again
        val order = Dig::class.java.declaredFields.map { it.name }
        for (filled in listOf("_state", "past", "usualPlaces")) assertTrue(filled, order.indexOf(filled) in 0 until order.indexOf("loading"))
    }

    @Test fun aFileThatCantBeReadIsKeptAside() {
        val w = World()
        // this one has looked for the file by now
        w.dig.start(w.start)
        w.wait { it.places != null }
        File(w.dir, "dig.json").writeText("{")
        val next = w.service()
        next.start(w.start)
        runBlocking { withTimeout(10_000) { next.state.first { it.places != null } } }
        assertEquals("{", File(w.dir, "dig.json.unreadable").readText())
    }

    private fun Dig.ready(w: World) = apply { start(w.start); runBlocking { withTimeout(10_000) { state.first { it.places != null } } } }
    private fun World.aside() = dir.listFiles()!!.filter { it.name.startsWith("dig.json.unreadable") }.map { it.readText() }
    private fun saved(answer: String, title: String, similarity: Int) =
        """{"similarity":$similarity,"places":[{"kind":"NEW","title":"$title"}],"answers":[{"song":"$answer","artist":"somebody","liked":false,"at":1}]}"""

    @Test fun whatWasSavedIsReadBeforeAnythingIsSavedOverIt() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val w = World().apply { dig.ready(this) }
        val before = saved("before", "Mine", 40)
        val file = File(w.dir, "dig.json").apply { writeText(before) }
        file.heldFor(500) {
            val next = w.service()
            next.set(DigDial.ENERGY, 70)
            next.ready(w)
            assertEquals(listOf("Mine"), next.state.value.chosen.map { it.title })
        }
        runBlocking { withTimeout(10_000) { while (runCatching { file.readText() }.getOrDefault(before) == before) kotlinx.coroutines.delay(20) } }
        assertTrue(file.readText(), "before" in file.readText() && "Mine" in file.readText())
        assertEquals(emptyList<String>(), w.aside())
    }

    @Test fun whatAnEarlierStartCouldNotReadComesBack() {
        val w = World().apply { dig.ready(this) }
        val file = File(w.dir, "dig.json").apply { writeText(saved("since", "Guessed", 60)) }
        File(file.path + ".unreadable").writeText(saved("before", "Mine", 40))
        File(file.path + ".unreadable-2").writeText("{")
        val next = w.service().ready(w)
        assertEquals(40, next.state.value.dials.similarity)
        assertEquals(listOf("Mine"), next.state.value.chosen.map { it.title })
        assertTrue(file.readText(), "before" in file.readText() && "since" in file.readText())
        assertEquals(listOf("{"), w.aside())
        next.clear()
        runBlocking { withTimeout(10_000) { while ("before" in runCatching { file.readText() }.getOrDefault("before")) kotlinx.coroutines.delay(20) } }
        assertEquals(emptyList<String>(), w.aside())
    }

    // a playlist of aurora's own, with songs of a catalogue in it
    private fun World.playlist(vararg songs: Song): DigList = runBlocking { DigList("playlist", repository.savePlaylistCopy("Mixed", songs.map(::there))!!, "Mixed", around = "Around Mixed") }

    private fun World.digging(list: DigList): DigState {
        dig.start(list)
        wait { it.places != null && !it.measuring }
        dig.set(DigDial.POPULARITY, null)
        dig.dig()
        // around songs of one kind there may be nothing for a no
        return wait { it.card != null }
    }

    @Test fun aPlaylistLeadsToSongsItHasntGotAndGetsTheOnesYouLike() {
        val w = World()
        val had = listOf(warm[0], warm[1], cold[0])
        val list = w.playlist(*had.toTypedArray())
        w.digging(list)
        val first = w.wait { it.ifLiked != null && it.ifDisliked != null }
        val place = first.chosen.single()
        assertEquals("they go into the playlist itself", list.id, place.id)
        assertTrue(place.key in first.places!!.map { it.key })
        assertTrue("next to a song of the playlist", first.card!!.near!!.title in had.map { it.title })
        val met = ArrayList<String>()
        // the no closes off one crowd, so the other gets its turn
        repeat(4) { n -> met += w.wait { it.answers.size == n && it.card != null }.card!!.song.title; w.dig.answer(liked = n != 1) }
        assertTrue("$met", met.none { title -> had.any { it.title == title } })
        assertTrue("both sides of it are looked at: $met", met.any { "w" in it.substringAfter(' ') } && met.any { "c" in it.substringAfter(' ') })
        val done = w.wait { s -> s.kept.size == 3 && s.answers.filter { it.liked }.all { it.saved[place.key] == DigSaved.SAVED } }
        val page = runBlocking { w.repository.detail("playlist", list.id)!! }
        assertEquals(had.map { it.title } + done.kept.map { it.title }, page.tracks.map { it.title })
        assertEquals("nothing else was made", 1, w.store.playlists().size)
    }

    @Test fun aPlaylistOfSomebodyElseGetsANewOneBesideIt() {
        val w = World()
        w.own.lists["theirs"] = ArrayList(listOf("mine-w1"))
        w.own.editable = false
        w.digging(places = emptyList())
        val hearts = w.place(DigPlace.Kind.LIKED, ServerType.YOUTUBE_MUSIC)
        w.dig.choose(listOf(hearts))
        val list = DigList("playlist", "theirs", "Theirs", around = "Around Theirs")
        w.dig.start(list)
        val s = w.wait { it.ready && it.chosen.singleOrNull()?.kind == DigPlace.Kind.NEW }
        assertEquals("Around Theirs", s.chosen.single().title)
        assertTrue("back leads to where it was started", !w.dig.back())
        w.dig.start(w.start)
        assertEquals("one song keeps its own places", listOf(hearts.key), w.dig.state.value.chosen.map { it.key })
        assertTrue(w.dig.back())
        assertEquals(DigStage.PICK, w.dig.state.value.stage)
    }

    @Test fun anAlbumAndAnArtistPutTheirFindsWhereASongDoes() {
        val w = World()
        w.own.lists["page"] = ArrayList(listOf("mine-w1"))
        w.digging(places = emptyList())
        val hearts = w.place(DigPlace.Kind.LIKED, ServerType.YOUTUBE_MUSIC)
        w.dig.choose(listOf(hearts))
        for (kind in listOf("album", "artist")) {
            val s = w.digging(DigList(kind, "page", "Warm 1", around = "Around Warm 1"))
            assertEquals(kind, listOf(hearts.key), s.chosen.map { it.key })
            assertEquals(kind, "Tune w1", s.card!!.near!!.title)
            assertNotEquals(kind, "Warm 1", s.card!!.song.artist)
        }
        w.dig.choose(emptyList())
        w.dig.start(w.start)
        assertEquals("a choice made there is kept", emptyList<DigPlace>(), w.dig.state.value.chosen)
    }

    @Test fun aMixPutsItsFindsWhereASongDoesToo() {
        val w = World()
        w.own.lists["daily-1"] = ArrayList(listOf("mine-w1", "mine-x"))
        w.digging(places = emptyList())
        val hearts = w.place(DigPlace.Kind.LIKED, ServerType.YOUTUBE_MUSIC)
        w.dig.choose(listOf(hearts))
        val s = w.digging(DigList(MIX_KIND, "daily-1", "Daily Mix 1", around = "Around Daily Mix 1"))
        assertEquals("a mix takes no songs, and nothing is made beside it either", listOf(hearts.key), s.chosen.map { it.key })
    }

    @Test fun aPlaylistThatCantBeReadSaysSo() {
        val w = World()
        val list = DigList("playlist", "gone", "Gone")
        w.dig.start(list)
        assertFalse(w.wait { it.unread }.ready)
        w.own.lists["gone"] = ArrayList(listOf("mine-w1", "mine-x"))
        w.dig.retry()
        assertTrue(w.wait { it.ready }.list === list)
    }

    @Test fun aSongIsFoundOnEverySource() = runBlocking {
        val w = World(library = { MergedBackend(listOf(it), it.session) })
        val found = w.dig.find("tune w1").last()
        assertEquals("one line for the song both have", 1, found.count { it.title == "Tune w1" })
        assertTrue(found.all { MERGE_NAMESPACE_SEP in it.id })
        assertTrue(w.dig.sourceOf(found.first()).isNotBlank())
        assertTrue(w.dig.find("  ").let { flow -> var any = false; flow.collect { any = true }; !any })
    }
}
