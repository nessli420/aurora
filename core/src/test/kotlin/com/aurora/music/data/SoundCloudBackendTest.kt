package com.aurora.music.data

import com.aurora.music.data.remote.*
import com.aurora.music.model.Song
import com.aurora.music.playback.PlaybackReportSnapshot
import com.aurora.music.playback.PlaybackReportTracker
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.Base64

class SoundCloudBackendTest {
    private val session = Session(SoundCloudClient.WEB, "listener", "", "opaque-reference", ServerType.SOUNDCLOUD, "42")
    private fun track(id: Int, title: String = "Track $id") =
        """{"id":$id,"title":"$title","duration":30000,"full_duration":322606,"artwork_url":"https://i1.sndcdn.com/artworks-a-large.jpg","user":{"id":7,"username":"uploader","avatar_url":"https://i1.sndcdn.com/avatars-b-large.jpg"},"publisher_metadata":{"artist":"Real Artist","album_title":"Record","explicit":true}}"""
    private fun stub(id: Int) = """{"id":$id,"kind":"track","policy":"ALLOW"}"""

    @Test fun longFormSearchBrowsesBothCategoriesAndKeepsPlayableTracksInRankOrder() = runBlocking {
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        fun upload(id: Int, minutes: Int, genre: String = "", preview: Boolean = false) =
            """{"id":$id,"title":"Upload $id","duration":${minutes * 60_000},"genre":"$genre","media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/$id","snipped":$preview,"format":{"protocol":"hls"}}]}}"""
        val backend = SoundCloudBackend(session, SoundCloudTransport { path ->
            asked += path
            val tracks = when {
                path.contains("DJ+set") -> listOf(upload(1, 45), upload(3, 3), upload(4, 50, preview = true))
                path == "/more-sets" -> listOf(upload(1, 45), upload(5, 35))
                path.contains("podcast") -> listOf(upload(2, 8, "Podcast"), upload(1, 45))
                else -> error(path)
            }
            val next = if (path.contains("podcast")) "null" else "\"/more-sets\""
            JsonParser.parseString("""{"collection":[${tracks.joinToString(",")}],"next_href":$next}""")
        })
        for (query in listOf("", "deep & live")) {
            val found = backend.search(query, SOUNDCLOUD_LONG_FORM)
            assertEquals(listOf("1", "2", "5"), found.songs.map { it.id })
            assertTrue(found.albums.isEmpty() && found.playlists.isEmpty() && found.artists.isEmpty())
            assertEquals("aurora-sc://track/2", backend.songFor("2")?.streamUrl)
        }
        assertEquals(2, asked.count { it == "/more-sets" })
        assertEquals(setOf("/more-sets", "/search/tracks?q=DJ+set&limit=30", "/search/tracks?q=podcast&limit=30",
            "/search/tracks?q=deep+%26+live+DJ+set&limit=30", "/search/tracks?q=deep+%26+live+podcast&limit=30"), asked.toSet())
    }

    @Test fun aLabelsSongReachesFurtherThanItsPlaysHereSay() = runBlocking {
        fun track(id: Int, more: String) = """{"id":$id,"kind":"track","title":"T$id","duration":200000,"full_duration":200000,"playback_count":100,"streamable":true,"policy":"MONETIZE","user":{"id":1,"username":"U"}$more}"""
        val tracks = listOf(track(1, ""), track(2, ""","publisher_metadata":{"artist":"A","upc_or_ean":"0123"}"""), track(3, ""","monetization_model":"SUB_HIGH_TIER","publisher_metadata":{"artist":"A","upc_or_ean":"0123"}"""))
        val backend = SoundCloudBackend(session, SoundCloudTransport { JsonParser.parseString("""{"collection":$tracks,"next_href":null}""") })
        backend.importStages().first().search("t")
        assertEquals(listOf<Long?>(400, 3_000, 40_000), listOf("1", "2", "3").map(backend::reach))
        assertEquals(100L, backend.plays("3"))
    }

    @Test fun mapsTracksWithPublisherArtistFullLengthAndLargeArt() {
        val song = SoundCloudBackend.song(JsonParser.parseString(track(5)).asJsonObject)!!
        assertEquals("Real Artist", song.artist)
        assertEquals("Record", song.album)
        assertEquals(322, song.durationSec)
        assertEquals("https://i1.sndcdn.com/artworks-a-t500x500.jpg", song.artworkUrl)
        assertEquals("aurora-sc://track/5", song.streamUrl)
        assertEquals("7", song.artistId)
        assertTrue(song.explicit)
        assertNull(SoundCloudBackend.song(JsonParser.parseString(stub(6)).asJsonObject))
    }

    @Test fun playlistsHydrateIdStubsInOrder() = runBlocking {
        val asked = mutableListOf<String>()
        val backend = SoundCloudBackend(session, SoundCloudTransport { path ->
            asked += path
            JsonParser.parseString(when {
                path.startsWith("/playlists/9") -> """{"id":9,"title":"Mix","is_album":false,"user":{"id":42,"username":"listener"},"tracks":[${track(1)},${stub(2)},${track(3)},${stub(4)}]}"""
                path.startsWith("/tracks?ids=") -> "[${track(4)},${track(2)}]"
                else -> error(path)
            })
        })
        val detail = backend.detail("playlist", "9")!!
        assertEquals(listOf("1", "2", "3", "4"), detail.tracks.map { it.id })
        assertTrue(detail.info.editable)
        assertEquals(listOf("/playlists/9", "/tracks?ids=2,4"), asked)
    }

    @Test fun libraryFollowsEveryPageAndSplitsAlbumsFromPlaylists() = runBlocking {
        val backend = SoundCloudBackend(session, SoundCloudTransport { path ->
            JsonParser.parseString(when (path) {
                "/me/library/all?limit=200" -> """{"collection":[{"type":"playlist","playlist":{"id":1,"title":"Mine","track_count":3,"user":{"username":"listener"}}}],"next_href":"https://api-v2.soundcloud.com/me/library/all?offset=1"}"""
                "https://api-v2.soundcloud.com/me/library/all?offset=1" -> """{"collection":[{"type":"album-like","playlist":{"id":2,"title":"LP","is_album":true,"track_count":9,"release_date":"2001-03-12T00:00:00Z","user":{"username":"band"}}},{"type":"system-playlist-like","system_playlist":{"urn":"soundcloud:system-playlists:weekly:42","title":"Weekly","tracks":[{"id":1}]}}],"next_href":null}"""
                else -> error(path)
            })
        })
        assertEquals(listOf("1", "soundcloud:system-playlists:weekly:42"), backend.allPlaylists().map { it.id })
        assertEquals(listOf(2001), backend.allAlbums().map { it.year })
    }

    @Test fun coverlessPlaylistsBorrowTheirFirstTrackArtOnce() = runBlocking {
        val asked = mutableListOf<String>()
        val backend = SoundCloudBackend(session, SoundCloudTransport { path ->
            asked += path
            JsonParser.parseString(when (path) {
                "/me/library/all?limit=200" -> """{"collection":[{"type":"playlist","playlist":{"id":1,"title":"Bare","artwork_url":null}},{"type":"playlist","playlist":{"id":2,"title":"Drawn","artwork_url":"https://i1.sndcdn.com/artworks-own-large.jpg"}}]}"""
                "/playlists/1?representation=mini" -> """{"id":1,"tracks":[${stub(8)},${track(5)}]}"""
                else -> error(path)
            })
        })
        val first = backend.allPlaylists().associate { it.id to it.coverUrl }
        assertEquals("https://i1.sndcdn.com/artworks-a-t500x500.jpg", first["1"])
        assertEquals("https://i1.sndcdn.com/artworks-own-t500x500.jpg", first["2"])
        backend.allPlaylists()
        assertEquals(1, asked.count { it.startsWith("/playlists/") })
    }

    private class Recorder(private val reads: (String) -> String) : SoundCloudTransport {
        val writes: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        override suspend fun get(path: String) = JsonParser.parseString(reads(path))
        override suspend fun send(method: String, path: String, body: com.google.gson.JsonObject?, form: Map<String, String>?): com.google.gson.JsonElement {
            writes += "$method $path ${body ?: ""}".trim()
            val tracks = body?.getAsJsonObject("playlist")?.getAsJsonArray("tracks")
            return JsonParser.parseString(if (method == "PUT" && tracks != null) """{"track_count":${tracks.size()}}""" else """{"id":77}""")
        }
    }

    @Test fun streamsSkipPreviewsAndDrmAndPreferHighQuality() {
        fun coding(preset: String, protocol: String, quality: String = "sq", snipped: Boolean = false) =
            """{"url":"https://api-v2.soundcloud.com/media/$preset/$protocol","preset":"$preset","snipped":$snipped,"quality":"$quality","format":{"protocol":"$protocol"}}"""
        fun pick(vararg codings: String) = SoundCloudBackend.transcoding(JsonParser.parseString("""{"media":{"transcodings":[${codings.joinToString(",")}]}}""").asJsonObject)?.string("preset")
        assertEquals("aac_160k", pick(coding("aac_96k", "hls"), coding("abr_sq", "hls"), coding("aac_160k", "hls")))
        assertEquals("aac_96k", pick(coding("aac_160k", "ctr-encrypted-hls"), coding("aac_96k", "hls", "hq")))
        assertNull(pick(coding("mp3_1_0", "hls", snipped = true), coding("aac_160k", "cbc-encrypted-hls")))
    }

    @Test fun playbackResolvesTheSignedLinkWithTheTrackAuthorization() = runBlocking {
        val asked = mutableListOf<String>()
        val backend = SoundCloudBackend(session, SoundCloudTransport { path ->
            asked += path
            JsonParser.parseString(when {
                path == "/tracks/5" -> """{"track_authorization":"a+b","media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/soundcloud:tracks:5/x/stream/hls","preset":"aac_160k","format":{"protocol":"hls"}}]}}"""
                else -> """{"url":"https://playback.media-streaming.soundcloud.cloud/x/playlist.m3u8?expires=1"}"""
            })
        })
        assertEquals("https://playback.media-streaming.soundcloud.cloud/x/playlist.m3u8?expires=1", backend.playbackUrl("5"))
        assertEquals("https://api-v2.soundcloud.com/media/soundcloud:tracks:5/x/stream/hls?track_authorization=a%2Bb", asked[1])
    }

    @Test fun likesFollowsAndHistoryUseTheWebPlayersRoutes() = runBlocking {
        val api = Recorder { error(it) }
        val backend = SoundCloudBackend(session, api)
        backend.setStarred("5", true, "song")
        backend.setStarred("9", false, "playlist")
        backend.setStarred("7", true, "artist")
        backend.setStarred("soundcloud:system-playlists:weekly:42", true, "playlist")
        backend.scrobble("5")
        kotlinx.coroutines.withTimeout(5_000) { while (api.writes.size < 5) kotlinx.coroutines.delay(10) }
        assertEquals(setOf("PUT /users/42/track_likes/5", "DELETE /users/42/playlist_likes/9", "POST /me/followings/7",
            "PUT /users/42/system_playlist_likes/soundcloud:system-playlists:weekly:42",
            """POST /me/play-history {"track_urn":"soundcloud:tracks:5"}"""), api.writes.toSet())
    }

    @Test fun repostsReadEveryIdPageAndUseTheWebPlayersRoutes() = runBlocking {
        val api = Recorder { path -> when (path) {
            "/me/track_reposts/ids?limit=200" -> """{"collection":[3,4],"next_href":"https://api-v2.soundcloud.com/me/track_reposts/ids?offset=2"}"""
            "https://api-v2.soundcloud.com/me/track_reposts/ids?offset=2" -> """{"collection":[1234567890123],"next_href":null}"""
            else -> error(path)
        } }
        val backend = SoundCloudBackend(session, api)
        assertTrue(backend.isReposted("4"))
        assertTrue(backend.isReposted("1234567890123"))
        assertFalse(backend.isReposted("6"))
        assertFalse(backend.supportsReposts("soundcloud:system-playlists:weekly:42"))
        assertTrue(backend.setReposted("4", false))
        assertTrue(backend.setReposted("6", true))
        assertEquals(listOf("DELETE /me/track_reposts/4", "PUT /me/track_reposts/6"), api.writes)
    }

    @Test fun playlistEditsSendTheWholeTrackListBack() = runBlocking {
        val api = Recorder { """{"id":9,"track_count":3,"tracks":[${track(1)},${stub(2)},${stub(1)}]}""" }
        val backend = SoundCloudBackend(session, api)
        assertTrue(backend.addToPlaylist("9", listOf("4")))
        assertTrue(backend.removeFromPlaylist("9", listOf("1")))
        assertFalse(backend.removeFromPlaylist("9", listOf("8")))
        assertTrue(backend.updatePlaylist("9", "New", null))
        assertEquals(listOf("""PUT /playlists/9 {"playlist":{"tracks":[1,2,1,4]}}""", """PUT /playlists/9 {"playlist":{"tracks":[2]}}""",
            """PUT /playlists/9 {"playlist":{"title":"New","tracks":[1,2,1]}}"""), api.writes)
        assertEquals("77", backend.createPlaylistWithId("Mix", listOf("5")))
        assertEquals("""POST /playlists {"playlist":{"title":"Mix","sharing":"private","tracks":[5]}}""", api.writes.last())
    }

    @Test fun editsRefuseAPlaylistThatCameBackIncomplete() = runBlocking {
        val backend = SoundCloudBackend(session, Recorder { """{"id":9,"track_count":4,"tracks":[${stub(1)}]}""" })
        assertThrows(java.io.IOException::class.java) { runBlocking { backend.addToPlaylist("9", listOf("4")) } }
        Unit
    }

    @Test fun commentsFollowEveryPageInTrackOrderAndPostAtAPosition() = runBlocking {
        fun comment(id: Int, at: Int) = """{"id":$id,"body":" nice $id ","timestamp":$at,"user":{"username":"fan$id","avatar_url":"https://i1.sndcdn.com/avatars-x-large.jpg"}}"""
        val api = object : SoundCloudTransport {
            val writes = mutableListOf<String>()
            override suspend fun get(path: String) = JsonParser.parseString(when (path) {
                "/tracks/5/comments?threaded=0&filter_replies=0&limit=200" -> """{"collection":[${comment(1, 90000)},{"id":9,"body":""}],"next_href":"https://api-v2.soundcloud.com/tracks/5/comments?offset=2"}"""
                "https://api-v2.soundcloud.com/tracks/5/comments?offset=2" -> """{"collection":[${comment(2, 1500)}],"next_href":null}"""
                else -> error(path)
            })
            override suspend fun send(method: String, path: String, body: com.google.gson.JsonObject?, form: Map<String, String>?): com.google.gson.JsonElement {
                writes += "$method $path $form"
                return JsonParser.parseString(comment(3, 42000))
            }
        }
        val backend = SoundCloudBackend(session, api)
        val song = SoundCloudBackend.song(JsonParser.parseString(track(5)).asJsonObject)!!
        val comments = backend.comments(song, ServerType.SOUNDCLOUD)!!.comments
        assertEquals(listOf("2", "1"), comments.map { it.id })
        assertEquals("nice 2", comments.first().body)
        assertEquals("https://i1.sndcdn.com/avatars-x-t500x500.jpg", comments.first().avatarUrl)
        assertEquals(42000L, backend.postComment(song, ServerType.SOUNDCLOUD, "wow", 42000)!!.timestampMs)
        assertEquals(listOf("POST /tracks/5/comments {body=wow, timestamp=42000}"), api.writes)
        assertNull(backend.comments(song.copy(id = "soundcloud:system-playlists:x"), ServerType.SOUNDCLOUD))
        assertNull(backend.comments(song, ServerType.YOUTUBE_MUSIC))
    }

    @Test fun homeShelvesDropRepeatedItems() = runBlocking {
        val user = """{"kind":"user","id":7,"username":"uploader"}"""
        val backend = SoundCloudBackend(session, SoundCloudTransport { path ->
            if (!path.startsWith("/mixed-selections")) error(path)
            JsonParser.parseString("""{"collection":[{"id":"artists","title":"Artists","items":{"collection":[$user,$user]}}]}""")
        })
        assertEquals(listOf("artist:7"), backend.home().sections.single().items.map { it.key })
    }

    @Test fun nextLinksStayOnTheApiHost() {
        assertEquals("api-v2.soundcloud.com", SoundCloudClient.url("/me").host)
        assertThrows(IllegalArgumentException::class.java) { SoundCloudClient.url("https://evil.example/me") }
        assertThrows(IllegalArgumentException::class.java) { SoundCloudClient.url("/me/../oauth") }
    }

    @Test fun sessionReadsTheTokenExpiryAndRotatesCookies() {
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"exp":1792103236}""".toByteArray())
        val web = SoundCloudWebSession("sc_anonymous_id=x; oauth_token=h.$payload.s; oauth_refresh_token=old", "UA")
        assertEquals(1792103236L, web.expiresAt)
        assertTrue(web.canRefresh)
        val next = web.refreshed(listOf("oauth_token=fresh; Path=/; Secure", "oauth_refresh_token=new; HttpOnly", "sc_anonymous_id=; Max-Age=0"))
        assertEquals("fresh", next.token)
        assertEquals("oauth_token=fresh; oauth_refresh_token=new", next.cookie)
        assertEquals(next.cookie, SoundCloudWebSession.decode(next.encode()).cookie)
        assertEquals("https://soundcloud.com/n/api/refresh-token", web.refreshUrl)
    }

    @Test fun mobileLoginsKeepTheirSiteThroughRefreshAndStorage() {
        val mobile = SoundCloudWebSession("oauth_token=a.b.c", "UA", SoundCloudWebSession.MOBILE)
        assertEquals("https://m.soundcloud.com/-/refresh-token", mobile.refreshUrl)
        assertEquals(SoundCloudWebSession.MOBILE, SoundCloudWebSession.decode(mobile.refreshed(listOf("oauth_token=d.e.f")).encode()).origin)
        assertThrows(java.io.IOException::class.java) { SoundCloudWebSession.decode(SoundCloudWebSession("oauth_token=x", "", "https://evil.example").encode()) }
    }

    @Test fun likesCountHereStraightAwayWhileSoundCloudRefusesThem() = runBlocking {
        val backend = SoundCloudBackend(session, object : SoundCloudTransport {
            override suspend fun get(path: String) = JsonParser.parseString(when (path) {
                "/users/42/track_likes?limit=200" -> """{"collection":[{"track":${track(5)}}]}"""
                "/tracks?ids=9" -> "[${track(9)}]"
                else -> error(path)
            })
            override suspend fun send(method: String, path: String, body: com.google.gson.JsonObject?, form: Map<String, String>?): com.google.gson.JsonElement =
                throw SoundCloudCheckException()
        })
        assertTrue(backend.setStarred("9", true, "song"))
        assertEquals(listOf("9", "5"), backend.allSongs().map { it.id })
        backend.setStarred("5", false, "song")
        assertEquals(listOf("9"), backend.allSongs().map { it.id })
        backend.setStarred("9", false, "song")
        assertEquals(emptyList<String>(), backend.allSongs().map { it.id })
        backend.setStarred("5", true, "song")
        assertEquals(listOf("5"), backend.allSongs().map { it.id })
    }

    // an account with this many likes, 200 to a page
    private fun likesPage(path: String, total: Int): com.google.gson.JsonElement = likesPage(path, (0 until total).toList())
    private fun likesPage(path: String, liked: List<Int>, bare: Set<Int> = emptySet()): com.google.gson.JsonElement {
        assertTrue(path, path.startsWith("/users/42/track_likes?limit=200"))
        val offset = path.substringAfter("&offset=", "0").toInt()
        val next = if (offset + 200 < liked.size) "\"/users/42/track_likes?limit=200&offset=${offset + 200}\"" else "null"
        return JsonParser.parseString("""{"collection":[${liked.drop(offset).take(200).joinToString(",") { "{\"track\":${if (it in bare) stub(it) else "{\"id\":$it,\"title\":\"Track $it\"}"}}" }}],"next_href":$next}""")
    }

    @Test fun thousandsOfLikesAllComeBack() = runBlocking {
        val asked = mutableListOf<String>()
        val backend = SoundCloudBackend(session, SoundCloudTransport { asked += it; likesPage(it, 5_300) })
        assertEquals((0 until 100).map { "$it" }, backend.songsPage(0, 100).map { it.id })
        assertEquals("the first page of songs is one request", 1, asked.size)
        assertEquals((0 until 5_300).map { "$it" }, backend.allSongs().map { it.id })
        assertEquals(5_300, backend.starredCount())
        assertEquals("every page is asked for once", 27, asked.size)
    }

    @Test fun anUnlikeWaitsUntilTheWholeListAgrees() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("aurora-sc-likes-").toFile()
        try {
            SoundCloudPendingLikes(dir).apply { set("42", "track:250", PendingLike(false)); set("42", "track:900", PendingLike(false)) }
            val pending = SoundCloudPendingLikes(dir)
            val backend = SoundCloudBackend(session, object : SoundCloudTransport {
                override suspend fun get(path: String) = likesPage(path, 450)
                override suspend fun send(method: String, path: String, body: com.google.gson.JsonObject?, form: Map<String, String>?): com.google.gson.JsonElement =
                    throw SoundCloudCheckException()
            }, pending = pending)
            backend.songsPage(0, 100)
            assertEquals("the first page doesn't show what is further down", setOf("track:250", "track:900"), pending.of("42").keys)
            assertEquals(449, backend.allSongs().size)
            assertEquals(setOf("track:250"), pending.of("42").keys)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun pagesOfLikesStayInStepWhileOneOfThemIsPending() = runBlocking {
        val pending = SoundCloudPendingLikes()
        val backend = SoundCloudBackend(session, object : SoundCloudTransport {
            override suspend fun get(path: String) = likesPage(path, 450)
            override suspend fun send(method: String, path: String, body: com.google.gson.JsonObject?, form: Map<String, String>?): com.google.gson.JsonElement =
                throw SoundCloudCheckException()
        }, pending = pending)
        backend.songsPage(0, 400)
        backend.setStarred("250", true, "song")
        val pages = (0 until 500 step 100).flatMap { backend.songsPage(it, 100) }.map { it.id }
        assertEquals(listOf("250") + (0 until 450).filter { it != 250 }.map { "$it" }, pages)
    }

    @Test fun listsAreCheckedAgainstTheLikesLastRead() = runBlocking {
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val backend = SoundCloudBackend(session, object : SoundCloudTransport {
            override suspend fun get(path: String): com.google.gson.JsonElement {
                asked += path
                return if ("track_likes" in path) likesPage(path, 450) else JsonParser.parseString("""{"collection":[]}""")
            }
            override suspend fun send(method: String, path: String, body: com.google.gson.JsonObject?, form: Map<String, String>?) = JsonParser.parseString("{}")
        }, listingMs = 0)
        assertEquals(450, backend.starredIds().size)
        asked.clear()
        assertEquals(setOf("3", "440"), backend.likedSongIds(listOf("3", "440", "900")))
        backend.setStarred("900", true, "song")
        backend.setStarred("3", false, "song")
        assertEquals(setOf("440", "900"), backend.likedSongIds(listOf("3", "440", "900")))
        assertEquals("nothing is read again", emptyList<String>(), asked)
    }

    @Test fun aSongLikedWhileTheLikesAreReadKeepsItsHeart() = runBlocking {
        for (readBefore in listOf(false, true)) {
            var liked = (0 until 450).toList()
            var halfway: CompletableDeferred<Unit>? = null
            val goOn = CompletableDeferred<Unit>()
            val pending = SoundCloudPendingLikes()
            val backend = SoundCloudBackend(session, object : SoundCloudTransport {
                override suspend fun get(path: String): com.google.gson.JsonElement {
                    if (path == "/tracks?ids=900") return JsonParser.parseString("[]")
                    halfway?.takeIf { "offset=200" in path }?.let { it.complete(Unit); goOn.await() }
                    return likesPage(path, liked)
                }
                override suspend fun send(method: String, path: String, body: com.google.gson.JsonObject?, form: Map<String, String>?): com.google.gson.JsonElement {
                    liked = listOf(900) + liked
                    return JsonParser.parseString("{}")
                }
            }, pending = pending, listingMs = 0)
            if (readBefore) backend.allSongs()
            val reached = CompletableDeferred<Unit>().also { halfway = it }
            val reading = async { backend.allSongs() }
            reached.await()
            backend.setStarred("900", true, "song")
            withTimeout(5000) { pending.syncStatuses.first { "42" !in it } }
            goOn.complete(Unit)
            reading.await()
            assertEquals("900", backend.songsPage(0, 100).first().id)
            assertTrue("soundcloud lists it now", pending.of("42").isEmpty())
            assertEquals(setOf("900"), backend.likedSongIds(listOf("900", "901")))
        }
    }

    @Test fun theLikeCountIsTheListNotSoundCloudsDriftingCounter() = runBlocking {
        val backend = SoundCloudBackend(session, SoundCloudTransport { path ->
            when (path) {
                "/me" -> JsonParser.parseString("""{"id":42,"likes_count":14}""")
                "/users/42/track_likes?limit=200" -> JsonParser.parseString("""{"collection":[{"track":${track(1)}},{"track":${track(2)}},{"track":${track(3)}}]}""")
                else -> error(path)
            }
        })
        assertEquals(3, backend.starredCount())
        assertEquals(3, backend.starredSongs().size)
    }

    @Test fun pagedLikesRecoverMissingMetadataInTheOriginalOrder() = runBlocking {
        val requested = mutableListOf<Int>()
        val backend = SoundCloudBackend(session, SoundCloudTransport { path ->
            if (path.startsWith("/tracks?ids=")) {
                val ids = path.substringAfter("ids=").split(",").map(String::toInt)
                requested += ids
                JsonParser.parseString(ids.filter { it != 662 }.reversed().joinToString(",", "[", "]") { track(it) })
            } else {
                val start = path.substringAfter("offset=", "0").toInt()
                val end = minOf(start + 200, 662)
                val rows = (start + 1..end).map { id ->
                    // 28 resolvable ID-only entries spread across multiple pages, plus an unavailable track.
                    val item = if (id % 23 == 0 || id == 662) stub(id) else track(id)
                    """{"track":$item}"""
                }.toMutableList()
                if (start > 0) rows.add(0, """{"track":${track(1)}}""")
                val next = if (end < 662) "\"/users/42/track_likes?offset=$end\"" else "null"
                JsonParser.parseString("""{"collection":[${rows.joinToString(",")}],"next_href":$next}""")
            }
        })
        assertEquals(661, backend.starredCount())
        assertEquals((1..661).map { it.toString() }, backend.starredSongs().map { it.id })
        assertEquals((23..661 step 23).toList() + 662, requested)
    }

    @Test fun failedMetadataLookupKeepsCompleteLikesAndCanRecover() = runTest {
        var lookups = 0
        val backend = SoundCloudBackend(session, SoundCloudTransport { path ->
            when (path) {
                "/users/42/track_likes?limit=200" -> JsonParser.parseString("""{"collection":[{"track":${stub(2)}},{"track":${track(1)}}]}""")
                "/tracks?ids=2" -> {
                    if (++lookups <= 2) throw java.io.IOException("connection lost")
                    JsonParser.parseString("[${track(2)}]")
                }
                else -> error(path)
            }
        })
        assertEquals(listOf("1"), backend.starredSongs().map { it.id })
        assertEquals(listOf("2", "1"), backend.starredSongs().map { it.id })
    }

    @Test fun missingMetadataDoesNotConfirmAnUnlike() = runBlocking {
        val pending = SoundCloudPendingLikes()
        pending.set("42", "track:2", PendingLike(false, sentAt = System.currentTimeMillis()))
        val backend = SoundCloudBackend(session, SoundCloudTransport { path ->
            JsonParser.parseString(when (path) {
                "/users/42/track_likes?limit=200" -> """{"collection":[{"track":${stub(2)}},{"track":${track(1)}}]}"""
                "/tracks?ids=2" -> "[]"
                else -> error(path)
            })
        }, pending = pending)
        assertEquals(listOf("1"), backend.starredSongs().map { it.id })
        assertTrue("SoundCloud still lists track 2 as liked", "track:2" in pending.of("42"))
    }

    // soundcloud lists the [bare] likes without a title. [answer] gets the ids their songs are asked for by and says which of them it has
    private inner class LikesWithGaps(private val liked: List<Int>, private val bare: Set<Int>, private val answer: suspend (List<Int>) -> List<Int> = { it }) : SoundCloudTransport {
        val lookups = mutableListOf<List<Int>>()
        override suspend fun get(path: String): com.google.gson.JsonElement {
            if ("track_likes" in path) return likesPage(path, liked, bare)
            if (!path.startsWith("/tracks?ids=")) return JsonParser.parseString("""{"collection":[]}""")
            val ids = path.substringAfter("ids=").split(",").map(String::toInt)
            lookups += ids
            return JsonParser.parseString(answer(ids).joinToString(",", "[", "]") { track(it) })
        }
        override suspend fun send(method: String, path: String, body: com.google.gson.JsonObject?, form: Map<String, String>?) = JsonParser.parseString("{}")
    }
    private suspend fun SoundCloudBackend.likes() = starredSongs().map { it.id.toInt() }

    @Test fun pagesOfLikesStayFullAndInStepWhenSomeSongsAreGone() = runBlocking {
        val liked = (1..650).toList()
        val soundcloud = LikesWithGaps(liked, liked.filter { it % 5 == 0 }.toSet()) { ids -> ids.filter { it % 10 != 0 } }
        val backend = SoundCloudBackend(session, soundcloud)
        val pages = (0 until 700 step 100).map { offset -> backend.songsPage(offset, 100).map { it.id.toInt() } }
        assertEquals(liked.filter { it % 10 != 0 }, pages.flatten())
        assertEquals("a short page would pass for the last one", listOf(100, 100, 100, 100, 100, 85, 0), pages.map { it.size })
        assertEquals("each song is asked for once", liked.filter { it % 5 == 0 }, soundcloud.lookups.flatten().sorted())
        assertTrue("${soundcloud.lookups.map { it.size }}", soundcloud.lookups.all { it.size <= 50 })
    }

    @Test fun aSongThatIsGoneIsNotAskedForAgainBeforeTheListIsReadAnew() = runBlocking {
        val soundcloud = LikesWithGaps(listOf(1, 2, 3), setOf(2, 3)) { it - 2 }
        val backend = SoundCloudBackend(session, soundcloud)
        repeat(3) { assertEquals(listOf(1, 3), backend.likes()) }
        assertEquals(2, backend.starredCount())
        assertEquals(listOf(listOf(2, 3)), soundcloud.lookups)
        // every change has the lists read anew
        backend.deletePlaylist("9")
        assertEquals(listOf(1, 3), backend.likes())
        assertEquals("a song that was found stays known", listOf(listOf(2, 3), listOf(2)), soundcloud.lookups)
    }

    @Test fun aLookupAlsoAsksForTheBareLikesThatFollow() = runBlocking {
        // for each song that is gone the list is read on by one more like, and here that one is gone as well
        val gone = LikesWithGaps((1..200).toList(), (100..150).toSet()) { emptyList() }
        assertEquals((1..99) + 151, SoundCloudBackend(session, gone).songsPage(0, 100).map { it.id.toInt() })
        assertEquals(listOf((100..149).toList(), listOf(150)), gone.lookups)
        // those that were found stay known, so when the list is read anew the next ones get their room
        val found = LikesWithGaps((1..200).toList(), (100..200).toSet()) { it - 100 }
        val backend = SoundCloudBackend(session, found)
        repeat(2) { backend.songsPage(0, 100); backend.deletePlaylist("9") }
        assertEquals(listOf((100..149).toList(), listOf(100) + (150..198)), found.lookups)
        val full = LikesWithGaps((1..200).toList(), (51..200).toSet())
        SoundCloudBackend(session, full).songsPage(0, 100)
        assertEquals("a full request brings no other", listOf((51..100).toList()), full.lookups)
    }

    @Test fun aRefusedLookupIsNotRepeatedAndTheOthersGoOn() = runBlocking {
        val soundcloud = LikesWithGaps((1..260).toList(), (1..260).toSet()) { ids -> if (1 in ids) throw SoundCloudRefusedException("gone", gone = true) else ids }
        val backend = SoundCloudBackend(session, soundcloud)
        repeat(2) { assertEquals((51..260).toList(), backend.likes()) }
        assertEquals((1..260).toList(), soundcloud.lookups.flatten().sorted())
    }

    @Test fun aRateLimitLeavesSoundCloudAloneAndCostsOnlyTheBareLikes() = runBlocking {
        val liked = (1..600).toList()
        val bare = liked.filter { it % 2 == 0 }.toSet()
        var limited = true
        val soundcloud = LikesWithGaps(liked, bare) { ids -> if (limited) throw SoundCloudRateLimitException() else ids }
        val backend = SoundCloudBackend(session, soundcloud)
        assertEquals(liked - bare, backend.likes())
        assertEquals("a few requests at a time, and none after a refusal", 4, soundcloud.lookups.size)
        assertEquals((1..199 step 2).toList(), backend.songsPage(0, 100).map { it.id.toInt() })
        backend.deletePlaylist("9")
        assertEquals(liked - bare, backend.likes())
        assertEquals("nothing is looked up while the limit lasts", 4, soundcloud.lookups.size)
        val soon = SoundCloudBackend(session, soundcloud, listingMs = 50)
        assertEquals(liked - bare, soon.likes())
        limited = false
        delay(200)
        assertEquals(liked, soon.likes())
    }

    @Test fun readersAtTheSameTimeShareOneLookup() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        val soundcloud = LikesWithGaps(listOf(1, 2), setOf(2)) { asked.complete(Unit); goOn.await(); it }
        val backend = SoundCloudBackend(session, soundcloud)
        val readers = listOf(async { backend.likes() }, async { backend.songsPage(0, 100).map { it.id.toInt() } }, async { backend.likes() })
        asked.await()
        // as far as the others get in the meantime
        repeat(50) { yield() }
        goOn.complete(Unit)
        assertEquals(List(3) { listOf(1, 2) }, readers.awaitAll())
        assertEquals(listOf(listOf(2)), soundcloud.lookups)
    }

    @Test fun aReaderOfTheFirstPageDoesNotWaitForTheSongsOfTheWholeList() = runBlocking {
        val answers = Channel<Unit>(Channel.UNLIMITED)
        val soundcloud = LikesWithGaps((1..1000).toList(), (1..1000).toSet()) { answers.receive(); it }
        val backend = SoundCloudBackend(session, soundcloud)
        val all = async { backend.likes() }
        while (soundcloud.lookups.size < 4) yield()
        val page = async { backend.songsPage(0, 100).map { it.id.toInt() } }
        repeat(4) { answers.send(Unit) }
        assertEquals((1..100).toList(), withTimeout(5000) { page.await() })
        assertFalse(all.isCompleted)
        repeat(16) { answers.send(Unit) }
        assertEquals((1..1000).toList(), all.await())
        assertEquals(20, soundcloud.lookups.size)
    }

    @Test fun aConnectionLostForAMomentCostsNoSongs() = runTest {
        var lookups = 0
        val soundcloud = LikesWithGaps((1..1000).toList(), (1..1000).toSet()) { ids -> if (++lookups == 6) throw IOException("connection lost") else ids }
        assertEquals((1..1000).toList(), SoundCloudBackend(session, soundcloud).likes())
        assertEquals(21, soundcloud.lookups.size)
    }

    @Test fun onlyTheLookupThatFailedIsTriedAgain() = runTest {
        var down = true
        val soundcloud = LikesWithGaps((1..120).toList(), (2..120).toSet()) { ids -> if (down && 52 in ids) throw IOException("connection lost") else ids }
        val backend = SoundCloudBackend(session, soundcloud)
        assertEquals((1..51) + (102..120), backend.likes())
        down = false
        assertEquals((1..120).toList(), backend.likes())
        assertEquals(listOf(2, 52, 102, 52, 52), soundcloud.lookups.map { it.first() })
    }

    @Test fun aReadThatCannotLookSongsUpDoesNotKeepTrying() = runTest {
        val soundcloud = LikesWithGaps((1..450).toList(), (2..450).toSet()) { throw IOException("connection lost") }
        val backend = SoundCloudBackend(session, soundcloud)
        assertEquals(listOf(1), backend.likes())
        assertEquals("a few requests at a time, each of them twice, and none after one failed", 4 * 2, soundcloud.lookups.size)
        assertEquals(listOf(1), backend.songsPage(0, 100).map { it.id.toInt() })
        assertEquals("what is read on for a full page isn't looked up either", (4 + 2) * 2, soundcloud.lookups.size)
    }

    @Test fun afterThreeReadsInARowWithoutAnAnswerNoSongIsLookedUpForAWhile() = runTest {
        var read = 0
        // the third read gets one of its two answers, and the count starts again
        val soundcloud = LikesWithGaps((1..60).toList(), (2..60).toSet()) { ids -> if (read == 3 && 2 in ids) ids else throw IOException("unavailable") }
        val backend = SoundCloudBackend(session, soundcloud)
        val lookups = (1..8).map { read = it; backend.likes(); soundcloud.lookups.size }
        assertEquals(listOf(4, 8, 11, 13, 15, 17, 17, 17), lookups)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun aLookupThatHangsHoldsBackTheKnownSongsOnceAndNotForLong() = runTest {
        // one more like, which soundcloud took but doesn't list yet, needs its song looked up as well
        val pending = SoundCloudPendingLikes().apply { set("42", "track:9", PendingLike(true, sentAt = System.currentTimeMillis())) }
        val soundcloud = LikesWithGaps(listOf(1, 2), setOf(2)) { awaitCancellation() }
        val backend = SoundCloudBackend(session, soundcloud, pending = pending)
        assertEquals(listOf(1), backend.likes())
        assertTrue("$currentTime", currentTime in 1..10_000)
        val waited = currentTime
        assertEquals(listOf(1), backend.likes())
        assertEquals("the next read doesn't wait for it again", waited, currentTime)
        assertEquals(1, soundcloud.lookups.size)
    }

    @Test fun aReadThatIsCancelledLeavesTheLookupToTheNext() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        val soundcloud = LikesWithGaps(listOf(1, 2), setOf(2)) { if (asked.complete(Unit)) awaitCancellation() else it }
        val backend = SoundCloudBackend(session, soundcloud)
        val reading = launch { backend.likes(); fail("nobody waits for this any more") }
        asked.await()
        reading.cancelAndJoin()
        assertEquals(listOf(1, 2), backend.likes())
    }

    @Test fun aLikeWithoutASongKeepsItsHeart() = runBlocking {
        val soundcloud = LikesWithGaps(listOf(1, 2), setOf(2)) { emptyList() }
        assertEquals(setOf("2"), SoundCloudBackend(session, soundcloud).likedSongIds(listOf("2", "3")))
        val backend = SoundCloudBackend(session, soundcloud)
        assertEquals(setOf("1", "2"), backend.starredIds())
        assertEquals("a heart doesn't need the song", emptyList<List<Int>>(), soundcloud.lookups)
        assertEquals(listOf(1), backend.likes())
        assertEquals(setOf("2"), backend.likedSongIds(listOf("2", "3")))
    }

    @Test fun likesOfWhichNoSongCouldBeLoadedAreNoEmptyList() = runTest {
        var down = true
        val backend = SoundCloudBackend(session, LikesWithGaps(listOf(1, 2), setOf(1, 2)) { if (down) throw IOException("connection lost") else emptyList() })
        try { backend.starredSongs(); fail("the songs on screen would go") } catch (_: IOException) { }
        down = false
        assertEquals("soundcloud no longer has any of them", emptyList<Int>(), backend.likes())
    }

    @Test fun pendingLikesSurviveARestartAndSettleOnceSoundCloudAgrees() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("aurora-sc-likes-").toFile()
        try {
            SoundCloudPendingLikes(dir).set("42", "track:9", PendingLike(true))
            val backend = SoundCloudBackend(session, SoundCloudTransport { path ->
                if (path != "/users/42/track_likes?limit=200") error(path)
                JsonParser.parseString("""{"collection":[{"track":${track(9)}}]}""")
            }, pending = SoundCloudPendingLikes(dir))
            assertEquals(listOf("9"), backend.allSongs().map { it.id })
            assertTrue(SoundCloudPendingLikes(dir).of("42").isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun onlyVerifyingCanOpenTheBotCheckAndOnlyOnce() {
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"exp":4102444800}""".toByteArray())
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val text = if (chain.request().url.host == "soundcloud.com") """<script src="https://a-v2.sndcdn.com/assets/app.js">"""
                else """client_id:"abcdefghijklmnopqrstuvwxyz012345""""
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(text.toResponseBody()).build()
        }.build()
        val prompts = mutableListOf<Boolean>()
        val client = SoundCloudClient({ SoundCloudWebSession("oauth_token=h.$payload.s") }, http = http, browser = SoundCloudBrowser { _, _, _, _, _, _, prompt ->
            prompts += prompt
            403 to """{"url":"https://geo.captcha-delivery.com/captcha/?cid=x"}"""
        })
        assertThrows(SoundCloudCheckException::class.java) { runBlocking { client.send("POST", "/tracks/9/comments") } }
        assertThrows(SoundCloudCheckException::class.java) { runBlocking { client.sendWithCheck("PUT", "/users/42/track_likes/9") } }
        assertEquals(listOf(false, true), prompts)
    }

    @Test fun followsWaitTooAndVerifyingSendsWhatWaited() = runBlocking {
        val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
        val pending = SoundCloudPendingLikes()
        val backend = SoundCloudBackend(session, object : SoundCloudTransport {
            override suspend fun get(path: String) = JsonParser.parseString(when (path) {
                "/users/42/followings?limit=200" -> """{"collection":[]}"""
                "/users/7" -> """{"id":7,"username":"uploader"}"""
                else -> error(path)
            })
            override suspend fun send(method: String, path: String, body: com.google.gson.JsonObject?, form: Map<String, String>?): com.google.gson.JsonElement =
                throw SoundCloudCheckException()
            override suspend fun sendWithCheck(method: String, path: String): com.google.gson.JsonElement {
                sent += "$method $path"
                return JsonParser.parseString("{}")
            }
        }, pending = pending)
        backend.setStarred("7", true, "artist")
        withTimeout(5000) { pending.syncStatuses.first { it["42"] == SoundCloudSyncStatus.VERIFICATION_REQUIRED } }
        assertEquals(listOf("uploader"), backend.allArtists().map { it.name })
        assertTrue(backend.verify())
        assertEquals(listOf("POST /me/followings/7"), sent)
    }
    private val playable = """{"id":5,"policy":"ALLOW","monetization_model":"NOT_APPLICABLE","track_authorization":"auth-5","duration":30000,"full_duration":200000,"permalink_url":"https://soundcloud.com/uploader/track","user":{"id":7},"media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/x","preset":"aac_160k","quality":"sq","format":{"protocol":"hls"}}]}}"""

    @Test fun playEventsCarryTheTrackAuthorizationTheListenerAndTheOwner() {
        val event = SoundCloudBackend.playEvent(JsonParser.parseString(playable).asJsonObject, "42", 1500, now = 99).getAsJsonArray("events").single().asJsonObject
        assertEquals("audio", event.string("event"))
        val payload = event.obj("payload")
        listOf("action" to "play", "track" to "soundcloud:tracks:5", "track_owner" to "soundcloud:users:7", "user" to "soundcloud:users:42",
            "track_authorization" to "auth-5", "policy" to "ALLOW", "preset" to "aac_160k", "url" to "https://soundcloud.com/uploader/track",
        ).forEach { (key, value) -> assertEquals(key, value, payload.string(key)) }
        assertEquals(200000, payload.get("track_length").asInt)
        assertEquals(1500, payload.get("playhead_position").asLong)
        assertEquals(46941, payload.get("client_id").asInt)
        assertEquals(99, payload.get("ts").asLong)
    }

    @Test fun historyTakesEachPlayOnceAsItStartsOnTheAccountThatOwnsIt() = runBlocking {
        val friend = Session(SoundCloudClient.WEB, "friend", "", "friend-reference", ServerType.SOUNDCLOUD, "43")
        val mine = Recorder { if (it == "/tracks/5") playable else error(it) }
        val theirs = Recorder { error(it) }
        val merged = MergedBackend(listOf(SoundCloudBackend(friend, theirs), SoundCloudBackend(session, mine)), friend)
        val song = Song(mergeNamespace(session) + MERGE_NAMESPACE_SEP + "5", "Track", "Artist", "", "", 200,
            playbackSource = PlaybackSourceIdentity.fromSession(session, ""))
        val reports = mutableListOf<Pair<PlaybackReportTarget, PlaybackReport>>()
        val tracker = PlaybackReportTracker(merged::playbackReportTarget, { target, report -> reports += target to report })
        fun at(second: Long, position: Long, state: PlaybackReportState = PlaybackReportState.PLAYING, from: Long? = null, again: Boolean = false) =
            tracker.update(PlaybackReportSnapshot(song, position * 1000, 200_000, state), second * 1000, second * 1000, true,
                discontinuity = from != null, newOccurrence = again, endingPositionMs = from?.times(1000))
        (0L..40L).forEach { at(it, it) }
        at(41, 41, PlaybackReportState.PAUSED)
        at(50, 41)
        at(51, 120, from = 42)
        at(52, 121)
        at(53, 0, from = 122, again = true)
        reports.forEach { (target, report) -> target.send(report) }
        assertTrue(PlaybackReportEvent.SCROBBLE in reports.map { it.second.event })
        withTimeout(5_000) { while (mine.writes.size < 4) delay(10) }
        delay(100)
        var started = 0
        var recorded = 0
        for (write in mine.writes) {
            when {
                write.startsWith("POST /me {") && "\"action\":\"play\"" in write && "soundcloud:tracks:5" in write -> started++
                write == "POST /me/play-history {\"track_urn\":\"soundcloud:tracks:5\"}" -> recorded++
                else -> fail("Unexpected history write: $write")
            }
            assertTrue("A history entry must follow its play event", recorded <= started)
        }
        assertEquals(2, started)
        assertEquals(2, recorded)
        assertTrue(theirs.writes.isEmpty())
    }

    @Test fun guestsLeaveNoHistory() = runBlocking {
        val api = Recorder { error(it) }
        SoundCloudBackend(Session.guest(ServerType.SOUNDCLOUD, "Guest"), api)
            .reportPlayback(PlaybackReport(Song("5", "Track", "Artist", "", "", 200), "play", PlaybackReportEvent.START, PlaybackReportState.PLAYING, 0, 200_000, 0, 0))
        delay(100)
        assertTrue(api.writes.isEmpty())
    }

    @Test fun anExpiredLoginRefreshesBeforeThePlayIsSent() = runBlocking {
        fun jwt(exp: Long) = "h." + Base64.getUrlEncoder().withoutPadding().encodeToString("""{"exp":$exp}""".toByteArray()) + ".s"
        val stale = jwt(1)
        val fresh = jwt(4102444800)
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
            if (request.url.host == "api-v2.soundcloud.com") {
                assertEquals("OAuth $fresh", request.header("Authorization"))
                return@addInterceptor response.body(playable.toResponseBody()).build()
            }
            assertEquals("https://soundcloud.com/n/api/refresh-token", request.url.toString())
            assertTrue("oauth_refresh_token=r1" in request.header("Cookie").orEmpty())
            response.addHeader("Set-Cookie", "oauth_token=$fresh; Path=/").addHeader("Set-Cookie", "oauth_refresh_token=r2; Path=/")
                .body("".toResponseBody()).build()
        }.build()
        val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
        var saved: SoundCloudWebSession? = null
        val client = SoundCloudClient({ SoundCloudWebSession("oauth_token=$stale; oauth_refresh_token=r1") }, { saved = it }, http,
            browser = SoundCloudBrowser { _, method, url, token, body, _, _ ->
                sent += "$method ${url.substringBefore('?')} $body ${token == fresh}"
                (if (token == fresh) 201 else 401) to "{}"
            }, savedClientId = { "abcdefghijklmnopqrstuvwxyz012345" })
        SoundCloudBackend(session, client)
            .reportPlayback(PlaybackReport(Song("5", "Track", "Artist", "", "", 200), "play", PlaybackReportEvent.START, PlaybackReportState.PLAYING, 0, 200_000, 0, 0))
        withTimeout(5_000) { while (sent.size < 2) delay(10) }
        assertTrue(sent[0], sent[0].startsWith("POST https://api-v2.soundcloud.com/me {") && sent[0].endsWith("true"))
        assertEquals("""POST https://api-v2.soundcloud.com/me/play-history {"track_urn":"soundcloud:tracks:5"} true""", sent[1])
        assertEquals(fresh, saved?.token)
    }

    @Test fun idleVerificationSkipsAccountProbes() = runBlocking {
        assertTrue(SoundCloudBackend(session, SoundCloudTransport { error("No work to verify") }).verify())
    }

    @Test fun followsAreTheAccountsFollowingsAndAGuestKeepsThemInAurora() = runBlocking {
        val backend = SoundCloudBackend(session, SoundCloudTransport { path ->
            JsonParser.parseString(when (path) {
                "/users/42/followings?limit=200" -> """{"collection":[{"id":7,"username":"uploader","avatar_url":"https://i1.sndcdn.com/avatars-b-large.jpg"}],"next_href":null}"""
                else -> error(path)
            })
        })
        assertTrue(backend.followsOnServer("7"))
        assertEquals(listOf("7" to "uploader"), backend.followedArtists().map { it.id to it.name })
        val guest = SoundCloudBackend(Session.guest(ServerType.SOUNDCLOUD, "Guest"), SoundCloudTransport { error(it) })
        assertFalse(guest.followsOnServer("7"))
        assertTrue(guest.followedArtists().isEmpty())
    }

}
