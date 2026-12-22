package com.aurora.music.data

import com.aurora.music.model.DetailInfo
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

class PlaylistOfflineTest {
    @get:Rule val folder = TemporaryFolder()
    private val session = Session("https://server.example", "listener", "", "token")
    private val owner = PlaybackSourceIdentity.fromSession(session, "")
    private fun song(id: String, url: String) = Song(id, id, "Artist", "", "", 10, streamUrl = url)
    private fun detail(songs: List<Song>, count: Int = songs.size) =
        DetailData(DetailInfo("Trip", "", "", 0, false, count, "Playlist"), songs)

    private fun source(onCollection: (String, String) -> Unit = { _, _ -> }, all: () -> List<Song>): MediaBackend = Proxy.newProxyInstance(MediaBackend::class.java.classLoader,
        arrayOf(MediaBackend::class.java)) { _, method, args ->
        when (method.name) {
            "getSession" -> session
            "getSupportsOfflineBrowsing" -> false
            "playbackSourceIdentity" -> owner
            "playbackCollectionIdentity" -> PlaybackCollectionIdentity("example-playlist", args[2] as? String)
            "streamUrl" -> ""
            "collectionTracks" -> { onCollection(args[0] as String, args[1] as String); all() }
            else -> error("Unexpected ${method.name}")
        }
    } as MediaBackend

    @Test fun startingFromDetailPreservesPlaylistManifestAndArtworkAndCanBeStoppedFromReopenedChecklist() = runBlocking {
        val release = CountDownLatch(1)
        val manager = DownloadManager(folder.newFolder(), { File(it).toURI().toString() }, { uri ->
            "cover".byteInputStream().takeIf { uri == "content://library/cover" }
        }, currentServerIdProvider = { session.server }, playbackSourceProvider = { owner },
            copyCached = { url, file, _ ->
                if (url.endsWith("/later")) check(release.await(5, TimeUnit.SECONDS))
                file.writeText("audio")
            })
        val songs = listOf("first", "later", "first").map { song(it, "aurora-cache://songs/$it") }
        val page = detail(songs.take(1), songs.size).let {
            it.copy(info = it.info.copy(subtitle = "Road mix", artUrl = "content://library/cover"))
        }
        val source = source { songs }
        val repository = MusicRepository({ source }, manager)
        try {
            assertTrue(repository.collectionOffline("playlist", "trip", page, session.accountKey()).downloadMissing())
            withTimeout(5000) { manager.downloads.first { "first" in it } }
            val checklist = repository.collectionOffline("playlist", "trip", page, session.accountKey())
            assertTrue(checklist.observe().first().downloading)
            checklist.stopDownloading()
            assertNull(manager.states.value["later"])
            val manifest = withTimeout(5000) { manager.collections.first { it.singleOrNull()?.coverPath?.isNotBlank() == true } }.single()
            assertEquals("Trip", manifest.title)
            assertEquals("Road mix", manifest.subtitle)
            assertEquals(songs.map { it.id }, manifest.trackIds)
            assertEquals("cover", File(manifest.coverPath).readText())
            val offline = MusicRepository({ null }, manager, offlineProvider = { true })
            val saved = requireNotNull(offline.detail("playlist", "trip"))
            assertEquals(3, saved.info.songCount)
            assertEquals(listOf("first", "first"), saved.tracks.map { it.id })
        } finally {
            release.countDown()
        }
    }

    @Test fun stoppingAbortsActiveCopiesAndSkipsQueuedSongsExceptAnIndependentRequest() = runBlocking {
        val started = CopyOnWriteArrayList<String>()
        val active = CountDownLatch(3)
        val release = CountDownLatch(1)
        val manager = DownloadManager(folder.newFolder(), { File(it).toURI().toString() }, { null },
            currentServerIdProvider = { session.server }, playbackSourceProvider = { owner },
            copyCached = { url, file, _ ->
                started += url.substringAfterLast('/')
                active.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                file.writeText("audio")
            })
        val songs = (1..8).map { song("s$it", "aurora-cache://songs/s$it") }
        val source = source { songs }
        val list = MusicRepository({ source }, manager).collectionOffline("playlist", "trip", detail(songs), session.accountKey())
        try {
            assertTrue(list.downloadMissing())
            assertTrue(active.await(5, TimeUnit.SECONDS))
            val independent = songs.first { it.id !in started }
            assertTrue(manager.downloadSong(independent))
            list.stopDownloading()
            withTimeout(5000) { manager.states.first { it[independent.id] is DownloadState.Downloading } }
            assertEquals(setOf(independent.id), manager.states.value.keys)
            release.countDown()
            withTimeout(5000) { manager.downloads.first { independent.id in it } }
            assertEquals(4, started.size)
            assertEquals(setOf(independent.id), manager.downloads.value.keys)
            assertFalse(list.observe().first().downloading)
        } finally {
            release.countDown()
        }
    }

    @Test fun pagedLikedSongsUseTheirViewAndSavedFavoritesRemainInOfflineLikedSongs() = runBlocking {
        val manager = DownloadManager(folder.newFolder(), { File(it).toURI().toString() }, { null },
            playbackSourceProvider = { owner }, copyCached = { _, file, _ -> file.writeText("audio") })
        val tracks = listOf(song("known", "aurora-cache://known"), song("new", "aurora-cache://new"))
        assertTrue(manager.downloadSong(tracks.first()))
        withTimeout(5000) { manager.downloads.first { tracks.first().id in it } }
        val requests = mutableListOf<Pair<String, String>>()
        val backend = source({ kind, id -> requests += kind to id }) { tracks }
        var offline = false
        val repository = MusicRepository({ backend }, manager, offlineProvider = { offline })
        val checklist = repository.collectionOffline("liked", "spotify", detail(tracks.take(1), 2), session.accountKey())
        assertEquals(listOf("liked" to "spotify"), requests)
        assertEquals(1, checklist.observe().first().ready)
        assertTrue(checklist.downloadMissing())
        withTimeout(5000) { checklist.observe().first { it.ready == 2 } }
        offline = true
        assertEquals(tracks.map { it.id }.toSet(), repository.detail("liked", ALL_LIKED_ID)!!.tracks.map { it.id }.toSet())
    }

    @Test fun removingLikedSongsKeepsWhatAPlaylistListsAndEndsItsOwnTransfers() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val manager = DownloadManager(folder.newFolder(), { File(it).toURI().toString() }, { null },
            currentServerIdProvider = { session.server }, playbackSourceProvider = { owner },
            copyCached = { url, file, _ ->
                if (url.endsWith("/slow")) { started.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
                file.writeText("audio")
            })
        val shared = song("shared", "aurora-cache://songs/shared")
        val loose = song("loose", "aurora-cache://songs/loose")
        val liked = listOf(shared, loose, song("slow", "aurora-cache://songs/slow"))
        val source = source { liked }
        val repository = MusicRepository({ source }, manager)
        try {
            assertTrue(manager.downloadCollection("trip", "playlist", "Trip", "", "", listOf(shared)))
            val list = repository.collectionOffline("liked", "all", detail(liked), session.accountKey())
            assertTrue(list.downloadMissing())
            assertTrue(started.await(5, TimeUnit.SECONDS))
            withTimeout(5000) { manager.downloads.first { it.keys == setOf("shared", "loose") } }
            assertTrue(repository.removeLooseDownloads("liked", "all", liked.map { it.id }))
            assertNull(manager.states.value["slow"])
            assertFalse(list.observe().first().downloading)
        } finally {
            release.countDown()
        }
        Thread.sleep(200)
        assertEquals(setOf("shared"), manager.downloads.value.keys)
        assertEquals("audio", File(manager.get("shared")!!.audioPath).readText())
        assertFalse(repository.removeLooseDownloads("liked", "all", listOf("loose", "slow")))
        assertTrue(repository.removeDownloadedCollection("trip", "playlist"))
        assertTrue(manager.downloads.value.isEmpty())
    }

    @Test fun removingAPlaylistKeepsWhatWasSavedForLikedSongsOrByItself() = runBlocking {
        val dir = folder.newFolder()
        fun open() = DownloadManager(dir, { File(it).toURI().toString() }, { null }, currentServerIdProvider = { session.server },
            playbackSourceProvider = { owner }, copyCached = { _, file, _ -> file.writeText("audio") })
        var manager = open()
        val songs = listOf("listed", "before", "after", "single").map { song(it, "aurora-cache://songs/$it") }
        val (listed, before, after, single) = songs
        val source = source { songs }
        fun repository() = MusicRepository({ source }, manager)
        suspend fun awaitDownloads(vararg ids: String) = withTimeout(5000) { manager.downloads.first { it.keys == ids.toSet() } }
        suspend fun like(vararg liked: Song) {
            withTimeout(5000) { manager.offlineBatches.first { it.isEmpty() } }
            assertTrue(repository().collectionOffline("liked", "all", detail(liked.toList()), session.accountKey()).downloadMissing())
        }
        like(before)
        assertTrue(manager.downloadSong(single))
        awaitDownloads("before", "single")
        assertTrue(manager.downloadCollection("trip", "playlist", "Trip", "", "", songs))
        awaitDownloads("listed", "before", "after", "single")
        // already here through the playlist when liked songs ask for it
        like(before, after)
        manager.flushNow()
        manager = open()
        assertTrue(repository().removeDownloadedCollection("trip", "playlist"))
        assertEquals(setOf("before", "after", "single"), manager.downloads.value.keys)

        assertTrue(manager.downloadCollection("trip", "playlist", "Trip", "", "", listOf(listed, before)))
        awaitDownloads("listed", "before", "after", "single")
        assertTrue("the playlist still lists one of them", repository().removeLooseDownloads("liked", "all", listOf("before", "after")))
        assertEquals(setOf("listed", "before", "single"), manager.downloads.value.keys)
        assertTrue(repository().removeDownloadedCollection("trip", "playlist"))
        assertEquals("nothing else asked for it any more", setOf("single"), manager.downloads.value.keys)
    }

    @Test fun stopReopenedBatchKeepsCompletedAndSharedDownloadsAndCanImmediatelyRetry() = runBlocking {
        val sharedStarted = CountDownLatch(1)
        val firstStarted = CountDownLatch(1)
        val staleFinished = CountDownLatch(1)
        val releaseStale = CountDownLatch(1)
        val releaseShared = CountDownLatch(1)
        val attempts = AtomicInteger()
        val sharedAttempts = AtomicInteger()
        val manager = DownloadManager(folder.newFolder(), { File(it).toURI().toString() }, { null },
            currentServerIdProvider = { session.server }, playbackSourceProvider = { owner },
            copyCached = { url, file, progress ->
                when (url.substringAfterLast('/')) {
                    "shared" -> {
                        sharedAttempts.incrementAndGet()
                        sharedStarted.countDown()
                        check(releaseShared.await(10, TimeUnit.SECONDS))
                        file.writeText("shared")
                    }
                    "slow" -> if (attempts.incrementAndGet() == 1) {
                        firstStarted.countDown()
                        // Model a third-party copy that finishes late even after cancellation.
                        while (releaseStale.count != 0L) {
                            try { releaseStale.await(10, TimeUnit.SECONDS) } catch (_: InterruptedException) {}
                        }
                        file.writeText("stale"); staleFinished.countDown(); progress(1f)
                    } else file.writeText("retry")
                    else -> file.writeText("done")
                }
            })
        val songs = listOf("done", "slow", "shared").map { song(it, "aurora-cache://music/$it") }
        val source = source { songs }
        val repository = MusicRepository({ source }, manager)
        val first = repository.collectionOffline("playlist", "a", detail(songs), session.accountKey())
        val second = repository.collectionOffline("playlist", "b", detail(songs.takeLast(1)), session.accountKey())
        try {
            assertTrue(first.downloadMissing())
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
            assertTrue(sharedStarted.await(5, TimeUnit.SECONDS))
            withTimeout(5000) { manager.downloads.first { "done" in it } }
            assertTrue(second.downloadMissing())
            val reopened = repository.collectionOffline("playlist", "a", detail(songs), session.accountKey())
            assertTrue(reopened.observe().first().downloading)
            reopened.stopDownloading()
            assertFalse(reopened.observe().first().downloading)
            assertTrue(second.observe().first().downloading)
            assertNull(manager.states.value["slow"])
            assertEquals("done", File(manager.get("done")!!.audioPath).readText())
            assertTrue(reopened.downloadMissing())
            withTimeout(5000) { manager.downloads.first { "slow" in it } }
            releaseStale.countDown()
            assertTrue(staleFinished.await(5, TimeUnit.SECONDS))
            releaseShared.countDown()
            withTimeout(5000) { reopened.observe().first { it.ready == 3 && !it.downloading } }
            assertFalse(second.observe().first().downloading)
            assertEquals("retry", File(manager.get("slow")!!.audioPath).readText())
            assertEquals(1, sharedAttempts.get())
        } finally {
            releaseStale.countDown()
            releaseShared.countDown()
        }
    }

    @Test fun fullPlaylistChecksReadableFilesCountsOccurrencesAndDownloadsOnlyTheMissingTracks() = runBlocking {
        val copied = CopyOnWriteArrayList<String>()
        val manager = DownloadManager(folder.newFolder(), { File(it).toURI().toString() }, { uri ->
            if (uri == "content://device/song") "audio".byteInputStream() else null
        }, currentServerIdProvider = { session.server }, playbackSourceProvider = { owner },
            copyCached = { url, file, _ -> copied += url; file.writeText("audio") })
        val disk = song("disk", folder.newFile("track 1.flac").apply { writeText("audio") }.toURI().toString() + "#t=0.000,2.000")
        val onDevice = song("device", "content://device/song")
        val missing = song("missing", "aurora-cache://missing")
        val gone = song("gone", "content://device/gone")
        val full = listOf(disk, onDevice, missing, gone, disk, missing)
        val source = source { full }
        val repository = MusicRepository({ source }, manager)
        val list = repository.collectionOffline("playlist", "p", detail(full.take(1), 7), session.accountKey())
        val initial = list.observe().first()
        assertEquals(3, initial.ready)
        assertEquals(7, initial.total)
        assertEquals(1, initial.unlisted)
        assertEquals(listOf(missing, gone, missing), initial.missing.map { it.song.copy(playbackSource = null) })
        assertEquals(OfflineTrackState.UNAVAILABLE, initial.missing[1].state)
        assertFalse(list.downloadMissing { false })
        assertTrue(list.downloadMissing())
        withTimeout(5000) { list.observe().first { it.ready == 5 } }
        assertTrue(list.downloadMissing())
        assertEquals(listOf(missing.streamUrl), copied)
        assertTrue(File(manager.get(missing.id)!!.audioPath).delete())
        assertEquals(3, list.observe().first().ready)
        assertTrue(list.downloadMissing())
        withTimeout(5000) { list.observe().first { it.ready == 5 } }
        assertEquals(listOf(missing.streamUrl, missing.streamUrl), copied)
    }

    @Test fun failureToListRemainingTracksAndAccountSwitchNeverMarkAPartialPlaylistReady() = runBlocking {
        val manager = DownloadManager(folder.newFolder(), { it }, { null })
        var active: MediaBackend? = source { error("server disconnected") }
        val repository = MusicRepository({ active }, manager)
        val list = repository.collectionOffline("playlist", "p", detail(listOf(song("a", "https://library/a")), 3), session.accountKey())
        val initial = list.observe().first()
        assertTrue(initial.listingFailed)
        assertEquals(2, initial.unlisted)
        active = null
        assertFalse(list.downloadMissing())
        assertTrue(manager.states.value.isEmpty())
    }

    @Test fun anotherAccountsMatchingRawIdCannotCountOrBeRetried() = runBlocking {
        val foreign = PlaybackSourceIdentity.fromSession(session.copy(username = "another"), "")
        val copies = CopyOnWriteArrayList<String>()
        val manager = DownloadManager(folder.newFolder(), { File(it).toURI().toString() }, { null },
            playbackSourceProvider = { foreign }, copyCached = { url, file, _ -> copies += url; file.writeText("foreign") })
        val track = song("same", "aurora-cache://same")
        assertTrue(manager.downloadSong(track.copy(playbackSource = foreign)))
        withTimeout(5000) { manager.states.first { it[track.id] == DownloadState.Done } }
        val source = source { listOf(track) }
        val checklist = MusicRepository({ source }, manager).collectionOffline("playlist", "p", detail(listOf(track.copy(playbackSource = owner))), session.accountKey())
        val summary = checklist.observe().first()
        assertEquals(0, summary.ready)
        assertEquals(OfflineTrackState.UNAVAILABLE, summary.missing.single().state)
        assertFalse(checklist.downloadMissing())
        assertEquals(listOf(track.streamUrl), copies)
    }

    @Test fun completeAndPartialBatchesRespectAnotherAccountsReservationWhileSafePartialDownloadsKeepTheirManifest() = runBlocking {
        var active = PlaybackSourceIdentity.fromSession(session.copy(username = "other"), "")
        val manager = DownloadManager(folder.newFolder(), { File(it).toURI().toString() }, { null },
            currentServerIdProvider = { session.server }, playbackSourceProvider = { active },
            copyCached = { url, file, _ ->
                check(!url.endsWith("/foreign"))
                file.writeText("audio")
            })
        val foreign = song("raw", "aurora-cache://songs/foreign")
        assertTrue(manager.downloadCollection("foreign", "playlist", "Foreign", "", "", listOf(foreign)))
        withTimeout(5000) { manager.states.first { it["raw"] == DownloadState.Failed } }
        active = owner
        val original = song("original", "aurora-cache://songs/original")
        assertTrue(manager.downloadCollection("trip", "playlist", "Trip", "", "", listOf(original)))
        withTimeout(5000) { manager.downloads.first { original.id in it } }
        val source = source { error("Cannot fetch remaining page") }
        val repository = MusicRepository({ source }, manager)
        for (count in 1..2) {
            val page = detail(listOf(song("raw", "aurora-cache://songs/other-song")), count)
            assertFalse(repository.collectionOffline("playlist", "trip", page, session.accountKey()).downloadMissing())
            assertNull(manager.get("raw"))
        }
        val safe = song("safe", "aurora-cache://songs/safe")
        val partial = repository.collectionOffline("playlist", "trip", detail(listOf(safe), 2), session.accountKey())
        assertTrue(partial.observe().first().listingFailed)
        assertTrue(partial.downloadMissing())
        withTimeout(5000) { manager.downloads.first { safe.id in it } }
        assertEquals(listOf(original.id), manager.collections.value.single { it.id == "trip" }.trackIds)
    }

    @Test fun zeroByteFilesAndProviderStreamsAreMissingWhileUsableLocalPlaybackFallbacksCountOffline() = runBlocking {
        val empty = folder.newFile("empty.flac").toURI().toString()
        val audio = folder.newFile("match.flac").apply { writeText("audio") }.toURI().toString()
        val manager = DownloadManager(folder.newFolder(), { File(it).toURI().toString() }, { ByteArray(0).inputStream() })
        val tracks = listOf(song("empty", empty), song("empty-provider", "content://media/empty"), song("matched", "https://library/matched"))
        val repository = MusicRepository({ null }, manager, offlineProvider = { true }, localPlaybackCopy = { original ->
            original.takeIf { it.id == "matched" }?.copy(streamUrl = audio,
                playbackSource = PlaybackSourceIdentity(source = com.aurora.music.data.rules.RuleSource.LOCAL_FILE))
        })
        val status = repository.collectionOffline("playlist", "p", detail(tracks), null).observe().first()
        assertEquals(1, status.ready)
        assertEquals(listOf("empty", "empty-provider"), status.missing.map { it.song.id })
    }

    @Test fun offlineSavedPlaylistRetainsItsTotalAfterRemovalAndRejectsAnotherAccountsReplacementFile() = runBlocking {
        var active = owner
        val manager = DownloadManager(folder.newFolder(), { File(it).toURI().toString() }, { null },
            currentServerIdProvider = { session.server }, playbackSourceProvider = { active },
            copyCached = { _, file, _ -> file.writeText("audio") })
        val tracks = listOf(song("one", "aurora-cache://one"), song("two", "aurora-cache://two"))
        assertTrue(manager.downloadCollection("trip", "playlist", "Trip", "", "", tracks))
        withTimeout(5000) { manager.downloads.first { it.size == 2 } }
        manager.removeDownload("two")
        active = PlaybackSourceIdentity.fromSession(session.copy(username = "other"), "")
        assertTrue(manager.downloadSong(tracks.last()))
        withTimeout(5000) { manager.downloads.first { it.size == 2 } }
        val repository = MusicRepository({ null }, manager, offlineProvider = { true })
        val detail = requireNotNull(repository.detail("playlist", "trip"))
        assertEquals(listOf("one"), detail.tracks.map { it.id })
        val status = repository.collectionOffline("playlist", "trip", detail, null).observe().first()
        assertEquals(2, status.total)
        assertEquals(1, status.ready)
        assertEquals(1, status.unlisted)
    }
}
