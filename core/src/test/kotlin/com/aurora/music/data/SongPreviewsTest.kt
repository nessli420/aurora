package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SongPreviewsTest {
    private val log = ArrayList<String>()
    private var finish = CompletableDeferred<Unit>()

    private val output = object : PreviewOutput {
        override suspend fun play(song: Song, startMs: suspend (Long) -> Long, onPlaying: (Long) -> Unit) {
            if (song.id == "broken") error("no stream")
            if (song.id == "stuck") withTimeout(5_000) { awaitCancellation() }
            log += "${song.id}@${startMs(200_000)}"
            onPlaying(30_000)
            try { finish.await() } finally { log += "quiet ${song.id}" }
        }
    }
    private val player = object : PreviewedPlayer {
        override val playing = MutableStateFlow(true)
        override fun hold() { log += "hold"; playing.value = false }
        override fun release(resume: Boolean) { log += "release $resume"; if (resume) playing.value = true }
    }
    private val failed = ArrayList<String>()

    private fun song(id: String) = Song(id, id, "artist", "album", "", 200)
    private fun TestScope.previews(lyrics: suspend (Song) -> Lyrics? = { null }) = SongPreviews(backgroundScope, output, player, lyrics) { failed += it.id }

    @Test fun thePlayerWaitsAndCarriesOnAfterwards() = runTest {
        val previews = previews()
        previews.toggle(song("a"))
        assertEquals("a", previews.state.value.song?.id)
        assertEquals(0, previews.state.value.startedAt)
        runCurrent()
        assertEquals(listOf("hold", "a@80000"), log)
        finish.complete(Unit)
        runCurrent()
        assertEquals(listOf("hold", "a@80000", "quiet a", "release true"), log)
        assertNull(previews.state.value.song)
    }

    @Test fun aSecondTapStopsAndAnotherSongTakesOver() = runTest {
        val previews = previews()
        previews.toggle(song("a")); runCurrent()
        previews.toggle(song("b")); runCurrent()
        assertEquals("b", previews.state.value.song?.id)
        previews.toggle(song("b")); runCurrent()
        assertEquals(listOf("hold", "a@80000", "quiet a", "b@80000", "quiet b", "release true"), log)
        assertNull(previews.state.value.song)
    }

    @Test fun aPausedPlayerStaysPaused() = runTest {
        player.playing.value = false
        val previews = previews()
        previews.toggle(song("a")); runCurrent()
        previews.stop(); runCurrent()
        assertEquals("release false", log.last())
        assertEquals(false, player.playing.value)
    }

    @Test fun pressingPlayOnThePlayerEndsThePreview() = runTest {
        val previews = previews()
        previews.toggle(song("a")); runCurrent()
        player.playing.value = true
        runCurrent()
        assertNull(previews.state.value.song)
        assertEquals(listOf("hold", "a@80000", "quiet a", "release false"), log)
        assertEquals(true, player.playing.value)
    }

    @Test fun aSongThatWontPlaySaysSo() = runTest {
        val previews = previews()
        previews.toggle(song("broken")); runCurrent()
        assertEquals(listOf("broken"), failed)
        assertNull(previews.state.value.song)
        assertEquals(listOf("hold", "release true"), log)
    }

    @Test fun aStreamThatNeverOpensSaysSoToo() = runTest {
        val previews = previews()
        previews.toggle(song("stuck"))
        testScheduler.advanceTimeBy(5_100)
        runCurrent()
        assertEquals(listOf("stuck"), failed)
        assertNull(previews.state.value.song)
        assertEquals("release true", log.last())
    }

    @Test fun slowLyricsDontHoldItUp() = runTest {
        val previews = previews { awaitCancellation() }
        previews.toggle(song("a"))
        testScheduler.advanceTimeBy(1_600)
        runCurrent()
        assertEquals(listOf("hold", "a@80000"), log)
    }
}
