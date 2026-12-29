package com.aurora.music.explore

import com.aurora.music.data.DetailData
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.EverySource
import com.aurora.music.data.HomeData
import com.aurora.music.data.Lyrics
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.SearchResults
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

class RelatedTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = Session("https://home.invalid", "listener", "salt", "token", ServerType.SUBSONIC, "user")

    private fun song(id: String, artist: String, title: String = "Title $id", album: String = "Album of $artist") = Song(id, title, artist, album, "", 200, albumId = "al-$id", artistId = "ar-$artist")

    private inner class Source(override val session: Session, val own: Song?, val near: List<Song>) : MediaBackend {
        var wait: CompletableDeferred<Unit>? = null
        val asked = CopyOnWriteArrayList<String>()
        var pages = emptyMap<String, List<Song>>()
        // what goes with one song in particular
        var after = emptyMap<String, List<Song>>()
        private val songs get() = (listOfNotNull(own) + near + pages.values.flatten() + after.values.flatten()).distinctBy { it.id }
        override suspend fun ping() = true
        override suspend fun home() = HomeData()
        override suspend fun allAlbums() = emptyList<Album>()
        override suspend fun allArtists() = emptyList<Artist>()
        override suspend fun allPlaylists() = emptyList<Playlist>()
        override suspend fun allSongs() = songs
        override suspend fun starredSongs() = emptyList<Song>()
        override suspend fun starredCount() = 0
        override suspend fun starredIds() = emptySet<String>()
        override suspend fun songFor(id: String) = songs.firstOrNull { it.id == id }
        override suspend fun search(query: String): SearchResults { asked += "search"; return SearchResults(songs = songs.filter { query.contains(it.title, true) }) }
        override suspend fun scrobble(id: String) = Unit
        override suspend fun radio(seedId: String): List<Song> { asked += "radio $seedId"; wait?.await(); return after[seedId] ?: near }
        override suspend fun createPlaylist(name: String) = false
        override suspend fun addToPlaylist(playlistId: String, trackIds: List<String>) = false
        override suspend fun updatePlaylist(id: String, name: String?, comment: String?) = false
        override suspend fun deletePlaylist(id: String) = false
        override suspend fun setStarred(id: String, starred: Boolean, kind: String) = true
        override suspend fun detail(kind: String, id: String): DetailData? { asked += "$kind $id"; pages[id]?.let { return DetailData(DetailInfo("Page", "", "", 0, false, it.size, kind), it) }; return songs.firstOrNull { it.artistId == id }?.let { s ->
            DetailData(DetailInfo(s.artist, "", "https://faces.invalid/${s.artist}.jpg", 0, true, 0, "Artist"), emptyList(),
                listOf(Album("a1", s.album, s.artist, "", 2020, 9), Album("a2", "Second", s.artist, "", 2022, 9), Album("a3", "Second (Deluxe Edition)", s.artist, "", 2022, 12)))
        } }
        override suspend fun serverLyrics(song: Song): Lyrics? = null
        override fun streamUrl(songId: String, maxBitrate: Int, lossless: Boolean) = "aurora-yt://$songId"
        override fun coverArtUrl(id: String, size: Int) = ""
    }

    private fun start(id: String) = song(id, "Seed", "Start", "First")
    private fun crowd(source: String, vararg n: Int) = n.map { song("$source$it", "Near $it", "Tune $it") }

    private inner class World(val own: Source, vararg others: Source) {
        val dir: File = temp.newFolder()
        val sources = EverySource({ own }, { listOf(server) }, { null }) { asked -> others.firstOrNull { it.session.type == asked.type } }
        val repository = MusicRepository({ own }, DownloadManager(dir, { "file://$it" }, { null }), outside = { sources.outside(it) })
        var state = ExploreState()
        val related = Related(repository, sources, { state })
        fun pages(song: Song) = runBlocking { withTimeout(20_000) { related.of(song).toList() } }
        fun pages(list: DigList) = runBlocking { withTimeout(20_000) { related.of(list).toList() } }
    }

    private fun open(type: ServerType, own: Song?, near: List<Song>) = Source(Session.guest(type, "Guest"), own, near)
    private fun home(near: List<Song> = emptyList()) = Source(server, start("mine"), near)

    @Test fun everySourceHasASayAndTheOnesTheyAgreeOnComeFirst() {
        val tube = open(ServerType.YOUTUBE_MUSIC, start("yt"), crowd("yt", 1, 2, 3, 4))
        val spot = open(ServerType.APPLE_MUSIC, start("sp"), crowd("sp", 7, 3, 8))
        val w = World(home(crowd("mine-", 9, 3)), tube, spot)
        val page = w.pages(start("mine")).last()
        assertEquals("Tune 3", page.songs.first().title)
        assertTrue("your own copy goes before one elsewhere", page.songs.first().id.endsWith("mine-3"))
        assertEquals(setOf(1, 2, 3, 4, 7, 8, 9).map { "Tune $it" }.toSet(), page.songs.map { it.title }.toSet())
        assertEquals("Near 3", page.artists.first().name)
        assertTrue(page.artists.all { it.imageUrl.startsWith("https://faces.invalid/") })
        assertEquals("without the album that plays, and one edition of each", listOf("Second"), page.albums.map { it.title })
        assertEquals("one search for the song and no more", 1, tube.asked.count { it == "search" })
    }

    @Test fun coversTakesAndCopiesAreNotRelated() {
        val near = listOf(song("a", "Fans", "Start"), song("b", "Near 1", "Tune 1 (Live)"), song("c", "Pianist", "Tune 2 (Piano Cover)"), song("d", "listener", "Stars - Hit (lyrics)", ""), song("e", "Near 5", "Tune 5"), song("f", "Near 5", "Tune 5 (Remastered 2011)"))
        val page = World(home(), open(ServerType.YOUTUBE_MUSIC, start("yt"), near)).pages(start("mine")).last()
        assertEquals(listOf("Tune 5"), page.songs.map { it.title })
    }

    @Test fun somebodyElsesSongOfTheSameNameIsNotTheSong() {
        val other = song("x", "Somebody Else", "Start")
        val both = open(ServerType.YOUTUBE_MUSIC, start("yt").copy(durationSec = 201), listOf(other) + crowd("yt", 1))
        val stranger = open(ServerType.APPLE_MUSIC, null, listOf(other) + crowd("sp", 2))
        val page = World(home(), both, stranger).pages(start("mine")).last()
        assertTrue(both.asked.any { it.endsWith("radio yt") })
        assertTrue(stranger.asked.none { it.startsWith("radio") })
        assertEquals(listOf("Tune 1"), page.songs.map { it.title })
    }

    @Test fun christmasSongsOnlyFollowChristmasSongs() {
        val near = listOf(song("a", "Near 1", "Merry Christmas Everyone"), song("b", "Near 2", "Bells", "A Christmas Album")) + crowd("yt", 3)
        fun after(seed: Song) = World(Source(server, seed.copy(id = "mine"), emptyList()), open(ServerType.YOUTUBE_MUSIC, seed.copy(id = "yt"), near)).pages(seed.copy(id = "mine")).last().songs.map { it.title }
        assertEquals(listOf("Tune 3"), after(start("mine")))
        assertEquals(3, after(song("mine", "Seed", "Christmas Time")).size)
    }

    @Test fun nobodyFillsTheList() {
        val near = (1..9).map { song("a$it", "Loud", "Loud $it") } + crowd("yt", 1, 2)
        val page = World(home(), open(ServerType.YOUTUBE_MUSIC, start("yt"), near)).pages(start("mine")).last()
        assertEquals(2, page.songs.count { it.artist == "Loud" })
        assertEquals(4, page.songs.size)
    }

    @Test fun aSlowSourceOnlyAddsToWhatIsThere() = runBlocking {
        val slow = open(ServerType.APPLE_MUSIC, start("sp"), crowd("sp", 9, 2)).also { it.wait = CompletableDeferred() }
        val w = World(home(), open(ServerType.YOUTUBE_MUSIC, start("yt"), crowd("yt", 1, 2, 3)), slow)
        var early = emptyList<String>()
        withTimeout(20_000) {
            w.related.of(start("mine")).first { page ->
                if (early.isEmpty() && page.songs.isNotEmpty()) { early = page.songs.map { it.title }; slow.wait!!.complete(Unit) }
                if (!page.waiting) assertEquals(early + "Tune 9", page.songs.map { it.title })
                !page.waiting
            }
        }
        assertEquals(listOf("Tune 1", "Tune 2", "Tune 3"), early)
    }

    @Test fun theAnswerIsKeptAndLeavesOutWhatYouSentAway() {
        val tube = open(ServerType.YOUTUBE_MUSIC, start("yt"), crowd("yt", 1, 2, 3))
        val w = World(home(), tube)
        w.pages(start("mine"))
        val asked = tube.asked.size
        w.state = ExploreState(dismissed = setOf(Explore.ARTIST_MARK + ExploreEngine.artistKey("Near 2")))
        val again = w.pages(start("mine")).single()
        assertEquals("nobody is asked twice", asked, tube.asked.size)
        assertEquals(listOf("Tune 1", "Tune 3"), again.songs.map { it.title })
        assertEquals(listOf("Near 1", "Near 3"), again.artists.map { it.name })
        w.state = ExploreState(off = setOf(w.sources.all().first { it.type == ServerType.YOUTUBE_MUSIC }.key))
        assertTrue("a source that is off isn't asked", w.pages(start("mine")).last().songs.isEmpty() && tube.asked.size == asked)
    }

    // two songs of a list, each with its own crowd and one they share
    private fun listed(kind: String): World {
        val list = listOf(song("l1", "Lead", "First One"), song("l2", if (kind == "playlist") "Other" else "Lead", "Second One"), song("l3", "Near 5", "Tune 5"))
        val tube = open(ServerType.YOUTUBE_MUSIC, null, emptyList())
        tube.after = mapOf(
            "l1" to crowd("yt", 1, 2, 5) + song("by", "Lead", "Unheard"),
            "l2" to crowd("yt", 3, 2) + song("again", "Lead", "First One (Remastered 2009)"),
            "l3" to crowd("yt", 2, 4),
        )
        tube.pages = mapOf("page" to list)
        return World(tube)
    }

    @Test fun aListLeadsToWhatItsSongsAgreeOnAndHasntGot() {
        val page = listed("playlist").pages(DigList("playlist", "page", "Mixed")).last()
        assertEquals("the one next to every song of it comes first", "Tune 2", page.songs.first().title)
        assertEquals(setOf("Tune 1", "Tune 2", "Tune 3", "Tune 4", "Unheard"), page.songs.map { it.title }.toSet())
        assertEquals("nobody who is in it already", setOf("Near 1", "Near 2", "Near 3", "Near 4"), page.artists.map { it.name }.toSet())
        assertTrue(page.albums.isEmpty())
    }

    @Test fun anArtistsPageLeadsToOthers() {
        val page = listed("artist").pages(DigList("artist", "page", "Lead")).last()
        assertEquals(setOf("Tune 1", "Tune 2", "Tune 3", "Tune 4"), page.songs.map { it.title }.toSet())
    }

    @Test fun aListIsKeptUntilItsSongsChange() {
        val w = listed("playlist")
        val tube = w.own
        val list = DigList("playlist", "page", "Mixed")
        fun radios() = tube.asked.count { it.startsWith("radio") }
        w.pages(list)
        assertEquals(3, radios())
        w.pages(list)
        assertEquals("nobody is asked twice", 3, radios())
        tube.pages = mapOf("page" to tube.pages.getValue("page").take(2))
        assertTrue("what left the list can come back", w.pages(list).last().songs.any { it.title == "Tune 5" })
    }

    @Test fun aListThatCantBeReadSaysSo() {
        val page = listed("playlist").pages(DigList("playlist", "gone", "Gone")).last()
        assertTrue(page.unread && page.isEmpty && !page.waiting)
    }

    @Test fun anEpisodeHasNothingNextToIt() {
        val tube = open(ServerType.YOUTUBE_MUSIC, start("yt"), crowd("yt", 1))
        assertTrue(World(home(), tube).pages(start("mine").copy(artist = "")).single().let { it.isEmpty && !it.waiting })
        assertTrue(tube.asked.isEmpty())
    }
}
