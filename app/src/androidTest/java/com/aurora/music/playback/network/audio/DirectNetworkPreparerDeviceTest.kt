package com.aurora.music.playback.network.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.data.rules.RuleSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.util.UUID

@OptIn(UnstableApi::class)
class DirectNetworkPreparerDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun directWaveRetainsEverySourceByteAndSniffsTheActualContainer() = runBlocking {
        temporary { directory ->
            val source = wave(8192, 41)
            val item = MediaItem.Builder().setUri("https://source.invalid/song.mp3?token=private")
                .setMimeType("audio/mpeg").build()
            val result = DirectNetworkPreparer.prepare(context, item, DataSource.Factory { ByteArrayDataSource(source) }, directory)
            assertArrayEquals(source, result.file.readBytes())
            assertEquals("audio/wav", result.mimeType)
            assertEquals(8192 * 1000L / 48_000, result.durationMs)
            assertEquals(listOf(result.file.name), directory.listFiles()!!.map { it.name })
            assertFalse(result.toString().contains("token=private"))
        }
    }

    @Test fun directAacKeepsTheCompressedFileAndReportsItsContainer() = runBlocking {
        temporary { directory ->
            val sourceFile = File(directory, "fixture.m4a")
            val fixture = ProcessedNetworkRendererDeviceTest().encodeAac(sourceFile)
            val source = sourceFile.readBytes()
            sourceFile.delete()
            val result = DirectNetworkPreparer.prepare(context, MediaItem.fromUri("memory://source"),
                DataSource.Factory { ByteArrayDataSource(source) }, directory)
            assertEquals("audio/mp4", result.mimeType)
            assertEquals(fixture.description, fixture.durationMs, result.durationMs)
            assertArrayEquals(source, result.file.readBytes())
        }
    }

    @Test fun directFlacRetainsAllCompressedBytesAndReadsPrecisionMetadata() = runBlocking {
        temporary { directory ->
            val source = InstrumentationRegistry.getInstrumentation().context.assets.open("network/lowbits-24.flac").use { it.readBytes() }
            val result = DirectNetworkPreparer.prepare(context, MediaItem.fromUri("memory://flac"),
                DataSource.Factory { ByteArrayDataSource(source) }, directory)
            assertEquals("audio/flac", result.mimeType)
            assertEquals(4096 * 1000L / 48_000, result.durationMs)
            assertArrayEquals(source, result.file.readBytes())
        }
    }

    @Test fun aFlacThatWasCutOffSaysHowMuchIsLeft() = runBlocking {
        temporary { directory ->
            val whole = InstrumentationRegistry.getInstrumentation().context.assets.open("gapless/whole.flac").use { it.readBytes() }
            suspend fun length(source: ByteArray) = DirectNetworkPreparer.prepare(context, MediaItem.fromUri("memory://flac"),
                DataSource.Factory { ByteArrayDataSource(source) }, directory).durationMs
            assertEquals(118_051 * 1000L / 48_000, length(whole))
            assertTrue(length(whole.copyOf(whole.size / 3)) in 500..1_200)
        }
    }

    @Test fun aFileThatCannotBeOpenedHereIsKeptForTheDecoder() = runBlocking {
        temporary { directory ->
            val source = "OggS".toByteArray() + ByteArray(5_000) { (it * 31).toByte() }
            suspend fun prepare(limited: Boolean) = DirectNetworkPreparer.prepare(context, MediaItem.fromUri("memory://ogg"),
                DataSource.Factory { ByteArrayDataSource(source) }, directory, limited = limited)
            assertTrue(runCatching { prepare(limited = true) }.exceptionOrNull() is NetworkRenderingException)
            val kept = prepare(limited = false)
            assertNull(kept.audio)
            assertArrayEquals(source, kept.file.readBytes())
        }
    }

    @Test fun directOpusRetainsTheSupportedContainerAndEverySourceByte() = runBlocking {
        temporary { directory ->
            val source = InstrumentationRegistry.getInstrumentation().context.assets.open("network/gapless.opus").use { it.readBytes() }
            val result = DirectNetworkPreparer.prepare(context, MediaItem.fromUri("memory://opus"),
                DataSource.Factory { ByteArrayDataSource(source) }, directory)
            assertEquals("audio/ogg", result.mimeType)
            assertArrayEquals(source, result.file.readBytes())
        }
    }

    @Test fun directWebmOpusAsYoutubeSendsItKeepsItsContainer() = runBlocking {
        temporary { directory ->
            val opus = File(directory, "source.opus")
            InstrumentationRegistry.getInstrumentation().context.assets.open("network/gapless.opus").use { input ->
                opus.outputStream().use(input::copyTo)
            }
            val webm = File(directory, "source.webm")
            val extractor = MediaExtractor()
            val muxer = MediaMuxer(webm.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM)
            try {
                extractor.setDataSource(opus.absolutePath)
                extractor.selectTrack(0)
                val track = muxer.addTrack(extractor.getTrackFormat(0))
                muxer.start()
                val packet = ByteBuffer.allocate(64 * 1024)
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val size = extractor.readSampleData(packet, 0)
                    if (size < 0) break
                    info.set(0, size, extractor.sampleTime, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    muxer.writeSampleData(track, packet, info)
                    extractor.advance()
                }
                muxer.stop()
            } finally { muxer.release(); extractor.release() }
            val source = webm.readBytes()
            opus.delete(); webm.delete()
            val result = DirectNetworkPreparer.prepare(context, MediaItem.fromUri("memory://webm"),
                DataSource.Factory { ByteArrayDataSource(source) }, directory)
            assertEquals("audio/webm", result.mimeType)
            assertEquals("webm", result.file.extension)
            assertArrayEquals(source, result.file.readBytes())
        }
    }

    @Test fun aRadioStationIsRefusedBeforeAnythingIsDownloaded() = runBlocking {
        temporary { directory ->
            var opened = 0
            val station = MediaItem.Builder().setUri("https://station.invalid/live").setMediaMetadata(MediaMetadata.Builder()
                .setExtras(Bundle().apply { putString("aurora.rules.source", RuleSource.RADIO.name) }).build()).build()
            val failure = runCatching {
                DirectNetworkPreparer.prepare(context, station, DataSource.Factory { opened++; ByteArrayDataSource(wave(96, 3)) }, directory)
            }.exceptionOrNull()
            assertEquals("Live and segmented sources cannot be shared.", failure?.message)
            assertEquals(0, opened)
        }
    }

    @Test fun aLostConnectionIsToldApartFromASongThatCannotBeShared() = runBlocking {
        temporary { directory ->
            suspend fun failure(error: IOException) = runCatching {
                DirectNetworkPreparer.prepare(context, MediaItem.fromUri("https://private.invalid?password=secret"),
                    DataSource.Factory { throw error }, directory)
            }.exceptionOrNull() as NetworkRenderingException
            fun answer(status: Int) = HttpDataSource.InvalidResponseCodeException(status, null, null, emptyMap(),
                DataSpec(Uri.parse("https://private.invalid?password=secret")), ByteArray(0))
            for (error in listOf(UnknownHostException("password=secret"), SocketTimeoutException("password=secret"), answer(503))) {
                val lost = failure(error)
                assertEquals(error.toString(), RenderingProblem.CONNECTION, lost.problem)
                assertNull(lost.cause)
                assertFalse(lost.toString().contains("secret"))
            }
            for (error in listOf(IOException("password=secret"), answer(404)))
                assertEquals(error.toString(), RenderingProblem.SONG, failure(error).problem)
        }
    }

    @Test fun cancelledCopyAndChangedSourceDoNotLeaveStaleBytes() = runBlocking {
        temporary { directory ->
            val opened = mutableListOf<String>()
            fun factory(bytes: ByteArray) = DataSource.Factory {
                val delegate = ByteArrayDataSource(bytes)
                object : DataSource by delegate {
                    override fun open(dataSpec: DataSpec): Long {
                        opened += dataSpec.uri.toString()
                        return delegate.open(dataSpec)
                    }
                }
            }
            val first = MediaItem.fromUri("https://first.invalid?secret=first")
            var cancelled = false
            try {
                DirectNetworkPreparer.prepare(context, first, factory(wave(48_000, 3)), directory,
                    onProgress = { throw CancellationException("cancelled") })
            } catch (_: CancellationException) { cancelled = true }
            assertTrue(cancelled)
            assertTrue(directory.listFiles()!!.isEmpty())
            val second = MediaItem.fromUri("https://second.invalid?secret=second")
            val source = wave(96, 19)
            val result = DirectNetworkPreparer.prepare(context, second, factory(source), directory)
            assertArrayEquals(source, result.file.readBytes())
            assertEquals(listOf(first.localConfiguration!!.uri.toString(), second.localConfiguration!!.uri.toString()), opened)
            assertEquals(listOf(result.file.name), directory.listFiles()!!.map { it.name })
        }
    }

    @Test fun directSourceErrorsAreSanitizedAndManifestsAreRejected() = runBlocking {
        temporary { directory ->
            val failure = runCatching {
                DirectNetworkPreparer.prepare(context, MediaItem.fromUri("https://private.invalid?password=secret"),
                    DataSource.Factory { throw IOException("https://private.invalid?password=secret") }, directory)
            }.exceptionOrNull()
            assertTrue(failure is NetworkRenderingException)
            assertNull(failure!!.cause)
            assertFalse(failure.toString().contains("secret"))
            val manifest = "#EXTM3U\n#EXTINF:12,\nhttps://private.invalid?password=secret".toByteArray()
            val unsupported = runCatching {
                DirectNetworkPreparer.prepare(context, MediaItem.fromUri("memory://stream"),
                    DataSource.Factory { ByteArrayDataSource(manifest) }, directory)
            }.exceptionOrNull()
            assertTrue(unsupported is NetworkRenderingException)
            assertTrue(directory.listFiles()!!.isEmpty())
        }
    }

    private fun wave(frames: Int, marker: Int) = NetworkWaveWriter.header(frames * 4L) + ByteArray(frames * 4) { (it * marker).toByte() }

    private suspend fun temporary(block: suspend (File) -> Unit) {
        val directory = File(context.cacheDir, "direct-network-test-${UUID.randomUUID()}")
        check(directory.mkdirs())
        try { block(directory) } finally { directory.deleteRecursively() }
    }
}
