package com.aurora.music.playback.network.endpoint

import com.aurora.music.data.DownloadManager
import com.aurora.music.data.DownloadedSong
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MergedBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlaybackSourceIdentity
import com.aurora.music.data.SearchResults
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.mergeNamespace
import com.aurora.music.data.stripMergeNamespace
import com.aurora.music.model.Song
import com.google.gson.Gson
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy
import kotlin.coroutines.EmptyCoroutineContext

/** A queue from a device whose library is put together in another way. */
class ConnectSongsTest {
    @get:Rule val folder = TemporaryFolder()

    private class Server(val name: String, vararg val held: Pair<String, String>, address: String = name, val waits: Long = 0) : MediaBackend by (Proxy.newProxyInstance(
        MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ -> throw UnsupportedOperationException(method.name) } as MediaBackend) {
        override val session = if (name == PHONE) Session.local() else Session("https://$address.invalid", name, "salt", "token", ServerType.SUBSONIC, "user-$name")
        override val supportsOfflineBrowsing = name == PHONE
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun libraryView(view: String) = this
        override fun distinct(results: SearchResults) = results
        override fun playbackSourceIdentity(song: Song) = PlaybackSourceIdentity.fromSession(session, "")
        override suspend fun songFor(id: String): Song? {
            asked += id
            delay(waits)
            return held.firstOrNull { it.first == id }?.let { (_, title) -> Song(id, title, "Artist", "", "", 200, streamUrl = "https://$name.invalid/$id") }
        }
        override suspend fun matchingSongs(song: Song) = held.filter { it.second == song.title }.mapNotNull { songFor(it.first) }
    }

    private val home = Server("home", "1" to "One", "2" to "Two", "3" to "Three")
    private val other = Server("other", "1" to "Another", "2" to "Different")
    private fun merged(vararg sources: Server) = MergedBackend(sources.toList(), sources[0].session)
    private fun repository(source: MediaBackend) = MusicRepository({ source }, DownloadManager(folder.newFolder(), { it }, { null }))
    private fun at(server: Server, id: String) = "${mergeNamespace(server.session)}\u0001$id"
    private fun track(id: String, title: String) = ConnectTrack(id, title, "Artist", durationSec = 200)
    private val tracks = listOf("1" to "One", "9" to "Nine", "2" to "Two", "1" to "One")
    private fun numbered(songs: IntRange) = songs.map { "$it" to "Song $it" }.toTypedArray()
    private fun play(on: MediaBackend, tracks: List<ConnectTrack>, index: Int, anyStart: Boolean = false) = runBlocking {
        repository(on).resolveConnectTracks(tracks, index, anyStart).let { found -> found.songs.map { it.id to it.title } to found.start }
    }

    @Test fun aSingleLibraryPlaysInAMergedOneThatHasItsServer() {
        val expected = listOf("1" to "One", "2" to "Two", "1" to "One").map { (id, title) -> at(home, id) to title }
        // the server that comes first has other songs under these ids
        assertEquals(expected to 1, play(merged(other, home), tracks.map { (id, title) -> track(id, title) }, 2))
        assertEquals("the one that was picked, not the same song before it", expected to 2, play(merged(home, other), tracks.map { (id, title) -> track(id, title) }, 3))
    }

    @Test fun aMergedLibraryPlaysInASingleOne() {
        val both = tracks.map { (id, title) -> track(at(home, id), title) } + track(at(other, "1"), "Another")
        assertEquals(listOf("1" to "One", "2" to "Two", "1" to "One") to 0, play(home, both, 0))
        assertNull("only the other server has it", play(home, both, 4).second)
        // the same server under the address it has outside
        val away = Server("home", *home.held, address = "home-away")
        assertEquals(listOf("1" to "One") to 0, play(away, both.take(1), 0))
        assertEquals(listOf(at(away, "1") to "One") to 0, play(merged(other, away), both.take(1), 0))
    }

    @Test fun aListNobodyPickedASongOfStartsWithTheNextOneThatIsHere() {
        val list = listOf("8" to "Eight", "1" to "One", "9" to "Nine", "2" to "Two", "7" to "Seven").map { (id, title) -> track(id, title) }
        val here = listOf("1" to "One", "2" to "Two")
        assertEquals("picked, but not here", here to null, play(home, list, 2))
        assertEquals(here to 0, play(home, list, 0, anyStart = true))
        assertEquals(here to 1, play(home, list, 2, anyStart = true))
        assertEquals(here to 1, play(home, list, 3, anyStart = true))
        assertEquals("nothing behind it, so from the top", here to 0, play(home, list, 4, anyStart = true))
        assertEquals(emptyList<Any>() to null, play(home, list.take(1), 0, anyStart = true))
    }

    @Test fun aListThatIsOnlyPartlyHereIsStillFound() {
        val held = (30..59).map { "$it" to "Song $it" }
        val later = Server("later", *held.toTypedArray())
        val all = (0..59).map { track("$it", "Song $it") }
        assertEquals(held.map { (id, title) -> at(later, id) to title }, play(merged(other, later), all, 0).first)
    }

    @Test fun withoutTheServersEveryDownloadCounts() {
        val away = Server("away")
        val dir = folder.newFolder()
        val saved = listOf(at(away, "1") to "One", at(home, "2") to "Two", "3" to "Three")
        File(dir, "index.json").writeText(Gson().toJson(saved.mapIndexed { i, (id, title) ->
            DownloadedSong(id, title, "Artist", "", "", "", 200, File(dir, "$i.audio").apply { writeText("x") }.path, "")
        }))
        val repository = MusicRepository({ home }, DownloadManager(dir, { it }, { null }), offlineProvider = { true })
        fun found(vararg tracks: ConnectTrack) = runBlocking { repository.resolveConnectTracks(tracks.toList(), 0).songs.map { it.id } }
        // one of a server that has no part in this library, the others from before and after the sources were merged
        assertEquals(saved.map { it.first }, found(track(at(away, "1"), "1. one.mp3"), track("2", "Two"), track(at(home, "3"), "Three")))
        assertEquals("another song under the same id", emptyList<String>(), found(track(at(other, "1"), "Another")))
    }

    @Test fun aDownloadOfAnotherServerWithTheSameNumberIsNotTheSong() {
        val dir = folder.newFolder()
        // saved from the other one before both were merged
        File(dir, "index.json").writeText(Gson().toJson(listOf("1" to "Another", at(home, "1") to "One", "2" to "Different").mapIndexed { i, (id, title) ->
            DownloadedSong(id, title, "Artist", "", "", "", 200, File(dir, "$i.audio").apply { writeText("x") }.path, "")
        }))
        val repository = MusicRepository({ merged(home, other) }, DownloadManager(dir, { it }, { null }), offlineProvider = { true })
        fun found(vararg tracks: ConnectTrack) = runBlocking { repository.resolveConnectTracks(tracks.toList(), 0).songs.map { it.id } }
        assertEquals(listOf(at(home, "1")), found(track("1", "One"), track("2", "Two")))
    }

    @Test fun aServerThatDoesNotAnswerCostsOnlyItsOwnSongs() = runTest {
        val dead = Server("dead", waits = 15_000)
        val later = Server("later", *numbered(1..60))
        suspend fun found(vararg sources: Server, tracks: List<ConnectTrack>) =
            MusicRepository({ merged(*sources) }, DownloadManager(folder.newFolder(), { it }, { null }), mapping = EmptyCoroutineContext)
                .resolveConnectTracks(tracks).songs.map { stripMergeNamespace(it.id) }
        val all = numbered(1..60).map { (id, title) -> track(id, title) }
        // these name no source, so each is tried
        assertEquals(all.map { it.id }, found(dead, later, tracks = all))
        assertTrue("it plays while that one still waits", testScheduler.currentTime < 10_000)
        val before = testScheduler.currentTime
        dead.asked.clear()
        val named = (1..250).map { track(at(dead, "$it"), "Gone $it") } + all.map { it.copy(id = at(later, it.id)) }
        assertEquals(all.map { it.id }, found(dead, later, tracks = named))
        assertEquals("it isn't asked for the others", 8, dead.asked.size)
        assertEquals(15_000, testScheduler.currentTime - before)
        // but one that only takes long still has them
        assertEquals(all.map { it.id }, found(home, Server("slow", *numbered(1..60), waits = 7_000), tracks = all))
    }

    @Test fun aFileOfAnotherDeviceIsNeverTakenForOneOfThisDevice() {
        val here = Server(PHONE, "7" to "Seven", "9" to "Nine")
        val expected = listOf("9" to "Nine", "7" to "Seven") to 0
        val there = listOf("7" to "Nine", "8" to "Seven", "9" to "Ten")
        assertEquals("the same files under other numbers", expected, play(here, there.map { (id, title) -> track(id, title) }, 0))
        val merged = there.map { (id, title) -> track(at(here, id), title) }
        assertEquals(expected, play(here, merged, 0))
        assertEquals(expected.first.map { (id, title) -> at(here, id) to title } to 0, play(merged(other, here), merged, 0))
    }

    @Test fun anotherServerThatCountsItsSongsAlikeHasNoneOfThem() {
        val elsewhere = listOf("1" to "Uno", "2" to "Dos", "3" to "Three").map { (id, title) -> track(id, title) }
        assertEquals(listOf("3" to "Three") to null, play(home, elsewhere, 0))
    }

    @Test fun librariesArrangedTheSameWayAskOnlyOnce() {
        assertEquals(listOf("1" to "One", "2" to "Two", "1" to "One") to 1, play(home, tracks.map { (id, title) -> track(id, title) }, 2))
        // what a list calls a song doesn't matter there
        assertEquals(listOf("2" to "Two") to 0, play(home, listOf(track("2", "2. two.mp3")), 0))
        assertEquals(listOf("1", "2", "2", "9"), home.asked.sorted())
        assertEquals(listOf(at(home, "1") to "One") to 0, play(merged(other, home), listOf(track(at(home, "1"), "one")), 0))
        assertEquals(0, other.asked.size)
    }

    private companion object { const val PHONE = "phone" }
}
