package com.aurora.music.data

import com.aurora.music.model.Song
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class DownloadRecoveryTest {
    @get:Rule val folder = TemporaryFolder()

    private val session = Session("https://music.example", "listener", "", "token")
    private val identity = PlaybackSourceIdentity.fromSession(session, "")
    private val audio = ByteArray(5_000) { (it % 251).toByte() }
    private val calls = CopyOnWriteArrayList<String>()

    private class Answer(val body: ByteArray, val type: String? = "audio/flac", val code: Int = 200, val breaksOff: (() -> Unit)? = null)

    private class HalfASong(private val start: ByteArray, private val breaksOff: () -> Unit) : ResponseBody() {
        override fun contentType() = "audio/flac".toMediaType()
        override fun contentLength() = start.size * 2L
        override fun source() = object : ForwardingSource(Buffer().write(start)) {
            override fun read(sink: Buffer, byteCount: Long) = super.read(sink, byteCount).also {
                if (it < 0) { breaksOff(); throw SocketTimeoutException("timeout") }
            }
        }.buffer()
    }

    // answers by the last part of the url instead of the network, counting from one
    private fun server(answer: (song: String, call: Int) -> Answer) = OkHttpClient.Builder().addInterceptor { chain ->
        val song = chain.request().url.pathSegments.last()
        val given = synchronized(calls) { calls += song; answer(song, calls.count { it == song }) }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(given.code).message("")
            .body(given.breaksOff?.let { HalfASong(given.body, it) } ?: given.body.toResponseBody(given.type?.toMediaType())).build()
    }.build()

    private fun manager(dir: File, http: OkHttpClient, allowed: MutableStateFlow<Boolean?> = MutableStateFlow(true),
                        account: () -> Session = { session }, pauses: List<Long> = listOf(1L, 1L),
                        persist: (File, ByteArray) -> Unit = ::persistBackupFileAtomically) = DownloadManager(dir, { it }, { null },
        streamUrlProvider = { id, _, _ -> "${account().server}/stream/$id" },
        currentServerIdProvider = { account().server },
        playbackSourceProvider = { PlaybackSourceIdentity.fromSession(account(), "") },
        copyCached = { _, file, _ -> file.writeBytes(audio) },
        httpProvider = { http }, networkAllowed = { allowed }, persist = persist, retryPauses = pauses)

    private fun song(id: String, url: String = "https://music.example/stream/$id") = Song(id, "Song $id", "Artist", "Album", "", 100, streamUrl = url)

    private suspend fun DownloadManager.await(id: String, state: DownloadState) = withTimeout(10_000) { states.first { it[id] == state } }

    private fun waitFor(check: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!check()) {
            assertTrue("this takes too long", System.currentTimeMillis() < until)
            Thread.sleep(10)
        }
    }

    @Test fun aShortConnectionLossDoesNotEndASong() = runBlocking {
        val downloads = manager(folder.newFolder(), server { _, call ->
            if (call == 1) throw SocketTimeoutException("timeout")
            if (call == 2) Answer(ByteArray(0), code = 503) else Answer(audio)
        })
        assertTrue(downloads.downloadSong(song("a")))
        downloads.await("a", DownloadState.Done)
        assertEquals(listOf("a", "a", "a"), calls)
        assertArrayEquals(audio, File(downloads.get("a")!!.audioPath).readBytes())
    }

    @Test fun aSongTheServerRefusesIsAskedForOnce() = runBlocking {
        val dir = folder.newFolder()
        val http = server { _, _ -> Answer(ByteArray(0), code = 404) }
        val downloads = manager(dir, http)
        assertTrue(downloads.downloadSong(song("a")))
        downloads.await("a", DownloadState.Failed)
        assertEquals(listOf("a"), calls)
        downloads.flushNow()
        manager(dir, http).resumeDownloads()
        Thread.sleep(200)
        assertEquals(listOf("a"), calls)
    }

    @Test fun aRefusedYoutubeStreamGivesWayToTheOthersAndThenToNewLinks() = runBlocking {
        val asked = CopyOnWriteArrayList<String?>()
        val http = server { link, _ -> if (link == "new2") Answer(audio) else Answer(ByteArray(0), code = 403) }
        val downloads = DownloadManager(folder.newFolder(), { it }, { null }, httpProvider = { http }, resolveSentinel = { _, refused ->
            asked += refused
            if (asked.size > 2) emptyList() else listOf(1, 2).map { "https://music.example/${if (refused == null) "old" else "new"}$it" }
        })
        assertTrue(downloads.downloadSong(song("a", "aurora-yt://video/a")))
        downloads.await("a", DownloadState.Done)
        assertEquals(listOf("old1", "old2", "new1", "new2"), calls)
        assertEquals(listOf(null, "https://music.example/old1"), asked)
        assertArrayEquals(audio, File(downloads.get("a")!!.audioPath).readBytes())

        // without a single link there is nothing to replace
        assertTrue(downloads.downloadSong(song("b", "aurora-yt://video/b")))
        downloads.await("b", DownloadState.Failed)
        assertEquals(3, asked.size)
    }

    @Test fun aSourceThatStaysAwayCostsItsOtherSongsOneTryAndAllOfThemComeBackLater() = runBlocking {
        var online = false
        val downloads = manager(folder.newFolder(), server { _, _ -> if (online) Answer(audio) else throw SocketTimeoutException("timeout") })
        assertTrue(downloads.downloadSong(song("a")))
        downloads.await("a", DownloadState.Failed)
        assertEquals(3, calls.size)
        assertTrue(downloads.downloadSong(song("b")))
        downloads.await("b", DownloadState.Failed)
        assertEquals(4, calls.size)
        online = true
        downloads.resumeDownloads()
        withTimeout(10_000) { downloads.downloads.first { it.keys == setOf("a", "b") } }
        assertEquals(6, calls.size)
    }

    @Test fun aSourceThatStaysAwayIsAskedForOneSongAtATime() = runBlocking {
        val (dir, reopened) = folder.newFolder() to folder.newFolder()
        val http = server { _, _ -> throw SocketTimeoutException("timeout") }
        val songs = (1..4).map { song("s$it") }
        val before = manager(dir, http, pauses = emptyList())
        assertTrue(before.downloadCollection("p", "playlist", "P", "", "", songs))
        withTimeout(10_000) { before.states.first { all -> songs.all { all[it.id] == DownloadState.Failed } } }
        before.flushNow()
        waitFor { runCatching { File(dir, "unfinished.json").copyTo(File(reopened, "unfinished.json"), overwrite = true) }.isSuccess }
        calls.clear()

        // each opening of the app costs one request and puts nothing on the screen, also after a restart
        val downloads = manager(reopened, http, pauses = emptyList())
        val shown = CopyOnWriteArrayList<DownloadState>()
        val watching = launch(Dispatchers.Default) { downloads.states.collect { shown += it.values } }
        for (asked in 1..songs.size) {
            downloads.resumeDownloads()
            waitFor { downloads.states.value.size == asked }
            assertEquals(asked, calls.size)
        }
        watching.cancel()
        assertEquals(setOf<DownloadState>(DownloadState.Failed), shown.toSet())
    }

    @Test fun aCopyFromTheCacheDoesNotMeanThatTheSourceIsBack() = runBlocking {
        val downloads = manager(folder.newFolder(), server { _, _ -> throw SocketTimeoutException("timeout") }, pauses = emptyList())
        assertTrue(downloads.downloadSong(song("a")))
        downloads.await("a", DownloadState.Failed)
        assertTrue(downloads.downloadSong(song("cached", "aurora-cache://cached")))
        downloads.await("cached", DownloadState.Done)
        Thread.sleep(200)
        assertEquals(listOf("a"), calls)
    }

    private fun neverCostsASong(outage: () -> Answer): Unit = runBlocking {
        var online = false
        val downloads = manager(folder.newFolder(), server { _, _ -> if (online) Answer(audio) else outage() }, pauses = emptyList())
        assertTrue(downloads.downloadAll(listOf(song("a"), song("b"))))
        waitFor { downloads.resumeDownloads(); calls.size >= 20 }
        online = true
        waitFor { downloads.resumeDownloads(); downloads.downloads.value.size == 2 }
    }

    @Test fun aSourceOutOfReachNeverCostsASong() = neverCostsASong { throw SocketTimeoutException("timeout") }

    // the proxy of a home server answers for it
    @Test fun aServerThatIsSwitchedOffNeverCostsASong() = neverCostsASong { Answer(ByteArray(0), code = 502) }

    @Test fun aSongThatKeepsBreakingOffIsGivenUp() = runBlocking {
        val downloads = manager(folder.newFolder(), server { _, _ -> Answer(audio, breaksOff = {}) }, pauses = emptyList())
        assertTrue(downloads.downloadSong(song("a")))
        downloads.await("a", DownloadState.Failed)
        waitFor { downloads.resumeDownloads(); calls.size == 3 }
        repeat(20) { downloads.resumeDownloads(); Thread.sleep(10) }
        assertEquals(3, calls.size)
        assertNull(downloads.get("a"))
    }

    @Test fun aSongThatFailsWhileItsSourceWorksIsGivenUp() = runBlocking {
        val downloads = manager(folder.newFolder(), server { song, _ -> Answer(if (song == "bad") ByteArray(0) else audio) }, pauses = emptyList())
        fun tries() = calls.count { it == "bad" }
        assertTrue(downloads.downloadSong(song("bad")))
        // every song that arrives has the bad one tried again
        for (round in 1..5) {
            waitFor { tries() == minOf(round, 3) && downloads.states.value["bad"] == DownloadState.Failed }
            assertTrue(downloads.downloadSong(song("good$round")))
            downloads.await("good$round", DownloadState.Done)
        }
        Thread.sleep(200)
        assertEquals(3, tries())
    }

    @Test fun askingAgainForASongThatIsTriedQuietlyShowsIt() = runBlocking {
        val held = CountDownLatch(1)
        val downloads = manager(folder.newFolder(), server { _, call ->
            if (call == 2) held.await()
            throw SocketTimeoutException("timeout")
        }, pauses = emptyList())
        assertTrue(downloads.downloadSong(song("a")))
        downloads.await("a", DownloadState.Failed)
        downloads.resumeDownloads()
        waitFor { calls.size == 2 }
        assertEquals(DownloadState.Failed, downloads.states.value["a"])
        assertTrue(downloads.downloadSong(song("a")))
        assertEquals(DownloadState.Queued, downloads.states.value["a"])
        held.countDown()
        downloads.await("a", DownloadState.Failed)
        assertEquals(2, calls.size)
    }

    @Test fun aSongThatIsTriedQuietlyShowsAsSoonAsSomethingArrives() = runBlocking {
        val allowed = MutableStateFlow<Boolean?>(true)
        val downloads = manager(folder.newFolder(), server { _, call ->
            if (call == 1) throw SocketTimeoutException("timeout")
            // progress is shown a few times a second
            Thread.sleep(300)
            Answer(audio, breaksOff = if (call == 2) ({ allowed.value = false }) else null)
        }, allowed, pauses = emptyList())
        assertTrue(downloads.downloadSong(song("a")))
        downloads.await("a", DownloadState.Failed)
        downloads.resumeDownloads()
        downloads.await("a", DownloadState.Queued)
        allowed.value = true
        downloads.await("a", DownloadState.Done)
        assertEquals(3, calls.size)
    }

    @Test fun whatWasAskedForGoesOnAfterARestart() = runBlocking {
        val dir = folder.newFolder()
        val waiting = manager(dir, server { _, _ -> Answer(audio) }, MutableStateFlow(false))
        assertTrue(waiting.downloadSong(song("single", "https://music.example/stream/single?t=login-token")))
        assertTrue(waiting.downloadCollection("album", "album", "Album", "", "", listOf(song("one").copy(trackNumber = 7), song("two"))))
        assertTrue(waiting.downloadCollection("gone", "playlist", "Gone", "", "", listOf(song("removed"))))
        waiting.removeCollection("gone")
        waiting.flushNow()
        assertTrue(calls.isEmpty())
        assertFalse("a login must not be stored", "login-token" in File(dir, "unfinished.json").readText())

        var account = session.copy(username = "somebody else")
        val reopened = manager(dir, server { _, _ -> Answer(audio) }, account = { account })
        reopened.resumeDownloads()
        Thread.sleep(200)
        assertTrue("another account must not fetch them", calls.isEmpty())
        account = session
        reopened.resumeDownloads()
        withTimeout(10_000) { reopened.downloads.first { it.keys == setOf("single", "one", "two") } }
        assertEquals(setOf("single", "one", "two"), calls.toSet())
        assertEquals(7, reopened.get("one")!!.trackNumber)
        assertEquals(identity.providerId, reopened.get("one")!!.playbackSource?.providerId)

        waitFor { !File(dir, "unfinished.json").exists() }
        manager(dir, server { _, _ -> Answer(audio) }).resumeDownloads()
        Thread.sleep(200)
        assertEquals(3, calls.size)
    }

    @Test fun aRestartOnlyRemovesWhatWasLeftHalfDone() = runBlocking {
        val dir = folder.newFolder()
        val kept = DownloadedSong("kept", "Kept", "Artist", "", "", "", 100,
            File(dir, "server/kept.audio").apply { parentFile.mkdirs(); writeText("audio") }.absolutePath, "")
        File(dir, "index.json").writeText(Gson().toJson(listOf(kept)))
        val half = File(dir, "server/transfer_123/audio").apply { parentFile.mkdirs(); writeText("half a song") }
        val older = File(dir, "transfer_9/audio").apply { parentFile.mkdirs(); writeText("half a song") }
        val cover = File(dir, "server/cover_1.part").apply { writeText("half a cover") }
        val downloads = manager(dir, server { _, _ -> Answer(audio) })
        waitFor { listOf(half.parentFile, older.parentFile, cover).none { it.exists() } }
        assertEquals(setOf("kept"), downloads.downloads.value.keys)
        assertEquals("audio", File(downloads.get("kept")!!.audioPath).readText())
    }

    // windows keeps a file that is open, the other systems delete it at once
    @Test fun aSongRemovedWhileItPlaysIsGoneAfterARestart() = runBlocking {
        val dir = folder.newFolder()
        val http = server { _, _ -> Answer(audio) }
        val before = manager(dir, http)
        assertTrue(before.downloadAll(listOf(song("a"), song("b"))))
        withTimeout(10_000) { before.downloads.first { it.size == 2 } }
        val (a, b) = listOf("a", "b").map { File(before.get(it)!!.audioPath) }
        listOf(a, b).map { it.inputStream() }.also { before.removeDownloads(listOf("a", "b")) }.forEach { it.close() }
        // one of them is downloaded again in the meantime
        assertTrue(before.downloadSong(song("b")))
        waitFor { runCatching { File(dir, "index.json").readText() }.getOrDefault("").let { "\"id\":\"b\"" in it && "\"id\":\"a\"" !in it } }
        manager(dir, http)
        waitFor { a.parentFile.list()?.toList() == listOf(b.name) }
        assertArrayEquals(audio, b.readBytes())
    }

    @Test fun songsWaitForAConnectionTheyMayUseWhileCopiesGoOn() = runBlocking {
        val allowed = MutableStateFlow<Boolean?>(null)
        val downloads = manager(folder.newFolder(), server { _, _ -> Answer(audio) }, allowed)
        val ids = (1..5).map { "s$it" }
        assertTrue(downloads.downloadAll(ids.map { song(it) }))
        assertTrue(downloads.downloadSong(song("cached", "aurora-cache://cached")))
        downloads.await("cached", DownloadState.Done)
        allowed.value = false
        Thread.sleep(200)
        assertTrue(calls.isEmpty())
        assertEquals(setOf(DownloadState.Queued), ids.map { downloads.states.value[it] }.toSet())
        allowed.value = true
        withTimeout(10_000) { downloads.downloads.first { it.keys.containsAll(ids) } }
        assertEquals(ids.size, calls.size)
    }

    @Test fun aSongOnTheDeviceIsCopiedWithoutAConnection() = runBlocking {
        val held = MutableStateFlow<Boolean?>(false)
        val downloads = DownloadManager(folder.newFolder(), { it }, { audio.inputStream() },
            streamUrlProvider = { id, _, _ -> if (id == "local") "content://media/local" else "https://music.example/stream/$id" },
            networkAllowed = { held })
        val local = song("local", "content://media/local")
        // a server's song with a match on the device is still fetched from the server
        val matched = song("matched", "content://media/other")
        assertFalse(downloads.needsNetwork(local))
        assertTrue(downloads.needsNetwork(matched))
        assertTrue(downloads.downloadAll(listOf(matched, local)))
        downloads.await("local", DownloadState.Done)
        assertArrayEquals(audio, File(downloads.get("local")!!.audioPath).readBytes())
        assertEquals(DownloadState.Queued, downloads.states.value["matched"])
    }

    @Test fun leavingTheAllowedConnectionPausesASongInsteadOfFailingIt() = runBlocking {
        val allowed = MutableStateFlow<Boolean?>(true)
        // on its last try, a later one would notice the change before it starts
        val downloads = manager(folder.newFolder(), server { _, call ->
            if (call == 1) { allowed.value = false; throw IOException("unexpected end of stream") }
            Answer(audio)
        }, allowed, pauses = emptyList())
        assertTrue(downloads.downloadSong(song("a")))
        waitFor { calls.size == 1 }
        downloads.await("a", DownloadState.Queued)
        Thread.sleep(200)
        assertEquals(1, calls.size)
        allowed.value = true
        downloads.await("a", DownloadState.Done)
        assertEquals(2, calls.size)
    }

    @Test fun aConnectionLeftDuringTheLookupIsNotUsedForTheSong() = runBlocking {
        val allowed = MutableStateFlow<Boolean?>(true)
        val http = server { _, _ -> Answer(audio) }
        val lookups = AtomicInteger()
        val downloads = DownloadManager(folder.newFolder(), { it }, { null }, httpProvider = { http }, networkAllowed = { allowed },
            downloadUrlResolverProvider = { { id, _, _ -> if (lookups.incrementAndGet() == 1) allowed.value = false; "https://music.example/stream/$id" } })
        assertTrue(downloads.downloadSong(song("a")))
        waitFor { lookups.get() == 1 }
        downloads.await("a", DownloadState.Queued)
        Thread.sleep(200)
        assertTrue(calls.isEmpty())
        allowed.value = true
        downloads.await("a", DownloadState.Done)
        assertEquals(listOf("a"), calls)
    }

    @Test fun anErrorPageIsNeverSavedAsASong() = runBlocking {
        val pages = mapOf(
            "xml" to Answer("""<subsonic-response status="failed"/>""".toByteArray(), "text/xml"),
            "json" to Answer("""{"error":"no license"}""".toByteArray(), "application/json; charset=utf-8"),
            "html" to Answer("<html>Sign in</html>".toByteArray(), "text/html"),
            "untyped" to Answer("\r\n<!DOCTYPE html>".toByteArray(), null),
        )
        val songs = mapOf("flac" to Answer(audio), "binary" to Answer(audio, "application/octet-stream"),
            "text" to Answer(audio, "text/plain"), "mislabelled" to Answer(audio, "text/html; charset=UTF-8"), "nothing" to Answer(audio, null))
        val downloads = manager(folder.newFolder(), server { song, _ -> pages[song] ?: songs.getValue(song) })
        for (id in pages.keys) {
            assertTrue(downloads.downloadSong(song(id)))
            downloads.await(id, DownloadState.Failed)
            assertNull(downloads.get(id))
        }
        assertEquals("a page stays a page", pages.size, calls.size)
        for (id in songs.keys) {
            assertTrue(downloads.downloadSong(song(id)))
            downloads.await(id, DownloadState.Done)
            assertArrayEquals(audio, File(downloads.get(id)!!.audioPath).readBytes())
        }
    }

    @Test fun aSourceThatTimesOutFailsInsteadOfStartingOverForGood() = runBlocking {
        val tries = AtomicInteger()
        val downloads = DownloadManager(folder.newFolder(), { it }, { null }, copyExtension = { _, _, _ ->
            tries.incrementAndGet()
            runBlocking { withTimeout(1) { delay(10_000) } }
        }, retryPauses = listOf(1L, 1L))
        assertTrue(downloads.downloadSong(song("a", "aurora-extension://plugin/a")))
        downloads.await("a", DownloadState.Failed)
        assertEquals(1, tries.get())
    }

    @Test fun aLongListSharesItsIndexWrites() = runBlocking {
        val writes = CopyOnWriteArrayList<Int>()
        val dir = folder.newFolder()
        val downloads = manager(dir, server { _, _ -> Answer(audio) }, persist = { file, bytes ->
            if (file.name == "index.json") writes += JsonParser.parseString(bytes.decodeToString()).asJsonArray.size()
            persistBackupFileAtomically(file, bytes)
        })
        val songs = (1..40).map { song("s$it") }
        assertTrue(downloads.downloadCollection("p", "playlist", "P", "", "", songs))
        withTimeout(10_000) { downloads.downloads.first { it.size == songs.size } }
        waitFor { writes.lastOrNull() == songs.size }
        assertTrue("${writes.size} writes for ${songs.size} songs", writes.size <= 3)
        withTimeout(10_000) { while (manager(dir, server { _, _ -> Answer(audio) }).downloads.value.size != songs.size) Thread.sleep(50) }
    }
}
