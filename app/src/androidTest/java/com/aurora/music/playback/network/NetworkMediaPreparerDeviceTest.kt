package com.aurora.music.playback.network

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.PlaybackPrefs
import com.aurora.music.data.ProcessingSettings
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.playback.YoutubeStreamException
import com.aurora.music.playback.network.audio.DirectNetworkPreparer
import com.aurora.music.playback.network.audio.NetworkWaveWriter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.InetAddress
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(UnstableApi::class)
class NetworkMediaPreparerDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val settings = MutableStateFlow(ProcessingSettings(AudioPrefs(dspMode = DspMode.OFF), PlaybackPrefs()))
    private val reverb = MutableStateFlow(ReverbPrefs())
    private val opened = CopyOnWriteArrayList<String>()
    private val refusals = ArrayDeque<IOException>()
    private var online = true
    private val wave = NetworkWaveWriter.header(9_600 * 4L) + ByteArray(9_600 * 4) { (it * 41).toByte() }

    @Test fun aLinkIsSharedFromTheAddressItPlaysFrom() = runBlocking {
        preparer(locate = { it.buildUpon().setUri("https://media.invalid/stream").build() }).use { preparer ->
            val media = preparer.prepare(item("aurora-yt://video/dQw4w9WgXcQ"), Speaker("Cast"), processed = false)
            assertEquals(listOf("https://media.invalid/stream"), opened.toList())
            assertArrayEquals(wave, read(media.url))
            assertEquals("audio/wav", media.mimeType)
            assertEquals(200L, media.durationMs)
            assertTrue(media.fits())
            media.release()
            assertThrows(IOException::class.java) { read(media.url) }
            assertFalse("its file is gone", media.fits())
        }
    }

    @Test fun aSongNobodyFindsIsSkippedUnlessThePhoneIsOffline() = runBlocking {
        preparer(locate = { throw YoutubeStreamException("Test stream unavailable.") }).use { preparer ->
            assertTrue(failure(preparer, item("aurora-yt://video/dQw4w9WgXcQ")) is UnplayableSongException)
            online = false
            assertFalse(failure(preparer, item("aurora-yt://video/dQw4w9WgXcQ")) is UnplayableSongException)
        }
    }

    @Test fun aLostConnectionIsWaitedOutAndAMissingSongIsNot() = runBlocking {
        preparer().use { preparer ->
            repeat(2) { refusals += UnknownHostException("media.invalid") }
            preparer.prepare(item("https://media.invalid/song"), Speaker("Cast"), processed = false).release()
            assertEquals(3, opened.size)
            refusals += FileNotFoundException("https://media.invalid/song?token=secret")
            val missing = failure(preparer, item("https://media.invalid/song"))
            assertTrue(missing is UnplayableSongException)
            assertFalse(generateSequence<Throwable>(missing) { it.cause }.any { "secret" in it.toString() })
            assertEquals(4, opened.size)
        }
    }

    @Test fun aCueSheetTrackIsCutOutOfItsAlbumForEveryReceiver() = runBlocking {
        preparer().use { preparer ->
            for ((kind, processed) in listOf("Cast" to false, "Aurora" to true, "DLNA" to true)) {
                val media = preparer.prepare(item("file:///music/album.wav#t=0.100,0.150", seconds = 1), Speaker(kind), processed)
                assertEquals(kind, 50L, media.durationMs)
                assertEquals(kind, "audio/wav", media.mimeType)
                assertEquals(kind, NetworkWaveWriter.header(0).size + 2_400 * 4, read(media.url).size)
                media.release()
            }
            assertTrue(failure(preparer, item("file:///music/album.wav#t=0.100", seconds = 10_800)) is UnplayableSongException)
        }
    }

    @Test fun aSongTooLongForAWavIsSentAsItIs() = runBlocking {
        val flac = InstrumentationRegistry.getInstrumentation().context.assets.open("network/lowbits-24.flac").use { it.readBytes() }
        preparer(source = flac).use { preparer ->
            val mix = item("https://media.invalid/mix", seconds = 10_800)
            val media = preparer.prepare(mix, Speaker("DLNA"), processed = true)
            assertArrayEquals(flac, read(media.url))
            assertEquals("audio/flac", media.mimeType)
            assertEquals(DirectNetworkPreparer.SUMMARY, media.processing)
            media.release()
            assertTrue("a speaker that only takes wav", failure(preparer, mix, Speaker("DLNA", "http-get:*:audio/wav:*")) is UnplayableSongException)
            val unknown = preparer.prepare(mix, Speaker("DLNA", ""), processed = true)
            assertEquals("one that says nothing gets it all the same", "audio/flac", unknown.mimeType)
            unknown.release()
        }
    }

    @Test fun anEpisodeLongerThanItsFeedSaysIsSentAsItIsToo() = runBlocking {
        // 48 minutes of silence, as mp3 frames of 72 ms
        val frame = byteArrayOf(0xff.toByte(), 0xe3.toByte(), 0x18, 0xc0.toByte()).copyOf(72)
        val episode = ByteArray(40_000 * frame.size) { frame[it % frame.size] }
        preparer(source = episode).use { preparer ->
            for (seconds in listOf(0, 60)) {
                val media = preparer.prepare(item("https://media.invalid/episode", seconds), Speaker("DLNA"), processed = true)
                assertArrayEquals(episode, read(media.url))
                assertEquals("audio/mpeg", media.mimeType)
                assertEquals(DirectNetworkPreparer.SUMMARY, media.processing)
                media.release()
            }
        }
    }

    @Test fun aSpeakerGetsTheFileItselfUntilSomethingIsProcessed() = runBlocking {
        val song = NetworkWaveWriter.header(8_820 * 4L, 44_100) + ByteArray(8_820 * 4) { (it * 41).toByte() }
        preparer(source = song).use { preparer ->
            val original = preparer.prepare(item("https://media.invalid/song"), Speaker("DLNA"), processed = true)
            assertArrayEquals(song, read(original.url))
            assertEquals(SharedAudio("audio/wav", 44_100, 16, 2, original = true), original.audio)
            assertEquals(DirectNetworkPreparer.UNTOUCHED, original.processing)
            assertFalse(original.changed)
            settings.value = settings.value.copy(audio = settings.value.audio.copy(dspMode = DspMode.CUSTOM, dspPreampDb = -3f))
            val deep = preparer.prepare(item("https://media.invalid/song"), Speaker("DLNA"), processed = true)
            assertEquals(SharedAudio("audio/wav", 44_100, 24, 2), deep.audio)
            assertEquals(NetworkWaveWriter.header(0, bits = 24).size + 8_820 * 6, read(deep.url).size)
            assertTrue(deep.changed)
            val plain = preparer.prepare(item("https://media.invalid/song"), Speaker("DLNA", ""), processed = true)
            assertEquals("what a speaker that says nothing has always got", SharedAudio("audio/wav", 48_000, 16, 2), plain.audio)
            assertEquals(44_100, plain.sourceRate)
            assertTrue(plain.processing, "44100 to 48000 Hz" in plain.processing && "TPDF" in plain.processing)
            original.release(); deep.release(); plain.release()
        }
    }

    @Test fun aPreparedFileNoLongerFitsOnceTheProcessingChanged() = runBlocking {
        preparer().use { preparer ->
            val processed = preparer.prepare(item("https://media.invalid/song"), Speaker("DLNA"), processed = true)
            val original = preparer.prepare(item("https://media.invalid/song"), Speaker("Cast"), processed = false)
            assertTrue(processed.fits() && original.fits())
            settings.value = settings.value.copy(audio = settings.value.audio.copy(dspMode = DspMode.CUSTOM, dspPreampDb = -3f))
            assertFalse(processed.fits())
            assertTrue(original.fits())
            processed.release(); original.release()
            settings.value = settings.value.copy(audio = AudioPrefs(dspMode = DspMode.SYSTEM))
            val setup = failure(preparer, item("https://media.invalid/song"), processed = true)
            assertTrue("no other song would work either", setup is NetworkOutputException && setup !is UnplayableSongException)
        }
    }

    @Test fun theReverbIsPartOfAPreparedFile() = runBlocking {
        preparer().use { preparer ->
            val dry = preparer.prepare(item("https://media.invalid/song"), Speaker("DLNA"), processed = true)
            reverb.value = ReverbPrefs(enabled = true)
            assertFalse(dry.fits())
            val wet = preparer.prepare(item("https://media.invalid/song"), Speaker("DLNA"), processed = true)
            assertTrue(wet.fits())
            assertTrue("the room goes on after the song", wet.durationMs > dry.durationMs)
            assertTrue(wet.processing, "Reverb" in wet.processing)
            reverb.value = ReverbPrefs(enabled = true, mix = 0.6f)
            assertFalse(wet.fits())
            val original = preparer.prepare(item("https://media.invalid/song"), Speaker("Cast"), processed = false)
            assertArrayEquals(wave, read(original.url))
            dry.release(); wet.release(); original.release()
        }
    }

    @Test fun aProtectedPlaylistIsSkippedAndLeavesNothingBehind() = runBlocking {
        val folder = File(context.cacheDir, "network-audio")
        val before = folder.list().orEmpty().toSet()
        BoundedHttpServer(handler = {
            HttpResponse(200, body = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:10,\npart.m4s\n#EXT-X-ENDLIST".toByteArray())
        }).use { server ->
            server.start(InetAddress.getByName("127.0.0.1"))
            preparer().use { assertTrue(failure(it, item("http://127.0.0.1:${server.port}/song.m3u8")) is UnplayableSongException) }
        }
        assertTrue("the playlist is never taken for the song", opened.isEmpty())
        assertEquals(before, folder.list().orEmpty().toSet())
    }

    private fun preparer(source: ByteArray = wave, locate: suspend (MediaItem) -> MediaItem = { it }) = NetworkMediaPreparer(context, {
        val bytes = ByteArrayDataSource(source)
        object : DataSource by bytes {
            override fun open(dataSpec: DataSpec): Long {
                opened += dataSpec.uri.toString()
                refusals.removeFirstOrNull()?.let { throw it }
                return bytes.open(dataSpec)
            }
        }
    }, locate, OkHttpClient(), settings, reverb, { null }, { emptyMap() }, { null }, { online }, { false })

    private suspend fun failure(preparer: NetworkMediaPreparer, item: MediaItem, speaker: Speaker = Speaker("Cast"),
        processed: Boolean = speaker.kind == "DLNA"): Throwable? = try { preparer.prepare(item, speaker, processed).release(); null }
        catch (error: Exception) { error }

    private fun item(uri: String, seconds: Int = 0) = MediaItem.Builder().setMediaId(uri).setUri(uri).setMediaMetadata(
        MediaMetadata.Builder().setTitle("Song").setExtras(Bundle().apply { putInt("aurora.durationSec", seconds) }).build()).build()

    private fun read(url: String): ByteArray = URL(url).openStream().use { it.readBytes() }

    private class Speaker(override val kind: String,
        private val takes: String = "http-get:*:audio/wav:*,http-get:*:audio/flac:*,http-get:*:audio/mpeg:*") : NetworkReceiver {
        override val name = "Test speaker"
        override val host = "127.0.0.1"
        override suspend fun formats() = ReceiverFormats(DlnaClient.parseProtocols(takes))
        override suspend fun load(item: MediaItem, media: NetworkMedia, positionMs: Long) = Unit
        override suspend fun playing(value: Boolean) = Unit
        override suspend fun seek(positionMs: Long) = Unit
        override suspend fun volume(value: Float) = Unit
        override suspend fun status() = NetworkReceiverState(false, 0, 0)
        override suspend fun stop() = Unit
    }
}
