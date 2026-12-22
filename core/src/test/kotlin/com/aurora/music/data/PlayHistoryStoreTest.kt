package com.aurora.music.data

import com.aurora.music.model.Song
import com.google.gson.Gson
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PlayHistoryStoreTest {
    private val root: File = Files.createTempDirectory("aurora-history").toFile()
    private val file = File(root, "play_history.json")
    private val recentFile = File(root, "play_history_recent.json")
    private val written = CopyOnWriteArrayList<String>()

    @After fun tearDown() {
        root.deleteRecursively()
    }

    private fun song(id: String) = Song(id, "Title $id", "Artist", "Album", "", 200)
    private fun event(id: String, at: Long) = PlayEvent(id, "Title $id", "Artist", "Album", "", "", "", 200, at, 60_000)

    // newest first, one play every minute from the first day on
    private fun longHistory(size: Int = 3_000) = List(size) { event("old${size - it}", (size - it) * 60_000L) }

    private fun counting() = PlayHistoryStore(root) { target, content -> written += target.name; writeFileAtomically(target, content) }

    private fun eventually(check: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!check() && System.currentTimeMillis() < until) Thread.sleep(10)
        assertTrue(check())
    }

    @Test fun flushNowPersistsListeningTimeTheSaveThrottleHeldBack() {
        val store = PlayHistoryStore(root)
        val start = System.currentTimeMillis()
        store.recordListening(song("a"), 5_000, start)
        store.recordListening(song("a"), 4_000, start + 5_000)
        store.flushNow()
        assertEquals(9_000L, PlayHistoryStore(root).snapshot().single().listenedMs)
    }

    @Test fun flushNowIsIdempotentAndQueuedSavesDoNotRewriteFlushedState() {
        val store = PlayHistoryStore(root)
        store.record(song("a"), 1_000)
        store.flushNow()
        assertTrue(file.delete())
        store.flushNow()
        Thread.sleep(200)
        assertFalse(file.exists())
        store.record(song("b"), 60_000)
        store.flushNow()
        val reloaded = PlayHistoryStore(root)
        assertEquals(listOf("b", "a"), reloaded.snapshot().map { it.songId })
        assertTrue(file.delete())
        reloaded.flushNow()
        assertFalse(file.exists())
    }

    @Test fun concurrentRecordsAndFlushesLeaveTheLatestHistoryOnDisk() {
        val store = PlayHistoryStore(root)
        val pool = Executors.newFixedThreadPool(4)
        repeat(4) { worker ->
            pool.execute {
                repeat(25) { i ->
                    store.record(song("w$worker-$i"), worker * 1_000_000L + i * 20_000L)
                    if (i % 5 == 0) store.flushNow()
                }
            }
        }
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        store.flushNow()
        assertEquals(100, store.snapshot().size)
        assertEquals(store.snapshot(), PlayHistoryStore(root).snapshot())
    }

    @Test fun browseMediaIdsAreStoredAsTheSongId() {
        file.writeText("""[{"songId":"song_42","title":"t","artist":"a","album":"b","albumId":"c","artistId":"d","artworkUrl":"","durationSec":1,"timestamp":2},
            {"songId":"42","title":"t","artist":"a","album":"b","albumId":"c","artistId":"d","artworkUrl":"","durationSec":1,"timestamp":1}]""")
        assertEquals(listOf("42", "42"), PlayHistoryStore(root).snapshot().map { it.songId })
    }

    @Test fun aBrowseIdEventWithMissingFieldsDoesNotEmptyTheHistory() {
        file.writeText("""[{"songId":"song_42","title":"t","durationSec":1,"timestamp":2},
            {"songId":"7","title":"t","artist":"a","album":"b","albumId":"c","artistId":"d","artworkUrl":"","durationSec":1,"timestamp":1}]""")
        val events = PlayHistoryStore(root).snapshot()
        assertEquals(listOf("42", "7"), events.map { it.songId })
        assertEquals("", events.first().artworkUrl)
    }

    @Test fun theFileStaysTheListEarlierVersionsWroteAndRead() {
        file.writeText("""[{"songId":"7","title":"t","durationSec":1,"timestamp":1}]""")
        val store = PlayHistoryStore(root)
        store.record(song("a"), 60_000)
        store.addImported(listOf(event("b", 30_000).copy(origin = "spotify@5", shuffle = true, ending = PlayEnding.SKIPPED)))
        store.flushNow()
        assertEquals(Gson().toJson(store.snapshot().toList()), file.readText())
        assertEquals(store.snapshot(), PlayHistoryStore(root).snapshot())
    }

    @Test fun aHistoryThatCannotBeReadIsPutAsideInsteadOfReplaced() {
        file.writeText("[{broken")
        val store = PlayHistoryStore(root)
        store.record(song("a"), 60_000)
        store.flushNow()
        assertEquals("[{broken", File(root, "play_history.json.unreadable").readText())
        assertEquals(listOf("a"), PlayHistoryStore(root).snapshot().map { it.songId })
    }

    @Test fun aHistoryPutAsideJoinsInAgainOnceItCanBeRead() {
        val aside = File(root, "play_history.json.unreadable")
        aside.writeText(Gson().toJson(listOf(event("b", 2_000), event("a", 1_000))))
        file.writeText(Gson().toJson(listOf(event("c", 3_000), event("b", 2_000))))
        val store = PlayHistoryStore(root)
        eventually { !aside.exists() }
        assertEquals(listOf("c", "b", "a"), store.snapshot().map { it.songId })
        assertEquals(listOf("c", "b", "a"), PlayHistoryStore(root).snapshot().map { it.songId })
    }

    @Test fun aPlayPutAsideInTwoStatesComesBackOnce() {
        val aside = File(root, "play_history_recent.json.unreadable")
        aside.writeText(Gson().toJson(listOf(event("b", 2_000).copy(listenedMs = 90_000), event("b", 2_000), event("a", 1_000))))
        val store = PlayHistoryStore(root)
        eventually { !aside.exists() }
        assertEquals(listOf("b" to 90_000L, "a" to 60_000L), store.snapshot().map { it.songId to it.listenedMs })
    }

    @Test fun clearingTheHistoryAlsoDeletesWhatWasPutAside() {
        val aside = File(root, "play_history.json.unreadable").apply { writeText("[{broken") }
        val store = PlayHistoryStore(root)
        store.clear()
        eventually { !aside.exists() }
        assertTrue(PlayHistoryStore(root).snapshot().isEmpty())
    }

    @Test fun songsLeaveTheFileOfALongHistoryAlone() {
        file.writeText(Gson().toJson(longHistory()))
        val store = counting()
        val start = 10_000_000_000L
        repeat(10) { i ->
            store.recordListening(song("s$i"), 5_000, start + i * 200_000L)
            store.recordListening(song("s$i"), 5_000, start + i * 200_000L + 5_000)
            store.endListeningSession()
            store.flushNow()
        }
        assertEquals(setOf("play_history_recent.json"), written.toSet())
        assertTrue(recentFile.length() < file.length() / 50)
        assertEquals(3_010, store.snapshot().size)
        assertEquals(10_000L, store.snapshot().first().listenedMs)
        assertEquals(store.snapshot(), PlayHistoryStore(root).snapshot())
        // and the next start goes on from both files
        val reopened = counting()
        reopened.record(song("later"), start + 9_000_000)
        reopened.flushNow()
        assertEquals(setOf("play_history_recent.json"), written.toSet())
        assertEquals(reopened.snapshot(), PlayHistoryStore(root).snapshot())
        assertEquals(3_011, reopened.snapshot().size)
    }

    @Test fun aPlayThatIsStillRunningWhenEverythingIsWrittenStaysOnePlay() {
        file.writeText(Gson().toJson(longHistory()))
        val store = counting()
        val start = 10_000_000_000L
        store.recordListening(song("a"), 5_000, start)
        store.addImported(listOf(event("imported", 90_000L)))
        store.flushNow()
        assertTrue("play_history.json" in written)
        written.clear()
        store.recordListening(song("a"), 4_000, start + 5_000)
        store.flushNow()
        assertEquals(listOf("play_history_recent.json"), written.toList())
        val reopened = PlayHistoryStore(root).snapshot()
        assertEquals(9_000L, reopened.single { it.songId == "a" }.listenedMs)
        assertEquals(store.snapshot(), reopened)
    }

    @Test fun manyNewPlaysMoveIntoTheHistoryFile() {
        file.writeText(Gson().toJson(longHistory()))
        val store = counting()
        repeat(300) { store.record(song("n$it"), 10_000_000_000L + it * 60_000L); store.flushNow() }
        assertEquals(1, written.count { it == "play_history.json" })
        assertEquals(3_300, store.snapshot().size)
        assertEquals(store.snapshot(), PlayHistoryStore(root).snapshot())
    }

    @Test fun aLongHistoryPutRightWhileLoadingIsWrittenOnceAsAWhole() {
        file.writeText(Gson().toJson(longHistory().map { if (it.songId == "old7") it.copy(songId = "song_old7") else it }))
        val store = counting()
        repeat(2) { store.record(song("n$it"), 10_000_000_000L + it * 60_000L); store.flushNow() }
        assertEquals(listOf("play_history.json", "play_history_recent.json"), written.toList())
        assertFalse("song_" in file.readText())
        assertEquals(store.snapshot(), PlayHistoryStore(root).snapshot())
    }

    @Test fun aClearedHistoryStaysEmptyWhateverWasLeftToSave() {
        file.writeText(Gson().toJson(longHistory()))
        val store = PlayHistoryStore(root)
        store.recordListening(song("a"), 5_000, 10_000_000_000L)
        store.flushNow()
        val leftOver = recentFile.readBytes()
        store.recordListening(song("a"), 5_000, 10_000_005_000L)
        store.clear()
        store.flushNow()
        assertFalse(recentFile.exists())
        // the app may have been closed between the two files
        recentFile.writeBytes(leftOver)
        assertTrue(PlayHistoryStore(root).snapshot().isEmpty())
    }

    @Test fun aWriteThatRunsOutOfMemoryIsTriedAgain() {
        var full = true
        val store = PlayHistoryStore(root) { target, content -> if (full) throw OutOfMemoryError("test") else writeFileAtomically(target, content) }
        store.record(song("a"), 60_000)
        store.flushNow()
        assertFalse(file.exists())
        full = false
        store.flushNow()
        assertEquals(listOf("a"), PlayHistoryStore(root).snapshot().map { it.songId })
    }

    @Test fun aRunningWriteNeverHoldsUpTheNextTick() {
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val store = PlayHistoryStore(root) { target, content -> writing.countDown(); release.await(); writeFileAtomically(target, content) }
        store.record(song("a"), 60_000)
        assertTrue(writing.await(10, TimeUnit.SECONDS))
        val tick = Executors.newSingleThreadExecutor()
        try {
            tick.submit { store.recordListening(song("b"), 5_000, 120_000) }.get(5, TimeUnit.SECONDS)
        } finally {
            release.countDown()
            tick.shutdown()
        }
        assertEquals(listOf("b", "a"), store.snapshot().map { it.songId })
        store.flushNow()
        assertEquals(listOf("b", "a"), PlayHistoryStore(root).snapshot().map { it.songId })
    }
}
