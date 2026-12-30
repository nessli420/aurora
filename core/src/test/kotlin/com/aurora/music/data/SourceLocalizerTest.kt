package com.aurora.music.data

import com.aurora.music.data.remote.PlexClient
import com.aurora.music.data.remote.SpotifyGraphql
import com.aurora.music.data.remote.SubsonicClient
import com.aurora.music.data.remote.testClientInfo
import com.aurora.music.data.rules.RuleSource
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import com.google.gson.JsonObject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SourceLocalizerTest {
    @get:Rule val folder = TemporaryFolder()

    private val device = Session("On this device", "Local Library", "", "local", ServerType.LOCAL)
    private val shelf = Session("https://books.example", "reader", "", "token", ServerType.AUDIOBOOKSHELF)
    private val navidrome = Session("https://music.example", "alice", "salt", "token")
    private val otherNavidrome = Session("https://other.example", "alice", "salt", "token")
    private val chapter = Song("abs:account:book1::11", "Chapter 1", "A. Writer", "River", "", 600,
        streamUrl = "https://books.example/api/items/book1/file/11", albumId = "book1", spokenPart = SpokenPart("abs:account:book1:", resumeMs = 5_000),
        playbackSource = PlaybackSourceIdentity.fromSession(shelf, "book1"))
    private val track = Song("42", "River", "Singer", "Album", "", 200, streamUrl = "https://music.example/rest/stream.view?id=42",
        playbackSource = PlaybackSourceIdentity.fromSession(navidrome, "7"))
    private val anotherBooksFile = Song("device", "Chapter 1", "A. Writer", "Another book", "", 600, streamUrl = "file:///books/another/1.mp3")

    private fun localizer(downloads: DownloadManager, priority: List<String> = DEFAULT_SOURCE_PRIORITY, preferLocal: Boolean = true) =
        SourceLocalizer(device, downloads, { preferLocal }, { priority }, { it.startsWith("file:") }, { _, _, _ -> anotherBooksFile })

    private suspend fun downloaded(vararg songs: Song): DownloadManager {
        val manager = DownloadManager(folder.newFolder(), { File(it).toURI().toString() }, { "audio".byteInputStream() },
            streamUrlProvider = { _, _, _ -> "file://fixture/audio" })
        for (song in songs) {
            assertTrue(manager.downloadSong(song))
            withTimeout(5_000) { manager.downloads.first { song.id in it } }
        }
        return manager
    }

    private fun DownloadManager.address(id: String) = File(get(id)!!.audioPath).toURI().toString()

    private fun subsonic(session: Session) = SubsonicBackend(SubsonicClient(session), { 0 }, { it })

    @Test fun aDownloadedYoutubeSongStillNamesItsVideo() = runBlocking {
        val youtube = Session.guest(ServerType.YOUTUBE_MUSIC, "Guest")
        val id = "dQw4w9WgXcQ"
        fun from(account: Session, id: String) = Song(id, "River", "Singer", "Album", "", 200, streamUrl = "aurora-yt://video/$id", playbackSource = PlaybackSourceIdentity.fromSession(account, "7"))
        val merged = from(youtube, "a_b-c123456").inNamespace(youtube)
        // plays the copy of another service, whose own id says nothing about the video
        val swapped = from(youtube, id).copy(id = "4uLU6hMCjMI75M1A2tKUQC").let { it.copy(playbackSource = it.playbackSource!!.copy(songId = id)) }
        val same = from(navidrome, "exactly11ch").copy(streamUrl = "https://music.example/rest/stream.view?id=exactly11ch")
        val downloads = downloaded(from(youtube, id), merged, swapped, same)
        fun video(id: String) = downloads.get(id)!!.toSong(downloads.fileUri).also { assertTrue(it.streamUrl.startsWith("file:")) }.ratingSubject().videoId
        assertEquals(listOf(id, "a_b-c123456", id, ""), listOf(id, merged.id, swapped.id, same.id).map(::video))
        assertEquals("in a list too", id, localizer(downloads, listOf("downloaded")).localize(from(youtube, id)).ratingSubject().videoId)
        assertEquals("an id of another shape is no video", "", from(youtube, id).copy(id = "cached:0123", streamUrl = "file:///cache/1").ratingSubject().videoId)
    }

    @Test fun aBookPlaysFromItsDownloadAndNeverFromAnotherBooksFile() = runBlocking {
        val downloads = downloaded(chapter)
        val found = localizer(downloads).localize(chapter)
        assertEquals(downloads.address(chapter.id), found.streamUrl)
        assertEquals("the server still gets its progress", chapter.id, found.id)
        assertEquals(chapter.spokenPart, found.spokenPart)
        assertEquals(chapter, localizer(downloaded()).localize(chapter))
        assertEquals("music still does", anotherBooksFile.streamUrl, localizer(downloaded()).localize(track).streamUrl)
    }

    @Test fun aSongQueuedBeforeItsDownloadPlaysTheFile() = runBlocking {
        val downloads = downloaded(chapter, track)
        val localizer = localizer(downloads)
        assertEquals(downloads.address(chapter.id), localizer.withDownload(chapter).streamUrl)
        assertEquals("even one saved without its account", downloads.address(chapter.id), localizer.withDownload(chapter.copy(playbackSource = null)).streamUrl)
        assertEquals(downloads.address(track.id), localizer.withDownload(track).streamUrl)
        // downloaded from the server alone, queued in the merged library
        val merged = track.inNamespace(navidrome)
        assertEquals(downloads.address(track.id), localizer.withDownload(merged).streamUrl)
        assertEquals(merged.id, localizer.withDownload(merged).id)
    }

    @Test fun anotherServersDownloadWithTheSameIdIsNotTaken() = runBlocking {
        val localizer = localizer(downloaded(track))
        val stranger = track.copy(playbackSource = PlaybackSourceIdentity.fromSession(otherNavidrome, "7"))
        assertSame(stranger, localizer.withDownload(stranger))
        assertEquals(stranger.inNamespace(otherNavidrome), localizer.withDownload(stranger.inNamespace(otherNavidrome)))
        val unknown = track.copy(playbackSource = null)
        assertSame(unknown, localizer.withDownload(unknown))
    }

    @Test fun theSourceOrderStillDecides() = runBlocking {
        val downloads = downloaded(track)
        assertSame(track, localizer(downloads, preferLocal = false).withDownload(track))
        assertSame(track, localizer(downloads, listOf("local", "stream", "downloaded")).withDownload(track))
    }

    @Test fun aQueuedSongWhoseDownloadWasDeletedStreamsAgain() = runBlocking {
        val books = AudiobookshelfBackend(shelf)
        val chapter = chapter.copy(id = "abs:${mergeNamespace(shelf)}:book1::11")
        val downloads = downloaded(chapter)
        val localizer = localizer(downloads)
        val queued = localizer.withDownload(chapter)
        assertSame("still there", queued, localizer.withDownload(queued, books))
        downloads.removeDownload(chapter.id)
        val again = localizer.withDownload(queued, books)
        assertEquals(books.streamUrl(chapter.id, 0, false), again.streamUrl)
        assertEquals(RuleSource.STREAM, again.playbackSource?.source)
        assertSame("a device file is left alone", anotherBooksFile, localizer.withDownload(anotherBooksFile, books))
    }

    // a queue outlives its account and the merged library it was made in
    @Test fun aDeletedDownloadStreamsFromTheAccountItCameFromOrNotAtAll() = runBlocking {
        val downloads = downloaded(track)
        val localizer = localizer(downloads)
        val queued = localizer.withDownload(track)
        val inMergedLibrary = queued.inNamespace(navidrome)
        downloads.removeDownload(track.id)
        val own = subsonic(navidrome)
        val merged = MergedBackend(listOf(subsonic(otherNavidrome), own), otherNavidrome)
        val plex = PlexBackend(PlexClient(Session("https://plex.example", "alice", "", "token", ServerType.PLEX, "machine"), testClientInfo), { 320 }, { it })
        for (song in listOf(queued, inMergedLibrary)) {
            assertEquals(own.streamUrl("42", 320, false), localizer.withDownload(song, own, 320).streamUrl)
            assertEquals(own.streamUrl("42", 320, false), localizer.withDownload(song, merged, 320).streamUrl)
            assertEquals("without a limit it is the original", own.streamUrl("42", 0, true), localizer.withDownload(song, merged).streamUrl)
            assertEquals("the converted file's", 0, localizer.withDownload(song.copy(bitrateKbps = 128), own, 320).bitrateKbps)
            assertSame("it has its own song 42", song, localizer.withDownload(song, subsonic(otherNavidrome), 320))
            assertSame(song, localizer.withDownload(song, plex, 320))
        }
    }

    @Test fun aDeletedDownloadOfAStreamingServiceIsSearchedByItsNameAgain() = runBlocking {
        val account = Session(SpotifyWebBackend.SERVER, "Listener", SpotifyWebBackend.WEB_PLAYER, "reference", ServerType.SPOTIFY, "listener")
        val spotify = SpotifyWebBackend(account, object : SpotifyGraphql {
            override suspend fun query(operation: String, variables: JsonObject): JsonObject = error("unused")
            override suspend fun spclient(path: String, body: JsonObject?): JsonObject = error("unused")
        }) { it }
        val song = track.copy(streamUrl = "aurora-yt://42?q=River+Singer&dur=200", playbackSource = PlaybackSourceIdentity.fromSession(account, ""))
        val downloads = downloaded(song)
        val queued = localizer(downloads).withDownload(song)
        assertEquals(downloads.address(song.id), queued.streamUrl)
        downloads.removeDownload(song.id)
        assertEquals(song.streamUrl, localizer(downloads).withDownload(queued, spotify).streamUrl)
    }
}
