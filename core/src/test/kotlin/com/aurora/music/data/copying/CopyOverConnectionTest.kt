package com.aurora.music.data.copying

import com.aurora.music.playback.network.endpoint.CopyDirection
import com.aurora.music.playback.network.endpoint.CopyRequest
import com.aurora.music.playback.network.endpoint.CopyState
import com.aurora.music.playback.network.endpoint.EndpointAdvertiser
import com.aurora.music.playback.network.endpoint.EndpointServer
import com.aurora.music.playback.network.endpoint.EndpointTls
import com.aurora.music.playback.network.endpoint.PairedRenderer
import com.aurora.music.playback.network.endpoint.RendererClient
import com.aurora.music.playback.network.endpoint.RendererException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Two auroras with their own profiles, copying over the real encrypted connection. */
class CopyOverConnectionTest {
    private val closing = ArrayList<() -> Unit>()
    @After fun clean() = closing.reversed().forEach { it() }

    private val silent = object : EndpointAdvertiser {
        override fun start(name: String, id: String, port: Int, connect: Boolean) = Unit
        override fun stop() = Unit
    }

    private inner class App(val name: String, val device: CopyDevice, times: CopyTimes = CopyTimes(checkMs = 50), copies: Boolean = true, limits: CopyLimits = CopyLimits()) {
        private val identity = HeldCertificate.Builder().ecdsa256().commonName(name).build().let { held ->
            HandshakeCertificates.Builder().heldCertificate(held).build().sslContext() to EndpointTls.fingerprint(held.certificate)
        }
        private val folder = File(device.folder, "copies")
        val desk = CopyDesk({ device.stores }, folder, device.scope, { name }, times = times, limits = limits)
        val runner = CopyRunner({ device.stores }, folder, device.scope, { name }, retryMs = 20)
        val server = EndpointServer(name, { identity }, emptyList(), {}, silent, { "127.0.0.1" }, "test", copy = if (copies) desk else null)
        val address = server.start(port = 0)
        init { closing += { device.close() }; closing += { server.stop() } }

        fun pair(with: App): PairedRenderer = RendererClient(with.address).use { it.pair(name, with.server.beginPairing().code) }
        suspend fun asked(): HostedCopy = withTimeout(10_000) { desk.shown.first { it?.state == CopyState.WAITING }!! }
        suspend fun at(vararg steps: CopyStep): CopyRun = withTimeout(30_000) { runner.run.first { it?.step in steps }!! }
        val leftovers: List<String> get() = folder.list().orEmpty().toList()
    }

    private val t = 1_760_000_000_000L
    private fun phone(copies: Boolean = true) = App("Phone", CopyDevice("phone", listOf(song("1", "One"), song("2", "Two"))).apply {
        val id = local.createPlaylist("Road")
        local.addTracks(id, listOf("1", "2"))
        local.setLiked("2", true)
        runBlocking { history.restore((1..3_000L).map { play("1", "One", t + it * 600_000) }.reversed()) }
    }, copies = copies)
    private fun computer(times: CopyTimes = CopyTimes(checkMs = 50), copies: Boolean = true, limits: CopyLimits = CopyLimits()) =
        App("Desk", CopyDevice("desk", listOf(song("local-a", "One"))), times, copies, limits)
    private val parts = setOf(CopyPart.PLAYLISTS, CopyPart.LIKES, CopyPart.HISTORY)
    private fun wanted(part: CopyPart, format: Int = COPY_FORMAT) = CopyRequest(CopyDirection.FETCH, mapOf(part to 0), format)
    private suspend fun code(block: suspend () -> Unit): String? = try { block(); null } catch (e: RendererException) { e.code }

    @Test fun sendsAfterTheOtherOneAgrees() = runBlocking {
        val phone = phone(); val desk = computer()
        val peer = phone.pair(desk)
        phone.runner.send(peer, parts)
        val question = desk.asked()
        assertEquals("Phone", question.device)
        assertEquals(CopyDirection.SEND, question.direction)
        assertEquals(mapOf(CopyPart.PLAYLISTS to 1, CopyPart.LIKES to 1, CopyPart.HISTORY to 3_000), question.parts)
        assertEquals(0, desk.device.history.snapshot().size)
        desk.desk.answer(question.id, true)
        val done = phone.at(CopyStep.DONE, CopyStep.FAILED)
        assertNull(done.error)
        assertEquals(mapOf(CopyPart.PLAYLISTS to 1, CopyPart.LIKES to 1, CopyPart.HISTORY to 3_000), done.result!!.added)
        assertEquals(UnmatchedSong("Two", "Band"), done.result!!.unmatched.single())
        assertEquals(done.result, desk.desk.shown.value!!.result)
        assertEquals("local-a", desk.device.history.snapshot().first().songId)
        // and once more
        phone.runner.dismiss()
        phone.runner.send(peer, parts)
        desk.desk.answer(desk.asked().id, true)
        assertTrue(phone.at(CopyStep.DONE).result!!.changesNothing)
        assertEquals(3_000, desk.device.history.snapshot().size)
        // what the other device says about songs that left arrives as well
        phone.device.local.removeTracks(phone.device.local.playlists().single().id, listOf("1"))
        phone.runner.dismiss()
        phone.runner.send(peer, parts)
        desk.desk.answer(desk.asked().id, true)
        assertEquals(1, phone.at(CopyStep.DONE).result!!.cutSongs)
        assertEquals(1, desk.device.local.playlists().single().trackIds!!.size)
        phone.runner.join()
        assertEquals(emptyList<String>(), desk.leftovers + phone.leftovers)
    }

    @Test fun fetchesAndShowsWhatItWouldAddFirst() = runBlocking {
        val phone = phone(); val desk = computer()
        desk.runner.fetch(desk.pair(phone), parts)
        val question = phone.asked()
        assertEquals(CopyDirection.FETCH, question.direction)
        phone.desk.answer(question.id, true)
        val review = desk.at(CopyStep.REVIEW, CopyStep.FAILED)
        assertNull(review.error)
        assertEquals(3_000, review.preview!!.added[CopyPart.HISTORY])
        assertEquals(0, desk.device.history.snapshot().size)
        assertEquals(CopyState.DONE, withTimeout(5_000) { phone.desk.shown.first { it!!.state.over }!!.state })
        desk.runner.confirm()
        assertEquals(review.preview, desk.at(CopyStep.DONE).result)
        assertEquals(3_000, desk.device.history.snapshot().size)
        desk.runner.join()
        assertEquals(emptyList<String>(), desk.leftovers + phone.leftovers)
    }

    @Test fun aPairedDeviceGetsNothingWithoutAYes() = runBlocking {
        val phone = phone(); val desk = computer()
        val peer = desk.pair(phone)
        val other = App("Other", CopyDevice("other")).pair(phone)
        RendererClient(peer).use { client ->
            val asked = client.copyBegin(wanted(CopyPart.HISTORY))
            assertEquals(CopyState.WAITING, asked.state)
            assertEquals("copy_not_allowed", code { client.copyRead(asked.id, 0) })
            assertEquals("invalid_request", code { client.copyAction(asked.id, "agree") })
            assertEquals("copy_busy", code { client.copyBegin(wanted(CopyPart.HISTORY)) })
            // paired as well, but this isn't its copy
            RendererClient(other).use { assertEquals("copy_gone", code { it.copyStatus(asked.id) }) }
            RendererClient(phone.address).use { assertEquals("unauthorized", code { it.copyStatus(asked.id) }) }
            phone.desk.answer(asked.id, false)
            assertEquals(CopyState.DECLINED, client.copyStatus(asked.id).state)
            assertEquals("copy_not_allowed", code { client.copyRead(asked.id, 0) })
            assertNull(phone.desk.shown.value)
            // no asking again and again
            assertEquals("copy_declined", code { client.copyBegin(wanted(CopyPart.HISTORY)) })
        }
    }

    @Test fun onlyWhatWasAgreedToComesIn() = runBlocking {
        val phone = phone(); val desk = computer()
        val file = phone.device.file(parts)
        val bytes = file.readBytes()
        RendererClient(phone.pair(desk)).use { client ->
            val asked = client.copyBegin(CopyRequest(CopyDirection.SEND, mapOf(CopyPart.LIKES to 1), COPY_FORMAT, file.length(), CopyReader.sha256(file)))
            assertEquals("copy_not_allowed", code { client.copySend(asked.id, 0, bytes) })
            desk.desk.answer(asked.id, true)
            assertEquals("invalid_request", code { client.copySend(asked.id, 0, ByteArray(bytes.size + 1)) })
            assertEquals("invalid_request", code { client.copyAction(asked.id, "finish") })
            // the same piece twice is taken once
            val first = bytes.copyOf(1_000)
            client.copySend(asked.id, 0, first)
            assertEquals(1_000, client.copySend(asked.id, 0, first).received)
            client.copySend(asked.id, 1_000, bytes.copyOfRange(1_000, bytes.size))
            var status = client.copyAction(asked.id, "finish")
            while (!status.state.over) status = client.copyStatus(asked.id)
            assertEquals(CopyState.FAILED to CopyException.BAD_DATA, status.state to status.error)
            assertEquals(0, desk.device.history.snapshot().size)
            assertEquals(emptyList<String>(), desk.leftovers)
        }
    }

    @Test fun aConnectionThatIsGoneLeavesNothingBehind() = runBlocking {
        val phone = phone(); val desk = computer(CopyTimes(silentMs = 1_500, checkMs = 50))
        val file = phone.device.file(parts)
        RendererClient(phone.pair(desk)).use { client ->
            val asked = client.copyBegin(CopyRequest(CopyDirection.SEND, parts.associateWith { 1 }, COPY_FORMAT, file.length(), CopyReader.sha256(file)))
            desk.desk.answer(asked.id, true)
            client.copySend(asked.id, 0, file.readBytes().copyOf(1_000))
        }
        val ended = withTimeout(10_000) { desk.desk.shown.first { it!!.state.over }!! }
        assertEquals(CopyDesk.CONNECTION_LOST, ended.error)
        assertEquals(emptyList<String>(), desk.leftovers)
        assertEquals(0, desk.device.history.snapshot().size)
    }

    @Test fun theOtherDeviceGoingAwayIsSaidPlainly() = runBlocking {
        val phone = phone(); val desk = computer()
        val peer = phone.pair(desk)
        phone.runner.send(peer, parts)
        desk.asked()
        desk.server.stop()
        // whether the last answer still made it out is a matter of timing
        assertTrue(phone.at(CopyStep.FAILED).error in setOf(CopyDesk.CONNECTION_LOST, "copy_stopped_there"))
        assertNull(desk.desk.shown.value)
        phone.runner.join()
        phone.runner.dismiss()
        phone.runner.send(peer, parts)
        assertEquals("copy_unreachable", phone.at(CopyStep.FAILED).error)
        phone.runner.join()
        assertEquals(emptyList<String>(), phone.leftovers)
    }

    @Test fun cancellingEndsItOnBothSides() = runBlocking {
        val phone = phone(); val desk = computer()
        val peer = phone.pair(desk)
        phone.runner.send(peer, parts)
        desk.asked()
        phone.runner.cancel()
        phone.at(CopyStep.CANCELLED)
        withTimeout(5_000) { desk.desk.shown.first { it == null } }
        // free for the next one, and this time it stops at the look at what would be added
        desk.runner.fetch(desk.pair(phone), parts)
        phone.desk.answer(phone.asked().id, true)
        desk.at(CopyStep.REVIEW)
        desk.runner.cancel()
        desk.at(CopyStep.CANCELLED)
        desk.runner.join(); phone.runner.join()
        assertEquals(0, desk.device.history.snapshot().size)
        assertEquals(emptyList<String>(), desk.leftovers + phone.leftovers)
    }

    @Test fun takingThePairingAwayEndsIt() = runBlocking {
        val phone = phone(); val desk = computer()
        desk.runner.fetch(desk.pair(phone), parts)
        phone.asked()
        phone.server.revokeClient(phone.server.clients.value.single().id)
        assertNull(phone.desk.shown.value)
        assertTrue(desk.at(CopyStep.FAILED).error in setOf("copy_not_paired", "copy_stopped_there"))
    }

    @Test fun olderAndNewerVersionsSaySo() = runBlocking {
        val phone = phone(); val old = computer(copies = false)
        val peer = phone.pair(old)
        phone.runner.send(peer, parts)
        assertEquals("copy_too_old", phone.at(CopyStep.FAILED).error)
        // it still answers to everything it did before
        RendererClient(peer).use { client ->
            assertNull(client.info().get("copy"))
            assertEquals("not_found", code { client.copyStatus("x") })
            assertEquals("Desk", client.status().name)
        }
        val desk = computer()
        RendererClient(phone.pair(desk)).use { client ->
            assertEquals("copy_newer", code { client.copyBegin(wanted(CopyPart.LIKES, format = COPY_FORMAT + 1)) })
        }
    }

    @Test fun nobodyAnsweringAndTooMuchToTake() = runBlocking {
        val phone = phone(); val desk = computer(CopyTimes(answerMs = 300, checkMs = 50), limits = CopyLimits(fileBytes = 1_000))
        val peer = phone.pair(desk)
        phone.runner.send(peer, parts)
        assertEquals(CopyException.TOO_LARGE, phone.at(CopyStep.FAILED).error)
        phone.runner.join()
        phone.runner.dismiss()
        phone.runner.send(peer, setOf(CopyPart.LIKES))
        assertEquals("copy_expired", phone.at(CopyStep.FAILED).error)
    }

    @Test fun aFullDiskOnTheOtherSideIsSaidAndChangesNothing() = runBlocking {
        val phone = phone(); val desk = computer()
        desk.device.local.setLiked("local-a", true)
        val before = desk.device.everything()
        desk.device.broken += "play_history.json"
        phone.runner.send(phone.pair(desk), parts)
        desk.desk.answer(desk.asked().id, true)
        assertEquals("copy_storage_full_there", phone.at(CopyStep.FAILED).error)
        assertEquals(before, desk.device.everything())
    }
}
