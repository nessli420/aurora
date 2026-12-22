package com.aurora.music.desktop.video

import com.aurora.music.model.Song
import kotlinx.coroutines.awaitCancellation
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

class CompanionVideoTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = MockWebServer()
    private val others = decoders()
    private val song = Song("one", "Song", "Artist", "Album", "", 200)
    private val clip = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB), "gif", it) }.toByteArray()

    @Before fun setUp() = server.start()
    @After fun tearDown() = server.shutdown()

    private fun decoders() = Thread.getAllStackTraces().keys.filter { it.isAlive && it.name == "aurora-video" }.toSet()

    private fun answer(delayMs: Long, body: ByteArray) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setHeadersDelay(delayMs, TimeUnit.MILLISECONDS)
                .setHeader("Content-Type", "image/gif").setBody(Buffer().write(body))
        }
    }

    private fun video(canvasFor: suspend (Song) -> String? = { server.url("/clip.gif").toString() }) = CompanionVideo(resolver = { error("resolver") },
        canvasFor = canvasFor, sourceFor = { error("source") }, http = { error("no local copy") }, canvasDir = temp.root)

    private fun await(timeoutMs: Long = 30_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        return condition()
    }

    @Test fun aClipTheSongDidNotWaitForLeavesNothingBehind() {
        answer(1_000, clip)
        val video = video()
        var unavailable = 0
        video.request(song, wantCanvas = true) { unavailable++ }
        assertNotNull("the clip is loading", server.takeRequest(30, TimeUnit.SECONDS))
        video.clearIfSongChanged("two")
        assertTrue("its decoder ends", await { (decoders() - others).isEmpty() })
        Thread.sleep(300)
        assertEquals(CompanionVideoState(), video.state.value)
        assertEquals(0, unavailable)
    }

    @Test fun aSongWithoutAClipLeavesTheNextOneAlone() {
        val loader = CompletableFuture<Thread>()
        val answer = CountDownLatch(1)
        val video = video { if (it.id == song.id) { loader.complete(Thread.currentThread()); answer.await(); null } else awaitCancellation() }
        // nothing gets through while the lock is held, so the song changes exactly while the first one gives up
        synchronized(video) {
            video.request(song, wantCanvas = true) { }
            val thread = loader.get(30, TimeUnit.SECONDS)
            answer.countDown()
            assertTrue("it gives up", await { thread.state == Thread.State.BLOCKED })
            video.clearIfSongChanged("two")
            video.request(song.copy(id = "two"), wantCanvas = true) { }
        }
        Thread.sleep(300)
        assertTrue("the next one still loads", video.state.value.loading)
        video.clear()
    }

    @Test fun aClipThatCannotBePlayedIsReportedAndClosed() {
        answer(0, "no picture".toByteArray())
        val video = video()
        var unavailable = 0
        video.request(song, wantCanvas = true) { unavailable++ }
        assertTrue("reported", await { unavailable == 1 })
        assertTrue("its decoder ends", await { (decoders() - others).isEmpty() })
        assertEquals(CompanionVideoState(), video.state.value)
    }

    @Test fun aClipOnScreenRestsWhileTheWindowIsInTheTray() {
        answer(0, clip)
        val video = video()
        video.request(song, wantCanvas = true) { }
        assertTrue("shown", await { video.state.value.ready })
        val player = video.state.value.player!!
        video.setVisible(true)
        video.sync(0, playing = true, speed = 1f)
        assertTrue("plays on screen", await { player.positionMs > 100 })
        video.setWindowShown(false)
        video.sync(500, playing = true, speed = 1f)
        val rest = player.positionMs
        Thread.sleep(200)
        assertEquals(rest, player.positionMs)
        video.setWindowShown(true)
        assertTrue("goes on with the window", await { player.positionMs > rest + 100 })
        video.clear()
    }

    @Test fun aClipShowsOnceItIsThereAndEndsWithTheSong() {
        answer(0, clip)
        val video = video()
        video.request(song, wantCanvas = true) { }
        assertTrue("shown", await { video.state.value.ready })
        assertEquals(1, (decoders() - others).size)
        video.clearIfSongChanged("two")
        assertTrue("its decoder ends", await { (decoders() - others).isEmpty() })
    }
}
