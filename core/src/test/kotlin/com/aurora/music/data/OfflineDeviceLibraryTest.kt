package com.aurora.music.data

import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Song
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy

/** A merged library led by a server, without a connection: the files on the device are still there. */
class OfflineDeviceLibraryTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = Session("https://navidrome.example", "listener", "salt", "token", ServerType.SUBSONIC)
    private val device = Session("On this device", "Local Library", "", "local", ServerType.LOCAL)
    private val onDevice = "${mergeNamespace(device)}$MERGE_NAMESPACE_SEP"
    private val onServer = "${mergeNamespace(server)}$MERGE_NAMESPACE_SEP"
    private val second = Session("https://jellyfin.example", "listener", "salt", "token", ServerType.JELLYFIN)
    private val onSecond = "${mergeNamespace(second)}$MERGE_NAMESPACE_SEP"

    private fun file(id: String, title: String) = Song(id, title, "Me", "Own Record", "", 200, streamUrl = "content://media/$id", albumId = "a1", artistId = "m1")
    private class Files(override var songs: List<Song>) : LocalCatalog by NoDeviceFiles {
        override val folderRoot = "/music"
        override val albums = listOf(Album("a1", "Own Record", "Me", "", 2020, 2))
        override val artists = listOf(Artist("m1", "Me", "", 1))
        override fun song(id: String) = songs.firstOrNull { it.id == id }
        override fun songsByAlbumId(albumId: String) = songs.filter { it.albumId == albumId }
        override fun songsByArtistId(artistId: String) = songs.filter { it.artistId == artistId }
        override fun albumsByArtistId(artistId: String) = albums
        override fun artist(id: String) = artists.firstOrNull { it.id == id }
        override fun browse(path: String) = emptyList<String>() to songs
    }

    // whatever asks the server for something fails the test
    private val unreachable = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, args ->
        when (method.name) {
            "getSession" -> server
            "getSupportsOfflineBrowsing", "getAcceptsForeignTracks", "getSupportsFolders", "getSupportsPlaylistFolders" -> false
            "refreshed" -> args!![0]
            "playbackSourceIdentity" -> PlaybackSourceIdentity.fromSession(server, "")
            "playbackCollectionIdentity" -> null
            "hashCode" -> 1
            "equals" -> false
            "toString" -> "unreachable"
            else -> error("Asked the server for ${method.name}")
        }
    } as MediaBackend

    private val files = Files(listOf(file("l1", "On Disk"), file("l2", "Beside It")))
    private val store by lazy { LocalStore(folder.newFolder()) }
    private val library by lazy { MergedBackend(listOf(unreachable, LocalBackend(files, store, device)), server) }

    private fun repository(songs: List<Pair<String, String>> = listOf("${onServer}s1" to "Saved", "${onServer}s2" to "Loved"), liked: Set<String> = setOf("${onServer}s2"),
        lossless: String = "", library: MediaBackend = this.library, covers: PlaylistCovers? = null): MusicRepository {
        val dir = folder.newFolder()
        val saved = songs.mapIndexed { i, (id, title) ->
            val from = if (id.startsWith(onSecond)) second else server
            DownloadedSong(id, title, "Somebody", "Server Record", "${onServer}record", "${onServer}artist", 120,
                File(dir, "server/s${i + 1}.audio").apply { parentFile.mkdirs(); writeText("audio $i") }.absolutePath, "", serverId = from.server,
                playbackSource = PlaybackSourceIdentity.fromSession(from, "record"), liked = id in liked, suffix = if (id == lossless) "flac" else "mp3")
        }
        File(dir, "index.json").writeText(Gson().toJson(saved))
        return MusicRepository({ library }, DownloadManager(dir, { "file://$it" }, { null }), offlineProvider = { true }, playlistCovers = covers)
    }

    @Test fun aPlaylistOfThisDeviceCanGetACoverWithoutAConnection() = runBlocking {
        val covers = PlaylistCovers(folder.newFolder(), { "file://$it" })
        val repository = repository(covers = covers)
        assertEquals(CoverHome(), repository.coverHome("${onDevice}local-pl-1"))
        assertNull("one on a server waits for it", repository.coverHome("${onServer}p"))
        val picture = CoverImage(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1))
        assertTrue(repository.setPlaylistCover("${onDevice}local-pl-1", picture))
        assertTrue(repository.ownCover("${onDevice}local-pl-1")!!.startsWith("file://"))
        assertTrue(!repository.setPlaylistCover("${onServer}p", picture))
    }

    @Test fun theDevicesOwnMusicIsListedBesideTheDownloads() = runBlocking {
        val repository = repository()
        val all = listOf("${onDevice}l2", "${onServer}s2", "${onDevice}l1", "${onServer}s1")
        assertEquals(all, repository.allSongs().map { it.id })
        assertEquals(all, repository.librarySongs().map { it.id })
        assertEquals(all.take(2), repository.songsPage(0, 2).map { it.id })
        assertEquals(all.drop(2), repository.walkLibrary(from = 2).songs.map { it.id })
        assertEquals(listOf("Own Record", "Server Record"), repository.allAlbums().map { it.title })
        assertEquals(listOf("Me", "Somebody"), repository.allArtists().map { it.name })
        assertEquals("On Disk", repository.songFor("${onDevice}l1")!!.title)
        assertEquals(listOf("On Disk"), repository.search("disk").songs.map { it.title })
        assertEquals(listOf("Own Record"), repository.home().newReleases.map { it.title })
        // one library, so there is nothing to switch between
        assertTrue(repository.libraryViews.isEmpty())
        assertTrue(repository.supportsFolders)
        assertEquals(2, repository.browseFolder("")!!.songs.size)
    }

    @Test fun itsAlbumsArtistsLikesAndPlaylistsOpen() = runBlocking {
        val mine = store.createPlaylist("Mine")
        store.addTracks(mine, listOf("l1", "${onServer}s1", "${onServer}elsewhere"), listOf("s1", "elsewhere").map { id ->
            Song("$onServer$id", id, "Somebody", "", "", 120, streamUrl = "https://navidrome.example/$id").toSavedTrack() })
        store.setLiked("l2", true)
        val repository = repository()
        assertEquals(setOf("${onDevice}l1", "${onDevice}l2"), repository.detail("album", "${onDevice}a1")!!.tracks.mapTo(HashSet()) { it.id })
        assertEquals(2, repository.detail("artist", "${onDevice}m1")!!.tracks.size)
        assertEquals(setOf("${onDevice}l2", "${onServer}s2"), repository.detail("liked", "liked")!!.tracks.mapTo(HashSet()) { it.id })
        assertEquals(2, repository.starredCount())
        assertEquals(listOf("Mine"), repository.allPlaylists().map { it.title })
        // of the playlist's songs from the server only the one that was downloaded can play
        val playlist = repository.detail("playlist", "$onDevice$mine")!!.tracks
        assertEquals(listOf("${onDevice}l1", "${onServer}s1"), playlist.map { it.id })
        assertTrue(playlist.last().streamUrl.startsWith("file:"))
        val record = repository.allAlbums().single { it.title == "Server Record" }.id
        assertEquals(listOf("${onServer}s2", "${onServer}s1"), repository.detail("album", record)!!.tracks.map { it.id })
        assertNull(repository.detail("album", "${onServer}missing"))
    }

    @Test fun twoLikedDownloadsOfOneAccountStayTwoWhenTheyShareAName() = runBlocking {
        files.songs = listOf(file("l1", "Twin").copy(artist = "Somebody", durationSec = 121))
        store.setLiked("l1", true)
        // the second was saved before the accounts were merged
        val downloads = listOf("${onServer}s1", "s2")
        val repository = repository(downloads.map { it to "Twin" }, liked = downloads.toSet())
        assertEquals("the file on the device is a copy of one of them", downloads.toSet(), repository.detail("liked", "liked")!!.tracks.mapTo(HashSet()) { it.id })
        assertEquals(2, repository.starredCount())
    }

    @Test fun aSongDownloadedTwiceIsListedOnceWithItsBetterFile() = runBlocking {
        // before the accounts were merged, and again since then
        val downloads = listOf("s2", "${onServer}s2")
        for (better in downloads) {
            val repository = repository(downloads.map { it to "Loved" }, liked = downloads.toSet(), lossless = better)
            assertEquals(listOf(better), repository.detail("liked", "liked")!!.tracks.map { it.id })
            assertEquals(1, repository.starredCount())
        }
    }

    @Test fun aSongDownloadedFromTwoAccountsIsListedOnceWithoutTheDevicesFilesAsWell() = runBlocking {
        val downloads = listOf("${onServer}s1", "${onSecond}j1")
        val withoutFiles = MergedBackend(listOf(unreachable, LocalBackend(NoDeviceFiles, store, device)), server)
        for (merged in listOf(library, withoutFiles)) {
            val repository = repository(downloads.map { it to "Loved" }, liked = downloads.toSet(), library = merged)
            assertEquals(downloads.take(1), repository.detail("liked", "liked")!!.tracks.map { it.id })
            assertEquals(1, repository.starredCount())
        }
    }

    @Test fun theListIsOnlyPutTogetherAgainAfterAScan() = runBlocking {
        val repository = repository()
        val first = repository.allSongs()
        assertSame(first, repository.allSongs())
        files.songs = files.songs + file("l3", "New File")
        assertTrue(repository.allSongs().any { it.title == "New File" })
    }
}
