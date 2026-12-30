package com.aurora.music.data

import com.aurora.music.data.remote.AppleMusicTransport
import com.aurora.music.data.remote.SoundCloudClient
import com.aurora.music.data.remote.SoundCloudTransport
import com.aurora.music.data.remote.SpotifyGraphql
import com.aurora.music.data.remote.SpotifyGraphqlException
import com.aurora.music.data.remote.YouTubeMusicClient
import com.aurora.music.data.remote.YouTubeMusicTransport
import com.aurora.music.data.remote.YouTubeMusicWebSession
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Playlist
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.Base64

class PlaylistCoversTest {
    private val dir = Files.createTempDirectory("aurora-covers-").toFile()
    @After fun clean() { dir.deleteRecursively() }

    private var now = 0L
    private fun store(folder: File = dir) = PlaylistCovers(folder, { "file://$it" }, { now })
    private fun picture(mark: Int, size: Int = 40) = CoverImage(ByteArray(size) { mark.toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte() })
    private fun kept(folder: File = dir) = File(folder, "playlist_covers").listFiles().orEmpty().size
    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    @Test fun aCoverSurvivesARestartAndLeavesNothingBehindWhenItGoes() = runBlocking {
        store().set("a", picture(1))
        val again = store()
        val first = again.url("a")!!
        assertArrayEquals(picture(1).jpeg, File(first.removePrefix("file://")).readBytes())
        again.set("a", picture(2))
        assertNotEquals("a new picture has a new address", first, again.url("a"))
        assertEquals(1, kept())
        // two playlists with one picture share it
        again.set("b", picture(2))
        again.set("a", null)
        assertEquals(1, kept())
        assertNull(again.url("a"))
        again.set("b", null)
        assertEquals(0, kept())
        assertNull(store().url("b"))
    }

    @Test fun aLocalPlaylistRemembersWhenItsCoverChangedOrWent() = runBlocking {
        now = 100
        val covers = store()
        covers.set("local-pl-1", picture(1))
        covers.set("s::p", picture(1))
        now = 200
        covers.set("local-pl-1", picture(1))
        val index = File(dir, "playlist_covers.json")
        assertTrue(index.readText(), Regex("""\{"local-pl-1":"[0-9a-f]{64}@100","s::p":"[0-9a-f]{64}"}""").matches(index.readText()))
        covers.set("local-pl-1", null)
        covers.set("s::p", null)
        assertEquals("""{"local-pl-1":"@200"}""", index.readText())
        assertEquals(0, kept())
        assertFalse(store().has("local-pl-1"))
        assertEquals(200L, store().copied("local-pl-1")!!.at)
        // a clock that went back
        now = 50
        covers.set("local-pl-1", picture(2))
        assertTrue(index.readText().endsWith("""@201"}"""))
        covers.forget("local-pl-1")
        assertEquals("{}", index.readText())
        assertEquals(0, kept())
    }

    @Test fun onlySmallJpegsAreCovers() {
        assertTrue(runCatching { CoverImage("GIF89a".toByteArray()) }.isFailure)
        assertTrue(runCatching { picture(1, CoverImage.MAX_BYTES + 1) }.isFailure)
        val tried = mutableListOf<Pair<Int, Int>>()
        val fitted = CoverImage.fitting(4000) { edge, quality -> tried += edge to quality; if (edge > 800) ByteArray(300_000) else picture(1, 1000).jpeg }
        assertEquals(1000, fitted.jpeg.size)
        assertEquals(listOf(1000 to 92, 1000 to 85, 1000 to 75, 1000 to 60, 750 to 92), tried)
        CoverImage.fitting(50) { edge, _ -> assertEquals("a small picture is drawn larger", CoverImage.MIN_EDGE, edge); picture(1).jpeg }
        assertTrue("it gives up rather than going round for ever", runCatching { CoverImage.fitting(4000) { _, _ -> ByteArray(CoverImage.MAX_BYTES + 1) } }.isFailure)
    }

    @Test fun aPictureIsReadLargeEnoughForItsShorterSide() {
        for ((size, sample) in listOf((4032 to 3024) to 2, (1080 to 2400) to 1, (900 to 700) to 1, (12_000 to 8000) to 8, (400 to 90_000) to 2)) {
            assertEquals("$size", sample, CoverImage.sample(size.first, size.second))
            assertEquals("$size", sample, CoverImage.sample(size.second, size.first))
        }
    }

    @Test fun whatAServiceTookIsShownUntilItsOwnListsCatchUp() = runBlocking {
        val covers = store()
        covers.set("a", picture(1))
        covers.sent("a", picture(2))
        assertFalse(covers.has("a"))
        assertTrue(covers.url("a")!!.startsWith("file://"))
        now += 11 * 60_000
        assertNull(covers.url("a"))
        covers.set("b", picture(3))
        assertEquals("the one nothing shows any more is gone", 1, kept())
    }

    @Test fun aBackupBringsCoversBackAndCanBeUndone() = runBlocking {
        val covers = store()
        covers.set("a", picture(1))
        covers.set("b", picture(2))
        val saved = covers.exportBackup(null)!!
        val elsewhere = Files.createTempDirectory("aurora-covers-").toFile()
        try {
            val other = store(elsewhere)
            other.set("a", picture(9))
            other.set("c", picture(8))
            val before = listOf("a", "b", "c").map(other::url)
            val undo = other.restoreBackup(saved)
            assertArrayEquals(picture(1).jpeg, other.image("a")!!.jpeg)
            assertArrayEquals(picture(2).jpeg, other.image("b")!!.jpeg)
            assertArrayEquals("one the backup doesn't know stays", picture(8).jpeg, other.image("c")!!.jpeg)
            assertTrue(undo())
            assertEquals(before, listOf("a", "b", "c").map(other::url))
            assertArrayEquals(picture(9).jpeg, other.image("a")!!.jpeg)
            assertTrue(runCatching { other.restoreBackup("""{"a":"bm90IGEgcGljdHVyZQ=="}""") }.isFailure)
            assertArrayEquals("a broken backup changes nothing", picture(9).jpeg, other.image("a")!!.jpeg)
        } finally { elsewhere.deleteRecursively() }
        assertNull(store(File(dir, "empty").apply { mkdirs() }).exportBackup(null))
    }

    @Test fun aPlaylistHasOneKeyAloneAndInAMergedLibrary() {
        val ns = mergeNamespace(navidrome)
        assertEquals("$ns${MERGE_NAMESPACE_SEP}p", PlaylistCovers.key(ns, "p"))
        assertEquals("$ns${MERGE_NAMESPACE_SEP}p", PlaylistCovers.key("other", "$ns${MERGE_NAMESPACE_SEP}p"))
        for (own in listOf("local-pl-1", "${GuestLikes.DEVICE_PLAYLIST}1")) {
            assertEquals(own, PlaylistCovers.key(ns, own))
            assertEquals(own, PlaylistCovers.key("other", "$ns${MERGE_NAMESPACE_SEP}$own"))
        }
    }

    // what each service is sent

    private val soundCloud = Session(SoundCloudClient.WEB, "listener", "", "reference", ServerType.SOUNDCLOUD, "42")
    private val apple = Session("https://music.apple.com", "listener", "", "reference", ServerType.APPLE_MUSIC, "7")
    private val spotify = Session(SpotifyWebBackend.SERVER, "Listener", SpotifyWebBackend.WEB_PLAYER, "reference", ServerType.SPOTIFY, "listener")
    private val youTube = Session("https://music.youtube.com", "Listener", "", "reference", ServerType.YOUTUBE_MUSIC, "@listener")

    private inner class SoundCloudWrites(val fails: Boolean = false) : SoundCloudTransport {
        val sent = mutableListOf<Pair<String, JsonObject?>>()
        override suspend fun get(path: String): JsonElement = error(path)
        override suspend fun send(method: String, path: String, body: JsonObject?, form: Map<String, String>?): JsonElement {
            sent += "$method $path" to body
            if (fails) throw IOException("no")
            return json("""{"id":77}""")
        }
    }

    @Test fun soundCloudTakesACoverAsTextAndNeverGivesItBack() = runBlocking {
        val api = SoundCloudWrites()
        val backend = SoundCloudBackend(soundCloud, api)
        assertEquals(CoverHome(ServerType.SOUNDCLOUD), backend.playlistCoverHome("77", ""))
        assertTrue(backend.setPlaylistCover("77", picture(1)))
        val (call, body) = api.sent.single()
        assertEquals("PUT /playlists/soundcloud:playlists:77/artwork", call)
        assertEquals(setOf("image_data"), body!!.keySet())
        assertArrayEquals(picture(1).jpeg, Base64.getDecoder().decode(body["image_data"].asString))
        assertFalse(backend.setPlaylistCover("77", null))
        assertEquals(1, api.sent.size)
    }

    @Test fun appleCoversStayHereWithOrWithoutASubscription() = runBlocking {
        val backend = AppleMusicBackend(apple, object : AppleMusicTransport {
            override suspend fun get(path: String): JsonObject = error(path)
            override suspend fun storefront() = "us"
        })
        for (id in listOf("p.MIX", "${GuestLikes.DEVICE_PLAYLIST}1")) assertEquals(CoverHome(ServerType.APPLE_MUSIC, stays = true), backend.playlistCoverHome(id, ""))
    }

    @Test fun spotifyGetsThePictureThenThePlaylistThatShowsIt() = runBlocking {
        val steps = mutableListOf<String>()
        var refuses = false
        val backend = SpotifyWebBackend(spotify, object : SpotifyGraphql {
            override suspend fun query(operation: String, variables: JsonObject): JsonObject = error("unused")
            override suspend fun spclient(path: String, body: JsonObject?): JsonObject {
                steps += "$path $body"
                return json(if (path.endsWith("register-image")) """{"picture":"q83v"}""" else "{}")
            }
            override suspend fun picture(jpeg: ByteArray): JsonObject {
                if (refuses) throw SpotifyGraphqlException("no", 403)
                steps += "picture ${jpeg.size}"
                return json("""{"uploadToken":"tok"}""")
            }
        }) { it }
        assertTrue(backend.setPlaylistCover("p1", picture(1)))
        assertEquals(3, steps.size)
        assertEquals("picture 40", steps[0])
        assertEquals("""/playlist/v2/playlist/p1/register-image {"uploadToken":"tok"}""", steps[1])
        assertTrue(steps[2], steps[2].startsWith("/playlist/v2/playlist/p1/changes ") && "\"picture\":\"q83v\"" in steps[2])
        steps.clear()
        assertTrue(backend.setPlaylistCover("p1", null))
        assertTrue(steps.single(), "LIST_PICTURE" in steps.single())
        steps.clear()
        refuses = true
        assertFalse(backend.setPlaylistCover("p1", picture(1)))
        assertTrue("a refused picture changes no playlist", steps.isEmpty())
        assertTrue(backend.playlistCoverHome("p1", "https://i.scdn.co/image/ab67706c0000da84f").removable)
        assertFalse("the mosaic isn't the listener's", backend.playlistCoverHome("p1", "https://mosaic.scdn.co/640/ab67616d").removable)
    }

    @Test fun youTubeMusicNamesTheUploadedPictureInAnEdit() = runBlocking {
        val edits = mutableListOf<JsonObject>()
        val backend = YouTubeMusicBackend(youTube, object : YouTubeMusicTransport {
            override suspend fun request(endpoint: String, body: JsonObject): JsonObject {
                assertEquals("browse/edit_playlist", endpoint)
                edits += body
                return json("""{"status":"STATUS_SUCCEEDED"}""")
            }
            override suspend fun picture(jpeg: ByteArray) = "blob${jpeg.size}"
        })
        assertTrue(backend.setPlaylistCover("VLPL1", picture(1)))
        assertTrue(backend.setPlaylistCover("PL1", null))
        val key = """{"type":"PLAYLIST_IMAGE_TYPE_CUSTOM_THUMBNAIL","name":"studio_square_thumbnail"}"""
        assertEquals(listOf("PL1", "PL1"), edits.map { it["playlistId"].asString })
        assertEquals("""[{"action":"ACTION_SET_CUSTOM_THUMBNAIL","addedCustomThumbnail":{"playlistScottyEncryptedBlobId":"blob40","imageKey":$key}}]""", edits[0]["actions"].toString())
        assertEquals("""[{"action":"ACTION_REMOVE_CUSTOM_THUMBNAIL","deletedCustomThumbnail":$key}]""", edits[1]["actions"].toString())
    }

    private fun google(asked: MutableList<Pair<Request, ByteArray>>, code: (Int) -> Int = { 200 }, answer: (Int) -> Pair<Map<String, String>, String>) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        asked += request to Buffer().also { request.body?.writeTo(it) }.readByteArray()
        val (headers, body) = answer(asked.size)
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code(asked.size)).message("OK").apply { headers.forEach { (name, value) -> header(name, value) } }
            .body(body.toResponseBody()).build()
    }.build()

    private val login = YouTubeMusicWebSession("SAPISID=fixture; __Secure-3PAPISID=fixture", "visitor")

    @Test fun aYouTubeUploadAsksForAPlaceAndSendsEverythingThere() = runBlocking {
        val asked = mutableListOf<Pair<Request, ByteArray>>()
        val client = YouTubeMusicClient({ login }, google(asked) { step ->
            if (step == 1) mapOf("X-Goog-Upload-URL" to "https://evil.example/take?upload_id=u1&upload_protocol=resumable") to "" else emptyMap<String, String>() to """{"encryptedBlobId":"blob"}"""
        })
        assertEquals("blob", client.picture(picture(1).jpeg))
        val (start, send) = asked.map { it.first }
        assertEquals("start", start.header("X-Goog-Upload-Command"))
        assertEquals("40", start.header("X-Goog-Upload-Header-Content-Length"))
        assertEquals(0, asked[0].second.size)
        assertEquals("upload, finalize", send.header("X-Goog-Upload-Command"))
        assertEquals("0", send.header("X-Goog-Upload-Offset"))
        assertEquals("u1", send.url.queryParameter("upload_id"))
        assertEquals("the login only goes to youtube", setOf("music.youtube.com"), asked.map { it.first.url.host }.toSet())
        assertArrayEquals(picture(1).jpeg, asked[1].second)
    }

    @Test fun aRefusedPlaylistEditIsSentOnceMoreWithoutTheAccountsName() = runBlocking {
        val named = YouTubeMusicWebSession("SAPISID=fixture; __Secure-3PAPISID=fixture", "visitor", "account")
        val asked = mutableListOf<Pair<Request, ByteArray>>()
        fun user(at: Int) = json(asked[at].second.decodeToString()).getAsJsonObject("context").getAsJsonObject("user")
        YouTubeMusicClient({ named }, google(asked, { if (it == 1) 400 else 200 }) { emptyMap<String, String>() to "{}" }).request("browse/edit_playlist", JsonObject())
        assertEquals(listOf(true, false), listOf(0, 1).map { user(it).has("onBehalfOfUser") })
        for ((login, endpoint) in listOf(named to "browse", YouTubeMusicWebSession("SAPISID=fixture", "visitor", "account", pageId = "brand") to "browse/edit_playlist")) {
            asked.clear()
            assertTrue(runCatching { YouTubeMusicClient({ login }, google(asked, { 400 }) { emptyMap<String, String>() to "{}" }).request(endpoint, JsonObject()) }.isFailure)
            assertEquals(1, asked.size)
        }
    }

    @Test fun aYouTubeCoverNeedsAClearYes() = runBlocking {
        for (status in listOf("", "STATUS_FAILED")) assertFalse(YouTubeMusicBackend(youTube, object : YouTubeMusicTransport {
            override suspend fun request(endpoint: String, body: JsonObject) = json("""{"status":"$status"}""")
            override suspend fun picture(jpeg: ByteArray) = "blob"
        }).setPlaylistCover("PL1", picture(1)))
    }

    @Test fun aYouTubeUploadThatIsNotTakenSaysSo() = runBlocking {
        assertTrue(runCatching { YouTubeMusicClient({ login }, google(mutableListOf()) { emptyMap<String, String>() to "" }).picture(picture(1).jpeg) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { YouTubeMusicClient({ login }, google(mutableListOf()) { mapOf("X-GUploader-UploadID" to "u1") to "<html>" }).picture(picture(1).jpeg) }.exceptionOrNull() is IOException)
    }

    // the library with covers on top

    private inner class Source(val session: Session, var home: CoverHome = CoverHome(), var takes: Boolean = true, val art: String = "https://server/cover", val reachable: Boolean = true) {
        val sent = mutableListOf<Pair<String, CoverImage?>>()
        val backend = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { proxy, method, args ->
            when (method.name) {
                "getSession" -> session
                "allPlaylists" -> listOf(Playlist("p", "Mix", "", art, 0, 0), Playlist("q", "Other", "", "https://server/other", 0, 0))
                "detail" -> if (!reachable) null else DetailData(DetailInfo("Mix", "", art, 0, false, 0, "Playlist", editable = true), emptyList())
                "playlistCoverHome" -> home
                "setPlaylistCover" -> takes.also { if (it) sent += args[0] as String to args[1] as CoverImage? }
                "deletePlaylist" -> true
                "getAcceptsForeignTracks", "getSupportsOfflineBrowsing" -> false
                "playbackSourceIdentity" -> PlaybackSourceIdentity.fromSession(session, "")
                "playbackCollectionIdentity" -> null
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args[0]
                "toString" -> "Source"
                else -> error("Unexpected ${method.name}")
            }
        } as MediaBackend
    }

    private fun library(source: () -> MediaBackend?, covers: PlaylistCovers?, offline: () -> Boolean = { false }) =
        MusicRepository(source, DownloadManager(File(dir, "music").apply { mkdirs() }, { "file://$it" }, { null }), offlineProvider = offline, playlistCovers = covers)
    private suspend fun MusicRepository.cover(id: String = "p") = allPlaylists().first { it.id == id }.coverUrl

    private val navidrome = Session("https://music.example", "me", "salt", "token", ServerType.SUBSONIC)

    @Test fun aServersPlaylistWearsTheCoverKeptHereEverywhere() = runBlocking {
        val source = Source(navidrome)
        val covers = store()
        val repository = library({ source.backend }, covers)
        assertEquals(CoverHome(), repository.coverHome("p"))
        assertTrue(repository.setPlaylistCover("p", picture(1)))
        val shown = repository.cover()
        assertTrue(shown.startsWith("file://"))
        assertEquals("https://server/other", repository.cover("q"))
        assertEquals(shown, repository.detail("playlist", "p")!!.info.artUrl)
        assertTrue("nothing went to the server", source.sent.isEmpty())
        assertTrue(repository.coverHome("p")!!.removable)
        assertTrue(repository.setPlaylistCover("p", null))
        assertEquals("https://server/cover", repository.cover())
        repository.setPlaylistCover("p", picture(1))
        assertTrue(repository.deletePlaylist("p"))
        assertEquals("a deleted playlist takes its cover along", 0, kept())
    }

    @Test fun aServiceThatTakesCoversGetsThemAndARefusalChangesNothing() = runBlocking {
        val source = Source(spotify, CoverHome(ServerType.SPOTIFY), takes = false)
        val covers = store()
        val repository = library({ source.backend }, covers)
        assertFalse(repository.setPlaylistCover("p", picture(1)))
        assertEquals("https://server/cover", repository.cover())
        source.takes = true
        assertTrue(repository.setPlaylistCover("p", picture(1)))
        assertEquals("p", source.sent.single().first)
        assertTrue("shown before spotify's own list has it", repository.cover().startsWith("file://"))
        assertFalse(covers.has(PlaylistCovers.key(mergeNamespace(spotify), "p")))
        now += 11 * 60_000
        assertEquals("https://server/cover", repository.cover())
    }

    @Test fun aCoverThatNeverReachedItsServiceCanStillGo() = runBlocking {
        val source = Source(soundCloud, CoverHome(ServerType.SOUNDCLOUD), takes = false)
        val covers = store()
        covers.set(PlaylistCovers.key(mergeNamespace(soundCloud), "p"), picture(1))
        val repository = library({ source.backend }, covers)
        assertTrue(repository.coverHome("p")!!.removable)
        assertTrue(repository.setPlaylistCover("p", null))
        assertEquals("https://server/cover", repository.cover())
    }

    @Test fun aMergedLibraryAsksTheAccountThePlaylistIsFrom() = runBlocking {
        val server = Source(navidrome)
        val service = Source(spotify, CoverHome(ServerType.SPOTIFY))
        val merged = MergedBackend(listOf(server.backend, service.backend), navidrome)
        val covers = store()
        val repository = library({ merged }, covers)
        val (onServer, onService) = listOf(navidrome, spotify).map { "${mergeNamespace(it)}${MERGE_NAMESPACE_SEP}p" }
        assertEquals(CoverHome(), repository.coverHome(onServer))
        assertEquals(CoverHome(ServerType.SPOTIFY), repository.coverHome(onService))
        assertTrue(repository.setPlaylistCover(onService, picture(1)))
        assertEquals("p", service.sent.single().first)
        assertTrue(repository.setPlaylistCover(onServer, picture(2)))
        assertTrue(server.sent.isEmpty())
        assertEquals("the same cover with the account open alone", covers.url(PlaylistCovers.key(null, onServer)), library({ server.backend }, covers).cover())
    }

    @Test fun aPlexCoverOutlivesItsLogin() = runBlocking {
        val before = Session("https://plex.example", "me", "", "old token", ServerType.PLEX, "machine")
        val after = before.copy(token = "new token")
        assertNotEquals(mergeNamespace(before), mergeNamespace(after))
        val covers = store()
        assertTrue(library({ Source(before).backend }, covers).setPlaylistCover("p", picture(1)))
        val shown = library({ Source(after).backend }, covers).cover()
        assertTrue(shown.startsWith("file://"))
        val merged = library({ MergedBackend(listOf(Source(after).backend, Source(navidrome).backend), navidrome) }, covers)
        assertEquals(shown, merged.ownCover("${mergeNamespace(after)}${MERGE_NAMESPACE_SEP}p"))
        assertNull(merged.ownCover("${mergeNamespace(navidrome)}${MERGE_NAMESPACE_SEP}p"))
    }

    // the copy a downloaded playlist has of its cover

    private suspend fun downloaded(source: Source, covers: PlaylistCovers, change: suspend (MusicRepository) -> Unit, old: ByteArray = "old".toByteArray(), stays: Boolean = false, check: suspend (DownloadManager, MusicRepository) -> Unit) {
        val folder = File(dir, "saved").apply { mkdirs() }
        val copy = File(folder, "col_old.jpg").apply { writeBytes(old) }
        File(folder, "collections.json").writeText(com.google.gson.Gson().toJson(listOf(DownloadedCollection("p", "playlist", "Mix", "", copy.path, listOf("song"),
            source.session.server, null, PlaybackSourceIdentity.fromSession(source.session, "").providerId))))
        val downloads = DownloadManager(folder, { "file://$it" }, { "from $it".byteInputStream() })
        val repository = MusicRepository({ source.backend }, downloads, offlineProvider = { false }, playlistCovers = covers)
        change(repository)
        check(downloads, repository)
        assertEquals("only a copy that is out of date goes", stays, folder.walk().any { it.name == copy.name })
    }

    private fun MusicRepository.downloadedArt() = downloadedLibrary().collections.single { it.id == "p" }.coverUrl

    @Test fun aDownloadedPlaylistGetsTheCoverItsServiceWasGiven() = runBlocking {
        downloaded(Source(spotify, CoverHome(ServerType.SPOTIFY)), store(), { assertTrue(it.setPlaylistCover("p", picture(1))) }) { downloads, repository ->
            now += 11 * 60_000
            val path = downloads.collections.value.single().coverPath
            assertArrayEquals(picture(1).jpeg, File(path).readBytes())
            assertEquals("file://$path", repository.downloadedArt())
        }
    }

    @Test fun aDownloadedPlaylistGoesBackToTheCoverOfItsSource() = runBlocking {
        val covers = store()
        downloaded(Source(navidrome, art = "file:///server/cover"), covers, { repository ->
            assertTrue(repository.setPlaylistCover("p", picture(1)))
            assertEquals("shown in the downloads too", covers.url(PlaylistCovers.key(mergeNamespace(navidrome), "p")), repository.downloadedArt())
            assertTrue(repository.setPlaylistCover("p", null))
        }, old = picture(1).jpeg) { downloads, _ ->
            val back = withTimeout(5_000) { downloads.collections.first { it.single().coverPath.isNotBlank() } }.single()
            assertEquals("from file:///server/cover", File(back.coverPath).readText())
        }
    }

    @Test fun aServersOwnCoverSurvivesTryingAnotherWhileItCannotBeReached() = runBlocking {
        val source = Source(navidrome, reachable = false)
        downloaded(source, store(), {
            assertTrue(it.setPlaylistCover("p", picture(1)))
            assertTrue(it.setPlaylistCover("p", null))
        }, stays = true) { downloads, repository ->
            assertEquals("old", File(downloads.collections.value.single().coverPath).readText())
            assertTrue(repository.downloadedArt().endsWith("col_old.jpg"))
        }
    }

    @Test fun aRemovedCoverDoesNotStayBehindInTheDownload() = runBlocking {
        val source = Source(navidrome, reachable = false)
        downloaded(source, store(), {
            assertTrue(it.setPlaylistCover("p", picture(1)))
            assertTrue(it.setPlaylistCover("p", null))
        }, old = picture(1).jpeg) { downloads, _ -> assertEquals("", downloads.collections.value.single().coverPath) }
    }

    @Test fun aDownloadedPlexPlaylistKeepsItsCoverUnderAnotherAccount() = runBlocking {
        val plex = Session("https://plex.example", "me", "", "token", ServerType.PLEX, "machine")
        downloaded(Source(plex), store(), { assertTrue(it.setPlaylistCover("p", picture(1))) }) { downloads, _ ->
            assertArrayEquals(picture(1).jpeg, File(downloads.collections.value.single().coverPath).readBytes())
        }
    }

    @Test fun offlineACoverShowsButCannotBeChanged() = runBlocking {
        val source = Source(navidrome)
        assertNull(library({ source.backend }, store(), offline = { true }).coverHome("p"))
        assertFalse(library({ source.backend }, store(), offline = { true }).setPlaylistCover("p", picture(1)))
        assertNull(library({ source.backend }, null).coverHome("p"))
    }

    // a playlist from this device that goes to an account

    private fun takesPlaylists(session: Session, home: CoverHome, takes: Boolean, sent: MutableList<String>) =
        Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, args ->
            when (method.name) {
                "getSession" -> session
                "acceptsLikes", "addToPlaylist", "updatePlaylist" -> true
                "createPlaylistWithId" -> "new"
                "playlistCoverHome" -> home
                "setPlaylistCover" -> takes.also { sent += args[0] as String }
                else -> error("Unexpected ${method.name}")
            }
        } as MediaBackend

    @Test fun aCoverGoesAlongWhenItsPlaylistMovesToAnAccount() = runBlocking {
        for ((session, home, takes) in listOf(Triple(soundCloud, CoverHome(ServerType.SOUNDCLOUD), true), Triple(soundCloud, CoverHome(ServerType.SOUNDCLOUD), false),
            Triple(apple, CoverHome(ServerType.APPLE_MUSIC, stays = true), true))) {
            val folder = File(dir, "${session.type}$takes").apply { mkdirs() }
            val covers = store(folder)
            val likes = GuestLikes(folder)
            val old = likes.createPlaylist(session.type, "Mix", emptyList())
            covers.set(old, picture(1))
            val sent = mutableListOf<String>()
            val account = takesPlaylists(session, home, takes, sent)
            assertEquals(1, likes.moveTo(account, pauseMs = 0) { was, id -> covers.moved(was, id, account) })
            assertEquals(if (home.stays) emptyList<String>() else listOf("new"), sent)
            val key = PlaylistCovers.key(mergeNamespace(session), "new")
            assertEquals("kept here unless the service took it", home.stays || !takes, covers.has(key))
            assertTrue("shown either way", covers.url(key) != null)
            assertFalse(covers.has(old))
        }
    }
}
