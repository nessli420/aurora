package com.aurora.music.data.cache

import android.content.ContextWrapper
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.androidFileUri
import com.aurora.music.data.openUri
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlaybackSourceIdentity
import com.aurora.music.data.Session
import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.data.remote.ServerMediaAccess
import com.aurora.music.data.rules.RuleSource
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenChapter
import com.aurora.music.model.SpokenPart
import com.aurora.music.playback.PresetContextPublisher
import com.aurora.music.playback.StreamFailover
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AudioCacheDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private fun directory() = File(context.cacheDir, "cache-test-${UUID.randomUUID()}").apply { mkdirs() }

    private fun item(uri: String = "https://audio.invalid/track.wav", provider: String = "provider:" + "a".repeat(64),
                     part: SpokenPart? = null): MediaItem {
        val song = Song("same-id", "Cache fixture", "Artist", "Album", "", 2, streamUrl = uri, albumId = "album",
            playbackSource = PlaybackSourceIdentity(provider, "Fixture", RuleSource.STREAM, "album:" + "b".repeat(64)),
            spokenPart = part)
        return MediaItem.Builder().setMediaId(song.id).setUri(uri).setMediaMetadata(MediaMetadata.Builder()
            .setTitle(song.title).setArtist(song.artist).setAlbumTitle(song.album).setExtras(PresetContextPublisher.extras(song)).build()).build()
    }
    private fun read(factory: DataSource.Factory, item: MediaItem, limit: Int = Int.MAX_VALUE): ByteArray {
        val source = factory.createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(item.localConfiguration!!.uri).setKey(item.localConfiguration!!.customCacheKey).build())
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (output.size() < limit) {
                val count = source.read(buffer, 0, minOf(buffer.size, limit - output.size()))
                if (count == -1) break
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        } finally { source.close() }
    }
    private suspend fun ready(cache: AudioCache) = withTimeout(5000) {
        assertFalse(cache.status.first { it.ready || it.failed }.failed)
    }

    @Test fun completeAudioReplaysWithoutUpstreamAndSurvivesRecreation() = runBlocking {
        val root = directory()
        var cache = AudioCache(context, null, directory = root)
        val audio = ByteArray(32 * 1024) { (it % 127).toByte() }
        val requests = AtomicInteger()
        val upstream = DataSource.Factory {
            val data = ByteArrayDataSource(audio)
            object : DataSource by data {
                override fun open(dataSpec: DataSpec): Long { requests.incrementAndGet(); return data.open(dataSpec) }
            }
        }
        try {
            ready(cache)
            val part = SpokenPart("book", startMs = 9000, durationMs = 2000,
                chapters = listOf(SpokenChapter("Two", 9000)), resumeMs = 9500, totalDurationMs = 11000)
            val prepared = cache.prepare(item(part = part))
            assertArrayEquals(audio, read(cache.factory(upstream), prepared))
            cache.refresh()
            assertEquals(1, cache.status.value.tracks)
            assertEquals(audio.size.toLong(), cache.status.value.bytes)
            assertArrayEquals(audio, read(cache.factory(upstream), prepared))
            assertEquals("Second playback must reuse cached bytes", 1, requests.get())
            cache.release()
            cache = AudioCache(context, null, directory = root)
            ready(cache)
            assertEquals(part, cache.songs.value.single().spokenPart)
            val offline = cache.prepare(item(cache.songs.value.single().streamUrl))
            assertArrayEquals(audio, read(cache.factory(DataSource.Factory { error("Offline playback requested the network") }), offline))
        } finally { cache.release(); root.deleteRecursively() }
    }

    @Test fun partialDisabledAndClearedDataAreNotAdvertisedAsOffline() = runBlocking {
        val root = directory()
        val cache = AudioCache(context, null, directory = root)
        val audio = ByteArray(16 * 1024) { 42 }
        val upstream = DataSource.Factory { ByteArrayDataSource(audio) }
        try {
            ready(cache)
            val prepared = cache.prepare(item())
            read(cache.factory(upstream), prepared, 1024)
            cache.refresh()
            assertTrue(cache.status.value.bytes > 0)
            assertEquals(0, cache.status.value.tracks)
            cache.clear()
            cache.configure(AudioCachePrefs(enabled = false))
            read(cache.factory(upstream), prepared)
            cache.refresh()
            assertEquals(0L, cache.status.value.bytes)
            cache.configure(AudioCachePrefs(enabled = true))
            read(cache.factory(upstream), prepared)
            cache.refresh()
            assertEquals(1, cache.songs.value.size)
            cache.clear()
            assertEquals(0L, cache.status.value.bytes)
            assertTrue(cache.songs.value.isEmpty())
        } finally { cache.release(); root.deleteRecursively() }
    }

    @Test fun clearDuringAnOpenStreamDoesNotInterruptReadingOrRecommitOldData() = runBlocking {
        val root = directory()
        val cache = AudioCache(context, null, directory = root)
        val audio = ByteArray(8192) { 63 }
        val source = cache.factory(DataSource.Factory { ByteArrayDataSource(audio) }).createDataSource()
        try {
            ready(cache)
            val prepared = cache.prepare(item())
            source.open(DataSpec.Builder().setUri(prepared.localConfiguration!!.uri).setKey(prepared.localConfiguration!!.customCacheKey).build())
            val buffer = ByteArray(1024)
            assertEquals(1024, source.read(buffer, 0, buffer.size))
            cache.clear()
            var remaining = 0
            while (true) { val read = source.read(buffer, 0, buffer.size); if (read < 0) break; remaining += read }
            assertEquals(audio.size - 1024, remaining)
            source.close()
            cache.refresh()
            assertEquals(0L, cache.status.value.bytes)
            assertTrue(cache.songs.value.isEmpty())
        } finally { source.close(); cache.release(); root.deleteRecursively() }
    }

    @Test fun quotaEvictsLeastRecentlyUsedAndShrinksImmediately() {
        val root = directory()
        val evictor = ResizableCacheEvictor(8192) {}
        val cache = SimpleCache(root, evictor, StandaloneDatabaseProvider(context))
        try {
            fun fill(key: String) {
                val factory = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(
                    DataSource.Factory { ByteArrayDataSource(ByteArray(4096)) })
                read(factory, MediaItem.Builder().setUri("https://fixture/$key").setCustomCacheKey(key).build())
            }
            fill("a"); Thread.sleep(2); fill("b")
            Thread.sleep(2)
            cache.startReadWriteNonBlocking("a", 0, 1)
            Thread.sleep(2); fill("c")
            assertTrue(cache.isCached("a", 0, 4096))
            assertFalse(cache.isCached("b", 0, 4096))
            assertTrue(cache.cacheSpace <= 8192)
            evictor.resize(cache, 4096)
            assertTrue(cache.cacheSpace <= 4096)
        } finally { cache.release(); root.deleteRecursively() }
    }

    @Test fun offlineCatalogueUsesUniqueIdsAndClearPreservesDownloads() = runBlocking {
        val root = directory()
        val isolated = object : ContextWrapper(context) { override fun getFilesDir() = File(root, "files").apply { mkdirs() } }
        val downloadDir = File(isolated.filesDir, "downloads").apply { mkdirs() }
        val saved = File(downloadDir, "manual.flac").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val cache = AudioCache(context, null, directory = File(root, "streams"))
        val downloads = DownloadManager(File(isolated.filesDir, "downloads"), ::androidFileUri, isolated::openUri, { _, _, _ -> error("Saving cached audio must not request a URL") }, copyCached = cache::copyTo)
        try {
            ready(cache)
            val factory = cache.factory(DataSource.Factory { ByteArrayDataSource(ByteArray(4096)) })
            read(factory, cache.prepare(item(provider = "provider:" + "a".repeat(64))))
            read(factory, cache.prepare(item(provider = "provider:" + "c".repeat(64))))
            cache.refresh()
            val repository = MusicRepository({ null }, downloads, offlineProvider = { true }, cachedSongsProvider = { cache.songs.value })
            val ids = cache.songs.value.map { "cached:${it.streamUrl.substringAfter("://")}" }
            assertEquals(2, ids.distinct().size)
            val songs = ids.map { checkNotNull(repository.songFor(it)) }
            assertEquals("only what was downloaded is in the offline library", 0, repository.allSongs().size)
            downloads.downloadSong(songs.first())
            withTimeout(5000) { downloads.states.first { it[songs.first().id] == com.aurora.music.data.DownloadState.Done } }
            assertEquals(1, repository.allSongs().size)
            val promoted = File(downloads.get(songs.first().id)!!.audioPath)
            cache.clear()
            assertEquals(1, repository.allSongs().size)
            assertEquals(4096L, promoted.length())
            assertArrayEquals(byteArrayOf(1, 2, 3), saved.readBytes())
        } finally { cache.release(); root.deleteRecursively() }
    }

    private val opus = ByteArray(40_000) { 1 }
    private val aac = ByteArray(50_000) { 2 }
    private fun link(format: Int, file: ByteArray, lookup: Int) =
        "https://rr$lookup---sn-fixture.googlevideo.com/videoplayback?expire=$lookup&itag=$format&clen=${file.size}"

    // the streams of a song after one more lookup, best first; links without a file are refused
    private class Lookup(private vararg val streams: Pair<String, ByteArray?>) : DataSource.Factory {
        val failover = StreamFailover().apply { offer(streams.map { it.first }) }
        val opened = mutableListOf<Pair<String, Long>>()
        override fun createDataSource(): DataSource = object : DataSource {
            private var file: DataSource? = null
            override fun open(dataSpec: DataSpec): Long {
                val url = dataSpec.uri.toString()
                val bytes = streams.toMap()[url] ?: throw HttpDataSource.InvalidResponseCodeException(403, null, null, emptyMap(), dataSpec, ByteArray(0))
                opened += url to dataSpec.position
                return ByteArrayDataSource(bytes).also { file = it }.open(dataSpec)
            }
            override fun addTransferListener(listener: TransferListener) = Unit
            override fun read(buffer: ByteArray, offset: Int, length: Int) = file!!.read(buffer, offset, length)
            override fun getUri() = file?.uri
            override fun close() { file?.close(); file = null }
        }
        // the key names the song and the link one of its files, like in YoutubeMediaSource
        fun item(song: MediaItem): MediaItem = song.buildUpon().setUri(streams.first().first).build()
        fun factory(cache: AudioCache) = cache.factory(failover.factory(this, this), failover)
    }
    private val sentinel = "aurora-yt://song?title=Cache"
    private fun AudioCache.play(lookup: Lookup, limit: Int = Int.MAX_VALUE) = read(lookup.factory(this), lookup.item(prepare(item(sentinel))), limit)

    @Test fun aCachedPartGoesOnInItsOwnFileAfterAnotherLookup() = runBlocking {
        val root = directory()
        var cache = AudioCache(context, null, directory = root)
        try {
            ready(cache)
            assertArrayEquals(aac.copyOf(10_000), cache.play(Lookup(link(251, opus, 1) to null, link(140, aac, 1) to aac), 10_000))
            cache.release()
            cache = AudioCache(context, null, directory = root)
            ready(cache)
            val next = Lookup(link(251, opus, 2) to opus, link(140, aac, 2) to aac)
            assertArrayEquals(aac, cache.play(next))
            assertEquals(listOf(link(140, aac, 2) to 10_000L), next.opened)
        } finally { cache.release(); root.deleteRecursively() }
    }

    @Test fun aCachedPartIsDroppedWhenTheSongIsAnotherFileNow() = runBlocking {
        val root = directory()
        val cache = AudioCache(context, null, directory = root)
        try {
            ready(cache)
            cache.play(Lookup(link(140, aac, 1) to aac), 10_000)
            val other = Lookup(link(251, opus, 2) to opus)
            assertArrayEquals(opus, cache.play(other))
            assertArrayEquals(opus, cache.play(other))
            assertEquals("Second playback must reuse cached bytes", listOf(link(251, opus, 2) to 0L), other.opened)
            // a whole song goes too when its match was changed
            assertArrayEquals(aac, cache.play(Lookup(link(140, aac, 3) to aac)))
        } finally { cache.release(); root.deleteRecursively() }
    }

    @Test fun aCachedPartWhoseFileIsRefusedMakesRoomForAnotherFile() = runBlocking {
        val root = directory()
        val cache = AudioCache(context, null, directory = root)
        try {
            ready(cache)
            cache.play(Lookup(link(140, aac, 1) to aac), 10_000)
            val refusing = Lookup(link(140, aac, 2) to null, link(251, opus, 2) to opus)
            assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) { cache.play(refusing) }
            assertArrayEquals("The song must not stop at the same spot again", opus, cache.play(refusing))
        } finally { cache.release(); root.deleteRecursively() }
    }

    @Test fun partsWithoutANoteOfTheirFileAreFetchedAgain() = runBlocking {
        val root = directory()
        val key = AudioCache.keyFor(sentinel, "provider:" + "a".repeat(64))
        val old = SimpleCache(root, ResizableCacheEvictor(1L shl 20) {}, StandaloneDatabaseProvider(context))
        read(CacheDataSource.Factory().setCache(old).setUpstreamDataSourceFactory { ByteArrayDataSource(aac) },
            MediaItem.Builder().setUri(link(140, aac, 1)).setCustomCacheKey(key).build(), 10_000)
        assertTrue(old.isCached(key, 0, 10_000))
        old.release()
        val cache = AudioCache(context, null, directory = root)
        try {
            ready(cache)
            assertArrayEquals(opus, cache.play(Lookup(link(251, opus, 2) to opus)))
        } finally { cache.release(); root.deleteRecursively() }
    }

    // 4.1.0 kept it under its address with the login inside
    @Test fun aServersSongKeptByAnOlderVersionPlaysAndCountsAsWhole() = runBlocking {
        val root = directory()
        val provider = "provider:" + "a".repeat(64)
        val session = Session("http://music.local:4533", "mia", "5a1b", "0123456789abcdef0123456789abcdef")
        val address = "http://music.local:4533/rest/stream.view?id=s1&format=raw&u=mia&t=${session.token}&s=${session.salt}&v=1.16.1&c=Aurora&f=json"
        val key = AudioCache.keyFor(address, provider)
        val old = SimpleCache(root, ResizableCacheEvictor(1L shl 20) {}, StandaloneDatabaseProvider(context))
        old.applyContentMetadataMutations(key, ContentMetadataMutations().set("custom_aurora_track_v1",
            """{"id":"same-id","title":"Cache fixture","artist":"Artist","album":"Album","duration":2,"provider":"$provider"}"""))
        read(CacheDataSource.Factory().setCache(old).setUpstreamDataSourceFactory { ByteArrayDataSource(aac) },
            MediaItem.Builder().setUri(address).setCustomCacheKey(key).build())
        old.release()
        var offline = false
        val asked = AtomicInteger()
        val cache = AudioCache(context, null, { offline }, root, ServerMediaAccess({ asked.incrementAndGet(); listOf(session) }, { emptyList() })::signed)
        try {
            ready(cache)
            val link = ServerLinks.withoutLogin(address)
            val song = Song("same-id", "Cache fixture", "Artist", "Album", "", 2, streamUrl = link,
                playbackSource = PlaybackSourceIdentity(provider, "Fixture", RuleSource.STREAM, null))
            assertTrue(cache.holds(song))
            assertFalse(cache.holds(song.copy(streamUrl = link.replace("id=s1", "id=s2"))))
            // a queue asks for each of its songs, and the accounts are read again every time
            asked.set(0)
            repeat(100) { assertFalse(cache.holds(song.copy(id = "other $it", streamUrl = link.replace("id=s1", "id=other$it")))) }
            assertEquals(0, asked.get())
            assertArrayEquals(aac, read(cache.factory(DataSource.Factory { ByteArrayDataSource(ByteArray(4096)) }), cache.prepare(item(link, provider))))
            offline = true
            val here = cache.prepare(item(link, provider))
            assertEquals(AudioCache.SCHEME, here.localConfiguration!!.uri.scheme)
            assertArrayEquals(aac, read(cache.factory(DataSource.Factory { error("There is no network") }), here))
            assertEquals("http", cache.prepare(item(link.replace("id=s1", "id=s2"), provider)).localConfiguration!!.uri.scheme)
        } finally { cache.release(); root.deleteRecursively() }
    }

    @Test fun forgettingASongMidStreamKeepsItsOldAudioOut() = runBlocking {
        val root = directory()
        val cache = AudioCache(context, null, directory = root)
        val (old, new) = ByteArray(1_500_000) { 1 } to ByteArray(1_400_000) { 2 }
        val prepared = cache.prepare(item())
        val source = cache.factory(DataSource.Factory { ByteArrayDataSource(old) }).createDataSource()
        try {
            ready(cache)
            // the player writes pieces of 1 MB
            source.open(DataSpec.Builder().setUri(prepared.localConfiguration!!.uri).setKey(prepared.localConfiguration!!.customCacheKey)
                .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION).build())
            val buffer = ByteArray(1024)
            repeat(1_200) { source.read(buffer, 0, buffer.size) }
            cache.refresh()
            assertTrue(cache.status.value.bytes > 0)
            cache.forget(prepared.mediaId)
            withTimeout(5000) { cache.status.first { it.bytes == 0L } }
            assertTrue("Forgetting must not interrupt the stream", source.read(buffer, 0, buffer.size) > 0)
            source.close()
            assertArrayEquals(new, read(cache.factory(DataSource.Factory { ByteArrayDataSource(new) }), prepared))
        } finally { source.close(); cache.release(); root.deleteRecursively() }
    }

    @Test fun aSongReplacedOnItsServerIsReadFromItsStart() = runBlocking {
        val root = directory()
        val cache = AudioCache(context, null, directory = root)
        val server = MockWebServer()
        var file = aac
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val start = request.getHeader("Range")?.substringAfter('=')?.substringBefore('-')?.toInt() ?: 0
                return MockResponse().setResponseCode(206).setHeader("Content-Type", "audio/mp4")
                    .setHeader("Content-Range", "bytes $start-${file.size - 1}/${file.size}").setBody(Buffer().write(file, start, file.size - start))
            }
        }
        server.start()
        try {
            ready(cache)
            val factory = cache.factory(OkHttpDataSource.Factory(okhttp3.OkHttpClient()))
            val song = cache.prepare(item(server.url("/song.m4a").toString()))
            read(factory, song, 10_000)
            file = opus
            // the first bytes came from the former file already, so the player has to open the song again
            assertThrows(java.io.FileNotFoundException::class.java) { read(factory, song) }
            assertArrayEquals(opus, read(factory, song))
        } finally { server.shutdown(); cache.release(); root.deleteRecursively() }
    }

    @Test fun anErrorAnswerIsNotKeptAsTheSong() = runBlocking {
        val root = directory()
        val cache = AudioCache(context, null, directory = root)
        val server = MockWebServer()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/xml; charset=UTF-8").setBody("<subsonic-response status=\"failed\"/>"))
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/mp4").setBody(Buffer().write(aac)))
        server.start()
        try {
            ready(cache)
            val factory = cache.factory(OkHttpDataSource.Factory(okhttp3.OkHttpClient()))
            val song = cache.prepare(item(server.url("/rest/stream.view?id=1").toString()))
            read(factory, song)
            cache.refresh()
            assertEquals(0, cache.status.value.tracks)
            repeat(2) { assertArrayEquals(aac, read(factory, song)) }
            assertEquals(2, server.requestCount)
        } finally { server.shutdown(); cache.release(); root.deleteRecursively() }
    }

    @Test fun exoPlayerDecodesCachedAudioAfterTheHttpServerStops() = runBlocking {
        val root = directory()
        val cache = AudioCache(context, null, directory = root)
        val server = MockWebServer()
        val data = wav()
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(data)))
        server.start()
        try {
            ready(cache)
            val factory = cache.factory(DefaultDataSource.Factory(context))
            val original = cache.prepare(item(server.url("/audio.wav").toString()))
            play(factory, original)
            cache.refresh()
            assertEquals(1, cache.status.value.tracks)
            assertEquals(1, server.requestCount)
            server.shutdown()
            play(factory, cache.prepare(item(cache.songs.value.single().streamUrl)))
        } finally { runCatching { server.shutdown() }; cache.release(); root.deleteRecursively() }
    }

    private fun play(factory: DataSource.Factory, item: MediaItem) {
        val ended = CountDownLatch(1)
        var player: ExoPlayer? = null
        var failure: PlaybackException? = null
        instrumentation.runOnMainSync {
            player = ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(factory)).build().also {
                it.volume = 0f
                it.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) ended.countDown() }
                    override fun onPlayerError(error: PlaybackException) { failure = error; ended.countDown() }
                })
                it.setMediaItem(item); it.prepare(); it.play()
            }
        }
        try { assertTrue("Player did not finish", ended.await(10, TimeUnit.SECONDS)); assertNull(failure) }
        finally { instrumentation.runOnMainSync { player?.release() } }
    }

    @Test fun playerDecodesAnAudiobookshelfFileUsingItsAccountKey() {
        MockWebServer().use { server ->
            val audio = wav()
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                    if (request.path == "/books/api/items/book/file/123" && request.getHeader("Authorization") == "Bearer test-key")
                        MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(audio))
                    else MockResponse().setResponseCode(401)
            }
            server.start()
            val reader = com.aurora.music.data.Session(server.url("/books").toString(), "Reader", "", "test-key",
                com.aurora.music.data.ServerType.AUDIOBOOKSHELF)
            val http = okhttp3.OkHttpClient.Builder().addNetworkInterceptor(
                com.aurora.music.data.remote.AudiobookshelfMediaAccess { listOf(reader) }).build()
            val source = com.aurora.music.playback.StreamFailover().factory(DefaultDataSource.Factory(context), DefaultDataSource.Factory(context),
                accountMedia = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(http))
            play(source, item(com.aurora.music.data.remote.AudiobookshelfClient(reader).mediaUrl("book", "123")))
            assertTrue(server.requestCount > 0)
        }
    }

    private fun wav(): ByteArray {
        val samples = 8000 * 2
        val buffer = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(samples * 2)
        repeat(samples) { buffer.putShort((kotlin.math.sin(it * 2.0 * Math.PI * 440 / 8000) * 1000).toInt().toShort()) }
        return buffer.array()
    }
}
