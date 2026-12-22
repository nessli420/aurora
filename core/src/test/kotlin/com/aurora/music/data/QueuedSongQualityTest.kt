package com.aurora.music.data

import com.aurora.music.data.remote.JellyfinClient
import com.aurora.music.data.remote.PlexClient
import com.aurora.music.data.remote.PlexMedia
import com.aurora.music.data.remote.PlexMetadata
import com.aurora.music.data.remote.PlexPart
import com.aurora.music.data.remote.SubsonicClient
import com.aurora.music.data.remote.testClientInfo
import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Songs that were listed, queued or saved while another streaming quality applied. */
class QueuedSongQualityTest {
    @get:Rule val folder = TemporaryFolder()

    private var limit = 0
    private val navidrome = Session("https://music.example", "alice", "salt", "token")
    private val jelly = Session("https://jelly.example/", "Alice", "", "key", ServerType.JELLYFIN, userId = "user-1", clientToken = "device")
    private val plex = Session("http://plex.example:32400", "Den", "", "token", ServerType.PLEX, userId = "machine", clientToken = "device")

    private fun backend(session: Session): MediaBackend = when (session.type) {
        ServerType.JELLYFIN -> JellyfinBackend(JellyfinClient(session, testClientInfo), { limit }, { it })
        ServerType.PLEX -> PlexBackend(PlexClient(session, testClientInfo).apply {
            remember(PlexMetadata(ratingKey = "1", duration = 200_000, media = listOf(PlexMedia(parts = listOf(PlexPart(key = "/library/parts/7/file.flac"))))))
        }, { limit }, { it })
        else -> SubsonicBackend(SubsonicClient(session), { limit }, { it })
    }

    private fun song(source: MediaBackend, id: String = "1", kbps: Int = 900, seconds: Int = 200) =
        Song(id, "Song $id", "Artist", "Album", "", seconds, bitrateKbps = kbps, streamUrl = source.streamUrl(id, limit, limit == 0 || kbps <= limit))
            .let { it.copy(playbackSource = source.playbackSourceIdentity(it)) }

    private fun repository(source: MediaBackend, offline: Boolean = false, kept: (Song) -> Boolean = { false }) =
        MusicRepository({ source }, DownloadManager(folder.newFolder(), { "file://$it" }, { null }), { offline }, keptWhole = kept)

    @Test fun theLimitForMobileDataReachesSongsQueuedOnWifi() {
        for ((session, limited) in listOf(navidrome to "maxBitRate=96", jelly to "MaxStreamingBitrate=96000", plex to "musicBitrate=96")) {
            val source = backend(session)
            val library = repository(source)
            limit = 0
            val original = song(source)
            assertEquals(original, library.refreshed(original))
            limit = 96
            val converted = library.refreshed(original)
            assertTrue(converted.streamUrl, limited in converted.streamUrl)
            assertEquals(original.copy(streamUrl = converted.streamUrl), converted)
            assertEquals(converted, library.refreshed(converted))
            limit = 0
            assertEquals("back on wi-fi", original, library.refreshed(converted))
        }
    }

    @Test fun aSongUnderTheLimitIsNotConverted() {
        limit = 0
        for ((session, original) in listOf(navidrome to "format=raw", jelly to "static=true", plex to "/library/parts/7/")) {
            val source = backend(session)
            val small = song(source, kbps = 64)
            limit = 96
            val streamed = repository(source).refreshed(small).streamUrl
            assertTrue(streamed, original in streamed)
            limit = 0
        }
    }

    // plex converts without a length, so a long recording could not be searched any more
    @Test fun aLongRecordingOnPlexStaysAnOriginal() {
        val source = backend(plex)
        val book = song(source, seconds = 3 * 3600)
        limit = 96
        assertEquals(book, repository(backend(plex)).refreshed(book))
    }

    @Test fun anythingElseKeepsItsAddress() {
        limit = 96
        val source = backend(navidrome)
        val library = repository(source)
        for (address in listOf("https://music.example/radio/live.mp3", "https://other.example/rest/stream.view?id=1", "file:///music/1.flac",
            "content://media/1", "aurora-yt://1", "aurora-cache://abc", "")) {
            val other = Song("1", "Song", "Artist", "Album", "", 200, streamUrl = address)
            assertEquals(other, library.refreshed(other))
        }
        limit = 0
        val theirs = song(backend(navidrome.copy(username = "bob")))
        limit = 96
        assertEquals("a queue of another account", theirs, library.refreshed(theirs))
    }

    @Test fun aMergedLibraryAsksTheServerTheSongIsFrom() {
        val merged = MergedBackend(listOf(backend(navidrome), backend(jelly)), navidrome)
        limit = 0
        val queued = listOf(song(backend(navidrome)).inNamespace(navidrome), song(backend(jelly)).inNamespace(jelly))
        limit = 96
        val streamed = queued.map(repository(merged)::refreshed)
        assertEquals(queued.map { it.id }, streamed.map { it.id })
        assertTrue("maxBitRate=96" in streamed[0].streamUrl && "id=1&" in streamed[0].streamUrl)
        assertTrue("MaxStreamingBitrate=96000" in streamed[1].streamUrl && "/Audio/1/" in streamed[1].streamUrl)
        // the servers were taken apart while the queue plays on
        assertEquals(queued[0], repository(backend(navidrome)).refreshed(queued[0]))
        assertEquals(queued[1], repository(MergedBackend(listOf(backend(navidrome)), navidrome)).refreshed(queued[1]))
    }

    @Test fun aSongThatIsCompleteInTheCacheIsNotFetchedAgainInALowerQuality() {
        val source = backend(navidrome)
        val kept = { song: Song -> song.playbackSource?.providerId == source.playbackSourceIdentity(song.copy(playbackSource = null))?.providerId }
        val library = repository(source, kept = kept)
        limit = 0
        val original = song(source)
        limit = 96
        val small = song(source)
        assertEquals(original, library.refreshed(original))
        assertEquals(small, library.refreshed(small))
        limit = 0
        assertEquals("a better one is worth it on wi-fi", original, library.refreshed(small))
        assertEquals("without a connection there is no better one", small, repository(source, offline = true, kept).refreshed(small))
    }
}
