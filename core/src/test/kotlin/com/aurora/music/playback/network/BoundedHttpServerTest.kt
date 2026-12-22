package com.aurora.music.playback.network

import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ServerSocketFactory
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

class BoundedHttpServerTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val get = "GET / HTTP/1.1\r\n\r\n".toByteArray()

    @Test fun aReplySlowerThanTheTimeLimitStillArrivesWhole() {
        BoundedHttpServer(handler = {
            HttpResponse(200, bodyLength = 10, writeBody = { output ->
                repeat(10) { Thread.sleep(150); output.write(it); output.flush() }
            })
        }, requestTimeoutMillis = 1_000).use { server ->
            server.start(loopback)
            connect(server.port).use { socket ->
                socket.getOutputStream().write(get)
                val reply = socket.getInputStream().readBytes()
                assertArrayEquals(ByteArray(10) { it.toByte() }, reply.takeLast(10).toByteArray())
            }
        }
    }

    @Test fun aClientThatStopsReadingIsLetGo() {
        val ended = CountDownLatch(1)
        BoundedHttpServer(handler = {
            HttpResponse(200, bodyLength = Long.MAX_VALUE, writeBody = { output ->
                try { while (true) output.write(ByteArray(64 * 1024)) } finally { ended.countDown() }
            })
        }, requestTimeoutMillis = 200).use { server ->
            server.start(loopback)
            connect(server.port).use { socket ->
                socket.getOutputStream().write(get)
                assertTrue(ended.await(10, TimeUnit.SECONDS))
            }
        }
    }

    @Test fun aRequestThatTricklesInDoesNotHoldAWorker() {
        BoundedHttpServer(handler = { HttpResponse(200) }, requestTimeoutMillis = 60_000, requestReadMillis = 300).use { server ->
            server.start(loopback)
            connect(server.port).use { socket ->
                thread(isDaemon = true) {
                    runCatching { while (true) { socket.getOutputStream().write('a'.code); Thread.sleep(100) } }
                }
                assertTrue(ends(socket.getInputStream()))
            }
        }
    }

    @Test fun anErrorWhileAnsweringIsAnsweredToo() {
        BoundedHttpServer(handler = { throw StackOverflowError() }).use { server ->
            server.start(loopback)
            repeat(2) {
                val answer = connect(server.port).use { it.getOutputStream().write(get); it.getInputStream().readBytes() }
                assertTrue(String(answer).startsWith("HTTP/1.1 500"))
            }
        }
    }

    @Test fun oneDeviceCannotTakeEveryWorker() {
        val entered = CountDownLatch(2)
        val release = CountDownLatch(1)
        BoundedHttpServer(handler = { entered.countDown(); release.await(20, TimeUnit.SECONDS); HttpResponse(204) },
            maxConcurrentRequests = 4, maxPerClient = 2).use { server ->
            server.start(loopback)
            val held = List(2) { connect(server.port).apply { getOutputStream().write(get) } }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            connect(server.port).use { assertTrue(ends(it.getInputStream())) }
            release.countDown()
            held.forEach { socket -> assertTrue(String(socket.use { it.getInputStream().readBytes() }).startsWith("HTTP/1.1 204")) }
        }
    }

    @Test fun aDeviceNobodySharesWithIsTurnedAwayBeforeItsRequestIsRead() = withFile(256) { file ->
        ScopedMediaServer().use { server ->
            server.start(loopback)
            val speaker = server.grant(file, "audio/wav", allowedClient = InetAddress.getByName("192.168.1.2"))
            connect(server.port).use { assertTrue(ends(it.getInputStream())) }
            val open = server.grant(file, "audio/wav")
            assertEquals("200", status(server.port, open.path))
            assertEquals("403", status(server.port, speaker.path))
            server.revokeAll()
            assertEquals("404", status(server.port, open.path))
        }
    }

    @Test fun aSpeakerThatHungOnTheLastSongCanLoadTheNextOne() = withFile(32 * 1024 * 1024) { file ->
        ScopedMediaServer().use { server ->
            server.start(loopback)
            val last = server.grant(file, "audio/wav", allowedClient = loopback)
            val stalled = List(8) { connect(server.port).apply { getOutputStream().write("GET ${last.path} HTTP/1.1\r\n\r\n".toByteArray()) } }
            assertTrue(stalls { server.stats.bytesServed } < 8 * file.length())
            val next = server.grant(file, "audio/wav", allowedClient = loopback)
            assertEquals("", status(server.port, next.path, "HEAD"))
            server.revoke(last.token)
            val end = System.nanoTime() + 20_000_000_000L
            var answer = ""
            while (answer != "200" && System.nanoTime() < end) { Thread.sleep(100); answer = status(server.port, next.path, "HEAD") }
            assertEquals("200", answer)
            stalled.forEach(Socket::close)
        }
    }

    @Test fun closingDoesNotWaitForAClientThatStoppedReadingOverTls() {
        val held = HeldCertificate.Builder().ecdsa256().commonName("Aurora test").build()
        val tls = HandshakeCertificates.Builder().heldCertificate(held).build().sslContext()
        val trusting = HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build().sslContext()
        val size = 64L * 1024 * 1024
        val written = AtomicLong()
        val server = BoundedHttpServer(handler = {
            HttpResponse(200, bodyLength = size, writeBody = { output ->
                val chunk = ByteArray(64 * 1024)
                while (written.get() < size) { output.write(chunk); written.addAndGet(chunk.size.toLong()) }
            })
        }, serverSocketFactory = tls.serverSocketFactory)
        server.start(loopback)
        (trusting.socketFactory.createSocket(loopback, server.port) as SSLSocket).use { socket ->
            socket.enabledProtocols = arrayOf("TLSv1.2")
            socket.getOutputStream().write(get)
            assertTrue(stalls(written::get) < size)
            val closed = CountDownLatch(1)
            thread(isDaemon = true) { server.close(); closed.countDown() }
            assertTrue(closed.await(10, TimeUnit.SECONDS))
        }
    }

    // android's tls sockets send their goodbye before they close, straight into the connection nobody reads from
    @Test fun closingDoesNotWaitToSayGoodbyeToAClientThatStoppedReading() {
        val written = AtomicLong()
        val server = BoundedHttpServer(handler = {
            HttpResponse(200, bodyLength = Long.MAX_VALUE, writeBody = { output ->
                while (true) { output.write(ByteArray(64 * 1024)); written.addAndGet(64 * 1024) }
            })
        }, serverSocketFactory = object : ServerSocketFactory() {
            override fun createServerSocket() = object : ServerSocket() {
                override fun accept(): Socket = object : Socket() {
                    override fun close() {
                        if (!isClosed) runCatching { getOutputStream().write(ByteArray(32)) }
                        super.close()
                    }
                }.also(::implAccept)
            }
            override fun createServerSocket(port: Int) = throw UnsupportedOperationException()
            override fun createServerSocket(port: Int, backlog: Int) = throw UnsupportedOperationException()
            override fun createServerSocket(port: Int, backlog: Int, address: InetAddress?) = throw UnsupportedOperationException()
        })
        server.start(loopback)
        connect(server.port).use { socket ->
            socket.getOutputStream().write(get)
            stalls(written::get)
            val closed = CountDownLatch(1)
            thread(isDaemon = true) { server.close(); closed.countDown() }
            assertTrue(closed.await(10, TimeUnit.SECONDS))
        }
    }

    private fun withFile(size: Int, test: (File) -> Unit) {
        val file = File.createTempFile("aurora-network-", ".wav").apply { writeBytes(ByteArray(size)) }
        try { test(file) } finally { file.delete() }
    }

    // less than the five seconds after which the server drops a silent client anyway
    private fun connect(port: Int) = Socket(loopback, port).apply { soTimeout = 3_000 }

    // a refused connection ends or is reset, depending on what had been sent
    private fun ends(input: InputStream): Boolean =
        try { input.read() == -1 } catch (_: SocketTimeoutException) { false } catch (_: IOException) { true }

    /** The status of the reply, empty when the connection was refused. */
    private fun status(port: Int, path: String, method: String = "GET"): String = try {
        connect(port).use { socket ->
            socket.getOutputStream().write("$method $path HTTP/1.1\r\n\r\n".toByteArray())
            String(socket.getInputStream().readBytes(), Charsets.ISO_8859_1).substringAfter(' ', "").substringBefore(' ')
        }
    } catch (_: IOException) { "" }

    /** Waits until [sent] has started and stopped growing, and returns it. */
    private fun stalls(sent: () -> Long): Long {
        val end = System.nanoTime() + 30_000_000_000L
        var last = 0L
        var since = System.nanoTime()
        while (System.nanoTime() < end) {
            val now = sent()
            if (now != last) { last = now; since = System.nanoTime() }
            else if (now > 0 && System.nanoTime() - since > 1_000_000_000L) return now
            Thread.sleep(20)
        }
        throw AssertionError("The transfer did not stall.")
    }
}
