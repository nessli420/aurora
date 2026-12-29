package com.aurora.music.data

import com.aurora.music.data.remote.*
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class YouTubeMusicBackendTest {
    private val session = Session("https://music.youtube.com", "Listener", "", "opaque-reference", ServerType.YOUTUBE_MUSIC, "@listener")
    private fun parsed(value: String) = JsonParser.parseString(value).asJsonObject
    private fun track(id: String = "abcdefghijk") = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Track"}]}}}],"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"simpleText":"3:24"}}}]}}"""

    @Test fun downloadedSongsPlayTheirFileWhereverTheyAreListed() = runBlocking {
        val downloaded = "file:///music/Track.m4a"
        val shelf = """{"musicCarouselShelfRenderer":{"header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Quick picks"}]}}},"contents":[${track()}]}}"""
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { endpoint, body ->
            when {
                endpoint == "search" -> parsed("""{"musicShelfRenderer":{"contents":[${track()}]}}""")
                body.string("browseId") == "FEmusic_home" -> parsed("""{"sectionListRenderer":{"contents":[$shelf]}}""")
                else -> parsed("""{"musicPlaylistShelfRenderer":{"contents":[${track()}]}}""")
            }
        }, localize = { if (it.id == "abcdefghijk") it.copy(streamUrl = downloaded) else it })

        assertEquals(downloaded, backend.search("Track").songs.single().streamUrl)
        assertEquals(downloaded, backend.detail("playlist", "PLtest")!!.tracks.single().streamUrl)
        val home = backend.home().sections.flatMap { it.items }.filterIsInstance<HomeFeedItem.Track>()
        assertEquals(listOf(downloaded), home.map { it.song.streamUrl })
    }

    @Test fun aSongMetElsewhereNeedsNoRequestAndPlaysAreKeptFromTheLists() = runBlocking {
        val requests = mutableListOf<String>()
        val counted = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"bbbbbbbbbbb"},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Kelp"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"1.2K plays"}]}}}]}}"""
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { endpoint, _ -> requests += endpoint; parsed("""{"musicShelfRenderer":{"contents":[${track()},$counted]}}""") })
        val met = com.aurora.music.model.Song("ccccccccccc", "Moraine", "Glacier", "Firn", "", 200)
        backend.meet(met)
        assertEquals(met, backend.songFor(met.id))
        assertEquals(emptyList<String>(), requests)
        backend.search("Kelp")
        assertEquals(listOf(1_200L, null), listOf("bbbbbbbbbbb", "abcdefghijk").map(backend::plays))
    }

    @Test fun removalUsesEveryPlaylistOccurrenceAcrossPagesAndIgnoresSuggestions() = runBlocking {
        fun entry(key: String) = track().replace("\"videoId\":", "\"playlistSetVideoId\":\"$key\",\"videoId\":")
        val mutations = mutableListOf<JsonObject>()
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { endpoint, body ->
            when {
                endpoint == "browse/edit_playlist" -> { mutations += body; parsed("{}") }
                body.has("continuation") -> parsed("""{"continuationContents":{"musicPlaylistShelfContinuation":{"contents":[${entry("second")}]}}}""")
                else -> parsed("""{"musicPlaylistShelfRenderer":{"contents":[${entry("first")}],"continuations":[{"nextContinuationData":{"continuation":"next"}}]},"suggestions":[${entry("suggested")}] }""")
            }
        })
        assertTrue(backend.removeFromPlaylist("PLtest", listOf("abcdefghijk")))
        val request = mutations.single()
        assertEquals("PLtest", request.string("playlistId"))
        val actions = request.getAsJsonArray("actions").map { it.asJsonObject }
        assertEquals(listOf("first", "second"), actions.map { it.string("setVideoId") })
        assertTrue(actions.all { it.string("action") == "ACTION_REMOVE_VIDEO" && it.string("removedVideoId") == "abcdefghijk" })
    }

    @Test fun incompletePlaylistCannotPartiallyRemoveTracks() = runBlocking {
        var mutations = 0
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { endpoint, body ->
            if (endpoint == "browse/edit_playlist") mutations++
            if (body.has("continuation")) throw IOException("Disconnected")
            val entry = track().replace("\"videoId\":", "\"playlistSetVideoId\":\"first\",\"videoId\":")
            parsed("""{"musicPlaylistShelfRenderer":{"contents":[$entry],"continuations":[{"nextContinuationData":{"continuation":"next"}}]}}""")
        })
        try { backend.removeFromPlaylist("PLtest", listOf("abcdefghijk")); fail("Partial removal accepted") } catch (_: IOException) { }
        assertEquals(0, mutations)
    }

    @Test fun publicSearchFixtureKeepsAlbumsSeparateFromPlayButtonsAndParsesNestedSongs() {
        val root = javaClass.getResourceAsStream("/youtube-music/search.json")!!.bufferedReader().use { parsed(it.readText()) }
        val result = YouTubeMusicParser.results(root)
        assertTrue(result.songs.isNotEmpty())
        assertTrue(result.albums.isNotEmpty())
        assertTrue(result.playlists.isNotEmpty())
        assertTrue(result.songs.all { it.streamUrl == "aurora-yt://video/${it.id}" && it.durationSec > 0 })
        assertTrue(result.songs.none { it.id.startsWith("MPRE") })
    }

    @Test fun songsUnderAnArtistsCardAreTheirs() {
        fun row(id: String, title: String, vararg about: String) = """{"musicResponsiveListItemRenderer": {"playlistItemData": {"videoId": "$id"}, "flexColumns": [${
            (listOf(title) + about).joinToString { """{"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [${it.split(" • ").joinToString(""", {"text": " • "}, """) { t -> """{"text": "$t"}""" }}]}}}""" }}]}}"""
        fun card(title: String, browseId: String, rows: String) = """{"musicCardShelfRenderer": {"title": {"runs": [{"text": "$title", "navigationEndpoint": {"browseEndpoint": {"browseId": "$browseId"}}}]}, "contents": [$rows]}}"""
        val songs = YouTubeMusicParser.results(parsed(card("Wren Holloway", "UCwren", row("aaaaaaaaaaa", "Slow Burn", "Song • 3:08", "1M plays") + "," + row("bbbbbbbbbbb", "Ember (Live)", "Harbour Radio • 4.3M views • 9:30")))).songs
        assertEquals(listOf("Wren Holloway", "Harbour Radio"), songs.map { it.artist })
        assertEquals("UCwren", songs.first().artistId)
        assertEquals("", YouTubeMusicParser.results(parsed(card("Slow Burn", "MPREslow", row("aaaaaaaaaaa", "Slow Burn", "Lied • 3:08")))).songs.single().artist)
        val (kelp, plays) = YouTubeMusicParser.counted(parsed(row("ccccccccccc", "Kelp", "Tidewrack • Shore Leave • 4:02", "1.2K plays"))).single()
        assertEquals(listOf("Kelp", "Tidewrack", 242, 1_200L), listOf(kelp.title, kelp.artist, kelp.durationSec, plays))
        assertEquals(listOf(14L, 469_000_000L, 1L, null), listOf("14 plays", "469M plays", "1 play", "Be the Cowboy").map(YouTubeMusicParser::plays))
        val nobody = YouTubeMusicParser.results(parsed("""{"playlistPanelVideoRenderer": {"videoId": "fffffffffff", "title": {"simpleText": "Silt"}, "longBylineText": {"runs": [{"text": "Fen"}, {"text": " • "}, {"text": "Peat"}, {"text": " • "}, {"text": "2026"}]}}}"""))
        assertEquals("Fen", nobody.songs.single().artist)
        fun near(id: String, name: String, about: String) = """{"musicTwoRowItemRenderer": {"title": {"runs": [{"text": "$name"}]}, "subtitle": {"runs": [{"text": "$about"}]}, "navigationEndpoint": {"browseEndpoint": {"browseId": "$id"}}}}"""
        val shelf = { name: String, rows: String -> """{"musicCarouselShelfRenderer": {"header": {"musicCarouselShelfBasicHeaderRenderer": {"title": {"runs": [{"text": "$name"}]}}}, "contents": [$rows]}}""" }
        val versions = YouTubeMusicParser.versions(parsed("""{"contents": [${shelf("You might also like", row("eeeeeeeeeee", "Another", "Else", "3M plays", "Elsewhere"))},
            ${shelf("Other performances", row("ddddddddddd", "Moraine", "Glacier", "980 plays", "Firn"))}]}"""))
        assertEquals(listOf("ddddddddddd" to 980L), versions.map { it.first.id to it.second })
        val page = YouTubeMusicParser.artistPage(parsed("""{"contents": [{"musicShelfRenderer": {"contents": [${row("ddddddddddd", "Moraine", "Glacier", "980 plays", "Firn")}]}},
            {"musicCarouselShelfRenderer": {"contents": [${near("MPREx", "Firn", "2024")}, ${near("UCa", "Tam", "2.02K subscribers")}, ${near("UCb", "Aerial", "1.35M monthly audience")}]}}]}"""))
        assertEquals(listOf("Moraine" to 980L), page.songs.map { it.first.title to it.second })
        assertEquals(listOf("Tam" to 2_020L, "Aerial" to 1_350_000L), page.related.map { it.name to it.audience })
    }

    @Test fun playlistContinuationPreservesRepeatedTracksAndIgnoresSuggestions() = runBlocking {
        val requests = mutableListOf<JsonObject>()
        val api = YouTubeMusicTransport { _, body ->
            requests += body
            if (body.has("continuation")) parsed("""{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[${track()}]}}]}""")
            else parsed("""{"header":{"musicResponsiveHeaderRenderer":{"title":{"simpleText":"My playlist"}}},"contents":{"musicPlaylistShelfRenderer":{"contents":[${track()}],"continuations":[{"nextContinuationData":{"continuation":"page-2"}}]}},"suggestions":[${track("zyxwvutsrqp")}] }""")
        }
        val result = YouTubeMusicBackend(session, api).detail("playlist", "PLtest")!!
        assertEquals(listOf("abcdefghijk", "abcdefghijk"), result.tracks.map { it.id })
        assertEquals("My playlist", result.info.title)
        assertEquals(2, result.info.songCount)
        assertEquals("VLPLtest", requests[0].get("browseId").asString)
        assertEquals("page-2", requests[1].get("continuation").asString)
    }

    @Test fun failedContinuationCannotReturnAPartialCollection() = runBlocking {
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { _, body ->
            if (body.has("continuation")) throw IOException("Network failed")
            parsed("""{"musicPlaylistShelfRenderer":{"contents":[${track()}],"continuations":[{"nextContinuationData":{"continuation":"page-2"}}]}}""")
        })
        try { backend.collectionTracks("playlist", "PLtest"); fail("Partial collection was accepted") } catch (_: IOException) { }
    }

    @Test fun albumUsesAudioPlaylistIdsAndPreservesSameNamedVersionsInOrder() = runBlocking {
        val requests = mutableListOf<String>()
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { _, body ->
            val id = body.string("browseId")
            requests += id
            when (id) {
                "MPREversions" -> parsed("""{"header":{"musicResponsiveHeaderRenderer":{"title":{"simpleText":"Single"}}},"microformat":{"microformatDataRenderer":{"urlCanonical":"https://music.youtube.com/playlist?list=OLAK5uy_versions"}},"musicShelfRenderer":{"contents":[${track("sharedvideo")},${track("sharedvideo")}]}}""")
                "VLOLAK5uy_versions" -> parsed("""{"musicPlaylistShelfRenderer":{"contents":[${track("slowedaudio")}],"continuations":[{"nextContinuationData":{"continuation":"audio-page-2"}}]}}""")
                else -> {
                    assertEquals("audio-page-2", body.string("continuation"))
                    parsed("""{"continuationContents":{"musicPlaylistShelfContinuation":{"contents":[${track("normalaudio")}]}}}""")
                }
            }
        })
        val album = backend.detail("album", "MPREversions")!!
        assertEquals(listOf("slowedaudio", "normalaudio"), album.tracks.map { it.id })
        assertEquals(listOf("Track", "Track"), album.tracks.map { it.title })
        assertEquals(listOf("aurora-yt://video/slowedaudio", "aurora-yt://video/normalaudio"), album.tracks.map { it.streamUrl })
        assertTrue(album.tracks.all { it.album == "Single" && it.albumId == "MPREversions" })
        assertEquals(2, album.info.songCount)
        assertEquals(listOf("MPREversions", "VLOLAK5uy_versions", ""), requests)
    }

    @Test fun anAlbumIsByItsArtistThoughItsPageSaysAlbumAndTheYear() = runBlocking {
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { _, _ ->
            parsed("""{"header":{"musicResponsiveHeaderRenderer":{"title":{"simpleText":"Silt"},"subtitle":{"runs":[{"text":"Album"},{"text":" • "},{"text":"2001"}]},"straplineTextOne":{"runs":[{"text":"Peat"}]}}},"musicShelfRenderer":{"contents":[${track()}]}}""")
        })
        assertEquals("Peat", backend.detail("album", "MPREsilt")!!.albumArtist())
    }

    @Test fun albumPlaylistCanBeReadFromRowEndpointWithoutUsingItsSubstitutedVideo() {
        val root = parsed("""{"musicShelfRenderer":{"contents":[{"musicResponsiveListItemRenderer":{"navigationEndpoint":{"watchEndpoint":{"videoId":"sharedvideo","playlistId":"OLAK5uy_versions"}}}}]}}""")
        assertEquals("OLAK5uy_versions", YouTubeMusicParser.albumPlaylistId(root))
        assertNull(YouTubeMusicParser.albumPlaylistId(parsed("""{"watchEndpoint":{"playlistId":"RDAMVMsharedvideo"}}""")))
    }

    @Test fun failedAlbumAudioPlaylistDoesNotSilentlyPlaySubstitutedVersions() = runBlocking {
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { _, body ->
            if (body.string("browseId").startsWith("VL")) throw IOException("Network failed")
            parsed("""{"microformat":{"microformatDataRenderer":{"urlCanonical":"https://music.youtube.com/playlist?list=OLAK5uy_versions"}},"musicShelfRenderer":{"contents":[${track("sharedvideo")}]}}""")
        })
        try { backend.detail("album", "MPREversions"); fail("Substituted track was accepted") } catch (_: IOException) { }
    }

    @Test fun generatedMixUsesCurrentQueueWithoutFollowingRegeneratingPages() = runBlocking {
        var calls = 0
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { _, body ->
            calls++
            assertFalse(body.has("continuation"))
            parsed("""{"musicPlaylistShelfRenderer":{"contents":[${track()},${track("zyxwvutsrqp")}],"continuations":[{"nextContinuationData":{"continuation":"regenerating-mix"}}]}}""")
        })
        assertEquals(2, backend.collectionTracks("playlist", "RDTMfixture").size)
        assertEquals(1, calls)
    }

    @Test fun nextResponseUsesExactTrackAndNeverSearchesForASubstitute() = runBlocking {
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { endpoint, body ->
            assertEquals("next", endpoint)
            assertEquals("abcdefghijk", body.get("videoId").asString)
            parsed("""{"playlistPanelVideoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Exact version"},"lengthText":{"simpleText":"4:15"}}}""")
        })
        assertEquals("aurora-yt://video/abcdefghijk", backend.songFor("abcdefghijk")!!.streamUrl)
        assertEquals(255, backend.songFor("abcdefghijk")!!.durationSec)
    }

    @Test fun cachedRecommendationWithoutDurationIsEnrichedFromItsExactId() = runBlocking {
        val calls = mutableListOf<String>()
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { endpoint, body ->
            calls += endpoint
            if (endpoint == "next") assertEquals("abcdefghijk", body.get("videoId").asString)
            val length = if (endpoint == "next") "4:15" else ""
            parsed("""{"playlistPanelVideoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Exact version"},"lengthText":{"simpleText":"$length"}}}""")
        })
        assertEquals(0, backend.search("version").songs.single().durationSec)
        assertEquals(255, backend.songFor("abcdefghijk")!!.durationSec)
        assertEquals(255, backend.songFor("abcdefghijk")!!.durationSec)
        assertEquals(listOf("search", "next"), calls)
    }

    @Test fun cachedCardSongWithoutAlbumTakesAlbumFromNextOnce() = runBlocking {
        val calls = mutableListOf<String>()
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { endpoint, _ ->
            calls += endpoint
            val byline = if (endpoint == "next") ""","longBylineText":{"runs":[{"text":"Some Artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UCartist"}}},{"text":" • "},{"text":"The Album","navigationEndpoint":{"browseEndpoint":{"browseId":"MPREb_album"}}}]}""" else ""
            parsed("""{"playlistPanelVideoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Exact version"},"lengthText":{"simpleText":"4:15"}$byline}}""")
        })
        assertEquals("", backend.search("version").songs.single().album)
        val song = backend.songFor("abcdefghijk")!!
        assertEquals("The Album", song.album)
        assertEquals("MPREb_album", song.albumId)
        assertEquals("The Album", backend.songFor("abcdefghijk")!!.album)
        assertEquals(listOf("search", "next"), calls)
    }

    @Test fun playlistWritesUseExpectedActionsAndPrivateCreation() = runBlocking {
        val requests = mutableListOf<Pair<String, JsonObject>>()
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { endpoint, body ->
            requests += endpoint to body
            parsed(if (endpoint == "playlist/create") """{"playlistId":"PLnew"}""" else """{"status":"STATUS_SUCCEEDED"}""")
        })
        assertEquals("PLnew", backend.createPlaylistWithId("My music"))
        assertTrue(backend.addToPlaylist("PLnew", listOf("abcdefghijk", "abcdefghijk")))
        assertTrue(backend.setStarred("abcdefghijk", true, "song"))
        assertEquals("PRIVATE", requests[0].second.get("privacyStatus").asString)
        assertEquals(2, requests[1].second.getAsJsonArray("actions").size())
        assertEquals("like/like", requests[2].first)
        assertEquals("abcdefghijk", requests[2].second.getAsJsonObject("target").get("videoId").asString)
    }

    @Test fun listsAreCheckedAgainstTheLikesLastRead() = runBlocking {
        val asked = mutableListOf<String>()
        var liked = track()
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { endpoint, body ->
            asked += body.string("browseId").ifBlank { endpoint }
            parsed(if (body.string("browseId") == "VLLM") """{"musicPlaylistShelfRenderer":{"contents":[$liked]}}""" else "{}")
        }, pageMs = 0)
        assertEquals(setOf("abcdefghijk"), backend.starredIds())
        asked.clear()
        val list = listOf("abcdefghijk", "zyxwvutsrqp")
        assertEquals(setOf("abcdefghijk"), backend.likedSongIds(list))
        backend.setStarred("zyxwvutsrqp", true, "song")
        backend.setStarred("abcdefghijk", false, "song")
        assertEquals(setOf("zyxwvutsrqp"), backend.likedSongIds(list))
        assertEquals("nothing is read again", listOf("like/like", "like/removelike"), asked)
        // an empty answer is no reason to put out every heart
        liked = ""
        backend.starredSongs()
        assertEquals(setOf("zyxwvutsrqp"), backend.likedSongIds(list))
    }

    @Test fun aListReadWhileASongWasLikedIsNotKept() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var reads = 0
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { _, body ->
            if (body.string("browseId") != "VLLM") return@YouTubeMusicTransport parsed("{}")
            if (reads++ == 0) gate.await()
            parsed("""{"musicPlaylistShelfRenderer":{"contents":[${if (reads == 1) track() else track() + "," + track("zyxwvutsrqp")}]}}""")
        })
        val old = async(start = CoroutineStart.UNDISPATCHED) { backend.starredSongs() }
        backend.setStarred("zyxwvutsrqp", true, "song")
        gate.complete(Unit)
        assertEquals(1, old.await().size)
        assertEquals(listOf("abcdefghijk", "zyxwvutsrqp"), backend.starredSongs().map { it.id })
        assertEquals(setOf("zyxwvutsrqp"), backend.likedSongIds(listOf("zyxwvutsrqp")))
    }

    @Test fun exploreFailsOnlyWhenNoneOfItsPagesLoads() = runBlocking {
        val shelf = """{"musicCarouselShelfRenderer":{"header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"New albums"}]}}},"contents":[${track()}]}}"""
        val backend = YouTubeMusicBackend(session, YouTubeMusicTransport { _, body ->
            if (body.string("browseId") != "FEmusic_new_releases") throw IOException("no connection")
            parsed("""{"sectionListRenderer":{"contents":[$shelf]}}""")
        })
        assertEquals(listOf("New albums"), backend.explore().sections.map { it.title })
        try { YouTubeMusicBackend(session, YouTubeMusicTransport { _, _ -> throw IOException("no connection") }).explore(); fail("An empty page passed for Explore") }
        catch (e: IOException) { assertEquals("no connection", e.message) }
    }

    @Test fun exploreIsThereOnlineAndNotOffline() {
        val directory = java.nio.file.Files.createTempDirectory("aurora-explore-").toFile()
        try {
            val source = YouTubeMusicBackend(session, YouTubeMusicTransport { _, _ -> error("Asked while offline") })
            var offline = false
            val repository = MusicRepository({ source }, DownloadManager(directory, { it }, { null }), offlineProvider = { offline })
            assertTrue(repository.canExplore)
            offline = true
            assertFalse(repository.canExplore)
        } finally { directory.deleteRecursively() }
    }

    @Test fun expiredAccountReportsFailureWithoutCrashingScreenOrPretendingToSave() = runBlocking {
        val errors = mutableListOf<String>()
        val backend = ReportingMediaBackend(YouTubeMusicBackend(session, YouTubeMusicTransport { _, _ -> throw MediaAccountExpiredException() }), errors::add)
        assertEquals(emptyList<com.aurora.music.model.Album>(), backend.allAlbums())
        assertFalse(backend.setStarred("abcdefghijk", true, "song"))
        assertEquals(2, errors.size)
        assertTrue(errors.all { it.contains("reconnect") })
    }

    @Test fun cancellationIsNotConvertedIntoEmptyLibrary() = runBlocking {
        val backend = ReportingMediaBackend(YouTubeMusicBackend(session, YouTubeMusicTransport { _, _ -> throw CancellationException() })) { fail("Cancellation reported as failure") }
        try { backend.allSongs(); fail("Cancellation swallowed") } catch (_: CancellationException) { }
    }

    @Test fun youtubeAndSpotifyCanMerge() {
        assertTrue(ServerType.YOUTUBE_MUSIC.supportsMergedLibrary)
        assertTrue(ServerType.SPOTIFY.supportsMergedLibrary)
        assertTrue(ServerType.LOCAL.supportsMergedLibrary)
        assertTrue(ServerType.SUBSONIC.supportsMergedLibrary)
        assertTrue(ServerType.JELLYFIN.supportsMergedLibrary)
    }

    @Test fun accountIdentitySurvivesDisplayNameAndTokenChanges() {
        assertEquals(session.accountKey(), session.copy(username = "New name", token = "new-reference").accountKey())
        assertNotEquals(session.accountKey(), session.copy(userId = "@another-listener").accountKey())
    }

    private fun webSession(cookie: String = "SAPISID=fixture-secret; SID=fixture-id") =
        YouTubeMusicWebSession(cookie, "fixture-visitor", "fixture-channel", "2", "1.20260920.01.00", "fixture-browser")

    @Test fun browserRequestsSignCookiesAndPreserveSelectedProfile() = runBlocking {
        val auth = webSession()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("music.youtube.com", request.url.host)
            assertEquals(auth.cookie, request.header("Cookie"))
            assertEquals("2", request.header("X-Goog-AuthUser"))
            assertEquals("fixture-visitor", request.header("X-Goog-Visitor-Id"))
            val authorization = request.header("Authorization")!!
            val timestamp = authorization.substringAfter(' ').substringBefore('_').toLong()
            assertEquals(auth.authorization(timestamp), authorization)
            val buffer = okio.Buffer()
            request.body!!.writeTo(buffer)
            val context = parsed(buffer.readUtf8()).getAsJsonObject("context")
            assertEquals("fixture-channel", context.getAsJsonObject("user").get("onBehalfOfUser").asString)
            assertEquals("fixture-visitor", context.getAsJsonObject("client").get("visitorData").asString)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture").body("{}".toResponseBody()).build()
        }.build()
        assertEquals(JsonObject(), YouTubeMusicClient({ auth }, http).request("browse", JsonObject()))
    }

    @Test fun expiredBrowserSessionDoesNotLoopOrPretendToReturnAnEmptyLibrary() = runBlocking {
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(403).message("Forbidden").body("{}".toResponseBody()).build()
        }.build()
        try { YouTubeMusicClient({ webSession() }, http).request("browse", JsonObject()); fail("Expected authorization failure") }
        catch (_: IOException) { }
        assertEquals(1, calls)
    }

    @Test fun browserCredentialsCannotFollowRedirects() = runBlocking {
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(302).message("Moved").header("Location", "https://example.com/")
                .body("".toResponseBody()).build()
        }.build()
        try { YouTubeMusicClient({ webSession() }, http).request("browse", JsonObject()); fail("Redirect was accepted") }
        catch (_: IOException) { }
        assertEquals(1, calls)
    }

    @Test fun browserSessionRoundTripAndSecureCookieFallback() {
        val auth = webSession("__Secure-3PAPISID=fixture-secret")
        val restored = YouTubeMusicWebSession.decode(auth.encode())
        assertEquals(auth.cookie, restored.cookie)
        assertEquals("fixture-channel", restored.dataSyncId)
        assertEquals(webSession().authorization(12345), restored.authorization(12345))
        assertEquals("SAPISIDHASH 12345_" + java.security.MessageDigest.getInstance("SHA-1")
            .digest("12345 fixture-secret https://music.youtube.com".toByteArray())
            .joinToString("") { "%02x".format(it) }, restored.authorization(12345))
    }

    @Test fun browserSessionExtractionRequiresExactSecureOrigin() {
        assertTrue(YouTubeMusicWebSession.isMusicPage("https://music.youtube.com/"))
        listOf("http://music.youtube.com", "https://music.youtube.com.evil.test", "https://accounts.google.com",
            "https://music.youtube.com:444", "https://x@music.youtube.com", "about:blank").forEach {
            assertFalse(it, YouTubeMusicWebSession.isMusicPage(it))
        }
        listOf("old-oauth@example.test", "{}", "null").forEach {
            try { YouTubeMusicWebSession.decode(it); fail("Invalid session accepted") } catch (_: IOException) { }
        }
    }

    @Test fun authenticatedProfileWithoutPublicHandleCanConnect() = runBlocking {
        val api = YouTubeMusicTransport { _, _ ->
            parsed("""{"activeAccountHeaderRenderer":{"accountName":{"simpleText":"Listener"}}}""")
        }
        assertEquals("profile-123", YouTubeMusicBackend.account(api, "profile-123").second)
        val signedOut = YouTubeMusicTransport { _, _ -> JsonObject() }
        try { YouTubeMusicBackend.account(signedOut, "profile-123"); fail("Anonymous account accepted") }
        catch (_: IOException) { }
    }
}
