package com.aurora.music.desktop.audio

import com.aurora.music.data.cache.AudioCachePrefs
import com.aurora.music.desktop.audio.decode.FfmpegDecoder
import com.aurora.music.desktop.audio.decode.RawServer
import com.aurora.music.desktop.audio.decode.TestAssets
import com.aurora.music.desktop.audio.decode.decodeAll
import com.aurora.music.desktop.audio.decode.markedWav
import com.aurora.music.desktop.audio.decode.sendFile
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenChapter
import com.aurora.music.model.SpokenPart
import com.aurora.music.playback.LostConnection
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

class AudioCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = MockWebServer()
    private val files = mutableMapOf<String, ByteArray>()
    private val http = OkHttpClient()
    private var offline = false

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val bytes = files[request.path!!.substringBefore('?')] ?: return MockResponse().setResponseCode(404)
                val range = request.getHeader("Range")?.let { Regex("bytes=(\\d+)-(\\d*)").find(it) }
                    ?: return MockResponse().setBody(Buffer().write(bytes)).setHeader("Content-Type", "audio/mpeg")
                val start = range.groupValues[1].toInt()
                val end = range.groupValues[2].takeIf { it.isNotEmpty() }?.toInt()?.coerceAtMost(bytes.size - 1) ?: (bytes.size - 1)
                return MockResponse().setResponseCode(206).setBody(Buffer().write(bytes.copyOfRange(start, end + 1)))
                    .setHeader("Content-Range", "bytes $start-$end/${bytes.size}").setHeader("Content-Type", "audio/mpeg")
            }
        }
        server.start()
    }

    @After fun stop() = server.shutdown()

    private fun cache(limitBytes: Long = 1L shl 30) = AudioCache(temp.newFolder(), http, null, offline = { offline }, limitOf = { limitBytes }).also {
        runBlocking { it.configure(AudioCachePrefs(enabled = true)) }
    }

    private fun song(id: String, path: String, duration: Int = 30) =
        Song(id, "Song $id", "Artist", "Album", "", duration, streamUrl = server.url(path).toString())

    private fun upstream(song: Song) = { ResolvedStream(song.streamUrl, mapOf("X-Test" to "1")) }

    private fun fetch(url: String, range: String? = null): ByteArray =
        http.newCall(Request.Builder().url(url).apply { range?.let { header("Range", it) } }.build()).execute().use { it.body!!.bytes() }

    private fun fetch(url: String, range: String, out: java.io.OutputStream) =
        http.newCall(Request.Builder().url(url).header("Range", range).build()).execute().use { it.body!!.byteStream().copyTo(out) }

    private fun content(stream: ResolvedStream): ByteArray =
        if (stream.url.startsWith("file:")) File(java.net.URI(stream.url)).readBytes() else fetch(stream.url)

    private fun awaitCached(cache: AudioCache, count: Int) {
        val deadline = System.currentTimeMillis() + 10_000
        while (cache.songs.value.size < count && System.currentTimeMillis() < deadline) Thread.sleep(25)
        assertEquals(count, cache.songs.value.size)
    }

    @Test fun cachedBookRetainsItsChaptersAndResumePositionAfterRestart() {
        val root = temp.newFolder()
        val part = SpokenPart("book", startMs = 60_000, durationMs = 30_000,
            chapters = listOf(SpokenChapter("Two", 60_000)), resumeMs = 68_000, totalDurationMs = 90_000)
        val song = song("file2", "/file2.mp3").copy(spokenPart = part)
        files["/file2.mp3"] = byteArrayOf(1, 2, 3)
        AudioCache(root, http, null).use { cache ->
            runBlocking { cache.configure(AudioCachePrefs(enabled = true)) }
            fetch(cache.resolve(song, upstream(song)).url)
            awaitCached(cache, 1)
        }
        AudioCache(root, http, null).use { restored ->
            awaitCached(restored, 1)
            assertEquals(part, restored.songs.value.single().spokenPart)
        }
    }

    @Test fun streamsThroughTheCacheAndPlaysFromDiskAfterwards() {
        val audio = TestAssets.file("gapless.mp3").readBytes()
        files["/song.mp3"] = audio
        val cache = cache()
        val song = song("a1", "/song.mp3")
        val first = cache.resolve(song, upstream(song))
        assertTrue(first.url.startsWith("http://127.0.0.1:"))
        val streamed = FfmpegDecoder.open(first.url).use { decodeAll(it) }
        val original = FfmpegDecoder.open(TestAssets.file("gapless.mp3").path).use { decodeAll(it) }
        assertArrayEquals(original, streamed, 0.0)
        awaitCached(cache, 1)
        assertEquals("1", server.takeRequest().getHeader("X-Test"))

        val second = cache.resolve(song) { error("should not reach the network") }
        assertTrue(second.url.startsWith("file:"))
        assertArrayEquals(audio, File(java.net.URI(second.url)).readBytes())
        val cached = cache.songs.value.single()
        assertTrue(cached.streamUrl.startsWith("aurora-cache://"))
        assertEquals("Song a1", cached.title)
        assertTrue(cache.resolve(cached) { error("cached songs resolve locally") }.url.startsWith("file:"))
        assertEquals(audio.size.toLong(), cache.status.value.bytes)

        val copy = temp.newFile("promoted.mp3")
        cache.copyTo(cached.streamUrl, copy) {}
        assertArrayEquals(audio, copy.readBytes())
        cache.close()
    }

    // the player still gets audio from the source after the background download gives up
    @Test fun aFailedDownloadFallsBackToTheSource() {
        val audio = TestAssets.file("gapless.mp3").readBytes()
        files["/flaky.mp3"] = audio
        var failures = 1
        val flaky = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (failures-- > 0) MockResponse().setResponseCode(503) else flaky.dispatch(request)
        }
        val cache = cache()
        val song = song("f1", "/flaky.mp3")
        val local = cache.resolve(song, upstream(song))
        Thread.sleep(500)
        val streamed = FfmpegDecoder.open(local.url).use { decodeAll(it) }
        val original = FfmpegDecoder.open(TestAssets.file("gapless.mp3").path).use { decodeAll(it) }
        assertArrayEquals(original, streamed, 0.0)
        assertTrue(cache.songs.value.isEmpty())
        cache.close()
    }

    @Test fun aDroppedConnectionOnlyDelaysTheDownload() {
        val bytes = ByteArray(9 * 1024 * 1024) { (it * 31 % 251).toByte() }
        files["/long.bin"] = bytes
        val drops = java.util.concurrent.atomic.AtomicInteger(2)
        val shaky = http.newBuilder().addInterceptor { chain ->
            val later = chain.request().header("Range")?.startsWith("bytes=0-") == false
            if (later && drops.getAndDecrement() > 0) throw java.net.SocketException("Connection reset")
            chain.proceed(chain.request())
        }.build()
        AudioCache(temp.newFolder(), shaky, null).use { cache ->
            runBlocking { cache.configure(AudioCachePrefs(enabled = true)) }
            val song = song("long", "/long.bin")
            val url = cache.resolve(song, upstream(song)).url
            // like ffmpeg, which comes back for the rest once it is hung up on
            val got = java.io.ByteArrayOutputStream()
            eventually(20_000) {
                runCatching { fetch(url, "bytes=${got.size()}-", got) }
                got.size() >= bytes.size
            }
            assertArrayEquals(bytes, got.toByteArray())
            awaitCached(cache, 1)
            assertTrue(drops.get() <= 0)
        }
    }

    @Test fun whoeverReadsAlongHearsOfALostConnectionAtOnce() {
        val bytes = ByteArray(5 * 1024 * 1024) { (it * 31 % 251).toByte() }
        files["/long.bin"] = bytes
        val dead = http.newBuilder().addInterceptor { chain ->
            if (chain.request().header("Range")?.startsWith("bytes=0-") == false) throw java.net.SocketException("Connection reset")
            chain.proceed(chain.request())
        }.build()
        AudioCache(temp.newFolder(), dead, null).use { cache ->
            runBlocking { cache.configure(AudioCachePrefs(enabled = true)) }
            val song = song("long", "/long.bin")
            val url = cache.resolve(song, upstream(song)).url
            val started = System.nanoTime()
            assertTrue(runCatching { fetch(url) }.exceptionOrNull() is java.io.IOException)
            assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
        }
    }

    // a wav is opened with a jump back to its start, which must not wait until all of it has arrived
    @Test fun aSongStartsAndSeeksWhileTheRestOfItIsStillLoading() {
        val body = markedWav(20_000)
        val rest = java.util.concurrent.CountDownLatch(1)
        RawServer { request, out -> out.sendFile(request, body, pauseAt = body.size / 2) { rest.await(30, TimeUnit.SECONDS) } }.use { upstream ->
            cache().use { cache ->
                val song = song("wav", "/song.wav", duration = 20).copy(streamUrl = "${upstream.base}/song.wav")
                val url = cache.resolve(song) { ResolvedStream(song.streamUrl) }.url
                val opened = java.util.concurrent.CompletableFuture.supplyAsync {
                    FfmpegDecoder.open(url).use { decoder ->
                        val block = DoubleArray(480 * 2)
                        fun heardAt(ms: Long): Int {
                            decoder.seek(ms)
                            return if (decoder.read(block) > 0) Math.round(block[0] * 32_768).toInt() else -1
                        }
                        listOf(0L, 5_000L, 1_000L).map(::heardAt)
                    }
                }
                try { assertEquals(listOf(1, 5_001, 1_001), opened.get(10, TimeUnit.SECONDS)) } finally { rest.countDown() }
            }
        }
    }

    // subsonic servers report errors with status 200
    @Test fun anErrorAnswerIsNotKeptAsTheSong() {
        val page = "<subsonic-response status=\"failed\"/>"
        val audio = ByteArray(5000) { it.toByte() }
        files["/rest/stream.view"] = audio
        var failing = true
        val songs = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (failing) MockResponse().setHeader("Content-Type", "text/xml; charset=UTF-8").setBody(page) else songs.dispatch(request)
        }
        val cache = cache()
        val song = song("e1", "/rest/stream.view")
        assertEquals(page, String(fetch(cache.resolve(song, upstream(song)).url)))
        failing = false
        // a play right after the failed copy may still go past the cache
        val deadline = System.currentTimeMillis() + 10_000
        var url = cache.resolve(song, upstream(song)).url
        while (!url.startsWith("file:") && System.currentTimeMillis() < deadline) {
            assertArrayEquals(audio, fetch(url))
            Thread.sleep(25)
            url = cache.resolve(song, upstream(song)).url
        }
        assertArrayEquals(audio, File(java.net.URI(url)).readBytes())
        cache.close()
    }

    @Test fun servesRangesWhileDownloading() {
        val bytes = ByteArray(9 * 1024 * 1024) { (it * 31 % 251).toByte() }
        files["/big.bin"] = bytes
        val cache = cache()
        val song = song("big", "/big.bin")
        val url = cache.resolve(song, upstream(song)).url
        assertArrayEquals(bytes.copyOfRange(100, 200), fetch(url, "bytes=100-199"))
        assertArrayEquals(bytes.copyOfRange(bytes.size - 50, bytes.size), fetch(url, "bytes=${bytes.size - 50}-"))
        assertArrayEquals(bytes, fetch(url))
        awaitCached(cache, 1)
        cache.close()
    }

    @Test fun evictsTheLeastRecentlyPlayedOverTheLimit() {
        val cache = cache(limitBytes = 1024 * 1024)
        listOf("one", "two", "three").forEachIndexed { i, id ->
            files["/$id.bin"] = ByteArray(400 * 1024) { (it + i).toByte() }
            val song = song(id, "/$id.bin")
            fetch(cache.resolve(song, upstream(song)).url)
            // it is listed once the older ones have made room for it
            eventually(10_000) { cache.songs.value.any { it.id == id } }
            Thread.sleep(20)
        }
        assertEquals(listOf("Song three", "Song two"), cache.songs.value.map { it.title }.sorted())
        assertTrue(cache.status.value.bytes <= 1024 * 1024)
        cache.close()
    }

    @Test fun leavesRadioDisabledAndStreamingFormatsAlone() {
        files["/s.mp3"] = ByteArray(1000)
        val cache = cache()
        val radio = Song("radio:1", "Radio", "", "", "", 0, streamUrl = server.url("/s.mp3").toString())
        assertEquals(radio.streamUrl, cache.resolve(radio, upstream(radio)).url)
        val hls = song("h", "/list.m3u8")
        assertEquals(hls.streamUrl, cache.resolve(hls, upstream(hls)).url)
        val local = Song("l", "Local", "", "", "", 30, streamUrl = "file:///C:/music/a.flac")
        assertEquals(local.streamUrl, cache.resolve(local) { ResolvedStream(local.streamUrl) }.url)
        runBlocking { cache.configure(AudioCachePrefs(enabled = false)) }
        val plain = song("p", "/s.mp3")
        assertEquals(plain.streamUrl, cache.resolve(plain, upstream(plain)).url)
        cache.close()
    }

    @Test fun offlineModePlaysOnlyWhatIsHere() {
        files["/s.mp3"] = ByteArray(1000)
        val cache = cache()
        val kept = song("kept", "/s.mp3")
        fetch(cache.resolve(kept, upstream(kept)).url)
        awaitCached(cache, 1)
        offline = true
        assertTrue(cache.resolve(kept) { error("network used") }.url.startsWith("file:"))
        for (address in listOf("https://music.example/a.mp3", "aurora-yt://1", "aurora-sc://1")) {
            val failure = runCatching { cache.resolve(kept.copy(id = address, streamUrl = address)) { error("network used") } }.exceptionOrNull()
            assertTrue("$failure", failure is java.io.IOException && !LostConnection.isConnectionLoss(failure))
        }
        for (own in listOf(Song("l", "Local", "", "", "", 30, streamUrl = "C:/music/a.flac"), Song("f", "File", "", "", "", 30, streamUrl = "file:///C:/music/a.flac"),
            Song("radio:1", "Radio", "", "", "", 0, streamUrl = "http://radio.example/live"))) {
            assertEquals(own.streamUrl, cache.resolve(own, upstream(own)).url)
        }
        cache.close()
    }

    private fun secureServer(): Pair<MockWebServer, HeldCertificate> {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val secure = MockWebServer()
        secure.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory(), false)
        secure.dispatcher = server.dispatcher
        secure.start()
        return secure to certificate
    }

    @Test fun httpsLinksAreOpenedByTheAppsOwnClient() {
        val cache = cache()
        fun opened(song: Song) = cache.resolve(song) { ResolvedStream(song.streamUrl) }.url
        val link = song("s", "/").copy(streamUrl = "https://music.example/rest/stream.view?u=a&t=b&s=c")
        val own = "http://127.0.0.1:"
        assertTrue(opened(link.copy(durationSec = 0)).startsWith(own))
        assertTrue(cache.checked(link, ResolvedStream(link.streamUrl)).url.startsWith(own))
        runBlocking { cache.configure(AudioCachePrefs(enabled = false)) }
        assertTrue(opened(link).startsWith(own))
        for (left in listOf(link.copy(streamUrl = "https://cdn.example/playlist.m3u8"), link.copy(id = "radio:1", durationSec = 0))) {
            assertEquals(left.streamUrl, opened(left))
        }
        cache.close()
    }

    @Test fun aServerWithAnUnknownCertificateNeverSeesTheLink() {
        files["/song.mp3"] = TestAssets.file("gapless.mp3").readBytes()
        val (secure, certificate) = secureServer()
        val trusting = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val knows = http.newBuilder().sslSocketFactory(trusting.sslSocketFactory(), trusting.trustManager).build()
        secure.use {
            for (enabled in listOf(true, false)) for (client in listOf(http, knows)) AudioCache(temp.newFolder(), client, null).use { cache ->
                runBlocking { cache.configure(AudioCachePrefs(enabled)) }
                val song = song("s$enabled", "/").copy(streamUrl = "https://localhost:${secure.port}/song.mp3?u=a&t=b&s=c")
                val before = secure.requestCount
                val stream = cache.resolve(song) { ResolvedStream(song.streamUrl) }
                if (client === knows) assertEquals(10_001 * 2, FfmpegDecoder.open(stream.url).use { decodeAll(it) }.size)
                else {
                    val failure = runCatching { FfmpegDecoder.open(stream.url).close() }.exceptionOrNull()
                    assertTrue("$failure", failure != null && !LostConnection.isConnectionLoss(failure))
                    assertEquals(before, secure.requestCount)
                }
            }
        }
    }

    // a youtube match is usually corrected while the wrong song is still streaming in: that audio must not finish into
    // the cache and come back on the next play
    @Test fun forgettingASongMidStreamKeepsItsOldAudioOut() {
        files["/wrong.bin"] = ByteArray(2 * 1024 * 1024) { (it % 249).toByte() }
        val slow = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                slow.dispatch(request).throttleBody(64 * 1024, 40, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        val cache = cache()
        val song = song("m1", "/wrong.bin")
        val url = cache.resolve(song, upstream(song)).url
        val player = Thread { runCatching { fetch(url) } }.apply { start() }
        Thread.sleep(300)
        runBlocking { cache.forget(song.id).join() }
        player.join(15_000)
        Thread.sleep(300)
        assertTrue(cache.songs.value.isEmpty())
        var upstreamAgain = false
        cache.resolve(song) { upstreamAgain = true; ResolvedStream(song.streamUrl) }
        assertTrue("the corrected song is looked up again", upstreamAgain)
        cache.close()
    }

    @Test fun aCopyOfLowerQualityGivesWayOnceMoreIsAskedFor() {
        val low = ByteArray(4_000) { 1 }
        val full = ByteArray(9_000) { 2 }
        val cache = cache()
        for ((id, limited, higher) in listOf(Triple("subsonic", "maxBitRate=128", "maxBitRate=320"), Triple("jellyfin", "MaxStreamingBitrate=128000", "static=true"))) {
            files["/$id"] = low
            val before = song(id, "/$id?$limited")
            fetch(cache.resolve(before, upstream(before)).url)
            eventually(10_000) { cache.resolve(before, upstream(before)).url.startsWith("file:") }
            val after = song(id, "/$id?$higher")
            offline = true
            assertTrue(cache.resolve(after) { error("offline") }.url.startsWith("file:"))
            offline = false
            files["/$id"] = full
            assertArrayEquals(full, fetch(cache.resolve(after, upstream(after)).url))
            eventually(10_000) { cache.local(after)?.let { content(it).contentEquals(full) } == true }
            assertTrue(cache.resolve(before) { error("better than asked for") }.url.startsWith("file:"))
        }
        cache.close()
    }

    @Test fun aCopyKeptBeforeTheBestWasAskedForGivesWayUnlessItIsAServersOwnFile() {
        files["/youtube"] = ByteArray(4_000) { 1 }
        files["/best"] = ByteArray(9_000) { 2 }
        var best = false
        val cache = AudioCache(temp.newFolder(), http, null, offline = { offline }, best = { best })
        runBlocking { cache.configure(AudioCachePrefs(enabled = true)) }
        val found = song("yt", "/youtube").copy(streamUrl = "aurora-yt://video/yt")
        val own = song("server", "/youtube")
        fun file(path: String) = { ResolvedStream(server.url(path).toString()) }
        for (song in listOf(found, own)) {
            fetch(cache.resolve(song, file("/youtube")).url)
            eventually(10_000) { cache.resolve(song, file("/youtube")).url.startsWith("file:") }
        }
        best = true
        assertTrue(cache.resolve(own) { error("a server's file is already the best") }.url.startsWith("file:"))
        offline = true
        assertTrue(cache.resolve(found) { error("offline") }.url.startsWith("file:"))
        offline = false
        assertArrayEquals(files["/best"], fetch(cache.resolve(found, file("/best")).url))
        eventually(10_000) { cache.local(found)?.let { content(it).contentEquals(files["/best"]) } == true }
        assertTrue(cache.resolve(found) { error("already the best") }.url.startsWith("file:"))
        cache.close()
    }

    @Test fun theOlderCopyStaysWhenTheBetterOneCanNotBeHad() {
        val low = ByteArray(4_000) { 1 }
        val full = ByteArray(9_000) { 2 }
        files["/s"] = low
        val cache = cache()
        val before = song("s", "/s?maxBitRate=128")
        val after = song("s", "/s")
        fetch(cache.resolve(before, upstream(before)).url)
        awaitCached(cache, 1)
        files.clear()
        assertArrayEquals(low, fetch(cache.resolve(after, upstream(after)).url))
        files["/s"] = full
        // it may still be playing
        File(java.net.URI(cache.local(after)!!.url)).inputStream().use { playing ->
            playing.read()
            assertArrayEquals(full, fetch(cache.resolve(after, upstream(after)).url))
            assertArrayEquals(low.copyOf(low.size - 1), playing.readBytes())
        }
        eventually(10_000) {
            assertArrayEquals(full, content(cache.resolve(after, upstream(after))))
            cache.local(after)?.let { content(it).contentEquals(full) } == true
        }
        cache.close()
    }

    @Test fun showsThatNumberTheirEpisodesAlikeKeepTheirOwnSound() {
        val cache = cache()
        val shows = listOf("one", "two").map { song("podcast:1", "/$it").copy(album = "Show $it") }
        shows.forEach { files["/${it.album.substringAfter(' ')}"] = it.album.toByteArray() }
        for (episode in shows + shows) {
            val stream = cache.resolve(episode, upstream(episode)).url
            assertTrue(stream, stream.startsWith("http"))
            assertEquals(episode.album, String(fetch(stream)))
            eventually(10_000) { cache.songs.value.map { it.album } == listOf(episode.album) }
            assertEquals(episode.album, String(content(cache.resolve(episode) { error("it is kept") })))
        }
        slowly()
        files["/one"] = ByteArray(1024 * 1024)
        open(cache.resolve(shows[0], upstream(shows[0])).url).use {
            assertEquals("the other show's episode is still loading", shows[1].streamUrl, cache.resolve(shows[1], upstream(shows[1])).url)
        }
        cache.close()
    }

    // half a megabyte a second
    private fun slowly() {
        val fast = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = fast.dispatch(request).throttleBody(16 * 1024, 32, TimeUnit.MILLISECONDS)
        }
    }

    private fun open(url: String): okhttp3.Response = http.newCall(Request.Builder().url(url).header("Range", "bytes=0-").build()).execute()
        .also { it.body!!.byteStream().read(ByteArray(1024)) }

    @Test fun songsThatWereSkippedAreNotFetchedToTheEnd() {
        slowly()
        val names = listOf("a", "b", "c", "d", "e")
        names.forEach { files["/$it.bin"] = ByteArray(1024 * 1024) { i -> (i % 247).toByte() } }
        AudioCache(temp.newFolder(), http, null, abandonedAfterMs = 700).use { cache ->
            runBlocking { cache.configure(AudioCachePrefs(enabled = true)) }
            for (name in names.dropLast(1)) song(name, "/$name.bin").let { open(cache.resolve(it, upstream(it)).url).close() }
            val last = song("e", "/e.bin")
            assertEquals(1024 * 1024, fetch(cache.resolve(last, upstream(last)).url).size)
            awaitCached(cache, 1)
            Thread.sleep(1_500)
            assertEquals(listOf("Song e"), cache.songs.value.map { it.title })
        }
    }

    @Test fun aSongThatIsOpenedAgainSoonGoesOnLoading() {
        slowly()
        files["/a.bin"] = ByteArray(2 * 1024 * 1024) { (it % 247).toByte() }
        AudioCache(temp.newFolder(), http, null, abandonedAfterMs = 1_500).use { cache ->
            runBlocking { cache.configure(AudioCachePrefs(enabled = true)) }
            val song = song("a", "/a.bin")
            val url = cache.resolve(song, upstream(song)).url
            repeat(4) {
                open(url).close()
                Thread.sleep(500)
            }
            assertEquals(url, cache.resolve(song, upstream(song)).url)
            assertArrayEquals(files["/a.bin"], fetch(url))
            awaitCached(cache, 1)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun aSongThatWasStoppedCanBeFetchedAgain() {
        slowly()
        files["/a.bin"] = ByteArray(1024 * 1024) { (it % 247).toByte() }
        AudioCache(temp.newFolder(), http, null, abandonedAfterMs = 300).use { cache ->
            runBlocking { cache.configure(AudioCachePrefs(enabled = true)) }
            val song = song("a", "/a.bin")
            val first = cache.resolve(song, upstream(song)).url
            open(first).close()
            Thread.sleep(1_200)
            val second = cache.resolve(song, upstream(song)).url
            assertFalse(first == second)
            assertArrayEquals(files["/a.bin"], fetch(second))
            awaitCached(cache, 1)
            // whoever still holds the old address gets the song from its source
            assertArrayEquals(files["/a.bin"], fetch(first))
        }
    }

    @Test fun clearingRemovesEverything() {
        files["/c.bin"] = ByteArray(5000) { it.toByte() }
        val cache = cache()
        val song = song("c", "/c.bin")
        fetch(cache.resolve(song, upstream(song)).url)
        awaitCached(cache, 1)
        runBlocking { cache.clear() }
        assertEquals(0, cache.songs.value.size)
        assertEquals(0L, cache.status.value.bytes)
        assertFalse(cache.resolve(song, upstream(song)).url.startsWith("file:"))
        cache.close()
    }
}
