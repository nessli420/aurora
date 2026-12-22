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
import com.aurora.music.model.Song
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy

/** A queue from a device whose library is put together in another way. */
class ConnectSongsTest {
    @get:Rule val folder = TemporaryFolder()

    private class Server(val name: String, vararg val held: Pair<String, String>, address: String = name) : MediaBackend by (Proxy.newProxyInstance(
        MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ -> throw UnsupportedOperationException(method.name) } as MediaBackend) {
        override val session = Session("https://$address.invalid", name, "salt", "token", ServerType.SUBSONIC, "user-$name")
        override val supportsOfflineBrowsing = false
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun libraryView(view: String) = this
        override fun distinct(results: SearchResults) = results
        override fun playbackSourceIdentity(song: Song) = PlaybackSourceIdentity.fromSession(session, "")
        override suspend fun songFor(id: String): Song? {
            asked += id
            return held.firstOrNull { it.first == id }?.let { (_, title) -> Song(id, title, "Artist", "", "", 200, streamUrl = "https://$name.invalid/$id") }
        }
    }

    private val home = Server("home", "1" to "One", "2" to "Two", "3" to "Three")
    private val other = Server("other", "1" to "Another", "2" to "Different")
    private fun merged(vararg sources: Server) = MergedBackend(sources.toList(), sources[0].session)
    private fun repository(source: MediaBackend) = MusicRepository({ source }, DownloadManager(folder.newFolder(), { it }, { null }))
    private fun at(server: Server, id: String) = "${mergeNamespace(server.session)}\u0001$id"
    private fun track(id: String, title: String) = ConnectTrack(id, title, "Artist", durationSec = 200)
    private val tracks = listOf("1" to "One", "9" to "Nine", "2" to "Two", "1" to "One")
    private fun play(on: MediaBackend, tracks: List<ConnectTrack>, index: Int) = runBlocking {
        repository(on).resolveConnectTracks(tracks, index).let { found -> found.songs.map { it.id to it.title } to found.start }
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

    @Test fun librariesArrangedTheSameWayAskOnlyOnce() {
        assertEquals(listOf("1" to "One", "2" to "Two", "1" to "One") to 1, play(home, tracks.map { (id, title) -> track(id, title) }, 2))
        // what a list calls a song doesn't matter there
        assertEquals(listOf("2" to "Two") to 0, play(home, listOf(track("2", "2. two.mp3")), 0))
        assertEquals(listOf("1", "2", "2", "9"), home.asked.sorted())
        assertEquals(listOf(at(home, "1") to "One") to 0, play(merged(other, home), listOf(track(at(home, "1"), "one")), 0))
        assertEquals(0, other.asked.size)
    }
}
