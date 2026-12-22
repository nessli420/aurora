package com.aurora.music.search

import com.aurora.music.data.AudioTags
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MergedBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlaybackSourceIdentity
import com.aurora.music.data.SearchResults
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.remote.GeniusClient
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

private fun unsupported(): MediaBackend = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
    throw UnsupportedOperationException(method.name)
} as MediaBackend

class LibrarySearchTest {
    @get:Rule val folder = TemporaryFolder()

    private class Server(name: String = "home") : MediaBackend by unsupported() {
        override val session = Session("https://$name.invalid", name, "salt", "token", ServerType.SUBSONIC, "user-$name")
        override val supportsOfflineBrowsing = false
        override val acceptsForeignTracks = false
        @Volatile var songs = List(1_200) { song("$it") }
        @Volatile var albums = songs.chunked(12).mapIndexed { i, tracks -> Album("album$i", "Album $i", "Artist", "", 1990, tracks.size) }
        @Volatile var playlists = listOf(playlist("One"), playlist("Two"))
        // songs from here on fail to load, which looks like the end of the list
        @Volatile var cutAt = Int.MAX_VALUE
        @Volatile var limit = 0
        @Volatile var pages = 0
        @Volatile var listings = 0
        @Volatile var beforePlaylists = {}
        override fun libraryView(view: String) = this
        override fun distinct(results: SearchResults) = results
        override suspend fun ping() = true
        override suspend fun songsPage(offset: Int, count: Int): List<Song> {
            pages++
            return if (offset >= cutAt) emptyList() else songs.drop(offset).take(count).map { it.copy(streamUrl = streamUrl(it.id, limit, limit == 0 || it.bitrateKbps in 1..limit)) }
        }
        override suspend fun allAlbums() = albums.also { listings++ }
        override suspend fun allArtists() = listOf(Artist("artist", "Artist", "", 0))
        override suspend fun allPlaylists(): List<Playlist> { beforePlaylists(); return playlists }
        override suspend fun createPlaylistWithId(name: String): String { playlists = playlists + playlist(name); return name }
        override suspend fun updateMetadata(songId: String, tags: AudioTags): Boolean { songs = songs.map { if (it.id == songId) it.copy(title = tags.title) else it }; return true }
        override fun playbackSourceIdentity(song: Song) = PlaybackSourceIdentity.fromSession(session, song.albumId)
        override fun streamUrl(songId: String, maxBitrate: Int, lossless: Boolean) =
            if (songId.startsWith("catalogue")) "aurora-yt:$songId" else "${session.server}/$songId?" + if (lossless) "raw" else "limit=$maxBitrate"
    }

    private val job = Job()
    private val server = Server()
    private var source: MediaBackend = server
    @Volatile private var now = 0L
    @Volatile private var offline = false
    @Volatile private var limit = 0
    @Volatile private var copies = emptyMap<String, String>()
    private val repository by lazy {
        MusicRepository({ source }, DownloadManager(folder.newFolder(), { "file://$it" }, { null }), offlineProvider = { offline },
            localPlaybackCopy = { song ->
                (copies[song.id] ?: copies["${song.playbackSource?.providerId}/${song.id}"])?.let { song.copy(streamUrl = it, bitrateKbps = 128) }
            })
    }
    private val search by lazy {
        LibrarySearch(repository, SavedLyrics(folder.newFile()), { GeniusClient() }, CoroutineScope(job + Dispatchers.Default), maxBitrate = { limit }, clock = { now })
    }

    @After fun stop() = job.cancel()

    // only the listener for changed playlists is left once everything has been read
    private suspend fun settled(): SearchIndex? {
        val ready = search.readyIndex()
        withTimeout(20_000) { while (job.children.count() > 1) delay(5) }
        return ready?.let { search.readyIndex() }
    }

    private suspend fun later(ms: Long): SearchIndex { now += ms; return settled()!! }

    @Test fun theLibraryIsKeptForHours() = runBlocking {
        assertNull(search.readyIndex())
        assertEquals(1_200, search.index().songs.size)
        val pages = server.pages
        later(5 * HOUR)
        assertEquals(pages, server.pages)
        later(2 * HOUR)
        assertTrue(server.pages > pages)
    }

    @Test fun aNewPlaylistIsFoundWithoutReadingTheSongsAgain() = runBlocking {
        search.index(); settled()
        val pages = server.pages; val listings = server.listings
        repository.createPlaylist("Three")
        withTimeout(20_000) { while (search.readyIndex()!!.playlists.size < 3) delay(5) }
        assertEquals(listOf("Three"), search.readyIndex()!!.search(SearchQuery.parse("three")).playlists.map { it.title })
        assertEquals(1_200, search.readyIndex()!!.songs.size)
        assertEquals(pages, server.pages)
        assertEquals(listings, server.listings)
    }

    @Test fun aNewPlaylistIsFoundAfterTheConnectionWasLostWhileAskingForIt() = runBlocking {
        search.index(); settled()
        server.beforePlaylists = { offline = true }
        repository.createPlaylist("Three")
        withTimeout(20_000) { while (search.readyIndex() != null) delay(5) }
        settled()
        server.beforePlaylists = {}
        offline = false
        val pages = server.pages
        withTimeout(20_000) { while (search.readyIndex()!!.playlists.size < 3) delay(5) }
        assertEquals(pages, server.pages)
    }

    @Test fun editedTagsArriveAfterMinutesWithoutAReadForEachSong() = runBlocking {
        search.index(); settled()
        val pages = server.pages
        for (id in listOf("5", "6")) assertTrue(repository.updateMetadata(id, AudioTags(title = "Corrected $id")))
        later(5 * MINUTE)
        assertEquals(pages, server.pages)
        assertEquals(listOf("Corrected 5", "Corrected 6"), later(6 * MINUTE).search(SearchQuery.parse("corrected")).songs.map { it.title })
        val again = server.pages
        later(HOUR)
        assertEquals(again, server.pages)
    }

    @Test fun aReadThatWasCutDoesNotReplaceTheLibrary() = runBlocking {
        search.index(); settled()
        server.cutAt = 500
        assertEquals(1_200, later(7 * HOUR).songs.size)
        server.cutAt = Int.MAX_VALUE
        val pages = server.pages
        assertEquals(1_200, later(2 * MINUTE).songs.size)
        assertTrue(server.pages > pages)
        // all is well again, so it stays for hours
        val again = server.pages
        later(HOUR)
        assertEquals(again, server.pages)
    }

    @Test fun aLibraryThatReallyShrankIsBelievedTheSecondTime() = runBlocking {
        search.index(); settled()
        server.songs = server.songs.take(400); server.albums = server.albums.take(34)
        assertEquals(1_200, later(7 * HOUR).songs.size)
        assertEquals(400, later(2 * MINUTE).songs.size)
        // a few songs fewer is nothing to wonder about
        server.songs = server.songs.take(390)
        assertEquals(390, later(7 * HOUR).songs.size)
    }

    @Test fun aFirstReadThatDoesntAddUpIsReadAgainSoon() = runBlocking {
        server.cutAt = 500
        assertEquals(500, search.index().songs.size); settled()
        server.cutAt = Int.MAX_VALUE
        assertEquals(1_200, later(2 * MINUTE).songs.size)
        // a server whose albums always promise more is only read twice
        server.songs = server.songs.take(1_190); server.albums = server.albums.map { it.copy(songCount = 40) }
        later(7 * HOUR); later(2 * MINUTE)
        val pages = server.pages
        later(HOUR)
        assertEquals(pages, server.pages)
    }

    @Test fun comingBackOnlineFindsTheLibraryAsItWas() = runBlocking {
        search.index(); settled()
        val pages = server.pages
        offline = true
        assertNull(search.readyIndex())
        assertTrue(search.index().songs.isEmpty())
        offline = false
        assertEquals(1_200, search.readyIndex()!!.songs.size)
        settled()
        assertEquals(pages, server.pages)
    }

    @Test fun aMergedServerOutOfReachIsLookedForAgain() = runBlocking {
        val away = Server("away").apply { songs = List(30) { song("away$it") }; albums = emptyList() }
        source = MergedBackend(listOf(server, away), server.session)
        val there = away.songs
        away.songs = emptyList()
        assertEquals(1_200, search.index().songs.size); settled()
        val pages = server.pages
        later(5 * MINUTE)
        assertEquals(pages, server.pages)
        away.songs = there
        assertEquals(1_230, later(6 * MINUTE).songs.size)
    }

    @Test fun songsPlayAtTodaysQualityAndFromTodaysCopies() = runBlocking {
        server.songs = listOf(song("big", 900), song("small", 64), song("saved", 900), song("catalogue"))
        val held = search.index()
        fun addresses() = search.current(SearchResults(held.songs)).songs.associate { it.id to it.streamUrl.substringAfterLast('/') }
        assertEquals(mapOf("big" to "big?raw", "small" to "small?raw", "saved" to "saved?raw", "catalogue" to "aurora-yt:catalogue"), addresses())
        // the same song comes back when nothing changed
        assertTrue(search.current(SearchResults(held.songs)).songs.zip(held.songs).all { (a, b) -> a === b })
        limit = 96
        assertEquals(mapOf("big" to "big?limit=96", "small" to "small?raw", "saved" to "saved?limit=96", "catalogue" to "aurora-yt:catalogue"), addresses())
        copies = mapOf("saved" to "file:///saved")
        assertEquals("saved", addresses()["saved"])
        val saved = search.current(SearchResults(held.songs)).songs.first { it.id == "saved" }
        assertEquals("file:///saved", saved.streamUrl)
        // the copy is gone again, and what is left of it doesn't say how good the original is
        copies = emptyMap()
        assertEquals("saved?limit=96", search.current(SearchResults(listOf(saved))).songs.single().streamUrl.substringAfterLast('/'))
        offline = true
        assertEquals("file:///saved", search.current(SearchResults(listOf(saved))).songs.single().streamUrl)
    }

    @Test fun aSongTakesTheDownloadOfItsOwnServerOnly() = runBlocking {
        val other = Server("other")
        server.songs = listOf(song("1")); server.albums = emptyList()
        other.songs = listOf(song("1").copy(title = "Something Else")); other.albums = emptyList()
        source = MergedBackend(listOf(server, other), server.session)
        val held = search.index()
        copies = mapOf("${other.playbackSourceIdentity(song("1")).providerId}/1" to "file:///else")
        assertEquals(mapOf("Song 1" to "https://home.invalid/1?raw", "Something Else" to "file:///else"),
            search.current(SearchResults(held.songs)).songs.associate { it.title to it.streamUrl })
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        fun song(id: String, bitrate: Int = 0) = Song(id, "Song $id", "Artist", "Album", "", 200, bitrateKbps = bitrate)
        fun playlist(title: String) = Playlist(title, title, "", "", 1, 0)
    }
}
