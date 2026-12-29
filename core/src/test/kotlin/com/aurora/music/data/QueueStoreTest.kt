package com.aurora.music.data

import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.model.Song
import com.google.gson.Gson
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class QueueStoreTest {
    private val root: File = Files.createTempDirectory("aurora-queue").toFile()
    private val file = File(root, "queue_state.json")

    @After fun tearDown() {
        root.deleteRecursively()
    }

    private fun queue(vararg ids: String, position: Int = 0) =
        SavedQueue(ids.map { SavedTrack(id = it, streamUrl = "https://music.example/$it.flac") }, positionSec = position)

    @Test fun flushNowWritesPendingStateBeforeReturningAndOnlyOnce() {
        val writes = AtomicInteger()
        val store = QueueStore(root) { target, bytes -> writes.incrementAndGet(); persistBackupFileAtomically(target, bytes) }
        store.flushNow()
        assertFalse(file.exists())
        val saved = queue("a", "b", position = 42).copy(shuffle = true, shuffleOrder = listOf("b", "a"))
        store.save("alice", saved)
        store.flushNow()
        assertEquals(1, writes.get())
        assertEquals(saved, QueueStore(root).get("alice"))
        store.flushNow()
        store.requestFlush()
        Thread.sleep(100)
        assertEquals(1, writes.get())
    }

    @Test fun aQueueSavedWithTheServersLoginInItsAddressesLosesIt() {
        val signed = "https://music.example/rest/stream.view?id=a&u=alice&t=SECRET&s=SECRET&v=1.16.1&c=Aurora&f=json"
        file.writeText(Gson().toJson(mapOf("alice" to queue("a").let { it.copy(tracks = listOf(it.tracks!![0].copy(streamUrl = signed, artworkUrl = signed))) })))
        val store = QueueStore(root)
        val track = store.get("alice")!!.tracks!!.single()
        assertEquals(ServerLinks.withoutLogin(signed) to track.streamUrl, track.streamUrl to track.artworkUrl)
        store.save("bob", queue("x"))
        store.flushNow()
        assertFalse("SECRET" in file.readText())
        assertEquals(track, QueueStore(root).get("alice")!!.tracks!!.single())
    }

    @Test fun aQueueFromBeforeTheMusicBrainzIdStillLoadsAndGrowsOnlyWithIds() {
        file.writeText("""{"alice":{"tracks":[{"id":"s1","title":"Mysterons","artist":"Portishead","album":"Dummy","artworkUrl":"","streamUrl":"https://music.example/s1.flac",
            "albumId":"al1","artistId":"ar1","suffix":"flac","path":"","durationSec":306,"bitrateKbps":820,"sampleRateHz":44100,"bitDepth":16,"replayGainTrack":-6.5,"replayGainAlbum":-7.0,
            "liked":true,"explicit":false,"genre":"Trip Hop"}],"currentIndex":0,"positionSec":42,"shuffle":false,"repeat":0,"revision":3,"savedAtMs":1765000000000}}""")
        val old = QueueStore(root).get("alice")!!
        val song = old.tracks!!.single().toSong()
        assertEquals(42, old.positionSec)
        assertEquals("Mysterons" to "", song.title to song.ratingSubject().mbid)
        assertEquals("the same song as one listed today", song, song.toSavedTrack().toSong())
        fun written(song: Song) = QueueStore(root).run { save("alice", SavedQueue(listOf(song.toSavedTrack()))); flushNow(); file.readText() }
        assertFalse("mbid" in written(song))
        assertTrue("5d9e8ed0" in written(song.copy(mbid = "5d9e8ed0-9b1a-4b0f-9b6b-0c7a0a1c2f11")))
        assertEquals("5d9e8ed0-9b1a-4b0f-9b6b-0c7a0a1c2f11", QueueStore(root).get("alice")!!.tracks!!.single().toSong().mbid)
    }

    @Test fun aMovedPositionWritesOnlyTheSmallFileUntilTheQueueChanges() {
        val writes = mutableListOf<String>()
        val store = QueueStore(root) { target, bytes -> synchronized(writes) { writes += target.name }; persistBackupFileAtomically(target, bytes) }
        val alice = queue("a", "b", "c")
        store.save("alice", alice)
        store.save("bob", queue("x"))
        store.flushNow()
        store.save("alice", alice.copy(currentIndex = 2, positionSec = 30))
        store.flushNow()
        assertEquals(listOf("queue_state.json", "queue_positions.json"), synchronized(writes) { writes.toList() })
        val reloaded = QueueStore(root)
        assertEquals(alice.copy(currentIndex = 2, positionSec = 30), reloaded.get("alice"))
        assertEquals(queue("x"), reloaded.get("bob"))

        val reordered = alice.copy(currentIndex = 1, positionSec = 5, shuffleOrder = listOf("c", "b", "a"))
        store.save("alice", reordered)
        store.flushNow()
        assertEquals("queue_state.json", synchronized(writes) { writes.last() })
        assertEquals(listOf(file.name), root.list()!!.toList())
        assertEquals(reordered, QueueStore(root).get("alice"))
    }

    @Test fun theSameSongsInANewListOnlyMoveThePlace() {
        val writes = mutableListOf<String>()
        val store = QueueStore(root) { target, bytes -> synchronized(writes) { writes += target.name }; persistBackupFileAtomically(target, bytes) }
        store.save("alice", queue("a", "b"))
        store.flushNow()
        store.save("alice", queue("a", "b", position = 7))
        store.flushNow()
        assertEquals(listOf("queue_state.json", "queue_positions.json"), synchronized(writes) { writes.toList() })
        assertEquals(queue("a", "b", position = 7), QueueStore(root).get("alice"))
    }

    // the dj makes its lines anew each time, with the same content
    @Test fun aMovedPlaceDoesNotRewriteAQueueWithADjLine() {
        val writes = mutableListOf<String>()
        val store = QueueStore(root) { target, bytes -> synchronized(writes) { writes += target.name }; persistBackupFileAtomically(target, bytes) }
        fun lines(position: Int) = SavedQueue(listOf(SavedTrack("a", "A"), SavedTrack("radio:aurora-dj:1", "Aurora DJ")), positionSec = position)
        store.save("alice", lines(0))
        store.flushNow()
        for (second in 1..5) { store.save("alice", lines(second)); store.flushNow() }
        assertEquals(1, synchronized(writes) { writes.count { it == "queue_state.json" } })
        assertEquals(5, QueueStore(root).get("alice")!!.positionSec)
    }

    @Test fun songsQueuedUnderARowIdByOlderVersionsGetTheirOwnBack() = kotlinx.coroutines.runBlocking {
        val old = queue("song_a", "b", "song_c", position = 8).copy(shuffle = true, shuffleOrder = listOf("song_c", "song_a", "b"),
            autoplay = listOf("song_c"), smartPicks = listOf("b"))
        val own = queue("a", "b", "c", position = 8).copy(shuffle = true, shuffleOrder = listOf("c", "a", "b"), autoplay = listOf("c"), smartPicks = listOf("b"))
            .let { q -> q.copy(tracks = q.tracks!!.zip(old.tracks!!) { track, before -> track.copy(streamUrl = before.streamUrl) }) }
        file.writeText(com.google.gson.Gson().toJson(mapOf("alice" to old, "bob" to queue("x"))))
        val store = QueueStore(root)
        assertEquals(own, store.get("alice"))
        assertEquals(queue("x"), store.get("bob"))
        // a backup made back then too
        store.restoreAccount("carol", old)
        assertEquals(own, store.get("carol"))
        assertEquals(own, QueueStore(root).get("carol"))
    }

    @Test fun aShuffledQueueKeepsTheOrderItHadBefore() {
        val tracks = queue("b", "a", "c").tracks!!
        fun saved(shuffle: Boolean): SavedQueue? {
            QueueStore(root).apply {
                save("alice", playingQueue(tracks, 1, 5_900, 0, shuffle, listOf("a", "b", "c"), emptySet(), false, emptySet(), null))
                flushNow()
            }
            return QueueStore(root).get("alice")
        }
        assertEquals(listOf("a", "b", "c"), saved(shuffle = true)?.shuffleOrder)
        assertNull(saved(shuffle = false)?.shuffleOrder)
    }

    @Test fun aLostOriginIsWrittenInFullEvenWhenTheTracksStayTheSame() {
        val store = QueueStore(root)
        val alice = queue("a", "b").copy(origin = "playlist:p")
        store.save("alice", alice)
        store.flushNow()
        assertEquals("playlist:p", QueueStore(root).get("alice")?.origin)
        store.save("alice", alice.copy(origin = null, positionSec = 9))
        store.flushNow()
        assertNull(QueueStore(root).get("alice")?.origin)
    }

    @Test fun aFullWriteThatNeverLandsKeepsTheLastSavedPosition() {
        val fail = AtomicBoolean(false)
        val store = QueueStore(root) { target, bytes -> if (fail.get()) throw IOException("killed"); persistBackupFileAtomically(target, bytes) }
        val alice = queue("a", "b", "c")
        store.save("alice", alice)
        store.flushNow()
        store.save("alice", alice.copy(currentIndex = 2, positionSec = 30))
        store.flushNow()
        fail.set(true)
        store.save("alice", queue("a", "b", "c", "d"))
        store.flushNow()
        assertEquals(alice.copy(currentIndex = 2, positionSec = 30), QueueStore(root).get("alice"))
        fail.set(false)
        store.flushNow()
    }

    @Test fun positionsLeftBehindByAnotherWriterAreIgnored() {
        val store = QueueStore(root)
        val alice = queue("a", "b", "c")
        store.save("alice", alice)
        store.flushNow()
        store.save("alice", alice.copy(currentIndex = 2, positionSec = 30))
        store.flushNow()
        file.writeText("""{"alice":{"tracks":[{"id":"x","streamUrl":"u"}],"currentIndex":0,"positionSec":0}}""")
        val reloaded = QueueStore(root).get("alice")!!
        assertEquals(0, reloaded.currentIndex)
        assertEquals(0, reloaded.positionSec)
    }

    @Test fun djSpeechIsNeverSaved() {
        val line = "radio:aurora-dj:1"
        val store = QueueStore(root)
        store.save("alice", queue("a", line, "b", position = 42).copy(currentIndex = 2, shuffleOrder = listOf(line, "b", "a")))
        val saved = store.get("alice")!!
        assertEquals(listOf("a", "b"), saved.tracks.orEmpty().map { it.id })
        assertEquals(1, saved.currentIndex)
        assertEquals(42, saved.positionSec)
        assertEquals(listOf("b", "a"), saved.shuffleOrder)
        store.save("alice", queue("a", line, "b", position = 42).copy(currentIndex = 1))
        val onLine = store.get("alice")!!
        assertEquals(1, onLine.currentIndex)
        assertEquals(0, onLine.positionSec)
    }

    @Test fun failedFlushStaysPendingForTheNextOne() {
        val fail = AtomicBoolean(true)
        val store = QueueStore(root) { target, bytes ->
            if (fail.get()) throw IOException("disk full")
            persistBackupFileAtomically(target, bytes)
        }
        store.save("alice", queue("a"))
        store.flushNow()
        assertFalse(file.exists())
        fail.set(false)
        store.flushNow()
        assertEquals(queue("a"), QueueStore(root).get("alice"))
    }

    @Test fun saveDoesNotWaitForASlowWrite() {
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val store = QueueStore(root) { target, bytes ->
            writing.countDown()
            release.await()
            persistBackupFileAtomically(target, bytes)
        }
        store.save("alice", queue("a"))
        val flush = Thread { store.flushNow() }.apply { start() }
        assertTrue(writing.await(5, TimeUnit.SECONDS))
        val saved = CountDownLatch(1)
        Thread { store.save("alice", queue("b")); saved.countDown() }.start()
        val returned = saved.await(2, TimeUnit.SECONDS)
        release.countDown()
        flush.join()
        assertTrue("save must not wait for the write in progress", returned)
        store.flushNow()
        assertEquals(queue("b"), QueueStore(root).get("alice"))
    }

    @Test fun queuesSavedBeforeShuffleOrderExistedLoadWithoutOne() {
        file.writeText("""{"alice":{"tracks":[{"id":"a","streamUrl":"u"}],"currentIndex":0,"positionSec":5,"shuffle":true,"repeat":1}}""")
        val saved = QueueStore(root).get("alice")!!
        assertNull(saved.shuffleOrder)
        assertTrue(saved.shuffle)
        assertEquals(5, saved.positionSec)
        assertEquals(listOf("a"), saved.tracks?.map { it.id })
    }

    @Test fun concurrentFlushesNeverOverlapAndLeaveTheLatestStateOnDisk() {
        val active = AtomicInteger()
        val overlapped = AtomicBoolean()
        val store = QueueStore(root) { target, bytes ->
            if (active.incrementAndGet() > 1) overlapped.set(true)
            try { persistBackupFileAtomically(target, bytes) } finally { active.decrementAndGet() }
        }
        val pool = Executors.newFixedThreadPool(4)
        val start = CyclicBarrier(4)
        repeat(4) { worker ->
            pool.execute {
                start.await()
                repeat(25) { i ->
                    store.save("account$worker", queue("t$i", position = i))
                    if (i % 2 == 0) store.flushNow() else store.requestFlush()
                }
            }
        }
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        store.flushNow()
        assertFalse(overlapped.get())
        assertEquals(listOf(file.name), root.list()!!.toList())
        val reloaded = QueueStore(root)
        repeat(4) { assertEquals(queue("t24", position = 24), reloaded.get("account$it")) }
    }
}
