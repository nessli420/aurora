package com.aurora.music.desktop.player

import com.aurora.music.data.PreviewWindow
import com.aurora.music.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewEngineTest {
    private val engine = FakeEngine()
    private val volume = MutableStateFlow(1f)
    private val output = PreviewEngine({ "dac" }, volume) { engine }

    private suspend fun until(what: () -> Boolean) = withTimeout(20_000) { while (!what()) delay(10) }

    private fun play(song: Song = song("a"), body: suspend (heard: CompletableDeferred<Long>, job: kotlinx.coroutines.Job) -> Unit) = runBlocking {
        val heard = CompletableDeferred<Long>()
        val job = launch { output.play(song, { PreviewWindow.startMs(it) }) { length -> heard.complete(length) } }
        body(heard, job)
    }

    @Test fun playsThirtySecondsFromTheMiddleAndCloses() = play { heard, job ->
        until { engine.playWhenReady }
        assertEquals(listOf("setOutput(dac, false)", "setQueue"), engine.calls.toList())
        assertEquals(80_000, engine.positionMs)
        engine.at(80_100)
        assertEquals(29_900, heard.await())
        until { engine.level == 1f }
        engine.at(109_600)
        until { engine.level < 0.6f }
        assertTrue(job.isActive)
        engine.at(110_000)
        job.join()
        assertTrue(engine.closed)
    }

    @Test fun startsByTheStreamsOwnLengthWhenTheLibraryIsWrong() = play(song("a").copy(durationSec = 0)) { _, job ->
        until { engine.playWhenReady }
        assertEquals(80_000, engine.positionMs)
        job.cancelAndJoin()
        assertTrue(engine.closed)
    }

    @Test fun followsTheVolumeAndGoesQuietWhenStopped() = play { heard, job ->
        until { engine.playWhenReady }
        engine.at(80_100)
        heard.await()
        until { engine.level == 1f }
        volume.value = 0f
        until { engine.level == 0f }
        volume.value = 1f
        until { engine.level == 1f }
        job.cancelAndJoin()
        assertEquals(0f, engine.level)
        assertTrue(engine.closed)
    }
}
