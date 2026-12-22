package com.aurora.music.data

import com.aurora.music.data.remote.JellyfinClient
import com.aurora.music.data.remote.PlexClient
import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.data.remote.SubsonicClient
import com.aurora.music.data.remote.testClientInfo
import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Songs of a server that were put in one of Aurora's own playlists some time ago. */
class SavedServerSongsTest {
    @get:Rule val temp = TemporaryFolder()

    private var bitrate = 0
    private val navidrome = Session("https://music.example", "alice", "salt", "token")
    private val jelly = Session("https://jelly.example", "Alice", "", "key", ServerType.JELLYFIN, userId = "user-1", clientToken = "device")
    private val plex = Session("http://plex.example:32400", "Den", "", "first", ServerType.PLEX, userId = "machine", clientToken = "device")

    private fun backend(session: Session): MediaBackend = when (session.type) {
        ServerType.JELLYFIN -> JellyfinBackend(JellyfinClient(session, testClientInfo), { bitrate }, { it })
        ServerType.PLEX -> PlexBackend(PlexClient(session, testClientInfo), { bitrate }, { it })
        else -> SubsonicBackend(SubsonicClient(session), { bitrate }, { it })
    }

    private fun song(source: MediaBackend, id: String, kbps: Int = 900) =
        Song(id, "Song $id", "Artist", "Album", source.coverArtUrl("7"), 200, albumId = "7", artistId = "8", bitrateKbps = kbps,
            streamUrl = source.streamUrl(id, bitrate, bitrate == 0 || kbps <= bitrate))

    @Test fun theirQualityFollowsTheSettingOfToday() {
        for (session in listOf(navidrome, jelly)) {
            val source = backend(session)
            bitrate = 0
            val original = song(source, "1")
            val small = song(source, "2", kbps = 96)
            bitrate = 128
            val limited = source.refreshed(original)
            assertEquals(source.streamUrl("1", 128, false), limited.streamUrl)
            assertFalse(limited.streamUrl == original.streamUrl)
            assertEquals("a song under the limit stays the original", source.streamUrl("2", 128, true), source.refreshed(small).streamUrl)
            bitrate = 0
            assertEquals(original, source.refreshed(limited))
        }
    }

    @Test fun aPlexOriginalKeepsItsAddressUntilTheServerListsTheSong() {
        val source = backend(plex)
        val saved = Song("1", "Song", "Artist", "Album", "", 200, bitrateKbps = 900,
            streamUrl = PlexClient(plex, testClientInfo).mediaUrl("/library/parts/12/1699/file.flac"))
        assertEquals(saved, source.refreshed(saved))
        bitrate = 128
        assertEquals(source.streamUrl("1", 128, false), source.refreshed(saved).streamUrl)
        // a playlist from a damaged backup still opens
        assertEquals("../1", source.refreshed(saved.copy(id = "../1")).id)
    }

    // plex converts without a length, so nobody could skip around in a long one
    @Test fun aSavedAudiobookOnPlexStaysTheOriginal() {
        bitrate = 128
        val chapter = Song("1", "Chapter", "Author", "Book", "", 12 * 60, bitrateKbps = 900, genre = "Audiobook",
            streamUrl = PlexClient(plex, testClientInfo).mediaUrl("/library/parts/12/1699/file.flac"))
        for (saved in listOf(chapter, chapter.copy(genre = "", durationSec = 45 * 60)))
            assertEquals(saved, backend(plex).refreshed(saved.toSavedTrack().toSong()).copy(accentArgb = saved.accentArgb))
    }

    @Test fun stationsAndFilesKeepTheirAddress() {
        bitrate = 128
        for (session in listOf(navidrome, jelly, plex)) for (link in listOf("https://radio.example/live?t=1", "file:///music/1.flac", "aurora-yt://1", "")) {
            val song = Song("1", "Song", "Artist", "Album", "", 200, streamUrl = link)
            assertEquals(song, backend(session).refreshed(song))
        }
    }

    @Test fun songsOfAnotherServerAndTypedStationsKeepTheirAddress() {
        for (session in listOf(navidrome, jelly)) {
            val source = backend(session)
            bitrate = 0
            val other = song(backend(session.copy(server = "https://other.example")), "1")
            val typed = song(source, "1").copy(id = "radio:custom:1", streamUrl = ServerLinks.withLogin(source.streamUrl("1", 0, true), listOf(session)))
            bitrate = 128
            assertEquals(other, source.refreshed(other))
            assertEquals(typed, source.refreshed(typed))
        }
    }

    @Test fun playlistsOnTheDeviceAndSavedMixesUseIt() = runBlocking {
        val source = backend(navidrome)
        val store = LocalStore(temp.root)
        val merged = MergedBackend(listOf(LocalBackend(NoDeviceFiles, store, Session.local()), source), navidrome)
        val lent = song(source, "1").inNamespace(navidrome)
        val id = store.createPlaylist("Mine")
        store.addTracks(id, listOf(lent.id), listOf(lent.toSavedTrack()))
        store.setOrigin(id, ORIGIN_MIX)

        bitrate = 128
        val today = source.streamUrl("1", 128, false)
        val shown = "${mergeNamespace(Session.local())}$MERGE_NAMESPACE_SEP$id"
        val tracks = merged.detail("playlist", shown)!!.tracks
        assertEquals(listOf(lent.id to today), tracks.map { it.id to it.streamUrl })
        assertEquals(tracks, merged.collectionTracks("playlist", shown))
        val alone = MusicRepository({ source }, DownloadManager(temp.newFolder(), { "file://$it" }, { null }), ownPlaylists = store)
        assertEquals(listOf("1" to today), alone.detail("playlist", id)!!.tracks.map { it.id to it.streamUrl })
    }

    @Test fun aNewPlexTokenKeepsTheSongsInTheListenersPlaylists() {
        val renewed = plex.copy(token = "second")
        val store = LocalStore(temp.root)
        val old = listOf("1", "2").map { song(backend(plex.copy()), it).copy(streamUrl = PlexClient(plex, testClientInfo).mediaUrl("/library/parts/$it/1/file.flac")).inNamespace(plex) }
        val again = song(backend(renewed), "2").copy(streamUrl = PlexClient(renewed, testClientInfo).mediaUrl("/library/parts/2/1/file.flac")).inNamespace(renewed)
        val other = song(backend(navidrome), "3").inNamespace(navidrome)
        val id = store.createPlaylist("Mine")
        store.addTracks(id, (listOf(old[0], other, old[1]).map { it.id } + "file-1" + again.id), (old + other + again).map { it.toSavedTrack() })
        val before = store.playlists()

        // both sign-ins are still there, or nobody is signed in to that server
        store.adoptSongs(listOf(plex, renewed))
        store.adoptSongs(listOf(navidrome, renewed.copy(server = "http://other.example:32400")))
        assertEquals(before, store.playlists())

        store.adoptSongs(listOf(renewed))
        val playlist = store.playlist(id)!!
        val namespace = mergeNamespace(renewed) + MERGE_NAMESPACE_SEP
        assertEquals("a song that was added again is there once", listOf(namespace + "1", other.id, namespace + "2", "file-1"), playlist.trackIds)
        assertEquals(listOf(namespace + "1", namespace + "2", other.id), playlist.foreign!!.map { it.id })
        val moved = playlist.foreign.first()
        assertEquals(namespace + "7" to namespace + "8", moved.albumId to moved.artistId)
        assertEquals(PlaybackSourceIdentity.fromSession(renewed, "7"), moved.playbackSource)
        assertTrue("X-Plex-Token=second" in ServerLinks.withLogin(moved.streamUrl!!, listOf(renewed)))
        assertEquals("songs of a server that is gone stay as they are", other.toSavedTrack(), playlist.foreign.last())
        store.removeTracks(id, listOf(namespace + "2"))
        assertEquals(listOf(namespace + "1", other.id, "file-1"), store.playlist(id)!!.trackIds)
    }
}
