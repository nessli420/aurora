package com.aurora.music.data

import com.aurora.music.data.remote.SubsonicClient
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenChapter
import com.aurora.music.model.SpokenPart
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.id3.ID3v24Tag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy

class DownloadedLibraryTest {
    @get:Rule val folder = TemporaryFolder()

    private fun entry(id: String, albumId: String, dir: File, server: String = "http://server") = DownloadedSong(
        id, "Song $id", "Artist", if (albumId.isBlank()) "" else "Album $albumId", albumId, "artist", 120,
        File(dir, "${DownloadSource.of(null, server).folder}/$id.audio").apply {
            parentFile.mkdirs()
            writeText("audio $id")
        }.absolutePath, "", serverId = server)

    private fun writeLegacyIndex(dir: File, tracks: List<DownloadedSong>) {
        val oldIndex = JsonParser.parseString(Gson().toJson(tracks)).asJsonArray
        oldIndex.forEach {
            it.asJsonObject.remove("trackNumber")
            it.asJsonObject.remove("discNumber")
        }
        File(dir, "index.json").writeText(oldIndex.toString())
    }

    @Test fun offlineBookRetainsItsChaptersAndResumePositionAfterRestart() = runBlocking {
        val dir = folder.newFolder()
        val manager = DownloadManager(dir, { it }, { "audio".byteInputStream() }, downloadBitrateProvider = { 128 })
        val part = SpokenPart("book", startMs = 60_000, durationMs = 90_000,
            chapters = listOf(SpokenChapter("Two", 60_000)), resumeMs = 70_000, totalDurationMs = 150_000)
        val song = Song("file2", "Two", "Author", "Book", "", 90,
            streamUrl = "file://fixture/file2", albumId = "book", suffix = "m4b", bitrateKbps = 96, spokenPart = part)
        assertTrue(manager.downloadSong(song))
        withTimeout(5000) { manager.downloads.first { song.id in it } }
        assertEquals(part, manager.get(song.id)!!.toSong { it }.spokenPart)
        withTimeout(5000) { while (!File(dir, "index.json").isFile) delay(20) }

        val reopened = DownloadManager(dir, { it }, { null })
        val repository = MusicRepository({ null }, reopened, offlineProvider = { true })
        val restored = repository.allSongs().single()
        assertEquals(part, restored.spokenPart)
        assertEquals("m4b", restored.suffix)
        assertEquals(96, restored.bitrateKbps)
        val shelves = SpokenShelves.split(repository.allAlbums())
        assertEquals("Book", shelves.audiobooks.single().title)
        assertTrue("it isn't an album", shelves.albums.isEmpty() && shelves.shows.isEmpty())
    }

    @Test fun onlyBooksAndShowsAreSpoken() {
        val dir = folder.newFolder()
        File(dir, "index.json").writeText(Gson().toJson(listOf(entry("c", "book", dir).copy(spokenPart = SpokenPart("book")), entry("m", "record", dir))))
        fun session(type: ServerType) = Session("https://$type.invalid", "Listener", "", "token", type, "listener")
        fun source(type: ServerType) = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
            if (method.name == "getSession") session(type) else error("Unexpected ${method.name}")
        } as MediaBackend
        fun MediaBackend?.spoken(id: String) = MusicRepository({ this }, DownloadManager(dir, { it }, { null })).isSpokenAlbum(id)
        assertTrue("a download knows it without its server", null.spoken("book"))
        assertFalse(null.spoken("record"))
        assertTrue(source(ServerType.AUDIOBOOKSHELF).spoken("any"))
        assertFalse(source(ServerType.SUBSONIC).spoken("any"))
        val merged = MergedBackend(listOf(source(ServerType.SUBSONIC), source(ServerType.AUDIOBOOKSHELF)), session(ServerType.SUBSONIC))
        fun of(type: ServerType) = merged.spoken(mergeNamespace(session(type)) + MERGE_NAMESPACE_SEP + "any")
        assertTrue(of(ServerType.AUDIOBOOKSHELF))
        assertFalse(of(ServerType.SUBSONIC))
    }

    @Test fun aDownloadedEpisodeIsUnderItsShowOffline() = runBlocking {
        val dir = folder.newFolder()
        val saved = listOf(entry("e", "show", dir).copy(spokenPart = SpokenPart("show:e", isPodcast = true)), entry("m", "record", dir))
        File(dir, "index.json").writeText(Gson().toJson(saved))
        val shelves = SpokenShelves.split(MusicRepository({ null }, DownloadManager(dir, { it }, { null }), offlineProvider = { true }).allAlbums())
        assertEquals("Album show", shelves.shows.single().title)
        assertEquals("Album record", shelves.albums.single().title)
    }

    @Test fun aDownloadedCacheEntryCanReportBookProgressAfterCacheEviction() = runBlocking {
        val session = Session("https://books.example", "reader", "", "token", ServerType.AUDIOBOOKSHELF)
        val backend = AudiobookshelfBackend(session)
        val original = Song("file2", "Two", "Author", "Book", "", 90,
            streamUrl = "aurora-cache://cached-book", albumId = "book",
            playbackSource = PlaybackSourceIdentity.fromSession(session, "book"), spokenPart = SpokenPart("book"))
        var entries = listOf(original)
        var offline = true
        val manager = DownloadManager(folder.newFolder(), { it }, { null },
            copyCached = { _, file, _ -> file.writeText("audio") })
        val repository = MusicRepository({ backend }, manager, offlineProvider = { offline }, cachedSongsProvider = { entries })
        val cached = requireNotNull(repository.songFor("cached:cached-book"))
        assertTrue(manager.downloadSong(cached))
        withTimeout(5000) { manager.downloads.first { cached.id in it } }
        entries = emptyList()
        val downloaded = repository.allSongs().single()
        offline = false
        val target = repository.playbackReportTarget(downloaded)
        assertEquals(original.id, target?.song?.id)
        assertEquals(original.spokenPart, target?.song?.spokenPart)
    }

    @Test fun oldSavedAlbumUsesItsRecordedOrderInOfflineLibraryAndPlayback() = runBlocking {
        val dir = folder.newFolder()
        val session = Session("https://navidrome.example", "listener", "salt", "token")
        val owner = PlaybackSourceIdentity.fromSession(session, "record")
        val tracks = listOf("alpha", "zulu").map { entry(it, "record", dir, session.server).copy(playbackSource = owner) }
        writeLegacyIndex(dir, tracks)
        File(dir, "collections.json").writeText(Gson().toJson(listOf(
            DownloadedCollection("record", "album", "Record", "", "", listOf("zulu", "missing", "alpha"), session.server, sourceProviderId = owner.providerId)
        )))
        val repo = MusicRepository({ null }, DownloadManager(dir, { it }, { null }), offlineProvider = { true })
        val album = repo.allAlbums().single().id
        assertEquals(listOf("zulu", "alpha"), repo.detail("album", album)!!.tracks.map { it.id })
        assertEquals(listOf("zulu", "alpha"), repo.collectionTracks("album", album).map { it.id })
        assertEquals(listOf("alpha", "zulu"), repo.songsPage(0, 10).map { it.id })
    }

    @Test fun offlineAlbumsKeepTheYearOfTheirSongs() = runBlocking {
        val dir = folder.newFolder()
        val tracks = listOf(entry("one", "record", dir), entry("two", "record", dir).copy(year = 1994), entry("three", "undated", dir))
        File(dir, "index.json").writeText(Gson().toJson(tracks))
        val repo = MusicRepository({ null }, DownloadManager(dir, { it }, { null }), offlineProvider = { true })
        assertEquals(mapOf("record" to 1994, "undated" to 0), repo.allAlbums().associate { it.id to it.year })
        assertEquals(1994, repo.search("album record").albums.single().year)
    }

    @Test fun severalDownloadsGoAtOnceButNeverThoseOfAnotherServer() = runBlocking {
        val dir = folder.newFolder()
        val session = Session("https://navidrome.example", "listener", "salt", "token")
        val owner = PlaybackSourceIdentity.fromSession(session, "record")
        val elsewhere = Session("https://other.example", "listener", "salt", "token")
        val tracks = listOf("one", "two", "three").map { entry(it, "record", dir, session.server).copy(playbackSource = owner) } +
            entry("four", "record", dir, elsewhere.server).copy(playbackSource = PlaybackSourceIdentity.fromSession(elsewhere, "record"))
        File(dir, "index.json").writeText(Gson().toJson(tracks))
        val manager = DownloadManager(dir, { it }, { null })
        val backend = SubsonicBackend(SubsonicClient(session), { 0 }, { it })
        val repo = MusicRepository({ backend }, manager)
        assertEquals(listOf("one", "two", "three"), tracks.map { it.id }.filter(repo::isDownloaded))
        assertEquals(2, repo.removeDownloads(listOf("one", "three", "four", "missing")))
        assertEquals(setOf("two", "four"), manager.downloads.value.keys)
        assertEquals(listOf(false, true, false, true), tracks.map { File(it.audioPath).exists() })
        assertEquals(0, repo.removeDownloads(listOf("one", "four")))
    }

    @Test fun theWholeListOfAPlaylistHasTheSongsHiddenInItToo() = runBlocking {
        val dir = folder.newFolder()
        File(dir, "index.json").writeText(Gson().toJson(listOf("one", "two", "three").map { entry(it, "record", dir) }))
        File(dir, "collections.json").writeText(Gson().toJson(listOf(
            DownloadedCollection("mix", "playlist", "Mix", "", "", listOf("three", "two", "one"), "http://server"))))
        val choices = TrackChoices(folder.newFolder()) { _, _ -> }
        choices.setHidden("playlist", "mix", "two", true)
        val repo = MusicRepository({ null }, DownloadManager(dir, { it }, { null }), offlineProvider = { true }, trackChoices = choices)
        assertEquals(listOf("three", "two", "one"), repo.allTracks("playlist", "mix").map { it.id })
        assertEquals(listOf("three", "one"), repo.collectionTracks("playlist", "mix").map { it.id })
    }

    @Test fun aDownloadedAlbumIsQueuedFromThisDeviceEvenOnline() = runBlocking {
        val dir = folder.newFolder()
        writeLegacyIndex(dir, listOf(entry("one", "record", dir), entry("two", "record", dir)))
        val account = Session("http://server", "listener", "salt", "token")
        val asked = mutableListOf<String>()
        val source = java.lang.reflect.Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
            when (method.name) {
                "getSession" -> account
                "getSupportsOfflineBrowsing" -> false
                "playbackSourceIdentity" -> null
                else -> { asked += method.name; throw java.io.IOException("offline") }
            }
        } as MediaBackend
        val repo = MusicRepository({ source }, DownloadManager(dir, { it }, { null }))
        assertEquals(setOf("one", "two"), repo.queueTracks(DOWNLOADED_ALBUM, "record").map { it.id }.toSet())
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun individuallyDownloadedSubsonicTracksFollowDiscAndTrackNumbers() = runBlocking {
        MockWebServer().use { server ->
            val trackList = listOf(Triple("Zulu", 1, 1), Triple("Middle", 1, 2), Triple("Alpha", 2, 1))
            val contents = trackList.joinToString(",") { (title, disc, track) ->
                """{"id":"$title","title":"$title","albumId":"record","discNumber":$disc,"track":$track}"""
            }
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"subsonic-response":{"status":"ok","album":{"id":"record","name":"Record","song":[$contents]}}}"""
            ))
            val session = Session(server.url("/").toString().trimEnd('/'), "listener", "salt", "token")
            val backend = SubsonicBackend(SubsonicClient(session), { 0 }, { it })
            val songs = backend.detail("album", "record")!!.tracks
            val expected = trackList.map { it.first }
            assertEquals(expected, songs.map { it.title })
            val manager = DownloadManager(folder.newFolder(), { it }, { it.byteInputStream() }, currentServerIdProvider = { session.server })
            for (song in songs.reversed()) {
                assertTrue(manager.downloadAll(listOf(song.copy(streamUrl = "file://fixture/${song.id}", artworkUrl = ""))))
                withTimeout(5000) { manager.downloads.first { song.id in it } }
            }
            val repo = MusicRepository({ null }, manager, offlineProvider = { true })
            assertEquals(expected, repo.detail("album", "record")!!.tracks.map { it.title })
            assertEquals(expected, repo.detail(DOWNLOADED_ALBUM, "record")!!.tracks.map { it.title })
        }
    }

    @Test fun oldLooseDownloadsRecoverPositionsFromTheirAudioTags() = runBlocking {
        val dir = folder.newFolder()
        val tracks = listOf("Zulu", "Alpha").mapIndexed { index, id ->
            val song = entry(id, "record", dir).copy(suffix = "mp3")
            val mp3 = folder.newFile("$id.mp3")
            val frame = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0)
            mp3.writeBytes(ByteArray(417 * 10).also { bytes -> repeat(10) { frame.copyInto(bytes, it * 417) } })
            AudioFileIO.read(mp3).apply {
                tag = ID3v24Tag().apply {
                    setField(FieldKey.TRACK, "1")
                    setField(FieldKey.DISC_NO, (index + 1).toString())
                }
                commit()
            }
            mp3.copyTo(File(song.audioPath), overwrite = true)
            song
        }
        writeLegacyIndex(dir, tracks.reversed())
        val repo = MusicRepository({ null }, DownloadManager(dir, { it }, { null }), offlineProvider = { true })
        assertEquals(listOf("Zulu", "Alpha"), repo.detail("album", "record")!!.tracks.map { it.id })
    }

    @Test fun anUnfinishedAlbumSaysHowMuchOfItIsOnTheDevice() = runBlocking {
        val dir = folder.newFolder("unfinished")
        val gone = entry("gone", "", dir).also { File(it.audioPath).delete() }
        File(dir, "index.json").writeText(Gson().toJson(listOf(entry("a", "", dir), entry("b", "", dir), gone)))
        File(dir, "collections.json").writeText(Gson().toJson(listOf(
            DownloadedCollection("part", "album", "Part", "Artist", "", listOf("a", "b", "missing", "a", "gone"), "http://server"),
            DownloadedCollection("whole", "playlist", "Whole", "", "", listOf("a", "b", "a"), "http://server"))))
        val rows = MusicRepository({ null }, DownloadManager(dir, { "file://$it" }, { null }), offlineProvider = { true }).downloadedLibrary().collections
        assertEquals(listOf("part" to (2 to 4), "whole" to (2 to 2)), rows.map { it.id to (it.saved to it.total) })
    }

    @Test fun downloadsListsAllSavedSongsAndKeepsAlbumsAndPlaylistsAvailableSeparately() = runBlocking {
        val dir = folder.newFolder("downloads")
        File(dir, "index.json").writeText(Gson().toJson(listOf(
            entry("a", "album-1", dir), entry("b", "album-1", dir), entry("c", "", dir),
            entry("p", "", dir, "https://open.spotify.com"))))
        val collection = DownloadedCollection("playlist", "playlist", "Saved playlist", "", "", listOf("p"), "https://open.spotify.com")
        File(dir, "collections.json").writeText(Gson().toJson(listOf(collection)))
        val repository = MusicRepository({ null }, DownloadManager(dir, { "file://$it" }, { null }), offlineProvider = { true })

        val library = repository.downloadedLibrary()
        assertEquals(listOf("a", "b", "c", "p"), library.songs.map { it.id }.sorted())
        assertEquals(true, library.songs.all { it.dateAddedSec > 0 && it.streamUrl.startsWith("file:") })
        assertEquals(listOf(DOWNLOADED_ALBUM to "album-1", "playlist" to "playlist"), library.collections.map { it.kind to it.id })
        assertEquals(listOf("p"), repository.downloadedLibrary("spotify").songs.map { it.id })
        assertEquals(listOf("playlist"), repository.downloadedLibrary("spotify").collections.map { it.id })
        assertEquals(listOf("Song a", "Song b", "Song c"), repository.detail("downloaded", "songs")!!.tracks.map { it.title }.sorted())

        val album = repository.detail(DOWNLOADED_ALBUM, "album-1")!!
        assertEquals("Album album-1", album.info.title)
        assertEquals(listOf("Song a", "Song b"), album.tracks.map { it.title }.sorted())
    }

    // offline mode with the device's own library in the lead: the server merged into it is left out
    @Test fun downloadsOfAServerThatWasLeftOutStillOpenNextToTheDevicesOwnMusic() = runBlocking {
        val dir = folder.newFolder()
        val server = Session("https://navidrome.example", "listener", "salt", "token")
        val device = Session("On this device", "Local Library", "", "local", ServerType.LOCAL)
        val merged = mergeNamespace(server) + MERGE_NAMESPACE_SEP
        // saved from the merged library, and before that from the server's own
        val tracks = listOf(
            entry("s1", "record", dir, device.server).copy(id = "${merged}s1", albumId = "${merged}record", playbackSource = PlaybackSourceIdentity.fromSession(server, "record")),
            entry("s2", "single", dir, server.server).copy(playbackSource = PlaybackSourceIdentity.fromSession(server, "single")))
        File(dir, "index.json").writeText(Gson().toJson(tracks))
        File(dir, "collections.json").writeText(Gson().toJson(listOf(DownloadedCollection("${merged}mix", "playlist", "Road trip", "", "", listOf("${merged}s1"), device.server,
            sourceProviderId = tracks[0].playbackSource?.providerId),
            DownloadedCollection("${merged}half", "playlist", "Half", "", "", listOf("${merged}s1", "${merged}s9"), device.server,
                sourceProviderId = tracks[0].playbackSource?.providerId))))
        val store = LocalStore(folder.newFolder())
        val own = "${mergeNamespace(device)}$MERGE_NAMESPACE_SEP${store.createPlaylist("Mine")}"
        val files = LocalBackend(object : LocalCatalog by NoDeviceFiles {}, store, device)
        var library = MergedBackend(listOf(files), device)
        var leftOut = false
        val repository = MusicRepository({ library }, DownloadManager(dir, { "file://$it" }, { null }), offlineProvider = { false }, serversLeftOut = { leftOut })
        assertTrue(repository.downloadedLibrary().songs.isEmpty())
        assertNull(repository.detail("album", "${merged}record"))

        leftOut = true
        assertEquals(setOf("${merged}s1", "s2"), repository.downloadedLibrary().songs.mapTo(HashSet()) { it.id })
        assertEquals(listOf("${merged}s1"), repository.detail("album", "${merged}record")!!.tracks.map { it.id })
        assertEquals(listOf("s2"), repository.collectionTracks("album", "single").map { it.id })
        assertEquals("Road trip", repository.detail("playlist", "${merged}mix")!!.info.title)
        assertEquals(listOf("${merged}s1"), repository.collectionTracks("playlist", "${merged}mix").map { it.id })
        assertEquals(listOf("${merged}s1"), repository.queueTracks("playlist", "${merged}half").map { it.id })
        assertTrue(repository.songFor("${merged}s1")!!.streamUrl.startsWith("file:"))
        assertEquals("Mine", repository.detail("playlist", own)!!.info.title)

        // without a connection it is still one of the sources, but nobody answers there
        library = MergedBackend(listOf(files, object : MediaBackend by SubsonicBackend(SubsonicClient(server), { 0 }, { it }) {
            override suspend fun detail(kind: String, id: String): DetailData? = null
            override suspend fun collectionTracks(kind: String, id: String): List<Song> = throw IOException()
        }), device)
        assertEquals("Mine", repository.detail("playlist", own)!!.info.title)
        assertEquals("Road trip", repository.detail("playlist", "${merged}mix")!!.info.title)
        assertEquals(listOf("${merged}s1"), repository.collectionTracks("album", "${merged}record").map { it.id })
    }
}
