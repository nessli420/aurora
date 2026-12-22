package com.aurora.music.ui.stats

import com.aurora.music.data.PlayEvent
import com.aurora.music.desktop.player.FakeEngine
import com.aurora.music.desktop.player.song
import com.aurora.music.desktop.player.volumeGain
import com.aurora.music.ui.screens.stats.StorySoundtrack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class StorySoundtrackTest {
    private val engines = mutableListOf<FakeEngine>()
    private val volume = MutableStateFlow(0.3f)

    private fun play(id: String) = listOf(PlayEvent(id, "Title $id", "Artist", "Album", "", "", "", 200, 0L, 200_000))

    private suspend fun until(what: () -> Boolean) = withTimeout(20_000) { while (!what()) delay(10) }

    private fun FakeEngine.move() = at(positionMs + 300)

    private fun story(lookup: suspend (PlayEvent) -> com.aurora.music.model.Song? = { song(it.songId) }, body: suspend (StorySoundtrack, CoroutineScope) -> Unit) = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val soundtrack = StorySoundtrack(scope, lookup, { "dac" }, volume) { FakeEngine().also { engines += it } }
        try { body(soundtrack, scope) } finally { soundtrack.close(); scope.cancel() }
    }

    @Test fun theMusicPlaysOnTheChosenDeviceAtThePlayersVolume() = story { soundtrack, _ ->
        soundtrack.play(play("a"))
        until { engines.singleOrNull()?.playWhenReady == true }
        val engine = engines.single()
        assertEquals(listOf("setOutput(dac, false)", "setQueue"), engine.calls.toList())
        assertEquals(0f, engine.level)
        engine.move()
        until { engine.level > 0f }
        // the fade ends at the player's volume
        until { abs(engine.level - volumeGain(0.3f)) < 0.0001f }
        volume.value = 0f
        until { engine.level == 0f }
        volume.value = 1f
        until { engine.level == 1f }
        soundtrack.muted = true
        volume.value = 0.5f
        delay(50)
        assertEquals(0f, engine.level)
        soundtrack.muted = false
        assertEquals(volumeGain(0.5f), engine.level, 0.0001f)
    }

    @Test fun aMutedPlayerHasASilentStory() {
        volume.value = 0f
        story { soundtrack, _ ->
            for (id in listOf("a", "b")) {
                soundtrack.play(play(id))
                until { engines.lastOrNull()?.playWhenReady == true && engines.size == (if (id == "a") 1 else 2) }
                engines.last().move()
                repeat(60) { engines.forEach { assertEquals(0f, it.level) }; delay(10) }
            }
        }
    }

    @Test fun aSongFoundAfterTheStoryClosedOpensNothing() {
        val answer = CompletableDeferred<Unit>()
        // as a source that doesn't notice that nobody waits for it any more
        story({ runCatching { answer.await() }; song(it.songId) }) { soundtrack, scope ->
            soundtrack.warm(listOf(play("a")))
            soundtrack.play(play("a"))
            delay(50)
            soundtrack.close()
            scope.cancel()
            answer.complete(Unit)
            delay(100)
        }
        assertTrue(engines.isEmpty())
    }
}
