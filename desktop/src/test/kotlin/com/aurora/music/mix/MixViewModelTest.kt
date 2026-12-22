package com.aurora.music.mix

import androidx.lifecycle.viewModelScope
import com.aurora.music.data.Session
import com.aurora.music.data.accountKey
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.audio.eventually
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.model.Song
import com.aurora.music.ui.testing.edt
import com.aurora.music.viewmodel.MixViewModel
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Saved mixes whose songs a server has to look up, some of them slowly. */
class MixViewModelTest {
    @get:Rule val temp = TemporaryFolder()
    private val answer = CountDownLatch(1)
    private val waiting = AtomicInteger()
    private val mostAtOnce = AtomicInteger()
    private val streamed = AtomicInteger()
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val id = request.requestUrl?.takeIf { it.encodedPath == "/rest/getSong.view" }?.queryParameter("id")
                if (request.path.orEmpty().startsWith("/rest/stream.view")) streamed.incrementAndGet()
                if (id == null) return MockResponse().setResponseCode(404)
                val now = waiting.incrementAndGet()
                mostAtOnce.updateAndGet { maxOf(it, now) }
                if (id.startsWith("slow")) answer.await(20, TimeUnit.SECONDS) else Thread.sleep(60)
                waiting.decrementAndGet()
                return MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("""{"subsonic-response":{"status":"ok","song":{"id":"$id","title":"From the server $id","duration":60}}}""")
            }
        }
    }
    private val container by lazy { DesktopContainer(DesktopPaths(File(temp.root, "Roaming"), File(temp.root, "Local"))) }
    private lateinit var model: MixViewModel

    @Before fun signIn() {
        server.start()
        runBlocking {
            container.sessionReady.first { it != null }
            container.applySession(Session(server.url("/").toString().trimEnd('/'), "alice", "salt", "token"))
        }
        model = edt { MixViewModel(container) }
    }

    @After fun close() {
        answer.countDown()
        edt { model.viewModelScope.cancel() }
        container.closeAndJoin()
        server.shutdown()
    }

    private fun mix(name: String, count: Int, song: String) = MixProject(name = name,
        clips = (1..count).map { MixClip(song = Song("$song$it", "Saved", "", "", "", 60), startSec = it * 50f) })

    private val state get() = model.state.value

    @Test fun theMixOpenedLastStaysHoweverLateAnotherOneArrives() {
        val small = mix("Small", 2, "b")
        edt { model.open(mix("Large", 8, "slow")) }
        eventually(20_000) { waiting.get() > 0 }
        assertTrue(state.busy)
        edt { model.open(small) }
        eventually(20_000) { state.project.id == small.id && !state.busy }
        answer.countDown()
        Thread.sleep(500)
        assertEquals("Small", state.project.name)
        assertEquals("From the server b1", state.project.clips.first().song.title)
        assertFalse(state.busy)
        assertNull(state.message)
    }

    @Test fun aNewMixIsNotReplacedByOneThatWasStillOpening() {
        edt { model.open(mix("Large", 8, "slow")) }
        eventually(20_000) { waiting.get() > 0 }
        edt {
            model.newMix()
            model.add(Song("mine", "Mine", "", "", "", 60, streamUrl = "https://example.invalid/mine"))
        }
        assertFalse(state.busy)
        answer.countDown()
        Thread.sleep(500)
        assertEquals(listOf("mine"), state.project.clips.map { it.song.id })
        assertTrue(state.canUndo)
        assertNull(state.message)
    }

    @Test fun songsMeasuredByAnEarlierVersionAreMixedWithoutReadingThemAgain() {
        val account = runBlocking { container.settingsStore.session.first()!!.accountKey() }
        val songs = listOf("a" to 120f, "b" to 125f, "new" to null).map { (id, bpm) ->
            Song(id, "Song $id", "", "", "", 40, streamUrl = server.url("/rest/stream.view?id=$id").toString())
                .also { if (bpm != null) measuredBy410(File(temp.root, "Local"), account, it, bpm) }
        }
        fun mixed(songs: List<Song>) {
            edt { model.newMix(); songs.forEach { model.add(it) }; model.dismissMessage(); model.autoMix() }
            eventually(20_000) { !state.building && state.message != null }
        }
        mixed(songs.take(2))
        assertEquals(0, streamed.get())
        assertEquals(120f / 125f, state.project.clips[1].speed, 0.001f)
        mixed(songs)
        assertTrue("one that nothing is known of is read", streamed.get() > 0)
    }

    @Test fun theSongsOfAMixAreLookedUpAFewAtATimeAndKeepTheirOrder() {
        val long = mix("Long", 24, "b")
        edt { model.open(long) }
        eventually(20_000) { state.project.id == long.id && !state.busy }
        assertEquals(long.clips.map { it.song.id to it.startSec }, state.project.clips.map { it.song.id to it.startSec })
        assertTrue(state.project.clips.all { it.song.title.startsWith("From the server") })
        assertTrue("${mostAtOnce.get()} at once", mostAtOnce.get() in 2..6)
    }
}
