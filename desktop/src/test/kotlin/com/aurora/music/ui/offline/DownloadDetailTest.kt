package com.aurora.music.ui.offline

import com.aurora.music.R
import com.aurora.music.data.DetailData
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.DownloadRow
import com.aurora.music.data.DownloadState
import com.aurora.music.data.MusicRepository
import com.aurora.music.localization.appString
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

// used by both apps
class DownloadDetailTest {
    @get:Rule val temp = TemporaryFolder()

    private val manager by lazy {
        DownloadManager(temp.newFolder(), { it }, { it.byteInputStream() }, currentServerIdProvider = { "https://music.example" },
            copyCached = { url, file, _ -> file.writeText(url) })
    }
    // without an account, so every download counts as one of the listener's own
    private val repository by lazy { MusicRepository({ null }, manager, offlineProvider = { true }) }
    private var held: String? = "Only over Wi-Fi"

    private fun song(id: String, url: String = "file://fixture/$id") = Song(id, "Song $id", "Artist", "Album", "", 100, streamUrl = url)
    private fun album(vararg songs: Song) = DetailData(DetailInfo("Album", "Artist", "", 0, false, songs.size, "Album"), songs.toList())
    private suspend fun awaitDone(id: String) = withTimeout(10_000) { manager.states.first { it[id] == DownloadState.Done } }

    @Test fun aSongThatMayNotBeFetchedNowSaysWhyAndIsNotQueued() = runBlocking {
        assertEquals(held, downloadSong(repository, manager, song("a"), { held }))
        assertTrue(manager.states.value.isEmpty())
        // a song the player already holds takes no connection
        assertEquals(appString(R.string.text_downloading_7f12a1, "Song cached"), downloadSong(repository, manager, song("cached", "aurora-cache://cached"), { held }))
        awaitDone("cached")
        held = null
        assertEquals(appString(R.string.text_downloading_7f12a1, "Song a"), downloadSong(repository, manager, song("a"), { held }))
        awaitDone("a")
        held = "Only over Wi-Fi"
        assertEquals(appString(R.string.text_already_downloaded_8acc8a), downloadSong(repository, manager, song("a"), { held }))
    }

    @Test fun albumsAndArtistsFollowTheSameRule() = runBlocking {
        val page = album(song("a"), song("b"))
        assertEquals(held, downloadDetail(repository, manager, "album", "al", page, null) { held })
        assertEquals(held, downloadDetail(repository, manager, "artist", "ar", page, null) { held })
        assertTrue(manager.states.value.isEmpty())
        assertTrue(manager.collections.value.isEmpty())
        held = null
        downloadDetail(repository, manager, "album", "al", page, null) { held }
        listOf("a", "b").forEach { awaitDone(it) }
        held = "Only over Wi-Fi"
        assertEquals(appString(R.string.text_already_downloaded_8acc8a), downloadDetail(repository, manager, "album", "al", page, null) { held })
    }

    @Test fun anUnfinishedAlbumSaysHowMuchOfItPlaysOffline() {
        val row = DownloadRow("al", "album", "Album", "Artist", "", 0, saved = 3, total = 12)
        assertEquals(appString(R.string.playlist_offline_count, 3, 12), row.offlineDetail())
        assertEquals("Artist", row.copy(saved = 12).offlineDetail())
    }
}
