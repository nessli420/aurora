package com.aurora.music.viewmodel

import androidx.lifecycle.viewModelScope
import com.aurora.music.data.PlaylistWrite
import com.aurora.music.data.Session
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** An edit takes several requests; going back from the playlist in between must not leave it half done. */
class LeavingAPlaylistTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = MockWebServer()
    // while [held] is set, requests that start with it wait for [go]
    @Volatile private var held: String? = null
    private val waiting = CountDownLatch(1)
    private val go = CountDownLatch(1)
    private val changes = CopyOnWriteArrayList<HttpUrl>()

    @After fun close() {
        go.countDown()
        server.shutdown()
    }

    private fun playlist(block: suspend CoroutineScope.(DetailViewModel) -> Unit) = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath == held) { waiting.countDown(); go.await(20, TimeUnit.SECONDS) }
                if (url.encodedPath == "/rest/updatePlaylist.view") changes += url
                val body = if (url.encodedPath != "/rest/getPlaylist.view") "" else
                    ""","playlist":{"id":"p","name":"Mine","owner":"alice","songCount":2,"entry":[{"id":"a","title":"A"},{"id":"b","title":"B"}]}"""
                return MockResponse().setHeader("Content-Type", "application/json").setBody("""{"subsonic-response":{"status":"ok"$body}}""")
            }
        }
        val container = DesktopContainer(DesktopPaths(File(temp.root, "Roaming"), File(temp.root, "Local")))
        try {
            withTimeout(20_000) { container.sessionReady.first { it != null } }
            container.applySession(Session(server.url("/").toString().trimEnd('/'), "alice", "salt", "token"))
            withContext(Dispatchers.Main) {
                val model = DetailViewModel(container)
                try {
                    model.load("playlist", "p")
                    withTimeout(20_000) { model.state.first { it.data?.tracks?.size == 2 } }
                    block(model)
                } finally { model.viewModelScope.cancel() }
            }
        } finally { container.closeAndJoin() }
    }

    // what going back does to the page's view model, once the service has the first request
    private suspend fun leave(model: DetailViewModel) {
        withContext(Dispatchers.IO) { assertTrue(waiting.await(20, TimeUnit.SECONDS)) }
        model.viewModelScope.cancel()
        go.countDown()
    }

    @Test fun removedSongsStillGoWhenThePageIsLeft() = playlist { model ->
        val done = CompletableDeferred<PlaylistWrite>()
        held = "/rest/getPlaylist.view"
        model.removeSongs("p", listOf(model.state.value.data!!.tracks[1])) { done.complete(it) }
        leave(model)
        assertEquals(PlaylistWrite(1), withTimeout(20_000) { done.await() })
        assertEquals(listOf("1"), changes.map { it.queryParameter("songIndexToRemove") })
    }

    @Test fun anAddedSuggestionIsStillReportedWhenThePageIsLeft() = playlist { model ->
        val done = CompletableDeferred<Boolean>()
        held = "/rest/updatePlaylist.view"
        model.suggestions("p", 5).add(Song("c", "C", "Artist", "Album", "", 200)) { done.complete(it) }
        leave(model)
        assertTrue(withTimeout(20_000) { done.await() })
        assertEquals(listOf("c"), changes.map { it.queryParameter("songIdToAdd") })
    }
}
