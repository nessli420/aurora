package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoplayFollowersTest {
    private val pressed = MutableStateFlow(false)
    private val server = CompletableDeferred<List<Song>>()
    private var library = listOf(Song("library", "Library", "One", "", "", 200))
    private val similar = listOf(Song("similar", "Similar", "Two", "", "", 200))
    private var asked = 0

    private fun CoroutineScope.followers(): Deferred<List<Song>> = async { Autoplay.followers(pressed, { server.await() }, { asked++; library }) }

    @Test fun withoutNextTheServerGetsAllItsTime() = runTest {
        val songs = followers()
        delay(Autoplay.NEXT_WAIT_MS + 500)
        assertFalse(songs.isCompleted)
        server.complete(similar)
        assertEquals(similar, songs.await())
        assertEquals(0, asked)
    }

    @Test fun theLibraryComesFirstOnceNextHasWaited() = runTest {
        val songs = followers()
        pressed.value = true
        delay(500)
        assertFalse(songs.isCompleted)
        assertEquals(library, songs.await())
    }

    @Test fun anEmptyLibraryCutsNobodyOff() = runTest {
        library = emptyList()
        val songs = followers()
        pressed.value = true
        delay(Autoplay.NEXT_WAIT_MS + 500)
        assertEquals(1, asked)
        server.complete(similar)
        assertEquals(similar, songs.await())
    }

    @Test fun aNextThatIsTakenBackNoLongerCounts() = runTest {
        val songs = followers()
        pressed.value = true
        delay(500)
        pressed.value = false
        delay(Autoplay.NEXT_WAIT_MS)
        assertEquals(0, asked)
        server.complete(emptyList())
        assertTrue(songs.await().isEmpty())
    }
}
