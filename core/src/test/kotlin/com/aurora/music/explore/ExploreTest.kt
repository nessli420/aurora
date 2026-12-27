package com.aurora.music.explore

import com.aurora.music.data.DetailData
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.EverySource
import com.aurora.music.data.HomeData
import com.aurora.music.data.HomeFeedItem
import com.aurora.music.data.HomeFeedSection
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
import com.aurora.music.foryou.MixClock
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExploreTest {
    @get:Rule val temp = TemporaryFolder()
    private var time = 1_795_032_000_000L

    private val server = Session("https://home.invalid", "listener", "salt", "token", ServerType.SUBSONIC, "user")
    private fun song(id: String, artist: String, title: String = "Title $id") = Song(id, title, artist, "Album of $artist", "", 200, albumId = "al-$artist", artistId = "ar-$artist")

    private open inner class Source(override val session: Session, val songs: List<Song>) : MediaBackend {
        var down = false
        var slow: CompletableDeferred<Unit>? = null
        val asked = ArrayList<String>()
        protected fun <T> say(what: String, value: T): T { synchronized(asked) { asked += what }; if (down) throw java.io.IOException("down"); return value }
        override suspend fun ping() = true
        override suspend fun home() = say("home", HomeData(sections = listOf(HomeFeedSection("fresh", "Fresh", items = listOf(HomeFeedItem.Record(Album("fresh", "Fresh", "Somebody", "", 2026, 9)))))))
        override suspend fun allAlbums() = say("albums", songs.groupBy { it.artist }.map { (artist, s) -> Album("al-$artist", "Album of $artist", artist, "", 0, s.size) })
        override suspend fun allArtists() = emptyList<Artist>()
        override suspend fun allPlaylists() = emptyList<Playlist>()
        override suspend fun allSongs() = songs
        override suspend fun starredSongs() = emptyList<Song>()
        override suspend fun starredCount() = 0
        override suspend fun starredIds() = emptySet<String>()
        override suspend fun songFor(id: String) = songs.firstOrNull { it.id == id }
        override suspend fun search(query: String) = say("search $query", songs.filter { query.contains(it.artist) }.let { hits ->
            SearchResults(songs = hits, artists = hits.map { Artist(it.artistId, it.artist, "https://faces.invalid/${it.artist}.jpg", 0) }.distinct()) })
        override suspend fun scrobble(id: String) = Unit
        // everyone plays next to the ones listed after them
        override suspend fun radio(seedId: String) = slow?.await().let { say("radio $seedId", songs.dropWhile { it.id != seedId }.drop(1).take(12)) }
        override suspend fun createPlaylist(name: String) = false
        override suspend fun addToPlaylist(playlistId: String, trackIds: List<String>) = false
        override suspend fun updatePlaylist(id: String, name: String?, comment: String?) = false
        override suspend fun deletePlaylist(id: String) = false
        override suspend fun setStarred(id: String, starred: Boolean, kind: String) = true
        override suspend fun detail(kind: String, id: String): DetailData? = say("$kind $id", songs.filter { it.artistId == id || it.albumId == id }.takeIf { it.isNotEmpty() }?.let { hits ->
            DetailData(DetailInfo(hits.first().artist, "", "https://faces.invalid/${hits.first().artist}.jpg", 0, kind == "artist", hits.size, kind), hits,
                if (kind == "artist") listOf(Album("new-$id", "New one", hits.first().artist, "", 2026, 9)) else emptyList())
        })
        override suspend fun serverLyrics(song: Song): Lyrics? = null
        override fun streamUrl(songId: String, maxBitrate: Int, lossless: Boolean) = "aurora-yt://$songId"
        override fun coverArtUrl(id: String, size: Int) = ""
    }

    private val yours = (1..3).flatMap { a -> (1..6).map { song("mine-$a-$it", "Yours $a") } }
    private val catalogue = (1..3).flatMap { a -> (1..6).map { song("yt-$a-$it", "Yours $a", "Title mine-$a-$it") } } + (1..60).map { song("yt-new-$it", "Newcomer ${it % 40}") }

    private inner class World(owned: List<Song> = yours, library: (Source) -> MediaBackend = { it }) {
        val dir: File = temp.newFolder()
        val own = Source(server, owned)
        val open = Source(Session.guest(ServerType.YOUTUBE_MUSIC, "Guest"), catalogue)
        val active = library(own)
        val sources = EverySource({ active }, { listOf(server) }, { null }) { if (it.type == ServerType.YOUTUBE_MUSIC) open else null }
        val history = PlayHistoryStore(dir)
        val repository = MusicRepository({ active }, DownloadManager(dir, { "file://$it" }, { null }), outside = { sources.outside(it) })
        fun service() = Explore(repository, sources, history, File(dir, "explore.json"), now = { time }, offset = { 0 })
        val explore = service()

        fun listen() = runBlocking {
            history.restore((1..12).flatMap { d -> (1..3).map { a -> yours[(a - 1) * 6 + d % 2] }.map { PlayEvent(it.id, it.title, it.artist, it.album, it.albumId, it.artistId, "", 200, time - d * MixClock.DAY) } })
        }
    }

    private fun Explore.built(): ExplorePage = runBlocking { withTimeout(20_000) { state.first { it.page != null && it.page!!.pending.isEmpty() && !it.building }.page!! } }

    @Test fun aServerAloneStillHearsFromTheOpenCatalogues() {
        val w = World()
        w.listen()
        w.explore.open()
        val page = w.explore.built()
        assertEquals(ExploreBasis.PLAYS, page.basis)
        assertEquals(setOf("Yours 1", "Yours 2", "Yours 3"), page.map.filter { it.ring == 0 }.map { it.name }.toSet())
        val found = page.map.filter { it.ring > 0 }
        assertTrue(found.isNotEmpty() && found.all { it.name.startsWith("Newcomer") })
        assertEquals("the library's own songs too", ServerType.SUBSONIC, page.sourceOf("mine-1-1")?.type)
        assertTrue("an outside song says whose it is", found.flatMap { it.songs }.all { MERGE_NAMESPACE_SEP in it.id })
        assertEquals(listOf("YouTube Music", "Subsonic"), page.sources.map { it.type.name }.map { if (it == "YOUTUBE_MUSIC") "YouTube Music" else "Subsonic" }.sortedDescending())
        assertTrue(page.listens.isNotEmpty() && page.trails.isNotEmpty() && page.releases.isNotEmpty())
        assertTrue("a trail starts with a song you play", page.trails.all { it.from.artist.startsWith("Yours") && it.to.artist.startsWith("Newcomer") })
        assertEquals("two songs of six were played", 2 to 6, page.started.first().let { it.heard to it.total })
    }

    @Test fun whatExploreFindsOpensAndPlaysLikeTheRest() = runBlocking {
        val w = World()
        w.listen()
        w.explore.open()
        val song = w.explore.built().listens.first { MERGE_NAMESPACE_SEP in it.song.id }.song
        val raw = song.id.substringAfter(MERGE_NAMESPACE_SEP)
        assertEquals(song.artist, w.repository.detail("artist", song.artistId)!!.info.title)
        assertTrue(w.repository.radio(song.id).all { MERGE_NAMESPACE_SEP in it.id })
        assertTrue("radio $raw" in w.open.asked)
        assertEquals(song.id, w.repository.songFor(song.id)!!.id)
        assertTrue(w.repository.collectionTracks("album", song.albumId).isNotEmpty())
        // and the library's own ids still go to the library
        assertEquals("mine-1-1", w.repository.songFor("mine-1-1")!!.id)
        assertNull(w.sources.outside("mine-1-1"))
    }

    @Test fun aMergedLibraryKeepsItsIdsAndTheRestComesBeside() {
        val w = World { MergedBackend(listOf(it), it.session) }
        w.listen()
        w.explore.open()
        w.explore.built()
        val all = w.sources.all()
        assertEquals(listOf(true, false), all.map { it.inLibrary })
        val own = runBlocking { all.first().backend.allSongs() }.first().id
        assertNull("the merge opens its own", w.sources.outside(own))
        assertEquals(all.first().key, w.sources.of(own)!!.key)
        assertSame(all.last().backend, w.sources.outside("${all.last().key}${MERGE_NAMESPACE_SEP}yt-new-1"))
    }

    @Test fun thePageIsKeptForTheDayAndBuiltAgainTomorrow() {
        val w = World()
        w.listen()
        w.explore.open()
        val first = w.explore.built()
        // the page shows before it is written
        runBlocking { withTimeout(10_000) { while (!File(w.dir, "explore.json").exists()) kotlinx.coroutines.delay(20) } }
        val asked = w.open.asked.size
        val again = w.service()
        again.open()
        val restored = again.built()
        fun ExplorePage.told() = map.map { a -> listOf(a.key, a.name, a.ring, a.strength, a.near, a.art, a.artistId, a.songs.map { it.id }) } to
            listOf(listens.map { it.song.id to it.near }, trails.map { t -> t.songs.map { it.id } }, releases, started.map { it.album to it.rest.size }, waiting, genres, sources)
        assertEquals(first.told(), restored.told())
        assertEquals("nothing was asked for it", asked, w.open.asked.size)
        time += MixClock.DAY
        again.open()
        runBlocking { withTimeout(20_000) { again.state.first { it.page!!.day > first.day } } }
        assertTrue(w.open.asked.size > asked)
    }

    @Test fun aPageOfYesterdayStaysWhenNobodyAnswersToday() {
        val w = World()
        w.listen()
        w.explore.open()
        val first = w.explore.built()
        time += MixClock.DAY
        w.own.down = true
        w.open.down = true
        w.explore.open()
        val after = runBlocking { withTimeout(20_000) { w.explore.state.first { !it.building && it.page != null } } }
        assertFalse(after.failed)
        assertNotNull(after.page)
        assertTrue(after.page!!.map.any { it.ring > 0 } || after.page!!.day > first.day)
    }

    @Test fun aNewListenerStartsFromTheirOwnLibrary() {
        val w = World()
        w.explore.open()
        val page = w.explore.built()
        assertEquals(ExploreBasis.LIKES, page.basis)
        assertTrue(page.map.any { it.ring > 0 })
    }

    @Test fun anAccountThatChangesHalfwayStartsThePageAgain() {
        val w = World()
        w.listen()
        val answer = CompletableDeferred<Unit>()
        w.open.slow = answer
        w.explore.open()
        runBlocking { withTimeout(20_000) { w.explore.state.first { it.page?.map?.isNotEmpty() == true } } }
        assertTrue(w.explore.state.value.building)
        val before = w.explore.state.value.era
        w.explore.recheck()
        assertEquals("the page on screen hears of it", before + 1, w.explore.state.value.era)
        assertFalse(w.explore.state.value.building)
        answer.complete(Unit)
        w.explore.open()
        assertTrue(w.explore.built().map.any { it.ring > 0 })
    }

    @Test fun choicesOutliveTheApp() {
        val w = World()
        w.listen()
        w.explore.open()
        val page = w.explore.built()
        val gone = page.map.first { it.ring > 0 }
        w.explore.dismiss(Explore.artistMark(gone))
        assertFalse("gone at once, before the next page is built", w.explore.state.value.shown!!.map.any { it.key == gone.key })
        w.explore.bringBack(Explore.artistMark(gone))
        assertTrue(w.explore.state.value.shown!!.map.any { it.key == gone.key })
        w.explore.setReach(Reach.FAR)
        w.explore.dismiss(Explore.artistMark(gone))
        w.explore.setSource(page.sources.first { !it.type.isCatalogue }.key, false)
        w.explore.setSource(page.sources.first { it.type.isCatalogue }.key, false)
        val choices = File(w.dir, "explore-choices.json")
        // the file is replaced while this looks at it
        fun saved() = runCatching { choices.readText() }.getOrDefault("").let { "FAR" in it && gone.key in it && "off\":[\"s" in it }
        runBlocking { withTimeout(10_000) { while (!saved()) kotlinx.coroutines.delay(20) } }
        val next = w.service()
        next.refresh()
        val rebuilt = runBlocking { withTimeout(20_000) { next.state.first { it.page?.round == 1 && !it.building }.page!! } }
        assertEquals(Reach.FAR, next.state.value.reach)
        assertEquals("the last source can't be switched off", 1, next.state.value.off.size)
        assertFalse(rebuilt.map.any { it.key == gone.key })
        assertFalse(rebuilt.listens.any { ExploreEngine.artistKey(it.song.artist) == gone.key })
    }

    @Test fun browsingShowsWhatASourcePutsForwardAndSaysWhenItCannot() {
        val w = World(owned = emptyList())
        w.explore.open()
        val page = w.explore.built()
        assertEquals(ExploreBasis.NOTHING, page.basis)
        assertTrue(page.isEmpty)
        assertFalse("a new listener is no failure", w.explore.state.value.failed)
        val key = page.browsable.single().key
        w.explore.browse(key)
        val shelves = runBlocking { withTimeout(10_000) { w.explore.state.first { it.shelves[key]?.loading == false }.shelves.getValue(key) } }
        assertFalse(shelves.failed)
        w.open.down = true
        w.explore.browse(key, again = true)
        assertTrue(runBlocking { withTimeout(10_000) { w.explore.state.first { it.shelves[key]?.failed == true }.shelves.getValue(key) } }.sections.isEmpty())
    }

    @Test fun clearedPlaysTakeThePageAlongAndImportedOnesRenewIt() = runBlocking {
        val w = World()
        w.listen()
        w.explore.open()
        w.explore.built()
        val kept = File(w.dir, "explore.json")
        withTimeout(10_000) { while (!kept.exists()) kotlinx.coroutines.delay(20) }
        val asked = synchronized(w.open.asked) { w.open.asked.size }
        w.explore.invalidate()
        w.explore.open()
        // the same day, but asked again; the page itself can be done before anyone sees it building
        withTimeout(20_000) { while (synchronized(w.open.asked) { w.open.asked.size } <= asked) kotlinx.coroutines.delay(5) }
        w.explore.built()
        w.explore.clear()
        assertNull(w.explore.state.value.page)
        // one that was just being written goes a moment later
        withTimeout(10_000) { while (kept.exists()) kotlinx.coroutines.delay(5) }
    }
}
