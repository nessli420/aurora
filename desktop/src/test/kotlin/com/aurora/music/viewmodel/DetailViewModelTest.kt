package com.aurora.music.viewmodel

import com.aurora.music.data.MusicRepository
import com.aurora.music.data.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The library's side pane keeps one model for every playlist that is opened in it. */
class DetailViewModelTest {
    private val slow = CountDownLatch(1)
    @Volatile private var name: String? = null

    @get:Rule val library = ServerLibrary({ Session(it, "alice", "salt", "token") }) { url ->
        if (url.encodedPath == "/rest/updatePlaylist.view") return@ServerLibrary """{"subsonic-response":{"status":"ok"}}"""
        if (url.encodedPath != "/rest/getPlaylist.view") return@ServerLibrary null
        val id = url.queryParameter("id")
        if (id == "slow") slow.await(10, TimeUnit.SECONDS)
        """{"subsonic-response":{"status":"ok","playlist":{"id":"$id","name":"${name ?: id}","songCount":1,"entry":[{"id":"song-$id","title":"$id"}]}}}"""
    }

    @After fun tearDown() = slow.countDown()

    private suspend fun DetailViewModel.awaitPage(title: String) = withTimeout(10_000) { state.first { it.data?.info?.title == title } }

    @Test fun aSlowPlaylistNeverReplacesTheOneOpenedAfterIt() = library.with(::DetailViewModel) { model ->
        model.load("playlist", "slow")
        withContext(Dispatchers.IO) {
            while (library.server.takeRequest(10, TimeUnit.SECONDS)?.requestUrl?.queryParameter("id").let { it != "slow" && it != null }) Unit
        }
        model.load("playlist", "fast")
        model.awaitPage("fast")
        slow.countDown()
        delay(300)
        assertEquals("fast", model.state.value.data?.info?.title)
        assertEquals(listOf("song-fast"), model.state.value.data?.tracks?.map { it.id })
    }

    @Test fun aRenamedPlaylistKeepsItsSongsOnThePage() {
        lateinit var repository: MusicRepository
        library.with({ repository = it.repository; DetailViewModel(it) }) { model ->
            model.load("playlist", "fast")
            model.awaitPage("fast")
            var emptied = false
            val watcher = launch { model.state.collect { if (it.data == null) emptied = true } }
            name = "Renamed"
            assertTrue(repository.updatePlaylist("fast", name, ""))
            model.awaitPage("Renamed")
            watcher.cancel()
            assertFalse(emptied)
            assertEquals(listOf("song-fast"), model.state.value.data?.tracks?.map { it.id })
        }
    }
}
