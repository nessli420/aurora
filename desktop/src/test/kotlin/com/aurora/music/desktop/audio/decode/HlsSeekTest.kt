package com.aurora.music.desktop.audio.decode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

// soundcloud streams are hls over http: the playlist's byte reader can't seek, but the demuxer does by time where the
// pieces carry their times, and calling them unseekable made the engine drop every seek and snap the waveform back
class HlsSeekTest {
    @Test fun aSeekInAPlaylistOfPlainMp3PiecesPlaysTheRightPlace() {
        val playlist = PiecePlaylist(4)
        RawServer { request, out -> out.sendFile(request, playlist.answer(request.substringAfter(' ').substringBefore(' '))) }.use { server ->
            FfmpegDecoder.open("${server.base}/list.m3u8").use { decoder ->
                fun loudAt(second: Int): Boolean {
                    decoder.seek(second * 1000L)
                    assertEquals(second * 1000L, decoder.positionMs)
                    val block = DoubleArray(9_600 * 2)
                    var peak = 0.0
                    repeat(4) { decoder.read(block).let { count -> for (i in 0 until count * 2) peak = maxOf(peak, abs(block[i])) } }
                    return peak > 0.01
                }
                assertEquals(16_032L, decoder.info.durationMs)
                assertEquals(listOf(false, true, false, true), listOf(2, 6, 10, 14).map(::loudAt))
            }
        }
    }

    @Test fun aPlaylistOfPiecesWithTimesIsSeekable() {
        val file = java.io.File.createTempFile("aurora-piece", ".aac")
        val piece = try { FfmpegRuntime.init(); encodedTone(file, "adts", "aac").readBytes() } finally { file.delete() }
        val list = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:3\n#EXT-X-PLAYLIST-TYPE:VOD\n" +
            "#EXTINF:2.0,\n0.aac\n#EXTINF:2.0,\n1.aac\n#EXTINF:2.0,\n2.aac\n#EXT-X-ENDLIST\n"
        RawServer { request, out -> out.sendFile(request, if (".m3u8" in request.substringBefore('\n')) list.toByteArray() else piece) }.use { server ->
            FfmpegDecoder.open("${server.base}/list.m3u8").use { assertTrue(it.info.seekable) }
        }
    }

    @Test fun piecesThatCanNotBeFetchedAreNotTheEndOfTheSong() {
        val playlist = PiecePlaylist(4)
        RawServer { request, out ->
            val path = request.substringAfter(' ').substringBefore(' ')
            if (playlist.piece(path) > 0) out.sendStatus("403 Forbidden") else out.sendFile(request, playlist.answer(path))
        }.use { server ->
            FfmpegDecoder.open("${server.base}/list.m3u8").use { decoder ->
                val failure = runCatching { decodeAll(decoder) }.exceptionOrNull()
                assertTrue("$failure", failure is StreamCutException)
                assertEquals(4.0, decoder.positionMs / 1000.0, 0.1)
            }
        }
    }

    @Test fun aSeekInAnHlsStreamLandsInALaterSegment() {
        val segment = TestAssets.file("gapless.mp3").readBytes()
        val segmentMs = FfmpegDecoder.open(TestAssets.file("gapless.mp3").path).use { it.info.durationMs }
        val playlist = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:3")
            appendLine("#EXT-X-TARGETDURATION:${(segmentMs + 999) / 1000}")
            appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
            repeat(3) { i -> appendLine("#EXTINF:${segmentMs / 1000.0},"); appendLine("segment$i.mp3") }
            appendLine("#EXT-X-ENDLIST")
        }.toByteArray()
        TestServer { exchange ->
            val body = if (exchange.requestURI.path.endsWith(".m3u8")) playlist else segment
            // whole responses only, as a cdn serving a playlist does: no ranges for the byte reader to seek with
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }.use { server ->
            FfmpegDecoder.open("${server.base}/playlist.m3u8").use { decoder ->
                assertTrue(decoder.info.container, "hls" in decoder.info.container)
                val rate = decoder.info.sampleRate
                val targetMs = segmentMs * 3 / 2
                decoder.seekToFrame(targetMs * rate / 1000)
                assertTrue(decoder.read(DoubleArray(2048)) > 0)
                assertEquals(targetMs.toDouble(), decoder.positionFrames * 1000.0 / rate, 100.0)
            }
        }
    }
}
