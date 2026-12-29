package com.aurora.music.data

import com.aurora.music.data.remote.JellyfinClient
import com.aurora.music.data.remote.SubsonicClient
import com.aurora.music.data.remote.testClientInfo
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

// servers also send tracks and releases, which look the same but can't be rated
class MusicBrainzIdsTest {
    private val recording = "5d9e8ed0-9b1a-4b0f-9b6b-0c7a0a1c2f11"
    private val track = "1f3c2f0e-6d0b-3c55-8a56-2a6b1f0f7a22"
    private val release = "76df3287-6cda-33eb-8e9a-044b5e15ffdd"
    private val group = "b1392450-e666-3926-a536-22c65f834433"

    private fun serve(type: ServerType, answer: (HttpUrl) -> String, block: suspend (MediaBackend, List<HttpUrl>) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            val seen = CopyOnWriteArrayList<HttpUrl>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    seen += request.requestUrl!!
                    return MockResponse().setHeader("Content-Type", "application/json").setBody(answer(request.requestUrl!!))
                }
            }
            val session = Session(server.url("/").toString().trimEnd('/'), "listener", "salt", "token", type, "user-id")
            block(if (type == ServerType.JELLYFIN) JellyfinBackend(JellyfinClient(session, testClientInfo), { 0 }, { it })
                else SubsonicBackend(SubsonicClient(session), { 0 }, { it }), seen)
        }
    }

    // navidrome 0.58, whose songs carry the recording and whose albums the release; the second song has no tags
    private val navidromeAlbum = """{"id":"al1","name":"Dummy","artist":"Portishead","artistId":"ar1","coverArt":"al-al1","songCount":2,"duration":552,"year":1994,
        "played":"2026-11-02T18:20:11Z","musicBrainzId":"$release","releaseTypes":["Album"],"displayArtist":"Portishead","song":[
        {"id":"s1","parent":"al1","isDir":false,"title":"Mysterons","album":"Dummy","artist":"Portishead","track":1,"year":1994,"size":31457280,"contentType":"audio/flac","suffix":"flac",
         "duration":306,"bitRate":820,"path":"Portishead/Dummy/01-01 - Mysterons.flac","albumId":"al1","artistId":"ar1","type":"music","mediaType":"song","musicBrainzId":"$recording","isrc":["GBBRL9400011"]},
        {"id":"s2","parent":"al1","isDir":false,"title":"Sour Times","album":"Dummy","artist":"Portishead","track":2,"duration":246,"albumId":"al1","type":"music","mediaType":"song","musicBrainzId":""}]}"""

    @Test fun anOpenSubsonicSongHasItsRecordingAndAnAlbumOnlyARelease() = serve(ServerType.SUBSONIC, { url ->
        val body = if ("getAlbumList2" in url.encodedPath) """"albumList2":{"album":[$navidromeAlbum]}""" else """"album":$navidromeAlbum"""
        """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","serverVersion":"0.58.0","openSubsonic":true,$body}}"""
    }) { source, _ ->
        val songs = source.detail("album", "al1")!!.tracks
        assertEquals(listOf(recording, ""), songs.map { it.mbid })
        assertEquals(recording, songs.first().ratingSubject().mbid)
        val listed = source.allAlbums().single()
        assertEquals("" to release, listed.ratingSubject().run { mbid to partId })
        assertEquals("" to release, source.detail("album", "al1")!!.info.run { mbid to releaseMbid })
    }

    @Test fun aServerWithoutOpenSubsonicStillLists() = serve(ServerType.SUBSONIC, {
        """{"subsonic-response":{"status":"ok","version":"1.15.0","album":{"id":"1","name":"Dummy","song":[{"id":"s1","title":"Mysterons","duration":306}]}}}"""
    }) { source, _ -> source.detail("album", "1")!!.let { assertEquals(listOf("", "", ""), listOf(it.tracks.single().mbid, it.info.mbid, it.info.releaseMbid)) } }

    private fun jellyfinSong(id: String, ids: String) = """{"Name":"Mysterons","ServerId":"f1","Id":"$id","RunTimeTicks":3060000000,"ProductionYear":1994,"IndexNumber":1,"ParentIndexNumber":1,
        "ProviderIds":{$ids},"IsFolder":false,"Type":"Audio","Artists":["Portishead"],"Album":"Dummy","AlbumId":"al1","AlbumArtist":"Portishead","MediaType":"Audio"}"""

    @Test fun aJellyfinSongHasItsRecordingAndNeverTheTrack() = serve(ServerType.JELLYFIN, { url ->
        val shared = """"MusicBrainzAlbum":"$release","MusicBrainzReleaseGroup":"$group","MusicBrainzTrack":"$track""""
        // 10.10 and older know the track alone
        if (url.encodedPath.endsWith("/al1")) """{"Name":"Dummy","Id":"al1","Type":"MusicAlbum","ProviderIds":{"MusicBrainzAlbum":"$release","MusicBrainzReleaseGroup":"$group"}}"""
        else """{"Items":[${jellyfinSong("new", """$shared,"MusicBrainzRecording":"$recording"""")},${jellyfinSong("old", shared)},${jellyfinSong("untagged", "")}]}"""
    }) { source, _ ->
        val page = source.detail("album", "al1")!!
        assertEquals(listOf(recording, "", ""), page.tracks.map { it.ratingSubject().mbid })
        assertEquals(group to release, page.info.run { mbid to releaseMbid })
    }

    @Test fun aJellyfinAlbumHasItsReleaseGroupAndNeverTheRelease() = serve(ServerType.JELLYFIN, {
        """{"Items":[{"Name":"Dummy","Id":"al1","Type":"MusicAlbum","AlbumArtist":"Portishead","ProviderIds":{"MusicBrainzAlbum":"$release","MusicBrainzReleaseGroup":"$group"}},
            {"Name":"Third","Id":"al2","Type":"MusicAlbum","AlbumArtist":"Portishead","ProviderIds":{"MusicBrainzAlbum":"$release"}}]}"""
    }) { source, _ ->
        assertEquals(listOf(group to release, "" to release), source.search("portishead").albums.map { it.ratingSubject().run { mbid to partId } })
    }

    @Test fun jellyfinListsOfTheWholeLibraryStayAsSmallAsTheyWere() = serve(ServerType.JELLYFIN, { """{"Items":[],"TotalRecordCount":0}""" }) { source, seen ->
        fun asked() = seen.count { "ProviderIds" in it.queryParameter("Fields").orEmpty() }
        source.librarySongs(500); source.songsPage(0, 500); source.allSongs(); source.starredSongs(); source.allAlbums()
        assertEquals(5 to 0, seen.size to asked())
        source.collectionTracks("album", "al1")
        assertEquals(1, asked())
    }
}
