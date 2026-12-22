package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PlaylistDownloadTest {
    @get:Rule val folder = TemporaryFolder()

    // The two accounts deliberately share a server and use identical song and playlist IDs.
    private fun source(account: String): MediaBackend {
        val session = Session("https://server.example", account, "", "token", ServerType.SUBSONIC)
        val identity = PlaybackSourceIdentity.fromSession(session, "")
        return Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, args ->
            when (method.name) {
                "getSession" -> session
                "playbackSourceIdentity" -> identity
                "playbackCollectionIdentity" -> PlaybackCollectionIdentity("$account/${args!![1]}", args[2] as? String)
                "streamUrl", "downloadUrl" -> "file://$account/${args!![0]}"
                else -> error("Unexpected ${method.name}")
            }
        } as MediaBackend
    }

    private fun DownloadManager.sync(source: MediaBackend, id: String, vararg tracks: String, title: String = id, cover: String = "") =
        reconcilePlaylistDownload(source, id, title, "${tracks.size} tracks", cover,
            tracks.map { Song(it, it, "Artist", "Album", "", 100) })

    private suspend fun DownloadManager.awaitState(id: String, state: DownloadState) {
        withTimeout(5_000) { states.first { it[id] == state } }
    }

    @Test fun refreshKeepsOccurrencesAndFilesAndOnlyFetchesMissingTracks() = runBlocking {
        val reads = AtomicInteger()
        val manager = DownloadManager(folder.newFolder(), { it }, { uri ->
            if (!uri.endsWith("/cover")) reads.incrementAndGet()
            uri.byteInputStream()
        })
        val source = source("alice")
        assertTrue(manager.sync(source, "p", "a", "b", "a", cover = "file://alice/cover"))
        manager.awaitState("a", DownloadState.Done)
        manager.awaitState("b", DownloadState.Done)
        val first = withTimeout(5_000) { manager.collections.first { it.singleOrNull()?.coverPath?.isNotEmpty() == true } }.single()
        assertEquals(listOf("a", "b", "a"), first.trackIds)
        assertEquals("file://alice/cover", File(first.coverPath).readText())
        assertTrue(manager.sync(source, "p", "b", "c", title = "Renamed"))
        manager.awaitState("c", DownloadState.Done)
        val refreshed = manager.collections.value.single()
        assertEquals("Renamed", refreshed.title)
        assertEquals("2 tracks", refreshed.subtitle)
        assertEquals(listOf("b", "c"), refreshed.trackIds)
        assertEquals(first.coverPath, refreshed.coverPath)
        assertEquals("file://alice/a", File(manager.get("a")!!.audioPath).readText())
        assertEquals(3, reads.get())
        assertTrue(File(manager.get("b")!!.audioPath).delete())
        assertTrue(manager.sync(source, "p", "b", "c"))
        manager.awaitState("b", DownloadState.Done)
        assertEquals("file://alice/b", File(manager.get("b")!!.audioPath).readText())
        assertEquals(4, reads.get())
    }

    @Test fun pendingSharedTrackIsCopiedOnceAndForeignOwnerCannotClaimIt() = runBlocking {
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val reads = AtomicInteger()
        val manager = DownloadManager(folder.newFolder(), { it }, { uri ->
            reads.incrementAndGet()
            started.countDown()
            check(proceed.await(5, TimeUnit.SECONDS))
            uri.byteInputStream()
        })
        val alice = source("alice")
        try {
            assertTrue(manager.sync(alice, "first", "a"))
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertTrue(manager.sync(alice, "second", "a"))
            assertFalse(manager.sync(source("bob"), "other", "a"))
            assertFalse(manager.sync(source("bob"), "first", "b"))
        } finally {
            proceed.countDown()
        }
        manager.awaitState("a", DownloadState.Done)
        assertEquals(1, reads.get())
        manager.removeCollection("first")
        assertEquals(listOf("second"), manager.collections.value.map { it.id })
        assertEquals("file://alice/a", File(manager.get("a")!!.audioPath).readText())
    }

    @Test fun failedTransferIsRetriedAtNextRefresh() = runBlocking {
        val attempts = AtomicInteger()
        val manager = DownloadManager(folder.newFolder(), { it }, { uri ->
            if (attempts.incrementAndGet() == 1) null else uri.byteInputStream()
        })
        val alice = source("alice")
        assertTrue(manager.sync(alice, "p", "a"))
        manager.awaitState("a", DownloadState.Failed)
        assertFalse(manager.sync(source("bob"), "other", "a"))
        assertTrue(manager.sync(alice, "p", "a"))
        manager.awaitState("a", DownloadState.Done)
        assertEquals(2, attempts.get())
    }

    @Test fun queuedTracksRecheckDownloadEligibilityBeforeOpeningTheirStream() = runBlocking {
        val active = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val allowed = java.util.concurrent.atomic.AtomicBoolean(true)
        val reads = AtomicInteger()
        val manager = DownloadManager(folder.newFolder(), { it }, { uri ->
            reads.incrementAndGet()
            active.countDown()
            check(proceed.await(5, TimeUnit.SECONDS))
            uri.byteInputStream()
        }, automaticDownloadsAllowed = { allowed.get() })
        val source = source("alice")
        val ids = (1..10).map { "track-$it" }.toTypedArray()
        try {
            assertTrue(manager.sync(source, "p", *ids))
            assertTrue(active.await(5, TimeUnit.SECONDS))
            allowed.set(false)
        } finally {
            proceed.countDown()
        }
        withTimeout(5_000) { manager.states.first { states ->
            states.values.none { it == DownloadState.Queued || it is DownloadState.Downloading }
        } }
        assertTrue(reads.get() in 1 until ids.size)
        allowed.set(true)
        assertTrue(manager.sync(source, "p", *ids))
        withTimeout(5_000) { manager.downloads.first { it.size == ids.size } }
        assertEquals(ids.size, reads.get())
    }

    @Test fun localPlaybackMatchKeepsTheOriginalPlaylistAccountsDownloadSource() = runBlocking {
        val manager = DownloadManager(folder.newFolder(), { it }, { it.byteInputStream() })
        val source = source("alice")
        val local = Session("device", "local", "", "", ServerType.LOCAL)
        val matched = Song("a", "A", "Artist", "Album", "", 100, streamUrl = "file://device/match",
            playbackSource = PlaybackSourceIdentity.fromSession(local, ""))
        assertTrue(manager.reconcilePlaylistDownload(source, "p", "P", "", "", listOf(matched)))
        manager.awaitState("a", DownloadState.Done)
        assertEquals(PlaybackSourceIdentity.fromSession(source.session, "").providerId, manager.get("a")!!.playbackSource?.providerId)
        assertEquals("file://alice/a", File(manager.get("a")!!.audioPath).readText())
    }

    @Test fun removingAPlaylistEndsItsTransfersAndFreesTheirSlots() = runBlocking {
        val active = CountDownLatch(3)
        val proceed = CountDownLatch(1)
        val opened = CopyOnWriteArrayList<String>()
        val manager = DownloadManager(folder.newFolder(), { it }, { uri ->
            opened += uri.substringAfterLast('/')
            if (!uri.endsWith("/other")) {
                active.countDown()
                check(proceed.await(5, TimeUnit.SECONDS))
            }
            uri.byteInputStream()
        })
        val ids = (1..10).map { "track-$it" }.toTypedArray()
        try {
            assertTrue(manager.sync(source("alice"), "p", *ids))
            assertTrue(active.await(5, TimeUnit.SECONDS))
            manager.removeCollection("p")
            assertTrue(manager.states.value.isEmpty())
            assertTrue(manager.downloadSong(Song("other", "Other", "Artist", "", "", 100, streamUrl = "file://alice/other")))
            manager.awaitState("other", DownloadState.Done)
        } finally {
            proceed.countDown()
        }
        Thread.sleep(200)
        assertEquals(4, opened.size)
        assertEquals(setOf("other"), manager.downloads.value.keys)
    }

    @Test fun removingAllDownloadsOfAServerEndsWhatIsOnItsWay() = runBlocking {
        val active = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val opened = CopyOnWriteArrayList<String>()
        var server = "https://one.example"
        val dir = folder.newFolder()
        val manager = DownloadManager(dir, { it }, { uri ->
            opened += uri.substringAfterLast('/')
            active.countDown()
            check(proceed.await(5, TimeUnit.SECONDS))
            uri.byteInputStream()
        }, currentServerIdProvider = { server })
        fun songs(vararg ids: String) = ids.map { Song(it, it, "Artist", "", "", 100, streamUrl = "file://fixture/$it") }
        try {
            assertTrue(manager.downloadAll(songs("a", "b", "c", "d", "e")))
            assertTrue(manager.downloadCollection("p", "playlist", "P", "", "", songs("e", "f")))
            server = "https://two.example"
            assertTrue(manager.downloadSong(songs("kept").single()))
            assertTrue(active.await(5, TimeUnit.SECONDS))
            manager.clearAll("https://one.example")
            assertEquals(setOf("kept"), manager.states.value.keys)
            assertTrue(manager.collections.value.isEmpty())
        } finally {
            proceed.countDown()
        }
        manager.awaitState("kept", DownloadState.Done)
        Thread.sleep(200)
        assertEquals(setOf("kept"), manager.downloads.value.keys)
        assertTrue(opened.size <= 4)
        manager.clearAll()
        assertTrue(manager.downloads.value.isEmpty())
        assertTrue(dir.walk().none { it.extension == "audio" })
    }

    @Test fun removingCollectionsWhileCopiesFinishCannotRestoreThemOrTheirExclusiveTrack() = runBlocking {
        val started = CountDownLatch(2)
        val proceed = CountDownLatch(1)
        val manager = DownloadManager(folder.newFolder(), { it }, { uri ->
            started.countDown()
            check(proceed.await(5, TimeUnit.SECONDS))
            uri.byteInputStream()
        })
        val source = source("alice")
        try {
            assertTrue(manager.sync(source, "p", "a", cover = "file://alice/cover"))
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertTrue(manager.sync(source, "second", "a"))
            manager.removeCollection("p")
            manager.removeCollection("second")
        } finally {
            proceed.countDown()
        }
        withTimeout(5_000) { manager.states.first { "a" !in it } }
        assertTrue(manager.collections.value.isEmpty())
        assertNull(manager.get("a"))
    }
}
