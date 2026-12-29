package com.aurora.music.data

import com.aurora.music.data.remote.JellyfinClient
import com.aurora.music.data.remote.RatingLookup
import com.aurora.music.data.remote.SubsonicClient
import com.aurora.music.data.remote.testClientInfo
import com.aurora.music.model.Song
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

// servers also send tracks and releases, which look the same but can't be rated
class MusicBrainzIdsTest {
    @get:Rule val folder = TemporaryFolder()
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
                    val body = answer(request.requestUrl!!)
                    if (body == SILENT) return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                    return MockResponse().setHeader("Content-Type", "application/json").setBody(body)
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
        assertEquals(listOf(recording to track, "" to track, "" to ""), page.tracks.map { it.ratingSubject().run { mbid to partId } })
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

    private fun repository(source: MediaBackend, offline: Boolean = false) =
        MusicRepository({ source }, DownloadManager(folder.newFolder(), { "file://$it" }, { null }), offlineProvider = { offline })

    // the list leaves the ids out, the song on its own has them
    private fun aJellyfinLibrary(alone: String, block: suspend (MediaBackend, List<HttpUrl>) -> Unit) =
        serve(ServerType.JELLYFIN, { if (it.encodedPath.endsWith("/s1")) alone else """{"Items":[${jellyfinSong("s1", "")}]}""" }, block)

    @Test fun aSongOfTheJellyfinLibraryGetsItsIdsOnceItIsLookedUp() {
        for ((ids, expected) in listOf(""""MusicBrainzTrack":"$track","MusicBrainzRecording":"$recording"""" to (recording to track), """"MusicBrainzTrack":"$track"""" to ("" to track), "" to ("" to "")))
            aJellyfinLibrary(jellyfinSong("s1", ids)) { source, seen ->
                for (library in listOf(source, MergedBackend(listOf(source), source.session))) {
                    val repository = repository(library)
                    val song = repository.librarySongs(10).single()
                    val listed = seen.size
                    val subject = song.ratingSubject()
                    val told = repository.withServerIds(subject)
                    assertEquals(expected, told.mbid to told.partId)
                    assertEquals(subject, told.copy(mbid = "", partId = ""))
                    assertEquals(listOf("/Users/user-id/Items/s1"), seen.drop(listed).map { it.encodedPath })
                    assertEquals(subject, repository(library, offline = true).withServerIds(subject))
                }
            }
    }

    @Test fun anotherSongUnderTheSameIdTellsNothing() = aJellyfinLibrary(jellyfinSong("s1", """"MusicBrainzRecording":"$recording"""")) { source, seen ->
        val subject = repository(source).librarySongs(10).single().ratingSubject()
        for (other in listOf(subject.copy(title = "Sour Times"), subject.copy(artist = "Somebody"), subject.copy(itemId = "")))
            assertEquals(other, repository(source).withServerIds(other))
        val asked = seen.size
        for (known in listOf(subject.copy(kind = RatingKind.ALBUM), subject.copy(mbid = recording), subject.copy(partId = track)))
            assertEquals(known, repository(source).withServerIds(known))
        assertEquals(asked, seen.size)
    }

    @Test fun aServerThatDoesNotAnswerHoldsTheLookupUpForSecondsOnly() = aJellyfinLibrary(SILENT) { source, _ ->
        val subject = repository(source).librarySongs(10).single().ratingSubject()
        val started = System.nanoTime()
        assertEquals(subject, repository(source).withServerIds(subject))
        assertTrue((System.nanoTime() - started) / 1_000_000 in 1_000..6_000)
    }

    @Test fun aServerWhoseListsHaveTheIdsIsNotAskedAgain() = serve(ServerType.SUBSONIC, {
        """{"subsonic-response":{"status":"ok","version":"1.16.1","album":$navidromeAlbum}}"""
    }) { source, seen ->
        val untagged = source.detail("album", "al1")!!.tracks.last().ratingSubject()
        assertEquals(untagged, repository(source).withServerIds(untagged))
        assertEquals(1, seen.size)
    }

    private object Nobody : MusicBrainzLogin {
        override val name = MutableStateFlow<String?>(null)
        override val refused = MutableStateFlow(false)
        override suspend fun signIn(clientId: String, clientSecret: String, open: (String) -> Unit) = error("not here")
        override suspend fun signOut() = Unit
        override suspend fun token(): String? = null
        override suspend fun tokenRefused(token: String) = Unit
    }

    // from the server's answer to the match on disk, with [groups] as musicbrainz lists them
    private suspend fun rating(source: MediaBackend, groups: () -> String, block: suspend (RatingCenter) -> Unit) = MockWebServer().use { brainz ->
        brainz.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = if (request.requestUrl!!.encodedPath.endsWith("/release-group")) MockResponse().setBody("""{"release-groups":[${groups()}]}""") else MockResponse().setResponseCode(404)
        }
        val matcher = RatingMatcher(RatingLookup(server = brainz.url("/"), waitsMs = emptyList(), beforeRequest = {}))
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            block(RatingCenter(folder.newFolder(), scope, Nobody, emptyFlow(), matcher::find, matcher::search, serverIds = { repository(source).withServerIds(it) }))
        } finally {
            scope.cancel()
        }
    }

    private fun group(id: String, release: String, title: String = "Weezer", artist: String = "Weezer") =
        """{"id":"$id","title":"$title","primary-type":"Album","artist-credit":[{"name":"$artist"}],"releases":[{"id":"$release","title":"$title","status":"Official"}]}"""

    @Test fun twoAlbumsOfOneNameOnOneServerNeverShareTheirStars() {
        val releases = listOf(release, release.replace("76df", "18fa"))
        fun album(i: Int) = """{"id":"al$i","name":"Weezer","artist":"Weezer","musicBrainzId":"${releases[i]}","song":[{"id":"s$i","title":"Song $i","album":"Weezer","artist":"Weezer","albumId":"al$i"}]}"""
        serve(ServerType.SUBSONIC, { url ->
            """{"subsonic-response":{"status":"ok","version":"1.16.1",${if ("getAlbumList2" in url.encodedPath) """"albumList2":{"album":[${album(0)},${album(1)}]}""" else """"album":${album(url.queryParameter("id")!!.last().digitToInt())}"""}}}"""
        }) { source, _ ->
            rating(source, { releases.indices.joinToString(",") { group("group $it", releases[it]) } }) { ratings ->
                val songs = listOf("al0", "al1").map { source.detail("album", it)!!.tracks.single().albumSubject()!! }
                val pages = source.allAlbums().map { it.ratingSubject() }
                val options = (ratings.find(songs[0]) as RatingMatch.Unclear).options
                ratings.choose(songs[0], options.first { it.mbid == "group 0" })
                assertEquals(listOf("group 0", null), pages.map { ratings.known(it)?.mbid })
                assertTrue(ratings.find(songs[1]) is RatingMatch.Unclear)
                assertEquals("group 1", (ratings.find(pages[1]) as RatingMatch.Found).target.mbid)
                assertEquals(listOf("group 0", "group 1"), songs.map { ratings.known(it)?.mbid })
            }
        }
    }

    @Test fun anItemIsTheSameForEveryAccountOnItsServer() {
        val accounts = listOf("https://one" to "anna", "https://one" to "ben", "https://two" to "anna").map { (server, name) -> Session(server, name, "salt", "token") }
        val sources = accounts.map { SubsonicBackend(SubsonicClient(it), { 0 }, { it }) }
        fun of(library: MediaBackend) = EverySource({ library }, { accounts }, { null }, { null })
        val merged = of(MergedBackend(sources, accounts[0]))
        val (anna, ben, elsewhere) = accounts.map { account -> { id: String -> "${mergeNamespace(account)}$MERGE_NAMESPACE_SEP$id" } }
        assertEquals(merged.serverOf(anna("1")), merged.serverOf(ben("2")))
        assertEquals("a library of one source leaves its name out", merged.serverOf(anna("1")), of(sources[0]).serverOf("1"))
        assertTrue(merged.serverOf(anna("1")) != merged.serverOf(elsewhere("1")))
        assertEquals("no server has these", List(2) { null }, listOf(merged.serverOf("1"), of(sources[0]).serverOf("cached:1")))
        val device = LocalBackend(NoDeviceFiles, LocalStore(folder.newFolder()), Session.local())
        assertEquals("a file is one in and out of the library", List(2) { ON_DEVICE }, listOf(of(device).serverOf("1"), merged.serverOf("${mergeNamespace(device.session)}${MERGE_NAMESPACE_SEP}1")))

        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val ratings = RatingCenter(folder.newFolder(), scope, Nobody, emptyFlow(), { RatingMatch.Missing }, { _, _ -> null }, serverOf = merged::serverOf)
            val album = RatingSubject(RatingKind.ALBUM, "Weezer", "Weezer")
            ratings.choose(album.copy(itemId = anna("1")), RatingTarget(RatingKind.ALBUM, "blue", "Weezer", "Weezer"))
            assertEquals(listOf("blue", null, "blue"), listOf(ben("1"), ben("2"), elsewhere("2")).map { ratings.known(album.copy(itemId = it))?.mbid })
        } finally {
            scope.cancel()
        }
    }

    // the lists made from downloads name an album by a hash
    @Test fun aDownloadedAlbumHasItsStarsInListsWithoutAConnection() = runBlocking {
        val session = Session("https://one", "anna", "salt", "token")
        val source = SubsonicBackend(SubsonicClient(session), { 0 }, { it })
        val dir = folder.newFolder()
        val audio = File(dir, "s1.audio").apply { writeText("audio") }
        val song = Song("s1", "Mysterons", "Portishead", "Dummy", "", 306, streamUrl = "https://one/s1", albumId = "42")
        File(dir, "index.json").writeText(Gson().toJson(listOf(DownloadedSong("s1", song.title, song.artist, song.album, "42", "ar1", 306, audio.path, "", serverId = session.server, playbackSource = source.playbackSourceIdentity(song)))))
        for (library in listOf(source, MergedBackend(listOf(source), session))) {
            val repository = MusicRepository({ library }, DownloadManager(dir, { "file://$it" }, { null }), offlineProvider = { true })
            val row = repository.allAlbums().single().ratingSubject()
            val page = row.copy(itemId = repository.detail("album", row.itemId)!!.tracks.single().albumId, partId = release)
            assertEquals("42", page.itemId)
            val scope = CoroutineScope(Dispatchers.Default)
            try {
                val ratings = RatingCenter(folder.newFolder(), scope, Nobody, emptyFlow(), { RatingMatch.Unreachable }, { _, _ -> null }, serverOf = EverySource({ library }, { emptyList() }, { null }, { null })::serverOf)
                fun target(mbid: String) = RatingTarget(RatingKind.ALBUM, mbid, "Dummy", "Portishead")
                for ((where, pick) in listOf(page to "found", row to "corrected in the list", row to "once more", page to "on the page")) {
                    ratings.choose(where, target(pick))
                    assertEquals(List(2) { pick }, listOf(row, page).map { (ratings.find(it) as? RatingMatch.Found)?.target?.mbid })
                }
            } finally {
                scope.cancel()
            }
        }
    }

    // lists have no ids there, the page has them, and before 10.11 its songs only have their track
    @Test fun whatWasPickedInAJellyfinListIsKnownOnThePage() {
        val ids = """"ProviderIds":{"MusicBrainzAlbum":"$release","MusicBrainzReleaseGroup":"$group"}"""
        fun album(ids: String) = """{"Name":"Dummy","Id":"al1","Type":"MusicAlbum","AlbumArtist":"Portishead"$ids}"""
        serve(ServerType.JELLYFIN, { url ->
            when {
                url.encodedPath.endsWith("/al1") -> album(",$ids")
                url.queryParameter("ParentId") == "al1" -> """{"Items":[${jellyfinSong("s1", """"MusicBrainzTrack":"$track"""")}]}"""
                url.encodedPath.endsWith("/s1") -> jellyfinSong("s1", """"MusicBrainzTrack":"$track"""")
                else -> """{"Items":[${if (url.queryParameter("IncludeItemTypes") == "Audio") jellyfinSong("s1", "") else album("")}]}"""
            }
        }) { source, _ ->
            val page = source.detail("album", "al1")!!
            val song = page.tracks.single()
            val album = source.allAlbums().single().copy(mbid = page.info.mbid, releaseMbid = page.info.releaseMbid)
            for (listed in listOf(source.allAlbums().single().ratingSubject(), source.librarySongs(10).single().albumSubject()!!)) rating(source, { group("live", "live release", "Dummy", "Portishead") }) { ratings ->
                val live = (ratings.find(listed) as RatingMatch.Found).target
                val onPage = album.ratingSubject().copy(itemId = song.albumId)
                assertEquals("its release group is another one", listOf("live", null), listOf(live, ratings.known(onPage)).map { it?.mbid })
                ratings.choose(listed, live)
                assertEquals("live", ratings.known(onPage)?.mbid)
            }
            rating(source, { "" }) { ratings ->
                val listed = source.librarySongs(10).single().ratingSubject()
                assertEquals(RatingMatch.Missing, ratings.find(listed))
                ratings.choose(listed, RatingTarget(RatingKind.SONG, "picked", "Mysterons", "Portishead"))
                assertEquals("" to track, song.run { mbid to trackMbid })
                assertEquals("picked", ratings.known(song.ratingSubject())?.mbid)
            }
        }
    }

    private companion object { const val SILENT = "silent" }
}
