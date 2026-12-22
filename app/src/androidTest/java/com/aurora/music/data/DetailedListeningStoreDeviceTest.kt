package com.aurora.music.data

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.UUID

/** Works on its own database in the cache, so the listener's statistics are never touched. */
class DetailedListeningStoreDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "listening-details-${UUID.randomUUID()}").apply { check(mkdirs()) }
    private val isolated = object : ContextWrapper(context) {
        override fun getNoBackupFilesDir() = root
        override fun getApplicationContext(): Context = this
    }

    @After fun tearDown() {
        root.deleteRecursively()
    }

    @Test fun theHistoryBringsInOnlyPlaysThatWereNotMeasured() = runBlocking {
        val store = DetailedListeningStore(isolated)
        val start = 1_800_000_000_000L
        val measured = DetailedPlay("live", start, start + 180_000, 180_000, PlayedTrack("a", "A", "Artist", "Album", "al", "ar", 180), ending = PlayEnding.COMPLETED)
        // the play history stamps a play with the first seconds it keeps
        val same = PlayEvent("a", "A", "Artist", "Album", "al", "ar", "", 180, start + 5_000, 180_000)
        val again = same.copy(timestamp = start + 3_600_000)
        val other = same.copy(songId = "b")
        val before = same.copy(timestamp = start - 20_000, listenedMs = 20_000)
        // what earlier versions left behind: the same play from both sides
        store.importHistory(listOf(same))
        store.save(measured)
        assertEquals(2, store.summary().plays)
        repeat(2) {
            store.importHistory(listOf(again, same, other, before))
            assertEquals(setOf("live", again.importedPlayId, other.importedPlayId, before.importedPlayId),
                store.plays(0, Long.MAX_VALUE).map { it.id }.toSet())
        }
        store.clear()
    }

    @Test fun aPlayThatWasRunningWhenMeasuringBeganIsNotCountedTwice() = runBlocking {
        val store = DetailedListeningStore(isolated)
        val start = 1_800_000_000_000L
        store.save(DetailedPlay("live", start, start + 180_000, 180_000, PlayedTrack("a", "A", "Artist", "Album", "al", "ar", 300), ending = PlayEnding.COMPLETED))
        val whole = PlayEvent("a", "A", "Artist", "Album", "al", "ar", "", 300, start - 115_000, 300_000)
        repeat(2) {
            store.importHistory(listOf(whole))
            assertEquals(mapOf("live" to 180_000L, whole.importedPlayId to 120_000L),
                store.plays(0, Long.MAX_VALUE).associate { it.id to it.listenedMs })
        }
        store.clear()
    }
}
