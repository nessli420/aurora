package com.aurora.music.playback.network.endpoint

import com.aurora.music.data.DownloadManager
import com.aurora.music.data.HiddenSong
import com.aurora.music.data.HiddenSongs
import com.aurora.music.data.MusicRepository
import com.aurora.music.model.Song
import com.aurora.music.viewmodel.SongQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ConnectLongListTest {
    private class Host : ConnectHost {
        @Volatile private var state = ConnectStatus()
        @Volatile var shuffleTurnsOff = true
        @Volatile var queue = emptyList<ConnectTrack>()
        // what a merged library over there puts before the ids of a source
        @Volatile var source = ""
        val executed = java.util.concurrent.CopyOnWriteArrayList<ConnectCommand>()
        val ids get() = queue.map { it.id }
        // the desktop app takes a moment to show a queue it was sent
        @Volatile private var before: Pair<Long, ConnectStatus>? = null

        // says nothing until it is sent something
        @Volatile var silent: CountDownLatch? = null

        override fun status(): ConnectStatus {
            silent?.await(10, TimeUnit.SECONDS)
            return before?.takeIf { System.nanoTime() < it.first }?.second ?: state.windowed(queue).copy(shuffleTurnsOff = shuffleTurnsOff)
        }
        override fun execute(command: ConnectCommand) {
            silent?.countDown()
            when (command) {
                is ConnectCommand.Play -> {
                    before = System.nanoTime() + 300_000_000 to status()
                    queue = command.tracks.map { it.copy(id = source + it.id) }
                    state = state.copy(index = command.index, positionMs = command.positionMs, playing = true)
                }
                is ConnectCommand.Add -> {
                    if (command.tracks.all { it.title == MISSING }) throw RendererException("not_available", "Those songs aren't available on that device.", 409)
                    queue = queue + command.tracks.map { it.copy(id = source + it.id) }
                }
                is ConnectCommand.Shuffle -> state = state.copy(shuffle = command.value)
                else -> Unit
            }
            executed += command
        }
    }

    private val host = Host()
    private fun songs(range: IntRange, title: String = "Track") = range.map { ConnectTrack("s$it", title).toSong() }
    private fun ids(range: IntRange) = range.map { "s$it" }

    private suspend fun await(what: String, check: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000
        while (!check()) {
            check(System.nanoTime() < deadline) { "Timed out waiting for $what, the other device has ${host.queue.size} songs" }
            delay(20)
        }
    }

    private fun connected(platform: String = "windows", block: suspend (ConnectSession) -> Unit) = runBlocking {
        val held = HeldCertificate.Builder().ecdsa256().commonName("Aurora test").build()
        val identity = HandshakeCertificates.Builder().heldCertificate(held).build().sslContext() to EndpointTls.fingerprint(held.certificate)
        val noAds = object : EndpointAdvertiser {
            override fun start(name: String, id: String, port: Int, connect: Boolean) = Unit
            override fun stop() = Unit
        }
        val server = EndpointServer("Desk", { identity }, emptyList(), {}, noAds, { "127.0.0.1" }, platform, connect = host)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val paired = RendererClient(server.start(port = 0)).use { it.pair("Phone", server.beginPairing().code) }
            ConnectSession(paired, scope).use { block(it) }
        } finally { scope.cancel(); server.stop() }
    }

    @Test fun aListLongerThanOnePageArrivesWholeAndInOrder() = connected { session ->
        val pages = flowOf(songs(700..999), songs(1_000..1_049, MISSING), songs(1_050..1_199))
        session.playCollection(songs(0..699), 0, shuffle = false, rest = pages)
        val expected = ids(0..999) + ids(1_050..1_199)
        await("the whole list") { host.queue.size == expected.size }
        assertEquals("a page nobody has over there is left out", expected, host.ids)
        assertTrue(host.executed.none { it is ConnectCommand.Shuffle })
    }

    @Test fun aLibraryThatIsStillBeingReadFollowsWithoutItsHiddenSongs() = connected { session ->
        val dir = java.nio.file.Files.createTempDirectory("aurora-connect").toFile()
        try {
            val hidden = HiddenSongs(listOf(HiddenSong("s700", "Hidden", "")))
            val repository = MusicRepository({ null }, DownloadManager(dir, { it }, { null }), hiddenSongs = { hidden })
            val library = SongQueue(songs(0..99)) { songs(0..1_100) }
            session.playCollection(library.songs, 0, shuffle = false, rest = library.others(repository))
            await("the library") { host.queue.size == 1_100 }
            assertEquals(ids(0..1_100) - "s700", host.ids)
            assertNull(SongQueue(songs(0..1)).others(repository))
        } finally { dir.deleteRecursively() }
    }

    @Test fun aSongFromTheMiddleBringsSomeBeforeItAndItsSavedPlace() = connected { session ->
        session.playCollection(songs(0..999), 300, shuffle = false, positionMs = 61_000)
        await("the rest") { host.ids.lastOrNull() == "s999" }
        val play = host.executed.first() as ConnectCommand.Play
        assertEquals(500, play.tracks.size)
        assertEquals(100, play.index)
        assertFalse("this one and no other", play.anyStart)
        assertEquals(61_000, play.positionMs)
        assertEquals(ids(200..999), host.ids)
    }

    @Test fun aMergedLibraryOverThereGetsTheWholeListToo() = connected { session ->
        host.source = "s${"ab".repeat(32)}\u0001"
        session.playCollection(songs(0..999), 0, shuffle = false, rest = flowOf(songs(1_000..1_099)))
        await("the whole list") { host.queue.size == 1_100 }
    }

    @Test fun shuffleStartsAtOnceAndTakesInEverySong() = connected { session ->
        val late = CompletableDeferred<Unit>()
        session.status.first { it != null }
        session.playCollection(songs(0..999), 600, shuffle = true, rest = flow { late.await(); emit(songs(1_000..1_099)) })
        assertEquals("s600", withTimeout(15_000) { session.status.first { it?.shuffle == true }!! }.current?.id)
        assertEquals("before the other songs are there", ConnectCommand.Shuffle(true), host.executed[1])
        late.complete(Unit)
        await("the last mix") { host.executed.count { it is ConnectCommand.Shuffle } == 3 }
        assertEquals(listOf(ConnectCommand.Shuffle(false), ConnectCommand.Shuffle(true)), host.executed.takeLast(2))
        assertEquals(ids(0..1_099).toSet(), host.ids.toSet())
        assertEquals(1_100, host.queue.size)
    }

    @Test fun aDeviceThatCannotTurnShuffleOffMixesOnceEverySongIsThere() {
        host.shuffleTurnsOff = false
        connected { session ->
            session.status.first { it != null }
            session.playCollection(songs(0..999), 600, shuffle = true, rest = flowOf(songs(1_000..1_099)))
            await("the mix") { host.executed.any { it is ConnectCommand.Shuffle } }
            assertEquals(1_100, host.queue.size)
            delay(300)
            assertEquals(listOf(ConnectCommand.Shuffle(true)), host.executed.filterIsInstance<ConnectCommand.Shuffle>())
        }
    }

    @Test fun aPhoneThatIsNotUpdatedYetMixesFromTheFirstSongOn() {
        host.shuffleTurnsOff = false
        connected("android") { session ->
            session.playCollection(songs(0..999), null, shuffle = true, rest = flow { awaitCancellation() })
            await("the mix") { host.executed.any { it is ConnectCommand.Shuffle } }
            assertEquals(ConnectCommand.Shuffle(true), host.executed[1])
            assertTrue((host.executed[0] as ConnectCommand.Play).anyStart)
        }
    }

    @Test fun shuffleTappedBeforeADeviceHasSaidWhatItIsStartsAtOnceToo() {
        host.silent = CountDownLatch(1)
        connected { session ->
            session.playCollection(songs(0..999), 600, shuffle = true, rest = flow { awaitCancellation() })
            await("the mix") { host.executed.any { it is ConnectCommand.Shuffle } }
            assertEquals(ConnectCommand.Shuffle(true), host.executed[1])
        }
    }

    @Test fun itsOwnCopyOfAFileCountsAsOneOfTheList() = connected { session ->
        // over there each file has another id, and only the names say which it is
        host.source = "file-"
        val named = songs(0..1_199).map { it.copy(title = it.id, artist = "Artist") }
        session.playCollection(named, 0, shuffle = false)
        await("the whole list") { host.queue.size == 1_200 }
    }

    @Test fun aQueueStartedMeanwhileTakesNoneOfThem() = connected { session ->
        session.status.first { it != null }
        val gate = CompletableDeferred<Unit>()
        fun pages(first: List<Song>, second: List<Song>) = flow { emit(first); gate.await(); emit(second) }
        session.playCollection(songs(0..99), 0, shuffle = true, rest = pages(songs(100..199), songs(200..299)))
        await("the first page") { host.queue.size == 200 }
        // picked over there
        host.execute(ConnectCommand.Play(songs(5_000..5_001).map(ConnectTrack::of), 0, 0, true))
        withTimeout(15_000) { session.status.first { it?.current?.id == "s5000" } }
        gate.complete(Unit)
        delay(500)
        assertEquals(ids(5_000..5_001), host.ids)
        assertEquals("only the first list was mixed", 1, host.executed.count { it is ConnectCommand.Shuffle })
    }

    @Test fun anotherPickHereEndsTheOneBefore() = connected { session ->
        val gate = CompletableDeferred<Unit>()
        session.playCollection(songs(0..99), 0, shuffle = false, rest = flow { emit(songs(100..199)); gate.await(); emit(songs(200..299)) })
        await("the first page") { host.queue.size == 200 }
        // the same songs again, so only the pick tells them apart
        session.playCollection(songs(0..9), 0, shuffle = false)
        await("the second pick") { host.queue.size == 10 }
        gate.complete(Unit)
        delay(500)
        assertEquals(ids(0..9), host.ids)
    }

    @Test fun aQueueThatWasOnlyPlayedElsewhereIsFoundHereAgain() {
        fun tracks(range: IntRange) = range.map { ConnectTrack("s$it", "Track") }
        val here = ids(0..999)
        // handed over from song 300 on, with a hundred before it, and by now at song 420
        val there = ConnectStatus(index = 220).windowed(tracks(200..699))
        assertEquals(420, there.indexIn(here))
        assertEquals("a short queue", 7, ConnectStatus(index = 7).windowed(tracks(0..99)).indexIn(ids(0..99)))
        assertEquals("cleared behind the song", null, ConnectStatus(index = 220).windowed(tracks(200..420)).indexIn(here))
        assertEquals("shuffled", null, ConnectStatus(index = 220).windowed(tracks(200..699).reversed()).indexIn(here))
        assertEquals("another queue", null, ConnectStatus().windowed(tracks(5_000..5_499)).indexIn(here))
        assertEquals("nothing there", null, ConnectStatus().indexIn(emptyList()))
    }

    private companion object { const val MISSING = "missing" }
}
