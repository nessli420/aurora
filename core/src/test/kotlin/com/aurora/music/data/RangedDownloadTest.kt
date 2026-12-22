package com.aurora.music.data

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ProtocolException

class RangedDownloadTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun youtubeStreamsArriveInRangesAndJoinBackTogether() {
        val audio = ByteArray(2_600_000) { (it % 251).toByte() }
        val ranges = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val range = request.header("Range")!!.removePrefix("bytes=")
            ranges += range
            val start = range.substringBefore('-').toInt()
            val end = minOf(range.substringAfter('-').toInt(), audio.size - 1)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(206).message("Partial")
                .header("Content-Range", "bytes $start-$end/${audio.size}")
                .body(audio.copyOfRange(start, end + 1).toResponseBody()).build()
        }.build()
        val file = folder.newFile("track.audio")
        val progress = mutableListOf<Float>()
        RangedDownload.fetch(http, "https://rr1---sn-x.googlevideo.com/videoplayback?id=1", file, progress::add)
        assertArrayEquals(audio, file.readBytes())
        assertEquals(listOf("0-1048575", "1048576-2097151", "2097152-3145727"), ranges)
        assertEquals(1f, progress.last())
        assertTrue(RangedDownload.isThrottled("https://rr1---sn-x.googlevideo.com/videoplayback"))
        assertFalse(RangedDownload.isThrottled("https://navidrome.example/rest/stream"))
    }

    @Test fun aLostConnectionCostsOnlyTheRangeItWasIn() {
        val audio = ByteArray(1_500_000) { (it % 251).toByte() }
        val starts = mutableListOf<Int>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val start = request.header("Range")!!.removePrefix("bytes=").substringBefore('-').toInt()
            starts += start
            val end = minOf(start + 1_048_575, audio.size - 1)
            val part = audio.copyOfRange(start, end + 1)
            // the second range breaks off in the middle
            val body = if (starts.size == 2) object : ForwardingSource(Buffer().write(part, 0, 100_000)) {
                override fun read(sink: Buffer, byteCount: Long) = super.read(sink, byteCount).also { if (it == -1L) throw ProtocolException("unexpected end of stream") }
            }.buffer().asResponseBody() else part.toResponseBody()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(206).message("Partial")
                .header("Content-Range", "bytes $start-$end/${audio.size}").body(body).build()
        }.build()
        val file = folder.newFile("track.audio")
        RangedDownload.fetch(http, "https://rr1---sn-x.googlevideo.com/videoplayback?id=1", file) {}
        assertArrayEquals(audio, file.readBytes())
        assertEquals(listOf(0, 1_048_576, 1_048_576), starts)
    }

    @Test fun aRefusedStreamIsNotAskedForAgain() {
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(403).message("").body("".toResponseBody()).build()
        }.build()
        assertThrows(RefusedDownloadException::class.java) {
            RangedDownload.fetch(http, "https://rr1---sn-x.googlevideo.com/videoplayback?id=1", folder.newFile("refused.audio")) {}
        }
        assertEquals(1, calls)
    }
}
