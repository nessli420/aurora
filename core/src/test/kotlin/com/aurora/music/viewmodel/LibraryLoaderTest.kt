package com.aurora.music.viewmodel

import com.aurora.music.data.DetailData
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.DownloadedSong
import com.aurora.music.data.HiddenSongs
import com.aurora.music.data.HomeData
import com.aurora.music.data.Lyrics
import com.aurora.music.data.MediaAccountExpiredException
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MergedBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.SearchResults
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.mergeNamespace
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.google.gson.Gson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.coroutines.EmptyCoroutineContext

class LibraryLoaderTest {
    private class Library(name: String, count: Int) : MediaBackend {
        override val session = Session("https://$name.invalid", name, "salt", "token", ServerType.SUBSONIC, "user-$name")
        var playlists = listOf(Playlist("$name-playlist", "Mix", "", "", 3))
        var albums = listOf(album("$name-album"))
        var artists = listOf(Artist("$name-artist", "Artist", "", 0))
        var songs = List(count) { Song("$name-$it", "Title $it", "Artist", "Album", "", 200) }
        var reachable = true
        override var signedIn = true
        var playlistsFail: (() -> Throwable?) = { null }
        var albumsFail: (suspend () -> Throwable?) = { null }
        // asked for every page of songs, by where it starts
        var page: suspend (Int) -> Unit = {}
        val pages = mutableListOf<Int>()

        fun fail(error: Throwable?) {
            playlistsFail = { error }
            albumsFail = { error }
            page = { error?.let { e -> throw e } }
        }

        override suspend fun ping() = reachable
        override suspend fun home() = HomeData()
        override suspend fun allAlbums() = albumsFail()?.let { throw it } ?: albums
        override suspend fun allArtists() = artists
        override suspend fun allPlaylists() = playlistsFail()?.let { throw it } ?: playlists
        override suspend fun allSongs() = songs
        override suspend fun songsPage(offset: Int, count: Int): List<Song> {
            pages += offset
            page(offset)
            return songs.drop(offset).take(count)
        }
        override suspend fun starredSongs() = emptyList<Song>()
        override suspend fun starredCount() = 7
        override suspend fun starredIds() = emptySet<String>()
        override suspend fun songFor(id: String) = null
        override suspend fun search(query: String) = SearchResults()
        override suspend fun scrobble(id: String) = Unit
        override suspend fun radio(seedId: String) = emptyList<Song>()
        override suspend fun createPlaylist(name: String) = false
        override suspend fun updatePlaylist(id: String, name: String?, comment: String?) = false
        override suspend fun deletePlaylist(id: String) = true
        override suspend fun setStarred(id: String, starred: Boolean, kind: String) = false
        override suspend fun detail(kind: String, id: String): DetailData? = null
        override suspend fun serverLyrics(song: Song): Lyrics? = null
        override fun streamUrl(songId: String, maxBitrate: Int, lossless: Boolean) = ""
        override fun coverArtUrl(id: String, size: Int) = ""

        companion object { fun album(id: String) = Album(id, "Album $id", "Artist", "", 2020, 10) }
    }

    private val dir = Files.createTempDirectory("aurora-library").toFile()
    private var library = Library("one", 450)
    private var offline = false
    private var hidden = HiddenSongs.NONE
    private val repository by lazy {
        MusicRepository({ library }, DownloadManager(dir, { "file://$it" }, { null }), offlineProvider = { offline }, mapping = EmptyCoroutineContext,
            hiddenSongs = { hidden })
    }
    private val failures = mutableListOf<Throwable>()

    @After fun clean() { dir.deleteRecursively() }

    // the view model's scope, whose uncaught errors would close the app: here they fail the test
    private fun loading(block: suspend TestScope.(LibraryLoader) -> Unit) = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        try { block(LibraryLoader(repository, scope, { testScheduler.currentTime }) { failures += it }) } finally { scope.cancel() }
    }

    private val LibraryLoader.now get() = lists.value

    @Test fun aFailedReloadKeepsEveryRowAndSaysWhy() = loading { loader ->
        loader.load()
        advanceUntilIdle()
        val before = loader.now
        assertEquals(450, before.songs.size)
        assertTrue(before.walked)
        assertFalse(before.loading)
        library.fail(IOException("no route to host"))
        library.artists = emptyList()
        library.reachable = false
        // nobody asked for this one, so it stays quiet
        loader.load()
        advanceUntilIdle()
        assertEquals(before, loader.now)
        assertEquals(emptyList<Throwable>(), failures)
        loader.load(asked = true)
        advanceUntilIdle()
        assertEquals(before, loader.now)
        assertEquals(listOf("no route to host"), failures.map { it.message })
    }

    @Test fun aDeletedPlaylistGoesWhenTheOthersCannotBeRead() = loading { loader ->
        library.playlists += Playlist("one-other", "Other", "", "", 1)
        loader.load()
        advanceUntilIdle()
        library.playlistsFail = { IOException("one server is away") }
        assertTrue(repository.deletePlaylist("one-playlist"))
        advanceUntilIdle()
        assertEquals(listOf("one-other"), loader.now.playlists.map { it.id })
    }

    @Test fun aFirstLoadThatFailsEndsAndNamesTheExpiredAccount() = loading { loader ->
        library.fail(IOException("no route to host"))
        library.page = { throw MediaAccountExpiredException() }
        library.artists = emptyList()
        loader.load()
        advanceUntilIdle()
        assertFalse(loader.now.loading)
        assertTrue(loader.now.isEmpty)
        assertTrue(failures.single() is MediaAccountExpiredException)
        library.fail(null)
        loader.loadIfStale()
        advanceUntilIdle()
        assertEquals(450, loader.now.songs.size)
        assertEquals(listOf("one-album"), loader.now.albums.map { it.id })
    }

    @Test fun aLibraryIsOnlyCalledEmptyWhenTheServerAnswers() = loading { loader ->
        // how navidrome and jellyfin answer when they can't be reached
        library = Library("away", 0).apply { playlists = emptyList(); albums = emptyList(); artists = emptyList(); reachable = false }
        loader.load()
        advanceUntilIdle()
        assertFalse(loader.now.loading)
        assertTrue(failures.single() is UnreachableLibraryException)
        library.reachable = true
        loader.load()
        advanceUntilIdle()
        assertTrue(loader.now.isEmpty)
        assertEquals(1, failures.size)
        // a guest has no library that could be missing
        library.reachable = false
        library.signedIn = false
        loader.load()
        advanceUntilIdle()
        assertEquals(1, failures.size)
    }

    @Test fun aRequestThatRunsIntoItsOwnTimeoutOnlyCostsThatList() = loading { loader ->
        library.albumsFail = { withTimeout(1_000) { delay(60_000) }; null }
        loader.load()
        advanceUntilIdle()
        assertFalse(loader.now.loading)
        assertEquals(emptyList<Album>(), loader.now.albums)
        assertEquals(listOf("one-artist"), loader.now.artists.map { it.id })
        assertEquals(listOf("one-playlist"), loader.now.playlists.map { it.id })
        assertEquals(450, loader.now.songs.size)
    }

    @Test fun anEmptyAnswerOnlyCountsWhenTheServerCanBeReached() = loading { loader ->
        loader.load()
        advanceUntilIdle()
        library.albums = emptyList()
        library.songs = emptyList()
        library.reachable = false
        loader.load(asked = true)
        advanceUntilIdle()
        assertEquals(1, loader.now.albums.size)
        assertEquals(450, loader.now.songs.size)
        assertTrue(failures.single() is UnreachableLibraryException)
        library.reachable = true
        loader.loadIfStale()
        advanceUntilIdle()
        assertEquals(emptyList<Album>(), loader.now.albums)
        assertEquals(emptyList<Song>(), loader.now.songs)
        assertNull(loader.now.nextSongs)
        assertEquals(1, loader.now.artists.size)
    }

    @Test fun rowsThatArriveTwiceAreShownOnce() = loading { loader ->
        library.albums = listOf(Library.album("a"), Library.album("b"), Library.album("a"))
        library.playlists += library.playlists
        library.artists += library.artists
        library.songs = library.songs.take(50) + library.songs.take(50)
        loader.load()
        advanceUntilIdle()
        assertEquals(listOf("a", "b"), loader.now.albums.map { it.id })
        assertEquals(1, loader.now.playlists.size)
        assertEquals(1, loader.now.artists.size)
        assertEquals(50, loader.now.songs.size)
    }

    @Test fun anotherAccountStartsEmptyAndNeverGetsTheOldOnesRows() = loading { loader ->
        loader.load()
        advanceUntilIdle()
        assertEquals(7, loader.now.likedSongCount)
        // the old account's answer comes after the switch, before the new account's load
        val answer = CompletableDeferred<Unit>()
        val old = library.apply { albums = listOf(Library.album("late")); albumsFail = { answer.await(); null } }
        loader.load()
        runCurrent()
        library = Library("two", 0).apply { playlistsFail = { IOException("down") } }
        answer.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("one-album"), loader.now.albums.map { it.id })
        assertEquals(1, old.albums.size)
        loader.load()
        runCurrent()
        assertEquals(emptyList<Song>(), loader.now.songs)
        advanceUntilIdle()
        assertEquals(listOf("two-album"), loader.now.albums.map { it.id })
        assertEquals(emptyList<Playlist>(), loader.now.playlists)
        assertEquals(emptyList<Song>(), loader.now.songs)
    }

    @Test fun playlistsKeepFollowingChangesAfterOneFailed() = loading { loader ->
        loader.load()
        advanceUntilIdle()
        library.playlistsFail = { IOException("down") }
        repository.deletePlaylist("x")
        advanceUntilIdle()
        assertEquals(listOf("one-playlist"), loader.now.playlists.map { it.id })
        library.playlistsFail = { null }
        library.playlists += Playlist("new", "New", "", "", 0)
        repository.deletePlaylist("x")
        advanceUntilIdle()
        assertEquals(listOf("one-playlist", "new"), loader.now.playlists.map { it.id })
    }

    @Test fun aPageThatFailsIsReadAgain() = loading { loader ->
        var broken = true
        library.page = { offset -> if (offset == 200 && broken) throw IOException("down") }
        loader.load()
        advanceUntilIdle()
        // the walk got to the broken page and no further
        assertEquals(200, loader.now.songs.size)
        assertFalse(loader.now.walked)
        loader.loadMoreSongs()
        advanceTimeBy(4_000)
        // still marked as loading, or the list would ask again without a pause
        assertTrue(loader.now.songsLoadingMore)
        advanceUntilIdle()
        assertFalse(loader.now.songsLoadingMore)
        assertEquals(200, loader.now.songs.size)
        assertEquals(200, loader.now.nextSongs)
        broken = false
        loader.loadMoreSongs()
        advanceUntilIdle()
        assertEquals(300, loader.now.songs.size)
        assertEquals(300, loader.now.nextSongs)
    }

    @Test fun oneFailedRequestDoesNotEndTheWalk() = loading { loader ->
        var failures = 1
        library.page = { offset -> if (offset == 200 && failures-- > 0) throw IOException("hiccup") }
        loader.load()
        advanceUntilIdle()
        assertEquals(450, loader.now.songs.size)
        assertTrue(loader.now.walked)
        assertNull(loader.now.nextSongs)
        // a later walk that breaks off keeps the longer list, and Play still covers it
        library.page = { offset -> if (offset >= 200) throw IOException("down") }
        loader.load()
        advanceUntilIdle()
        assertEquals(450, loader.now.songs.size)
        assertNull(loader.songQueue { it }.rest)
    }

    @Test fun playWaitsForASongThatIsNotHidden() = loading { loader ->
        hidden = HiddenSongs(emptyList(), listOf("Blocked"))
        library.songs = library.songs.mapIndexed { i, song -> if (i < 100) song.copy(artist = "Blocked") else song }
        val slow = CompletableDeferred<Unit>()
        library.page = { offset -> if (offset >= 100) slow.await() }
        loader.load()
        runCurrent()
        assertEquals(100, loader.now.songs.size)
        val queue = async { loader.songQueue { it } }
        advanceTimeBy(5_000)
        slow.complete(Unit)
        assertEquals("one-100", repository.visible(queue.await().songs).first().id)
    }

    @Test fun scrollingGoesOnPastTheWalk() = loading { loader ->
        library = Library("big", 10_250)
        loader.load()
        advanceUntilIdle()
        assertEquals(10_000, loader.now.songs.size)
        repeat(3) { loader.loadMoreSongs(); advanceUntilIdle() }
        assertEquals(10_250, loader.now.songs.size)
        repeat(2) { loader.loadMoreSongs(); advanceUntilIdle() }
        assertNull(loader.now.nextSongs)
    }

    @Test fun playStartsWithTheSongsThatAreInAndTheRestFollows() = loading { loader ->
        val slow = CompletableDeferred<Unit>()
        library.page = { offset -> if (offset >= 200) slow.await() }
        loader.load()
        runCurrent()
        assertEquals(100, loader.now.songs.size)
        val tapped = testScheduler.currentTime
        val queue = loader.songQueue { it.asReversed() }
        assertTrue(testScheduler.currentTime - tapped <= 500)
        assertEquals("one-99", queue.songs.first().id)
        val rest = async { requireNotNull(queue.rest)() }
        runCurrent()
        // a reload meanwhile starts the walk over without leaving the queue short
        loader.load()
        runCurrent()
        slow.complete(Unit)
        assertEquals(450, rest.await().size)
        assertEquals("one-449", rest.await().first().id)
        assertNull(loader.songQueue { it }.rest)
    }

    @Test fun selectingAllTakesTheSongsThatAreNotOnThePageYet() = loading { loader ->
        library.page = { offset -> if (offset >= 200) throw IOException("offline") }
        loader.load()
        advanceUntilIdle()
        assertTrue(runCatching { loader.allSongs { it } }.exceptionOrNull() is IOException)

        library.page = {}
        assertEquals(450, loader.allSongs { it }.size)
    }

    @Test fun theRestOfAnotherAccountNeverJoinsTheQueue() = loading { loader ->
        val slow = CompletableDeferred<Unit>()
        library.page = { offset -> if (offset >= 200) slow.await() }
        loader.load()
        runCurrent()
        val rest = loader.songQueue { it }.rest
        val more = async { requireNotNull(rest)() }
        runCurrent()
        library = Library("two", 30)
        loader.load()
        slow.complete(Unit)
        assertEquals(emptyList<Song>(), more.await())
    }

    @Test fun aShortTimeOfflineBringsTheListsBackWithoutReadingThem() = loading { loader ->
        loader.offlineChanged()
        advanceUntilIdle()
        val online = loader.now
        val read = library.pages.size
        // on a train it goes more than once
        repeat(2) {
            offline = true
            loader.offlineChanged()
            advanceUntilIdle()
            // nothing is downloaded here
            assertTrue(loader.now.isEmpty)
            offline = false
            loader.offlineChanged()
            advanceUntilIdle()
            assertEquals(online, loader.now)
            assertEquals(read, library.pages.size)
        }
        loader.loadIfStale()
        advanceUntilIdle()
        assertEquals("opening the library does not read it again either", read, library.pages.size)
        assertEquals(emptyList<Throwable>(), failures)
        // after a while the server may have changed
        offline = true
        loader.offlineChanged()
        advanceTimeBy(11 * 60_000L)
        offline = false
        library.albums += Library.album("new")
        loader.offlineChanged()
        advanceUntilIdle()
        assertEquals(2, loader.now.albums.size)
        assertEquals(450, loader.now.songs.size)
        assertTrue(library.pages.size > read)
    }

    private fun download(count: Int) = File(dir, "index.json").writeText(Gson().toJson(List(count) {
        DownloadedSong("saved$it", "Saved $it", "Artist", "", "", "", 200, File(dir, "$it.audio").apply { writeText("x") }.path, "", serverId = library.session.server)
    }))

    @Test fun aLibraryThatPlayHasReadIsNotReadAgainPageByPage() {
        download(150)
        offline = true
        loading { loader ->
            loader.load()
            advanceUntilIdle()
            library.fail(IOException("not yet"))
            offline = false
            loader.offlineChanged()
            advanceUntilIdle()
            library.fail(null)
            assertEquals(450, loader.songQueue { it }.songs.size)
            library.page = { offset -> if (offset >= 200) awaitCancellation() }
            loader.loadIfStale()
            runCurrent()
            assertEquals("the first page doesn't take its place", 450, loader.now.songs.size)
        }
    }

    @Test fun aSongInTheQueueUnderAnotherIdDoesNotFollowOnceMore() = runTest {
        val other = Library("two", 0)
        val (one, two) = listOf(library, other).map { mergeNamespace(it.session) + "\u0001" }
        fun song(id: String, title: String, seconds: Int = 200) = Song(id, title, "Artist", "Album", "", seconds)
        suspend fun following(source: MediaBackend, queued: List<Song>, all: List<Song>) =
            MusicRepository({ source }, DownloadManager(File(dir, "none"), { it }, { null }), mapping = EmptyCoroutineContext)
                .following(queued, all).let { found -> found.more.map { it.id } to found.order }
        val merged = MergedBackend(listOf(library, other), library.session)
        // downloaded before the sources were merged
        assertEquals(listOf("${one}c") to listOf("a", "b", "${one}c"),
            following(merged, listOf(song("a", "A"), song("b", "B")), listOf(song("${one}a", "A"), song("${one}b", "B", 0), song("${one}c", "C"))))
        // the list has the copy of one source, the queue that of the other
        assertEquals(listOf("${one}live", "${one}again") to listOf("${two}1", "${one}live", "${one}again"),
            following(merged, listOf(song("${two}1", "A", 202)), listOf(song("${one}a", "A"), song("${one}live", "A", 320), song("${one}again", "A"))))
        // versions of nearly the same length: the nearest one is the copy, and the other still follows
        assertEquals(listOf("${one}longer") to listOf("${one}longer", "${two}1"),
            following(merged, listOf(song("${two}1", "A", 200)), listOf(song("${one}longer", "A", 203), song("${one}a", "A", 198))))
        // a library of one source knows its songs apart by their ids
        assertEquals(listOf("y") to listOf("x", "y"), following(library, listOf(song("x", "A")), listOf(song("x", "A"), song("y", "A"))))
        assertEquals(listOf("y") to listOf("y"), following(library, listOf(song("x", "A")), listOf(song("y", "A"))))
    }

    @Test fun downloadsShownWithoutAConnectionMakeWayForTheLibrary() {
        download(150)
        offline = true
        loading { loader ->
            loader.load()
            advanceUntilIdle()
            assertEquals(150, loader.now.songs.size)

            library.fail(IOException("not yet"))
            offline = false
            loader.offlineChanged()
            advanceUntilIdle()
            assertEquals("still better than nothing", 150, loader.now.songs.size)
            assertNotNull("but Play knows that there is more", loader.songQueue { it }.rest)

            library.fail(null)
            val slow = CompletableDeferred<Unit>()
            library.page = { offset -> if (offset >= 200) slow.await() }
            loader.loadIfStale()
            runCurrent()
            assertEquals(List(100) { "one-$it" }, loader.now.songs.map { it.id })
            slow.complete(Unit)
            advanceUntilIdle()
            assertEquals(450, loader.now.songs.size)
        }
    }

    @Test fun anotherAccountPickedWhileOfflineIsReadAsUsual() = loading { loader ->
        loader.offlineChanged()
        advanceUntilIdle()
        offline = true
        loader.offlineChanged()
        advanceUntilIdle()
        library = Library("two", 20)
        offline = false
        loader.offlineChanged()
        advanceUntilIdle()
        assertEquals(List(20) { "two-$it" }, loader.now.songs.map { it.id })
    }
}
