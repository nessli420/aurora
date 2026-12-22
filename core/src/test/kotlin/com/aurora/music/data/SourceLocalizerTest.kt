package com.aurora.music.data

import com.aurora.music.data.rules.RuleSource
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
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
        val downloads = downloaded(chapter)
        val localizer = localizer(downloads)
        val queued = localizer.withDownload(chapter)
        val stream = { _: String -> chapter.streamUrl }
        assertSame("still there", queued, localizer.withDownload(queued, stream))
        downloads.removeDownload(chapter.id)
        val again = localizer.withDownload(queued, stream)
        assertEquals(chapter.streamUrl, again.streamUrl)
        assertEquals(RuleSource.STREAM, again.playbackSource?.source)
        assertSame("a device file is left alone", anotherBooksFile, localizer.withDownload(anotherBooksFile, stream))
    }
}
