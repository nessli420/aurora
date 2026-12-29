package com.aurora.music.data.copying

import com.aurora.music.data.DetailData
import com.aurora.music.data.JellyfinBackend
import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.StandIn
import com.aurora.music.data.SubsonicBackend
import com.aurora.music.data.TrackChoices
import com.aurora.music.data.inNamespace
import com.aurora.music.data.mergeNamespace
import com.aurora.music.data.remote.JellyfinClient
import com.aurora.music.data.remote.SubsonicClient
import com.aurora.music.data.remote.testClientInfo
import com.aurora.music.data.toSavedTrack
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A copied playlist holds files and server songs the other device can't get at; those play a match from elsewhere. */
class CopiedSongsElsewhereTest {
    private val devices = ArrayList<CopyDevice>()
    private fun device(name: String, files: List<Song>) = CopyDevice(name, files).also { devices += it }
    @After fun close() = devices.forEach { it.close() }

    private val jelly = Session("https://jelly.example", "Alice", "", "key", ServerType.JELLYFIN, userId = "user-1", clientToken = "device")
    private val navidrome = Session("https://music.example", "alice", "salt", "token")
    private val jellyfin: MediaBackend = JellyfinBackend(JellyfinClient(jelly, testClientInfo), { 0 }, { it })
    private val lent = Song("7", "On the server", "Singer", "Record", jellyfin.coverArtUrl("7"), 180, albumId = "70", artistId = "71", suffix = "flac",
        bitrateKbps = 900, streamUrl = jellyfin.streamUrl("7", 0, true), playbackSource = jellyfin.playbackSourceIdentity(Song("7", "", "", "", "", 0)), mbid = "recording").inNamespace(jelly)

    private val shared = song("p1", "Both have it")
    private val alone = song("p2", "Only on the phone", seconds = 215)
    private val list get() = devices[1].local.playlists().single()

    private fun phone() = device("phone", listOf(shared, alone)).also { phone ->
        val id = phone.local.createPlaylist("Mine")
        phone.local.addTracks(id, listOf("p1", "p2", lent.id), listOf(lent.toSavedTrack()))
        runBlocking { phone.library().detail("playlist", id) }
    }
    private fun computer() = device("computer", listOf(song("c1", "Both have it")))

    private fun MediaBackend.open(id: String): DetailData = runBlocking { detail("playlist", if (session.type == ServerType.LOCAL) id else
        "${mergeNamespace(Session.local())}$MERGE_NAMESPACE_SEP$id")!! }

    @Test fun nothingIsSkippedAndTheMatchIsLookedForByName() = runBlocking {
        val phone = phone()
        val computer = computer()
        computer.take(phone)
        val shown = computer.library().open(list.id)
        assertEquals(listOf("Both have it", "Only on the phone", "On the server"), shown.tracks.map { it.title })
        assertEquals(3, shown.info.songCount)
        assertEquals(3, computer.library().allPlaylists().single().songCount)
        assertFalse(StandIn.isOne(shown.tracks[0]))
        val (file, server) = shown.tracks.drop(1)
        assertTrue(file.streamUrl, file.streamUrl.endsWith("?q=Only+on+the+phone+Band&dur=215"))
        assertTrue(server.streamUrl, server.streamUrl.endsWith("?q=On+the+server+Singer&dur=180"))
        for (song in listOf(file, server)) {
            assertNotNull("another match can be picked", TrackChoices.matchKey(song.streamUrl))
            assertEquals(song.streamUrl.removePrefix("aurora-yt://").substringBefore('?'), java.net.URI(song.streamUrl).host)
            assertNull(song.playbackSource?.providerLabel)
        }
        assertEquals("nobody here can open that cover", "", server.artworkUrl)
        assertEquals("", server.suffix)
        assertEquals("it is still the same recording", lent.mbid, server.mbid)

        // the playlist still holds the songs themselves, so the phone gets nothing back
        assertEquals(lent.id, list.trackIds!!.last())
        assertEquals("Jellyfin", list.foreign!!.single().playbackSource!!.providerLabel!!.substringBefore(" · "))
        val before = phone.local.playlists()
        phone.take(computer)
        assertEquals(before.map { it.trackIds to it.foreign }, phone.local.playlists().map { it.trackIds to it.foreign })
    }

    @Test fun theSongItselfPlaysOnceItIsThere() = runBlocking {
        val computer = computer()
        computer.take(phone())
        computer.library = computer.library + song("c2", "Only on the phone", seconds = 215)
        // signed in to that server, whether or not this library is merged with it
        val shown = computer.library(accounts = listOf(jelly.copy(username = "Bob", userId = "user-2", token = "other"))).open(list.id).tracks
        assertEquals(listOf("c1", "c2", lent.id), shown.map { it.id })
        assertTrue(shown.none(StandIn::isOne))
        assertTrue(shown.last().streamUrl.startsWith("https://jelly.example/"))
        val merged = computer.library(listOf(jellyfin)).open(list.id).tracks
        assertEquals(lent.id to lent.streamUrl, merged.last().let { it.id to it.streamUrl })
    }

    @Test fun aMergedLibraryKeepsThemToo() = runBlocking {
        val computer = computer()
        computer.take(phone())
        val merged = computer.library(listOf(SubsonicBackend(SubsonicClient(navidrome), { 0 }, { it })))
        val shown = merged.open(list.id).tracks
        assertEquals(listOf("Both have it", "Only on the phone", "On the server"), shown.map { it.title })
        assertEquals(listOf(false, true, true), shown.map(StandIn::isOne))
        assertFalse("there is no account to like it on", merged.signedIn(lent.id))

        // put in another playlist and taken out of this one like any other song
        val other = merged.createMixedPlaylist("Other", shown.drop(1))!!
        assertEquals(shown.drop(1).map { it.title to it.streamUrl }, merged.detail("playlist", other)!!.tracks.map { it.title to it.streamUrl })
        assertTrue(merged.addSongsToPlaylist(other, listOf(shown.first())))
        assertTrue(merged.playlistAccepts(other, lent.id))
        val here = "${mergeNamespace(Session.local())}$MERGE_NAMESPACE_SEP${computer.local.playlists().first { it.title == "Mine" }.id}"
        assertTrue(merged.removeFromPlaylist(here, shown.drop(1).map { it.id }))
        assertEquals(listOf("Both have it"), merged.detail("playlist", here)!!.tracks.map { it.title })

        val signedIn = computer.library(listOf(jellyfin)).detail("playlist", other)!!.tracks
        assertEquals("the account came later", lent.streamUrl, signedIn.single { it.id == lent.id }.streamUrl)
        assertEquals(lent.streamUrl, computer.library(listOf(jellyfin)).refreshed(shown.last()).streamUrl)
    }

    @Test fun aCopyInYourOwnLibraryGoesFirst() = runBlocking {
        val computer = device("computer", listOf(song("c9", "On the server", "Singer", seconds = 181).copy(streamUrl = "file:///music/9.flac")))
        computer.take(phone())
        val merged = computer.library(listOf(SubsonicBackend(SubsonicClient(navidrome.copy(server = "http://127.0.0.1:1")), { 0 }, { it })))
        val song = merged.open(list.id).tracks.single { it.id == lent.id }
        assertEquals(listOf("file:///music/9.flac"), merged.playbackCandidates(song).map { it.streamUrl })
    }

    @Test fun booksAndNamelessFilesHaveNoMatch() = runBlocking {
        val computer = computer()
        val books = Session("https://books.example", "Alice", "", "key", ServerType.AUDIOBOOKSHELF)
        val chapter = lent.copy(id = "a", title = "Chapter 1", spokenPart = SpokenPart("a"))
        val copied = chapter.copy(id = "b", spokenPart = null, playbackSource = com.aurora.music.data.PlaybackSourceIdentity.fromSession(books, ""))
        val songs = listOf(chapter, copied, lent.copy(id = "c", title = " ")).map { it.inNamespace(books) }
        val id = computer.local.createPlaylist("Books")
        computer.local.addTracks(id, songs.map { it.id }, songs.map { it.toSavedTrack() })
        assertEquals(emptyList<Song>(), computer.library().open(id).tracks)
    }
}
