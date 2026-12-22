package com.aurora.music.data

import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Song
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

class PlaylistAutoDownloadRefreshTest {
    @get:Rule val folder = TemporaryFolder()
    private val session = Session("https://server.example", "listener", "", "token")
    private val songs = listOf("a", "b", "a").map { Song(it, it, "", "", "", 10) }
    private var pageReads = 0

    private fun source() = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, args ->
        when (method.name) {
            "getSession" -> session
            "getSupportsOfflineBrowsing" -> false
            "detail" -> DetailData(DetailInfo("Playlist", "", "", 0, false, 4, "Playlist"), songs.take(1))
            "collectionTracks" -> { pageReads++; songs }
            "playbackSourceIdentity" -> PlaybackSourceIdentity.fromSession(session, "")
            "playbackCollectionIdentity" -> null
            "downloadUrl", "streamUrl" -> "file://test/${args!![0]}"
            else -> error("Unexpected ${method.name}")
        }
    } as MediaBackend

    @Test fun refreshUsesEveryPlayableOccurrenceAndIgnoresUnavailableEntriesInServerCount() = runBlocking {
        val source = source()
        val manager = DownloadManager(folder.newFolder(), { it }, { it.byteInputStream() })
        val repo = MusicRepository({ source }, manager)
        repo.syncPlaylistDownload(source, "playlist") { true }
        withTimeout(5_000) { manager.downloads.first { it.keys == setOf("a", "b") } }
        assertEquals(listOf("a", "b", "a"), manager.collections.value.single().trackIds)
        assertEquals(1, pageReads)
    }

    @Test fun deletingDownloadsSwitchesOffThePlaylistsThatWouldBringThemBack() {
        val playlists = setOf(
            AutoDownloadPlaylist(session.accountKey(), "a"),
            AutoDownloadPlaylist(Session("https://plex.example", "Home", "", "token", ServerType.PLEX, "7").accountKey(), "b"),
            AutoDownloadPlaylist(Session("https://open.spotify.com", "Anna", "", "token", ServerType.SPOTIFY, "anna").accountKey(), "c"))
        assertEquals(setOf("a", "b", "c"), autoDownloadsOf(playlists, null).map { it.id }.toSet())
        assertEquals(listOf("a"), autoDownloadsOf(playlists, "https://server.example").map { it.id })
        assertEquals(listOf("b"), autoDownloadsOf(playlists, "https://plex.example").map { it.id })
        assertEquals(listOf("c"), autoDownloadsOf(playlists, "https://open.spotify.com").map { it.id })
        assertTrue(autoDownloadsOf(playlists, "https://other.example").isEmpty())
    }

    @Test fun accountSwitchOfflineAndOptOutDuringRefreshLeaveTheSavedPlaylistUntouched() = runBlocking {
        val original = source()
        var active: MediaBackend? = original
        var offline = false
        val manager = DownloadManager(folder.newFolder(), { it }, { it.byteInputStream() })
        val repo = MusicRepository({ active }, manager, { offline })
        repo.syncPlaylistDownload(original, "playlist") { false }
        repo.syncPlaylistDownload(original, "playlist") { offline = true; true }
        offline = false
        repo.syncPlaylistDownload(original, "playlist") { active = source(); true }
        assertEquals(3, pageReads)
        assertTrue(manager.collections.value.isEmpty())
        assertTrue(manager.states.value.isEmpty())
    }
}
