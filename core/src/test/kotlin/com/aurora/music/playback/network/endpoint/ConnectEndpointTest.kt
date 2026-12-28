package com.aurora.music.playback.network.endpoint

import com.aurora.music.playback.network.BoundedHttpServer
import com.aurora.music.playback.network.HttpRequest
import com.aurora.music.playback.network.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import javax.net.ssl.SSLContext

class ConnectEndpointTest {
    private val identity = newIdentity()
    private val noAds = object : EndpointAdvertiser {
        override fun start(name: String, id: String, port: Int, connect: Boolean) = Unit
        override fun stop() = Unit
    }

    private fun newIdentity() = HeldCertificate.Builder().ecdsa256().commonName("Aurora test").build().let { held ->
        HandshakeCertificates.Builder().heldCertificate(held).build().sslContext() to EndpointTls.fingerprint(held.certificate)
    }

    private class FakeHost : ConnectHost {
        @Volatile var state = ConnectStatus(queue = listOf(ConnectTrack("a", "One"), ConnectTrack("b", "Two")), durationMs = 200_000,
            outputs = listOf(ConnectOption("spk", "Speakers")), presets = listOf(ConnectOption("p1", "Warm")))
        val executed = CopyOnWriteArrayList<ConnectCommand>()
        @Volatile var playable = true
        @Volatile var answers = CountDownLatch(0)
        @Volatile var loadsMs = 0L
        override fun status(): ConnectStatus { answers.await(); return state }
        override fun execute(command: ConnectCommand) {
            if (command is ConnectCommand.Play && !playable) throw RendererException("not_available", "Those songs aren't available on that device.", 409)
            if (command is ConnectCommand.Play) Thread.sleep(loadsMs)
            executed += command
            state = when (command) {
                is ConnectCommand.Playing -> state.copy(playing = command.value)
                is ConnectCommand.Jump -> state.copy(index = command.index)
                is ConnectCommand.Volume -> state.copy(volume = command.value)
                is ConnectCommand.Shuffle -> state.copy(shuffle = command.value)
                is ConnectCommand.Play -> state.copy(queue = command.tracks, index = command.index, playing = command.playing)
                ConnectCommand.Stop -> state.copy(queue = emptyList(), index = 0, playing = false)
                else -> state
            }
        }
        override fun artwork(id: String): ByteArray? = if (id == "a") byteArrayOf(1, 2, 3) else null
    }

    // one more device in the house, already paired with this one
    private inner class Room(name: String) : AutoCloseable {
        private val own = newIdentity()
        val host = FakeHost()
        private val server = EndpointServer(name, { own }, emptyList(), {}, noAds, { "127.0.0.1" }, "windows", connect = host)
        val paired = RendererClient(server.start(port = 0)).use { it.pair("Phone", server.beginPairing().code) }
        override fun close() = server.stop()
    }

    @Test fun pairedControllerDrivesTheHostSessionAndLongPollWakesOnChange() = runBlocking {
        val host = FakeHost()
        val server = EndpointServer("Desk", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "windows", connect = host)
        try {
            val address = server.start(port = 0)
            RendererClient(address).use { anonymous ->
                assertEquals("unauthorized", assertThrows(RendererException::class.java) { runBlocking { anonymous.connectStatus() } }.code)
            }
            val port = address.address.substringAfterLast(':').toInt()
            assertEquals(address.fingerprint, EndpointTls.probe("127.0.0.1", port))
            val paired = RendererClient(address).use { it.pair("Phone", server.beginPairing().code) }
            RendererClient(paired).use { client ->
                val (status, tag) = client.connectStatus()
                assertEquals("Desk", status.name)
                assertEquals("windows", status.platform)
                assertEquals(listOf("One", "Two"), status.queue.map { it.title })
                assertEquals("Warm", status.presets.single().name)
                assertTrue(client.connectCommand(ConnectCommand.Playing(true)).first.playing)
                assertEquals(0.3f, client.connectCommand(ConnectCommand.Volume(0.3f)).first.volume, 0.001f)
                val waiting = async(Dispatchers.IO) { client.connectStatus(client.connectStatus().second, 0) }
                delay(400)
                assertFalse(waiting.isCompleted)
                host.execute(ConnectCommand.Jump(1))
                assertEquals(1, withTimeout(3_000) { waiting.await() }.first.index)
                assertArrayEquals(byteArrayOf(1, 2, 3), client.artwork("a"))
                assertEquals(null, client.artwork("missing"))
                assertEquals("receiver_disabled", assertThrows(RendererException::class.java) {
                    client.command(RendererCommand.Playing(false))
                }.code)
                server.connect = null
                assertEquals("connect_disabled", assertThrows(RendererException::class.java) { runBlocking { client.connectStatus() } }.code)
                assertTrue(tag.isNotEmpty())
            }
        } finally { server.stop() }
    }

    @Test fun commandsRoundTripAndRejectOutOfRangeValues() {
        val tracks = listOf(ConnectTrack("x", "X", "Artist", "Album", 120, "al", "ar"))
        listOf(ConnectCommand.Playing(true), ConnectCommand.Seek(5_000), ConnectCommand.Jump(3), ConnectCommand.Shuffle(true),
            ConnectCommand.Repeat(2), ConnectCommand.Volume(0.5f), ConnectCommand.Speed(1.25f), ConnectCommand.Like(true),
            ConnectCommand.Sleep(30, false), ConnectCommand.Output("spk"), ConnectCommand.Preset("p1"),
            ConnectCommand.Play(tracks, 0, 1_000, true), ConnectCommand.Play(tracks, 0, 0, true, anyStart = true), ConnectCommand.Add(tracks, -1), ConnectCommand.Remove(2),
            ConnectCommand.Move(1, 4), ConnectCommand.Next, ConnectCommand.Previous, ConnectCommand.Clear, ConnectCommand.Stop,
        ).forEach { assertEquals(it, ConnectJson.command(ConnectJson.encode(it))) }
        listOf(ConnectCommand.Volume(1.5f), ConnectCommand.Repeat(3), ConnectCommand.Play(tracks, 1, 0, true)).forEach {
            assertThrows(RendererException::class.java) { ConnectJson.command(ConnectJson.encode(it)) }
        }
        val status = ConnectStatus("id", "Desk", "linux", queue = tracks, volume = 0.4f, outputs = listOf(ConnectOption("o", "Out")),
            clearKeepsSong = true, shuffleTurnsOff = true)
        assertEquals(status, ConnectJson.status(ConnectJson.encode(status)).copy(total = 0))
        // 4.1.0 doesn't know these fields yet
        val older = ConnectJson.status(ConnectJson.encode(status).apply { remove("clearKeepsSong"); remove("shuffleTurnsOff") })
        assertFalse(older.clearKeepsSong || older.shuffleTurnsOff)
    }

    @Test fun strangersCannotFeedThePairingRequest() {
        val server = EndpointServer("Desk", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "android", connect = FakeHost())
        try {
            val address = server.start(port = 0)
            val trust = EndpointTls.pinnedTrust(address.fingerprint)
            val tls = SSLContext.getInstance("TLSv1.2").apply { init(null, arrayOf(trust), SecureRandom()) }
            val http = OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, trust).hostnameVerifier { _, _ -> true }.build()
            fun post(body: String): Pair<Int, String> = http.newCall(Request.Builder().url("${address.address}/v1/pair").post(body.toRequestBody()).build())
                .execute().use { it.code to RendererJson.parse(it.body!!.bytes()).get("error").asString }
            fun nested(levels: Int) = "[".repeat(levels) + "]".repeat(levels)
            val flat = "[" + List(300_000) { "{}" }.joinToString(",") + "]"
            listOf(nested(100_000), """{"version":[${nested(100_000)}]}""", flat, "{}").forEach { assertEquals(403 to "pairing_closed", post(it)) }
            val code = server.beginPairing().code
            listOf(nested(100_000), flat).forEach { assertEquals(400 to "invalid_request", post(it)) }
            assertEquals(400 to "invalid_json", post(nested(2_000)))
            assertEquals(400 to "invalid_request", post("""{"version":[1]}"""))
            // the server still answers and none of it used up one of the five tries
            RendererClient(address).use {
                assertEquals("Desk", it.info().get("name").asString)
                it.pair("Phone", code)
            }
            assertEquals("Phone", server.clients.value.single().name)
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        } finally { server.stop() }
    }

    @Test fun awayFromHomeOnlyPairedDevicesLearnWhoThisIs() {
        val server = EndpointServer("Desk", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "android", connect = FakeHost())
        try {
            val token = RendererClient(server.start(port = 0)).use { it.pair("Phone", server.beginPairing().code) }.token
            fun info(from: String, vararg headers: Pair<String, String>) =
                server.handle(HttpRequest("GET", "/v1/info", mapOf(*headers), byteArrayOf(), InetAddress.getByName(from)))
            assertTrue("Desk" in info("192.168.1.20").body.toString(Charsets.UTF_8))
            val stranger = info("2001:db8::1")
            assertEquals(401, stranger.status)
            assertFalse("Desk" in stranger.body.toString(Charsets.UTF_8))
            assertEquals(200, info("2001:db8::1", "authorization" to "Bearer $token").status)
        } finally { server.stop() }
    }

    @Test fun theCodeOnlyGoesToTheCertificateThatWasCompared() {
        val desk = EndpointServer("Desk", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "windows", connect = FakeHost())
        val impostorIdentity = newIdentity()
        val impostor = EndpointServer("Desk", { impostorIdentity }, emptyList(), {}, noAds, { "127.0.0.1" }, "windows", connect = FakeHost())
        try {
            val real = desk.start(port = 0)
            val fake = impostor.start(port = 0)
            val code = desk.beginPairing().code
            val open = impostor.beginPairing()
            val spoofed = DiscoveredRenderer(fake.fingerprint.take(32), "Desk", fake.address, true)
            assertNotEquals(EndpointTls.shortKey(real.fingerprint), EndpointTls.shortKey(ConnectPairing.identify(spoofed)))
            assertEquals("certificate_mismatch", assertThrows(RendererException::class.java) {
                ConnectPairing.pairDiscovered(spoofed, real.fingerprint, open.code, "Phone")
            }.code)
            assertTrue(impostor.clients.value.isEmpty())
            assertEquals(open, impostor.pairing.value)
            // borrowing the id of the real device doesn't get as far as a key to compare
            assertEquals("certificate_mismatch", assertThrows(RendererException::class.java) {
                ConnectPairing.identify(spoofed.copy(id = real.fingerprint.take(32)))
            }.code)
            val found = DiscoveredRenderer(real.fingerprint.take(32), "Desk", real.address, true)
            assertEquals(found.id, ConnectPairing.pairDiscovered(found, ConnectPairing.identify(found), code, "Phone").id)
            assertEquals("Phone", desk.clients.value.single().name)
        } finally { desk.stop(); impostor.stop() }
    }

    @Test fun aConnectionThatBreaksOffDuringTheHandshakeIsNotAPairingProblem() {
        java.net.ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { socket ->
            val hangsUp = kotlin.concurrent.thread(isDaemon = true) { runCatching { while (true) socket.accept().use { it.getInputStream().read() } } }
            assertEquals("renderer_unreachable", assertThrows(RendererException::class.java) {
                RendererClient("https://127.0.0.1:${socket.localPort}", identity.second).use { it.info() }
            }.code)
            socket.close()
            hangsUp.join(5_000)
        }
    }

    @Test fun aDeviceCannotPairUnderTheIdOfAnotherOne() {
        val (tls, fingerprint) = identity
        var id = "ab".repeat(16)
        val server = BoundedHttpServer({
            HttpResponse(200, body = """{"version":1,"id":"$id","name":"Desk","clientId":"client","token":"${"t".repeat(43)}","addresses":[]}""".toByteArray())
        }, serverSocketFactory = tls.serverSocketFactory)
        try {
            val address = EndpointAddress("https://127.0.0.1:${server.start()}", fingerprint)
            assertEquals("invalid_response", assertThrows(RendererException::class.java) {
                RendererClient(address).use { it.pair("Phone", "123456") }
            }.code)
            id = fingerprint.take(32)
            assertEquals(id, RendererClient(address).use { it.pair("Phone", "123456") }.id)
        } finally { server.close() }
    }

    @Test fun absurdNumbersFromADeviceStayInBounds() {
        val week = 7 * 24 * 60 * 60 * 1000L
        val tracks = listOf(ConnectTrack("a", "One"), ConnectTrack("b", "Two"))
        val status = ConnectJson.status(ConnectJson.encode(ConnectStatus(queue = tracks, offset = 40, index = Int.MAX_VALUE,
            positionMs = Long.MAX_VALUE, durationMs = Long.MAX_VALUE)))
        assertEquals(listOf(week, week), listOf(status.positionMs, status.durationMs))
        assertEquals("b", status.current?.id)
        val receiver = object : RendererPlayback {
            override fun status() = RendererStatus(positionMs = Long.MAX_VALUE, durationMs = Long.MAX_VALUE,
                queue = listOf(EndpointQueueItem("a", "One", durationMs = Long.MAX_VALUE)))
            override fun execute(command: RendererCommand) = status()
        }
        val server = EndpointServer("Desk", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "android", receiver)
        try {
            val paired = RendererClient(server.start(port = 0)).use { it.pair("Phone", server.beginPairing().code) }
            val seen = RendererClient(paired).use { it.status() }
            assertEquals(listOf(week, week, week), listOf(seen.positionMs, seen.durationMs, seen.queue.single().durationMs))
        } finally { server.stop() }
    }

    @Test fun aLongListOfPresetsDoesNotLockTheDeviceOut() = runBlocking {
        val host = FakeHost()
        host.state = host.state.copy(presets = List(100) { ConnectOption("p$it", "Preset\n$it" + "x".repeat(200)) }, outputs = listOf(ConnectOption("bad\n", "Odd"), ConnectOption("spk", "Speakers")))
        // what 4.1.0 accepts: at most 64 options, names of 128 characters and nothing unprintable
        val sent = ConnectJson.encode(host.state)
        val presets = sent.getAsJsonArray("presets").map { it.asJsonObject.get("name").asString }
        assertEquals(64, presets.size)
        assertTrue(presets.all { it.length <= 128 && it.none(Char::isISOControl) })
        assertEquals("spk", sent.getAsJsonArray("outputs").single().asJsonObject.get("id").asString)
        val raw = sent.apply { add("presets", RendererJson.gson.toJsonTree(host.state.presets)) }
        assertEquals("Preset0", ConnectJson.status(raw).presets.first().name.take(7))
        assertEquals(64, ConnectJson.status(raw).presets.size)
        val server = EndpointServer("Desk", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "windows", connect = host)
        try {
            val paired = RendererClient(server.start(port = 0)).use { it.pair("Phone", server.beginPairing().code) }
            assertEquals(64, RendererClient(paired).use { it.connectStatus() }.first.presets.size)
        } finally { server.stop() }
    }

    @Test fun clearingAheadReachesBehindTheWindowOnlyWhereTheSongGoesOn() {
        val window = List(CONNECT_QUEUE_WINDOW) { ConnectTrack("$it", "T$it") }
        val status = ConnectStatus(platform = "windows", queue = window, offset = 50, index = 60, total = 900)
        val oneByOne = (349 downTo 61).map { ConnectCommand.Remove(it) }
        assertEquals(listOf(ConnectCommand.Clear), status.removal(11, 300))
        assertEquals(listOf(ConnectCommand.Clear), status.copy(platform = "android", clearKeepsSong = true).removal(11, 300))
        assertEquals(oneByOne, status.copy(platform = "android").removal(11, 300))
        assertEquals(listOf(ConnectCommand.Remove(63), ConnectCommand.Remove(62)), status.removal(12, 14))
        assertEquals(listOf(ConnectCommand.Clear), status.removal(0, 300))
        assertEquals(listOf(ConnectCommand.Remove(0)), ConnectStatus(platform = "windows", queue = window.take(1)).removal(0, 1))
        assertEquals(emptyList<ConnectCommand>(), ConnectStatus(platform = "android", queue = window.take(3), index = 2).removal(3, 3))
    }

    @Test fun aNewAddressIsOnlyTakenFromTheDeviceItself() {
        val known = PairedRenderer("id", "Desk", "https://192.168.1.5:47801", "aa".repeat(32), "client", "token", listOf("https://100.101.102.103:47801"))
        fun found(host: String) = DiscoveredRenderer("id", "Desk", "https://$host:47801", true)
        val answers = mapOf("https://192.168.1.9:47801" to known.fingerprint, "https://192.168.1.66:47801" to "bb".repeat(32))
        val probed = mutableListOf<String>()
        val probe = { address: String -> probed += address; answers[address] ?: throw RendererException("renderer_unreachable", "", 503) }
        assertNull(ConnectPairing.moved(known, listOf(found("192.168.1.66")), probe))
        assertNull(ConnectPairing.moved(known, listOf(found("192.168.1.77")), probe))
        val moved = ConnectPairing.moved(known, listOf(found("192.168.1.66"), found("192.168.1.9")), probe)!!
        assertEquals("https://192.168.1.9:47801", moved.address)
        assertEquals(known.addresses + known.address, moved.addresses)
        assertEquals(known, moved.copy(address = known.address, addresses = known.addresses))
        probed.clear()
        assertNull(ConnectPairing.moved(known, listOf(found("192.168.1.9"), found("192.168.1.5")), probe))
        assertNull(ConnectPairing.moved(known, listOf(found("192.168.1.9").copy(id = "other")), probe))
        assertTrue(probed.isEmpty())
    }

    @Test fun theAnnouncementFollowsTheDeviceToAnotherNetwork() = runBlocking {
        val announced = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val ads = object : EndpointAdvertiser {
            override fun start(name: String, id: String, port: Int, connect: Boolean) { announced += port }
            override fun stop() = Unit
        }
        val hosts = java.util.concurrent.atomic.AtomicReference(listOf("192.168.1.5"))
        val server = EndpointServer("Desk", { identity }, emptyList(), {}, ads, { hosts.get().first() }, "windows", connect = FakeHost(), reachable = { hosts.get() })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val port = server.start(port = 0).address.substringAfterLast(':').toInt()
            val changes = kotlinx.coroutines.channels.Channel<EndpointAddress>(4)
            scope.launch(start = CoroutineStart.UNDISPATCHED) { server.followNetwork(everyMs = 50) { changes.send(it) } }
            delay(300)
            assertEquals(listOf(port), announced)
            hosts.set(emptyList())
            delay(300)
            assertEquals(listOf(port), announced)
            hosts.set(listOf("10.0.0.8", "100.101.102.103"))
            assertEquals("https://10.0.0.8:$port", withTimeout(5_000) { changes.receive() }.address)
            assertEquals(listOf(port, port), announced)
            assertEquals(listOf("https://10.0.0.8:$port", "https://100.101.102.103:$port"), server.addresses())
            server.stop()
            hosts.set(listOf("10.0.0.9"))
            delay(300)
            assertEquals(2, announced.size)
        } finally { scope.cancel(); server.stop() }
    }

    @Test fun moreThanAPageOfSongsArrivesInOrder() = runBlocking {
        val queue = mutableListOf("now", "later")
        val pages = mutableListOf<ConnectCommand.Add>()
        var missing = emptySet<String>()
        // like the desktop host, which puts songs with a place right behind the current one
        val host = object : ConnectHost {
            override fun status() = ConnectStatus(queue = listOf(ConnectTrack("now", "Now")))
            override fun execute(command: ConnectCommand) {
                val add = command as ConnectCommand.Add
                pages += add
                val ids = add.tracks.map { it.id } - missing
                if (ids.isEmpty()) throw RendererException("not_available", "Those songs aren't available on that device.", 409)
                if (add.index < 0) queue += ids else queue.addAll(1, ids)
            }
        }
        val server = EndpointServer("Desk", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "windows", connect = host)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val paired = RendererClient(server.start(port = 0)).use { it.pair("Phone", server.beginPairing().code) }
            ConnectSession(paired, scope).use { session ->
                val songs = List(1_200) { ConnectTrack("s$it", "Song $it") }
                val ids = songs.map { it.id }
                assertTrue(session.send(ConnectCommand.Add(songs, -1)))
                assertEquals(listOf(500, 500, 200), pages.map { it.tracks.size })
                assertEquals(listOf("now", "later") + ids, queue)
                queue.clear(); queue += listOf("now", "later"); pages.clear()
                assertTrue(session.send(ConnectCommand.Add(songs, 1)))
                assertEquals(3, pages.size)
                assertEquals(listOf("now") + ids + "later", queue)
                missing = ids.drop(1_000).toSet()
                assertTrue(session.send(ConnectCommand.Add(songs, -1)))
                assertNull(session.error.value)
                missing = ids.toSet()
                assertFalse(session.send(ConnectCommand.Add(songs, -1)))
                assertEquals("not_available", session.errorCode)
            }
        } finally { scope.cancel(); server.stop() }
    }

    @Test fun moreThanAPageStartsAnEmptyQueueInOrder() = runBlocking {
        val queue = CopyOnWriteArrayList<ConnectTrack>()
        // like the desktop host, which starts to play with whatever arrives first
        val host = object : ConnectHost {
            override fun status() = ConnectStatus().windowed(queue.toList())
            override fun execute(command: ConnectCommand) {
                val add = command as ConnectCommand.Add
                if (add.index < 0 || queue.isEmpty()) queue += add.tracks else queue.addAll(1, add.tracks)
            }
        }
        val server = EndpointServer("Desk", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "windows", connect = host)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val paired = RendererClient(server.start(port = 0)).use { it.pair("Phone", server.beginPairing().code) }
            ConnectSession(paired, scope).use { session ->
                withTimeout(15_000) { session.status.first { it != null } }
                val songs = List(1_200) { ConnectTrack("s$it", "Song $it") }
                assertTrue(session.send(ConnectCommand.Add(songs, 1)))
                assertEquals(songs, queue)
            }
        } finally { scope.cancel(); server.stop() }
    }

    @Test fun aLongListHoldsNothingUp() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val kitchen = Room("Kitchen")
        fun songs(name: String, count: Int) = List(count) { ConnectTrack("$name$it", "Song") }
        fun done() = kitchen.host.executed.map { command -> when (command) {
            is ConnectCommand.Add -> "${command.tracks.first().id} at ${command.index}"
            is ConnectCommand.Play -> "play ${command.tracks.first().id}"
            else -> command.toString()
        } }.also { kitchen.host.executed.clear() }
        try {
            ConnectSession(kitchen.paired, scope).use { session ->
                fun start(command: ConnectCommand) = async(start = CoroutineStart.UNDISPATCHED) { session.send(command) }
                withTimeout(15_000) { session.status.first { it != null } }
                // a pause comes between two pages, a new pick ends the rest and what waited behind it
                val waiting = listOf(start(ConnectCommand.Add(songs("a", 1_200), -1)), start(ConnectCommand.Add(songs("b", 600), -1)))
                assertTrue(session.send(ConnectCommand.Playing(false)))
                assertTrue(session.send(ConnectCommand.Play(songs("x", 3), 0, 0, true)))
                assertEquals(listOf(true, false), waiting.map { it.await() })
                assertEquals(null, session.error.value)
                assertEquals(listOf("a0 at -1", "Playing(value=false)", "a500 at -1", "play x0"), done())
                // two lists follow each other
                listOf(start(ConnectCommand.Add(songs("c", 600), -1)), start(ConnectCommand.Add(songs("d", 600), -1))).forEach { assertTrue(it.await()) }
                assertEquals(listOf("c0 at -1", "c500 at -1", "d0 at -1", "d500 at -1"), done())
                // what plays next stays next when somebody skips
                val next = start(ConnectCommand.Add(songs("e", 600), 1))
                assertTrue(session.send(ConnectCommand.Jump(1)))
                assertTrue(next.await())
                assertEquals(listOf("e500 at 1", "Jump(index=1)", "e0 at 2"), done())
                // the rest would start the music again after a stop
                val stopped = start(ConnectCommand.Add(songs("f", 600), -1))
                assertTrue(session.send(ConnectCommand.Stop))
                assertTrue(stopped.await())
                assertEquals(listOf("f0 at -1", "Stop"), done())
                // and a song picked while the device still looks for an album comes after the right one
                val album = start(ConnectCommand.Play(songs("g", 9), 4, 0, true))
                assertTrue(session.send(ConnectCommand.Add(songs("h", 1), 1)))
                assertTrue(album.await())
                assertEquals(listOf("play g0", "h0 at 5"), done())
            }
        } finally { scope.cancel(); kitchen.close() }
    }

    @Test fun playbackMovesStraightFromOneDeviceToTheNext() = runBlocking {
        val livingRoom = FakeHost()
        val kitchen = FakeHost()
        val other = newIdentity()
        val first = EndpointServer("Living room", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "windows", connect = livingRoom)
        val second = EndpointServer("Kitchen", { other }, emptyList(), {}, noAds, { "127.0.0.1" }, "windows", connect = kitchen)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val here = ConnectCommand.Play(listOf(ConnectTrack("mine", "Left on this device")), 0, 9_000, false)
        val playing = livingRoom.state.copy(index = 1, positionMs = 60_000, playing = true)
        try {
            val from = RendererClient(first.start(port = 0)).use { it.pair("Phone", first.beginPairing().code) }
            val to = RendererClient(second.start(port = 0)).use { it.pair("Phone", second.beginPairing().code) }
            suspend fun change(behaviour: Int, local: ConnectCommand.Play? = here): Boolean {
                livingRoom.state = playing; livingRoom.executed.clear(); kitchen.executed.clear()
                val old = ConnectSession(from, scope)
                withTimeout(15_000) { old.status.first { it != null } }
                return ConnectSession(to, scope).use { it.handOff(behaviour, local, old) }
            }
            assertTrue(change(ConnectSwitch.KEEP))
            assertTrue(change(ConnectSwitch.PAUSE))
            assertTrue(livingRoom.executed.isEmpty() && kitchen.executed.isEmpty())
            for (local in listOf(here, null)) {
                assertTrue(change(ConnectSwitch.MOVE, local))
                val moved = kitchen.executed.single() as ConnectCommand.Play
                assertEquals(playing.queue, moved.tracks)
                assertEquals(1, moved.index)
                assertTrue(moved.playing && moved.positionMs in 60_000..90_000)
                assertEquals(listOf<ConnectCommand>(ConnectCommand.Playing(false)), livingRoom.executed)
            }
            kitchen.playable = false
            assertFalse(change(ConnectSwitch.MOVE))
            assertTrue(livingRoom.executed.isEmpty())
            kitchen.playable = true
            kitchen.state = kitchen.state.copy(queue = emptyList(), index = 0)
            assertTrue(change(ConnectSwitch.PAUSE))
            assertEquals(listOf<ConnectCommand>(here), kitchen.executed)
            assertTrue(livingRoom.executed.isEmpty())
        } finally { scope.cancel(); first.stop(); second.stop() }
    }

    @Test fun movingOnFromADeviceThatNeverAnsweredTakesTheMusicFromWhereItStillPlays() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val here = ConnectCommand.Play(listOf(ConnectTrack("mine", "Left on this device")), 0, 9_000, false)
        val living = Room("Living room")
        val study = Room("Study")
        val off = PairedRenderer("off", "Bedroom", "https://127.0.0.1:1", "ab".repeat(32), "client", "t".repeat(43))
        try {
            living.host.state = living.host.state.copy(index = 1, positionMs = 60_000, playing = true)
            // the bedroom is picked first, but nobody answers there
            suspend fun throughTheBedroom(to: PairedRenderer): Boolean {
                val playing = ConnectSession(living.paired, scope)
                withTimeout(15_000) { playing.status.first { it != null } }
                val silent = ConnectSession(off, scope)
                scope.launch(start = CoroutineStart.UNDISPATCHED) { silent.handOff(ConnectSwitch.MOVE, here, playing) }
                return ConnectSession(to, scope).use { it.handOff(ConnectSwitch.MOVE, here, silent) }
            }
            // back where the music is, there is nothing to move
            assertTrue(throughTheBedroom(living.paired))
            assertTrue(living.host.executed.isEmpty())
            assertTrue(throughTheBedroom(study.paired))
            val moved = study.host.executed.single() as ConnectCommand.Play
            assertEquals(living.host.state.queue, moved.tracks)
            assertTrue(moved.playing && moved.positionMs in 60_000..90_000)
            assertEquals(listOf<ConnectCommand>(ConnectCommand.Playing(false)), living.host.executed)
        } finally { scope.cancel(); living.close(); study.close() }
    }

    @Test fun aDeviceLeftBeforeItAnsweredStaysQuiet() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val here = ConnectCommand.Play(listOf(ConnectTrack("mine", "Playing on this device")), 0, 9_000, true)
        val slow = Room("Bedroom")
        val study = Room("Study")
        try {
            listOf(slow, study).forEach { it.host.answers = CountDownLatch(1) }
            val left = ConnectSession(slow.paired, scope)
            scope.launch(start = CoroutineStart.UNDISPATCHED) { left.handOff(ConnectSwitch.MOVE, here) }
            delay(300)
            ConnectSession(study.paired, scope).use { picked ->
                val moving = async(start = CoroutineStart.UNDISPATCHED) { picked.handOff(ConnectSwitch.MOVE, here.copy(playing = false), left) }
                slow.host.answers.countDown()
                delay(1_000)
                study.host.answers.countDown()
                assertTrue(withTimeout(15_000) { moving.await() })
            }
            assertEquals("mine", (study.host.executed.single() as ConnectCommand.Play).tracks.single().id)
            assertTrue(slow.host.executed.isEmpty())
        } finally {
            listOf(slow, study).forEach { it.host.answers.countDown() }
            scope.cancel(); slow.close(); study.close()
        }
    }

    @Test fun aQueueStillOnItsWayMovesAlong() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val rooms = listOf(Room("Living room"), Room("Study"), Room("Kitchen"))
        val (living, study, kitchen) = rooms
        try {
            rooms.forEach { it.host.loadsMs = 700 }
            val album = ConnectCommand.Play(listOf(ConnectTrack("x", "New"), ConnectTrack("y", "Newer")), 1, 0, true)
            val first = ConnectSession(living.paired, scope)
            withTimeout(15_000) { first.status.first { it != null } }
            // the player that sends it is released with the switch
            scope.launch(start = CoroutineStart.UNDISPATCHED) { first.send(album) }.cancel()
            val second = ConnectSession(study.paired, scope)
            val passing = scope.launch(start = CoroutineStart.UNDISPATCHED) { second.handOff(ConnectSwitch.MOVE, null, first) }
            withTimeout(15_000) { second.status.first { it != null } }
            ConnectSession(kitchen.paired, scope).use { assertTrue(it.handOff(ConnectSwitch.MOVE, null, second)) }
            passing.join()
            rooms.forEach { assertEquals(album.tracks, (it.host.executed.first() as ConnectCommand.Play).tracks) }
            assertEquals(listOf(false, false, true), rooms.map { it.host.state.playing })
        } finally { scope.cancel(); rooms.forEach { it.close() } }
    }

    @Test fun anAlbumPickedWhileTheDeviceIsStillConnectingStays() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val here = ConnectCommand.Play(listOf(ConnectTrack("mine", "Left on this device")), 0, 9_000, false)
        val album = ConnectCommand.Play(listOf(ConnectTrack("x", "New"), ConnectTrack("y", "Newer")), 1, 0, true)
        val living = Room("Living room")
        val kitchen = Room("Kitchen")
        try {
            kitchen.host.loadsMs = 700
            for (behaviour in listOf(ConnectSwitch.PAUSE, ConnectSwitch.MOVE)) {
                kitchen.host.state = kitchen.host.state.copy(queue = emptyList(), index = 0)
                kitchen.host.executed.clear()
                kitchen.host.answers = CountDownLatch(1)
                val from = ConnectSession(living.paired, scope)
                withTimeout(15_000) { from.status.first { it != null } }
                ConnectSession(kitchen.paired, scope).use { session ->
                    val moving = async(start = CoroutineStart.UNDISPATCHED) { session.handOff(behaviour, here, from) }
                    val picked = async(start = CoroutineStart.UNDISPATCHED) { session.send(album) }
                    delay(300)
                    kitchen.host.answers.countDown()
                    assertTrue(withTimeout(15_000) { picked.await() && moving.await() })
                }
                assertEquals(listOf<ConnectCommand>(album), kitchen.host.executed)
            }
            // moved on, so it is quiet where the music was before
            assertEquals(listOf<ConnectCommand>(ConnectCommand.Playing(false)), living.host.executed)
        } finally { kitchen.host.answers.countDown(); scope.cancel(); living.close(); kitchen.close() }
    }

    @Test fun aLostDeviceDoesNotStartTheMusicHere() = runBlocking {
        val host = FakeHost()
        host.state = host.state.copy(playing = true)
        val server = EndpointServer("Desk", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "windows", connect = host)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val paired = RendererClient(server.start(port = 0)).use { it.pair("Phone", server.beginPairing().code) }
            ConnectSession(paired, scope, lostAfterMs = 1_500).use { session ->
                withTimeout(15_000) { session.connected.first { it } }
                assertTrue(session.resumesHere)
                server.stop()
                withTimeout(30_000) { session.lost.first { it } }
                assertTrue(session.status.value!!.playing)
                assertFalse(session.resumesHere)
            }
        } finally { scope.cancel(); server.stop() }
    }

    @Test fun sessionFollowsTheHostAndSerializesCommands() = runBlocking {
        val host = FakeHost()
        val server = EndpointServer("Desk", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "linux", connect = host)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val address = server.start(port = 0)
            val paired = RendererClient(address).use { it.pair("Phone", server.beginPairing().code) }
            val unreachable = paired.copy(address = "https://127.0.0.1:1", addresses = listOf(paired.address))
            ConnectSession(unreachable, scope).use { session ->
                assertEquals("Two", withTimeout(15_000) { session.status.first { it != null } }!!.queue[1].title)
                assertTrue(session.send(ConnectCommand.Playing(true)))
                assertTrue(session.send(ConnectCommand.Jump(1)))
                assertEquals(listOf(ConnectCommand.Playing(true), ConnectCommand.Jump(1)), host.executed)
                host.execute(ConnectCommand.Playing(false))
                assertFalse(withTimeout(5_000) { session.status.first { it?.playing == false } }!!.playing)
                assertTrue(session.connected.value)
                server.connect = null
                assertTrue(withTimeout(10_000) { session.lost.first { it } })
                assertEquals("Remote control is off on that device.", session.error.value)
            }
            server.connect = host
            ConnectSession(paired, scope, lostAfterMs = 1_500).use { session ->
                withTimeout(10_000) { session.connected.first { it } }
                server.stop()
                assertTrue(withTimeout(15_000) { session.lost.first { it } })
                assertFalse(session.connected.value)
                val frozen = session.positionMs()
                delay(300)
                assertEquals(frozen, session.positionMs())
            }
        } finally { scope.cancel(); server.stop() }
    }

    @Test fun handOffSendsTheQueueOnlyWhereItIsNeededAndSessionsRepeat() = runBlocking {
        val host = FakeHost()
        val server = EndpointServer("Phone", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "android", connect = host)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val play = ConnectCommand.Play(listOf(ConnectTrack("yt1", "Song")), 0, 5_000, true)
        try {
            val paired = RendererClient(server.start(port = 0)).use { it.pair("Tablet", server.beginPairing().code) }
            ConnectSession(paired, scope).use { session ->
                assertTrue(session.handOff(ConnectSwitch.PAUSE, play))
                assertTrue(session.handOff(ConnectSwitch.KEEP, play))
                assertTrue(session.handOff(ConnectSwitch.MOVE, null))
                assertTrue(host.executed.isEmpty())
                assertEquals("Phone", session.name)
            }
            host.state = host.state.copy(queue = emptyList())
            host.playable = false
            ConnectSession(paired, scope).use { session ->
                assertFalse(session.handOff(ConnectSwitch.PAUSE, play))
                assertEquals("not_available", session.errorCode)
                assertTrue(session.status.value!!.queue.isEmpty())
            }
            host.playable = true
            repeat(2) {
                host.state = host.state.copy(queue = emptyList(), index = 0)
                ConnectSession(paired, scope).use { session ->
                    assertTrue(session.handOff(ConnectSwitch.PAUSE, play))
                    assertEquals("yt1", session.status.value!!.current!!.id)
                    assertEquals(null, session.errorCode)
                }
            }
            ConnectSession(paired, scope).use { session -> assertTrue(session.handOff(ConnectSwitch.MOVE, play)) }
            assertEquals(3, host.executed.count { it == play })
            ConnectSession(paired.copy(address = "https://127.0.0.1:1", addresses = emptyList()), scope).use { session ->
                assertFalse(session.send(ConnectCommand.Playing(true)))
                assertEquals("renderer_unreachable", session.errorCode)
            }
        } finally { scope.cancel(); server.stop() }
    }

    @Test fun mergedIdsSurviveAndDisplayTextIsCleaned() {
        val merged = ConnectTrack("nav\u0001song-1", "Line\nbreak", "A\u0000B", "", 60, "nav\u0001album", "nav\u0001artist")
        val parsed = (ConnectJson.command(ConnectJson.encode(ConnectCommand.Play(listOf(merged), 0, 0, true))) as ConnectCommand.Play).tracks.single()
        assertEquals(merged.copy(title = "Linebreak", artist = "AB"), parsed)
        assertEquals(merged.id, ConnectJson.status(ConnectJson.encode(ConnectStatus(queue = listOf(merged)))).queue.single().id)
    }

    @Test fun playlistStartOnAnotherDeviceSelectsTheRowBeforeApplyingShuffle() = runBlocking {
        val host = FakeHost()
        val server = EndpointServer("Desk", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, "windows", connect = host)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val paired = RendererClient(server.start(port = 0)).use { it.pair("Phone", server.beginPairing().code) }
            ConnectSession(paired, scope).use { session ->
                val songs = (0..5).map { ConnectTrack("s$it", "Track $it").toSong() }
                session.playCollection(songs, 3, shuffle = true)
                val status = withTimeout(5_000) { session.status.first { it?.shuffle == true }!! }
                assertEquals("s3", status.current?.id)
                val play = host.executed.first() as ConnectCommand.Play
                assertEquals(songs.map { it.id }, play.tracks.map { it.id })
                assertEquals(listOf(play, ConnectCommand.Shuffle(true)), host.executed)
            }
        } finally { scope.cancel(); server.stop() }
    }

    @Test fun typedAddressesDefaultToTheConnectPort() {
        assertEquals("100.101.102.103" to CONNECT_PORT, ConnectPairing.hostAndPort(" 100.101.102.103 "))
        assertEquals("desk.tail.ts.net" to 9000, ConnectPairing.hostAndPort("https://desk.tail.ts.net:9000/"))
        assertEquals("fd7a::1" to 47801, ConnectPairing.hostAndPort("[fd7a::1]:47801"))
        listOf("", "bad host", "host:0", "user@host").forEach {
            assertThrows(RendererException::class.java) { ConnectPairing.hostAndPort(it) }
        }
    }

    @Test fun longQueuesAreWindowedAroundTheCurrentTrack() {
        val full = (0 until 1_000).map { ConnectTrack("$it", "T$it") }
        val status = ConnectStatus(index = 700).windowed(full)
        assertEquals(CONNECT_QUEUE_WINDOW, status.queue.size)
        assertEquals("700", status.current?.id)
        assertEquals(1_000, status.total)
    }
}
