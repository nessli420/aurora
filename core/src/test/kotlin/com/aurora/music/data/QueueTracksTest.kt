package com.aurora.music.data

import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.lang.reflect.Proxy

class QueueTracksTest {
    @get:Rule val folder = TemporaryFolder()
    private val session = Session("https://server.example", "listener", "", "token")
    private val asked = mutableListOf<String>()
    private var failing = false

    private fun song(i: Int) = Song("s$i", "Song $i", if (i % 10 == 0) "Blocked" else "Artist", "", "", 180)
    private val songs = (1..250).map(::song)

    // sends a playlist in pages of 100, as spotify does
    private val source = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, args ->
        if (method.name in setOf("detail", "collectionTracks")) asked += method.name
        when (method.name) {
            "getSession" -> session
            "getSupportsOfflineBrowsing" -> false
            "playbackSourceIdentity", "playbackCollectionIdentity" -> null
            "detail" -> if (args[0] == "artist") DetailData(DetailInfo("Artist", "", "", 0, true, 900, "Artist"), songs.take(10))
                else DetailData(DetailInfo("Long", "", "", 0, false, songs.size, "Playlist"), songs.take(100))
            "collectionTracks" -> if (failing) throw IOException("gone") else songs
            else -> error("Unexpected ${method.name}")
        }
    } as MediaBackend

    private val choices by lazy { TrackChoices(folder.newFolder()) }
    private val repository by lazy {
        MusicRepository({ source }, DownloadManager(folder.newFolder(), { it }, { null }), trackChoices = choices,
            hiddenSongs = { HiddenSongs(emptyList(), listOf("Blocked")) })
    }

    @Test fun aLongPlaylistIsQueuedWholeWithoutWhatIsHiddenInIt() = runBlocking {
        choices.setHidden("playlist", "long", "s7", true)
        val expected = songs.filter { it.artist != "Blocked" && it.id != "s7" }.map { it.id }
        assertEquals(expected, repository.queueTracks("playlist", "long").map { it.id })
        // the same from a page that has only the first part of it
        val page = requireNotNull(repository.detail("playlist", "long"))
        assertEquals(expected, repository.queueTracks("playlist", "long", page).map { it.id })
    }

    @Test fun halfAPlaylistIsNeverQueuedAsIfItWereAll() = runBlocking {
        failing = true
        assertTrue(runCatching { repository.queueTracks("playlist", "long") }.isFailure)
    }

    @Test fun whatThePageAlreadyHasIsNotAskedForAgain() = runBlocking {
        val page = DetailData(DetailInfo("Short", "", "", 0, false, 3, "Playlist"), songs.take(3))
        assertEquals(listOf("s1", "s2", "s3"), repository.queueTracks("playlist", "short", page).map { it.id })
        assertEquals(emptyList<String>(), asked)
        assertEquals(9, repository.queueTracks("artist", "somebody").size)
        assertEquals(listOf("detail"), asked)
    }
}
