package com.aurora.music.playback.network.endpoint

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RendererAppendTest {
    private val held = HeldCertificate.Builder().ecdsa256().commonName("Aurora test").build()
    private val identity = HandshakeCertificates.Builder().heldCertificate(held).build().sslContext() to EndpointTls.fingerprint(held.certificate)
    private val noAds = object : EndpointAdvertiser {
        override fun start(name: String, id: String, port: Int, connect: Boolean) = Unit
        override fun stop() = Unit
    }

    @Test fun songsAreAddedWithoutHoldingUpTheControls() = runBlocking {
        val fetching = CountDownLatch(1)
        val fetched = CountDownLatch(1)
        val speaker = object : RendererPlayback {
            @Volatile var state = RendererStatus()
            val stock = java.util.concurrent.CopyOnWriteArrayList<EndpointTrack>()
            override fun status() = state
            override fun execute(command: RendererCommand): RendererStatus {
                when (command) {
                    is RendererCommand.Append -> {
                        fetching.countDown()
                        check(fetched.await(20, TimeUnit.SECONDS) && command.sourceHost == "127.0.0.1" && command.authorizationValid())
                        stock += command.tracks
                    }
                    is RendererCommand.Reorder -> state = state.copy(queue = command.ids.map { id -> EndpointQueueItem(id, stock.first { it.id == id }.title) })
                    is RendererCommand.Playing -> state = state.copy(playWhenReady = command.value)
                    else -> error("Unexpected command")
                }
                return state
            }
        }
        val server = EndpointServer("Speaker", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "android", playback = speaker)
        try {
            val address = server.start(port = 0)
            val paired = RendererClient(address).use { it.pair("Phone", server.beginPairing().code) }
            RendererClient(paired).use { client ->
                assertTrue("append" in client.info().getAsJsonArray("commands").map { it.asString })
                val track = EndpointTrack("new", "Added", sourceUrl = "http://127.0.0.1:1/media/${"a".repeat(43)}")
                val adding = async(Dispatchers.IO) { client.commandCancellable(RendererCommand.Append(listOf(track))) }
                assertTrue(fetching.await(20, TimeUnit.SECONDS))
                assertTrue(client.command(RendererCommand.Playing(true)).playWhenReady)
                fetched.countDown()
                assertTrue(adding.await().queue.isEmpty())
                assertEquals(listOf("Added"), client.command(RendererCommand.Reorder(listOf("new"))).queue.map { it.title })
            }
        } finally {
            fetched.countDown()
            server.stop()
        }
    }
}
