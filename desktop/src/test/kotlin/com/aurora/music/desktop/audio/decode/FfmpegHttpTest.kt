package com.aurora.music.desktop.audio.decode

import com.aurora.music.data.remote.AuroraHttp
import com.aurora.music.playback.LostConnection
import com.sun.net.httpserver.Headers
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.bytedeco.ffmpeg.global.avutil.AVERROR_HTTP_NOT_FOUND
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.cert.CertificateFactory
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException
import kotlin.concurrent.thread
import kotlin.math.abs

class FfmpegHttpTest {
    @Test fun audiobookshelfPlaysThroughTheAccountProxyWithCachingDisabled() {
        val audio = TestAssets.file("gapless.mp3").readBytes()
        val requests = CopyOnWriteArrayList<String?>()
        TestServer { exchange ->
            requests += exchange.requestHeaders.getFirst("Authorization")
            assertEquals("/api/items/book/file/1", exchange.requestURI.toASCIIString())
            exchange.sendResponseHeaders(200, audio.size.toLong())
            exchange.responseBody.write(audio)
        }.use { server ->
            val session = com.aurora.music.data.Session(server.base, "reader", "", "fixture-key", com.aurora.music.data.ServerType.AUDIOBOOKSHELF)
            val http = okhttp3.OkHttpClient.Builder().addNetworkInterceptor(com.aurora.music.data.remote.AudiobookshelfMediaAccess { listOf(session) }).build()
            val dir = java.nio.file.Files.createTempDirectory("aurora-spoken-http").toFile()
            try {
                com.aurora.music.desktop.audio.AudioCache(dir, http, null).use { cache ->
                    val stream = cache.authenticatedStream(com.aurora.music.data.remote.AudiobookshelfClient(session).mediaUrl("book", "1"))
                    assertTrue(stream.headers.isEmpty())
                    FfmpegDecoder.open(stream.url).use { assertEquals(10_001 * 2, decodeAll(it).size) }
                }
            } finally { dir.deleteRecursively() }
            assertTrue(requests.isNotEmpty())
            assertTrue(requests.all { it == "Bearer fixture-key" })
        }
    }

    // the jdk's server closes a connection when it is asked to, but does not say so, and ffmpeg then seeks on it
    @Test fun aServerThatClosesConnectionsSilentlyIsSoonAskedAgain() {
        val body = markedWav(3_000)
        TestServer { exchange ->
            val from = exchange.requestHeaders.getFirst("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toInt() ?: 0
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            exchange.responseHeaders.add("Content-Range", "bytes $from-${body.size - 1}/${body.size}")
            exchange.sendResponseHeaders(206, (body.size - from).toLong())
            exchange.responseBody.write(body, from, body.size - from)
        }.use { server ->
            FfmpegDecoder.open("${server.base}/song.wav", HttpOptions(patient = false)).use { decoder ->
                assertEquals(3_000 * 48 * 2, decodeAll(decoder).size)
                decoder.seek(0)
                assertEquals(3_000 * 48 * 2, decodeAll(decoder).size)
            }
        }
    }

    @Test fun aLinkThatRunsOutOnTheWayIsNotTheEndOfTheSong() {
        val mp3 = PiecePlaylist(1).answer("/0.mp3")
        // long enough that ffmpeg asks for the tag at the end instead of reading on to it, which it does within a mac's large buffer
        for ((name, body) in mapOf("wav" to markedWav(6_000), "mp3" to ByteArray(mp3.size * 50) { mp3[it % mp3.size] })) {
            RawServer { request, out ->
                val from = Regex("bytes=(\\d+)-").find(request)?.groupValues?.get(1)?.toInt() ?: 0
                when {
                    from < body.size / 2 -> out.sendFile(request, body, until = body.size / 2)
                    // the tag at the end of an mp3, which is looked at first
                    from > body.size - 1_000 -> out.sendFile(request, body)
                    else -> out.sendStatus("403 Forbidden")
                }
            }.use { server ->
                FfmpegDecoder.open("${server.base}/song.$name").use { decoder ->
                    val lengthMs = decoder.info.durationMs
                    val failure = runCatching { decodeAll(decoder) }.exceptionOrNull()
                    assertTrue("$name $failure", failure is StreamCutException)
                    assertEquals(name, lengthMs / 2.0, decoder.positionMs.toDouble(), 100.0)
                }
            }
        }
    }

    @Test fun requestsCarryTheConfiguredHeadersAndUserAgent() {
        val mp3 = TestAssets.file("gapless.mp3").readBytes()
        val requests = CopyOnWriteArrayList<Headers>()
        TestServer { exchange ->
            requests += exchange.requestHeaders
            exchange.sendResponseHeaders(200, mp3.size.toLong())
            exchange.responseBody.write(mp3)
        }.use { server ->
            val http = HttpOptions(headers = mapOf("X-Aurora-Test" to "desktop", "Authorization" to "Bearer abc"), userAgent = "AuroraTest/1.0")
            FfmpegDecoder.open("${server.base}/rest/stream.view?id=1&t=token", http).use { decoder ->
                assertEquals("mp3", decoder.info.codec)
                val samples = decodeAll(decoder)
                assertEquals(10_001 * 2, samples.size)
                val reference = TestAssets.reference("gapless-mp3.pcm")
                assertTrue(samples.indices.all { abs(toPcm16(samples[it]) - reference[it]) <= 1 })
            }
        }
        assertTrue(requests.isNotEmpty())
        for (headers in requests) {
            assertEquals("desktop", headers.getFirst("X-Aurora-Test"))
            assertEquals("Bearer abc", headers.getFirst("Authorization"))
            assertEquals("AuroraTest/1.0", headers.getFirst("User-Agent"))
        }
    }

    // bounded ranges keep youtube from throttling video; live streams must keep one open-ended request
    @Test fun rangedRequestsAreBoundedOnlyWhenAskedFor() {
        val mp3 = TestAssets.file("gapless.mp3").readBytes()
        val ranges = CopyOnWriteArrayList<String>()
        TestServer { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty().also { ranges += it }
            val match = Regex("bytes=(\\d+)-(\\d*)").find(range)
            val start = match?.groupValues?.get(1)?.toInt() ?: 0
            val end = match?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }?.toInt()?.coerceAtMost(mp3.size - 1) ?: (mp3.size - 1)
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            if (match != null) exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${mp3.size}")
            exchange.sendResponseHeaders(if (match != null) 206 else 200, (end - start + 1).toLong())
            exchange.responseBody.write(mp3, start, end - start + 1)
        }.use { server ->
            FfmpegDecoder.open("${server.base}/a.mp3", HttpOptions(rangedRequests = true)).use { decodeAll(it) }
            assertTrue(ranges.toString(), ranges.isNotEmpty() && ranges.all { Regex("bytes=\\d+-\\d+").matches(it) })
            ranges.clear()
            FfmpegDecoder.open("${server.base}/a.mp3", HttpOptions()).use { decodeAll(it) }
            assertTrue(ranges.toString(), ranges.none { Regex("bytes=\\d+-\\d+").matches(it) })
        }
    }

    @Test fun interruptCancelsAStalledNetworkRead() {
        val wav = wavBytes(48_000, 2, 16, 960_000) { f, c -> (f + c) % 1000 }
        val sent = CountDownLatch(1)
        val release = CountDownLatch(1)
        TestServer { exchange ->
            exchange.sendResponseHeaders(200, wav.size.toLong())
            exchange.responseBody.write(wav, 0, 1536 * 1024)
            exchange.responseBody.flush()
            sent.countDown()
            release.await(30, TimeUnit.SECONDS)
        }.use { server ->
            val cancel = AtomicBoolean()
            val decoded = AtomicLong()
            val failure = AtomicReference<Throwable>()
            val worker = thread {
                try {
                    FfmpegDecoder.open("${server.base}/slow.wav", HttpOptions(timeoutMs = 60_000), cancel).use { decoder ->
                        val block = DoubleArray(2048)
                        while (true) decoded.addAndGet(decoder.read(block).takeIf { it >= 0 }?.toLong() ?: break)
                    }
                } catch (t: Throwable) {
                    failure.set(t)
                }
            }
            try {
                assertTrue(sent.await(10, TimeUnit.SECONDS))
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (decoded.get() == 0L && System.nanoTime() < deadline) Thread.sleep(20)
                Thread.sleep(500)
                val stalled = decoded.get()
                Thread.sleep(300)
                assertTrue("$stalled ${failure.get()}", stalled in 1 until 960_000)
                assertEquals(stalled, decoded.get())
                assertTrue(worker.isAlive)
                val started = System.nanoTime()
                cancel.set(true)
                worker.join(5_000)
                assertFalse(worker.isAlive)
                assertTrue("${failure.get()}", failure.get() is DecoderInterruptedException)
                assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(2))
            } finally {
                release.countDown()
                cancel.set(true)
                worker.join(5_000)
            }
        }
    }

    @Test fun interruptCancelsAStalledOpen() {
        val wav = wavBytes(48_000, 2, 16, 960_000) { f, c -> (f + c) % 1000 }
        for (headerBytes in listOf(0, 64 * 1024)) {
            val release = CountDownLatch(1)
            val requested = CountDownLatch(1)
            TestServer { exchange ->
                if (headerBytes > 0) {
                    exchange.sendResponseHeaders(200, wav.size.toLong())
                    exchange.responseBody.write(wav, 0, headerBytes)
                    exchange.responseBody.flush()
                }
                requested.countDown()
                release.await(30, TimeUnit.SECONDS)
            }.use { server ->
                val cancel = AtomicBoolean()
                val failure = AtomicReference<Throwable>()
                val worker = thread {
                    try {
                        FfmpegDecoder.open("${server.base}/hang.wav", HttpOptions(timeoutMs = 60_000), cancel).close()
                    } catch (t: Throwable) {
                        failure.set(t)
                    }
                }
                try {
                    assertTrue(requested.await(10, TimeUnit.SECONDS))
                    Thread.sleep(300)
                    assertTrue(worker.isAlive)
                    cancel.set(true)
                    worker.join(5_000)
                    assertFalse(worker.isAlive)
                    assertTrue("$headerBytes ${failure.get()}", failure.get() is DecoderInterruptedException)
                } finally {
                    release.countDown()
                    cancel.set(true)
                    worker.join(5_000)
                }
            }
        }
    }

    @Test fun manyConcurrentOpensKeepTheirOwnInterrupt() {
        val count = 16
        val release = CountDownLatch(1)
        val requested = CountDownLatch(count)
        TestServer { requested.countDown(); release.await(30, TimeUnit.SECONDS) }.use { server ->
            val cancels = List(count) { AtomicBoolean() }
            val failures = List(count) { AtomicReference<Throwable>() }
            val workers = List(count) { i ->
                thread {
                    try {
                        FfmpegDecoder.open("${server.base}/hang-$i.wav", HttpOptions(timeoutMs = 60_000), cancels[i]).close()
                    } catch (t: Throwable) {
                        failures[i].set(t)
                    }
                }
            }
            try {
                assertTrue(requested.await(10, TimeUnit.SECONDS))
                val (first, second) = workers.indices.partition { it % 2 == 0 }
                first.forEach { cancels[it].set(true) }
                first.forEach { workers[it].join(5_000) }
                assertTrue(first.none { workers[it].isAlive })
                assertTrue(second.all { workers[it].isAlive })
                second.forEach { cancels[it].set(true) }
                second.forEach { workers[it].join(5_000) }
                assertTrue(workers.none { it.isAlive })
                assertTrue(failures.map { it.get() }.toString(), failures.all { it.get() is DecoderInterruptedException })
            } finally {
                release.countDown()
                cancels.forEach { it.set(true) }
                workers.forEach { it.join(5_000) }
            }
        }
    }

    @Test fun httpErrorsKeepTheCodeAndHideTheQuery() {
        TestServer { exchange -> exchange.sendResponseHeaders(404, -1) }.use { server ->
            val failure = runCatching { FfmpegDecoder.open("${server.base}/missing.flac?api_key=secret-token") }.exceptionOrNull()
            assertTrue("$failure", failure is DecoderException)
            assertEquals(AVERROR_HTTP_NOT_FOUND, (failure as DecoderException).code)
            assertFalse(failure.message!!.contains("secret-token"))
            assertTrue(failure.message!!, failure.message!!.contains("/missing.flac"))
        }
    }

    @Test fun onlyServersWithATrustedCertificateGetToSeeTheLink() {
        val mp3 = TestAssets.file("gapless.mp3").readBytes()
        val folder = java.nio.file.Files.createTempDirectory("aurora-tls Zertifikate ü 音").toFile()
        fun held(name: String) = HeldCertificate.Builder().commonName(name).addSubjectAlternativeName(name).build()
        fun open(certificate: HeldCertificate, trusted: File?, link: String = "localhost:%d/rest/stream.view?u=a&t=b&s=c", live: Boolean = false): Pair<Throwable?, Int> = MockWebServer().use { server ->
            server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory(), false)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setBody(Buffer().write(mp3))
            }
            server.start()
            val url = "https://" + link.format(server.port)
            val failure = runCatching {
                FfmpegDecoder.open(url, HttpOptions(patient = false, live = live, certificates = trusted)).use { assertEquals(10_001 * 2, decodeAll(it).size) }
            }.exceptionOrNull()
            failure to server.requestCount
        }
        try {
            val own = held("localhost")
            val other = held("music.example")
            val trusted = File(folder, "trusted.pem").apply { writeText(own.certificatePem() + other.certificatePem()) }
            val (unknown, requests) = open(own, null)
            assertTrue("$unknown", unknown is DecoderException && generateSequence<Throwable>(unknown) { it.cause }.any { it is SSLException })
            assertFalse(LostConnection.isConnectionLoss(unknown!!))
            assertEquals(0, requests)
            val (known, _) = open(own, trusted)
            assertEquals(null, known)
            val (mismatch, sent) = open(other, trusted)
            assertTrue("$mismatch", mismatch is DecoderException)
            assertEquals(0, sent)
            // small stations often sign their own, but one that wants a login or a key has to be the right one
            for (public in listOf("listen/radio.mp3", "listen/club/320.mp3", "radio/8000/128.mp3", "live/club/1.mp3", "club/stream/1").map { "localhost:%d/$it" })
                assertEquals(public, null, open(own, null, public, live = true).first)
            for (private in listOf("localhost:%d/listen/radio.mp3?key=1", "me:secret@localhost:%d/listen/radio.mp3", "localhost:%d/live/me/secret/1.mp3", "localhost:%d/me/secret/1"))
                assertEquals(private, 0, open(own, null, private, live = true).also { assertTrue("$it", it.first is DecoderException) }.second)
            assertEquals(0, open(own, null, "localhost:%d/listen/radio.mp3").second)
        } finally { folder.deleteRecursively() }
    }

    @Test fun ffmpegGetsEveryCertificateTheAppTrusts() {
        val trusted = AuroraHttp.base.x509TrustManager!!.acceptedIssuers.toSet()
        val file = TrustedCertificates.file()!!
        val listed = file.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificates(it) }
        assertTrue(trusted.isNotEmpty())
        assertEquals(trusted, listed.toSet())
        assertEquals(file, TrustedCertificates.file())
        assertTrue(file.delete())
        assertTrue(TrustedCertificates.file()!!.isFile)
    }

    @Test fun aTruncatedResponseFailsInsteadOfEndingEarly() {
        val wav = wavBytes(48_000, 2, 16, 960_000) { f, c -> (f + c) % 1000 }
        TestServer { exchange ->
            exchange.sendResponseHeaders(200, wav.size.toLong())
            exchange.responseBody.write(wav, 0, wav.size / 2)
        }.use { server ->
            FfmpegDecoder.open("${server.base}/cut.wav", HttpOptions(reconnect = false)).use { decoder ->
                val block = DoubleArray(4096)
                var decoded = 0L
                val failure = runCatching { while (true) decoded += decoder.read(block).takeIf { it >= 0 } ?: break }.exceptionOrNull()
                assertTrue("$failure after $decoded", failure is DecoderException && failure !is DecoderInterruptedException)
                assertTrue(decoded in 1 until 960_000)
            }
        }
    }
}
