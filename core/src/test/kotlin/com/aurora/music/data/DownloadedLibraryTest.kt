package com.aurora.music.data

import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadedLibraryTest {
    @get:Rule val folder = TemporaryFolder()

    private fun entry(id: String, albumId: String, dir: File, server: String = "http://server") = DownloadedSong(
        id, "Song $id", "Artist", if (albumId.isBlank()) "" else "Album $albumId", albumId, "artist", 120,
        File(dir, "${DownloadSource.of(null, server).folder}/$id.audio").apply {
            parentFile.mkdirs()
            writeText("audio $id")
        }.absolutePath, "", serverId = server)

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
}
