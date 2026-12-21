package com.aurora.music.data

import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Song
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class DetailPagesTest {
    private fun songs(count: Int) = List(count) { Song("s$it", "Song $it", "Artist", "", "", 180) }
    private fun list(loaded: Int, total: Int) = DetailData(DetailInfo("List", "", "", 0, false, total, "Playlist"), songs(loaded))

    @Test fun aQueuePageThatFailsIsAskedForAgain() = runTest {
        var asked = 0
        val page = patientPage { if (++asked < 4) throw IOException("timeout") else songs(3) }
        assertEquals(3, page.size)
        assertEquals(4, asked)
        assertEquals(14_000L, currentTime)
    }

    @Test fun aLongOutageEndsTheQueueAfterAMinuteAndAnEmptyPageAtOnce() = runTest {
        assertTrue(patientPage { throw IOException("offline") }.isEmpty())
        assertEquals(60_000L, currentTime)
        var asked = 0
        assertTrue(patientPage { asked++; emptyList() }.isEmpty())
        assertEquals(1, asked)
        assertEquals(60_000L, currentTime)
    }

    @Test fun aFailedPageLeavesTheRestOfTheListToCome() {
        list(100, 250).withPage(null).let { (shown, more) -> assertEquals(100, shown.tracks.size); assertTrue(more) }
        list(100, 250).withPage(songs(100)).let { (shown, more) -> assertEquals(200, shown.tracks.size); assertTrue(more) }
        list(200, 250).withPage(songs(50)).let { (shown, more) -> assertEquals(250, shown.tracks.size); assertFalse(more) }
        list(100, 250).withPage(emptyList()).let { (shown, more) -> assertEquals(100, shown.tracks.size); assertFalse(more) }
    }

    @Test fun aListOpenedOfflineHasNoFurtherPagesToWaitFor() {
        assertTrue(list(12, 100).hasMore(offline = false))
        assertFalse(list(12, 100).hasMore(offline = true))
        assertFalse(list(100, 100).hasMore(offline = false))
    }

    @Test fun aSourceThatFailsIsNotTakenForTheEndOfTheListAnywhereOnTheWay() {
        val session = Session(SpotifyWebBackend.SERVER, "Listener", SpotifyWebBackend.WEB_PLAYER, "reference", ServerType.SPOTIFY, userId = "listener")
        var fails = true
        val source = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
            when (method.name) {
                "getSession" -> session
                "playbackSourceIdentity" -> null
                "detailPage" -> if (fails) throw IllegalStateException("timeout") else songs(2)
                else -> error("Unexpected ${method.name}")
            }
        } as MediaBackend
        val merged = MergedBackend(listOf(ReportingMediaBackend(source) { }), session)
        val id = "${mergeNamespace(session)}${MERGE_NAMESPACE_SEP}list"
        assertThrows(IllegalStateException::class.java) { runBlocking { merged.detailPage("playlist", id, 100) } }
        fails = false
        assertEquals(2, runBlocking { merged.detailPage("playlist", id, 100) }.size)

        val directory = Files.createTempDirectory("aurora-pages-").toFile()
        try {
            val offline = MusicRepository({ merged }, DownloadManager(directory, { it }, { null }), offlineProvider = { true })
            assertThrows(IOException::class.java) { runBlocking { offline.detailPage("playlist", id, 100) } }
        } finally { directory.deleteRecursively() }
    }
}
