package com.aurora.music.desktop.platform

import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.DownloadState
import com.aurora.music.data.DownloadedCollection
import com.aurora.music.data.DownloadedSong
import com.aurora.music.data.LocalBackend
import com.aurora.music.data.LocalProfile
import com.aurora.music.data.MergedBackend
import com.aurora.music.data.MusicBrainzAccount
import com.aurora.music.data.MusicBrainzSignIn
import com.aurora.music.data.PlaybackSourceIdentity
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.SubsonicBackend
import com.aurora.music.data.accountKey
import com.aurora.music.data.artwork.ArtworkRequest
import com.aurora.music.data.artwork.ArtworkUrls
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.auth.AccountAuthenticator
import com.aurora.music.desktop.audio.decode.TestAssets
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.R
import com.aurora.music.ui.rating.FakeBrainz
import com.aurora.music.viewmodel.LibraryViewModel
import com.google.gson.Gson
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

class DesktopContainerTest {
    @get:Rule val temp = TemporaryFolder()

    private val paths by lazy { DesktopPaths(File(temp.root, "Roaming"), File(temp.root, "Local")) }
    private val subsonic = Session("http://127.0.0.1:9", "alice", "salt", "token")

    private fun container(web: OkHttpClient? = null, keyring: KeyringNotice = KeyringNotice(), block: suspend DesktopContainer.() -> Unit) {
        val container = DesktopContainer(paths, web = web, keyringNotice = keyring)
        try {
            runBlocking { container.block() }
        } finally {
            container.closeAndJoin()
        }
    }

    private suspend fun <T> Flow<T>.await(predicate: (T) -> Boolean): T = withTimeout(10_000) { first(predicate) }

    private suspend fun DesktopContainer.awaitBackend(predicate: (Any?) -> Boolean) = withTimeout(10_000) {
        while (!predicate(backend)) delay(10)
    }

    @Test fun startsSignedOutWithTheLayoutInPlace() = container {
        assertEquals(false, sessionReady.await { it != null })
        assertNull(backend)
        assertFalse(offline.value)
        assertFalse(noNetwork.value)
        listOf(paths.roaming, paths.cache, paths.downloads, paths.logs, paths.library, paths.staging).forEach { assertTrue(it.path, it.isDirectory) }
        val file = File(temp.root, "Música ü/track #1.flac")
        assertEquals(desktopFileUri(file.path), downloadManager.fileUri(file.path))
        assertTrue(downloadManager.fileUri(file.path).startsWith("file:///"))
        assertEquals(clientInfo, desktopClientInfo)
    }

    @Test fun libraryOpensOnAllAndCanSwitchBackToAnIndividualSource() {
        paths.createDirectories()
        val tracks = listOf("server" to subsonic.server, "spotify" to "https://open.spotify.com").map { (id, server) ->
            val audio = temp.newFile("$id.mp3")
            DownloadedSong(id, "Track $id", "Artist $id", "Album $id", "album-$id", "artist-$id", 60,
                audio.absolutePath, "", serverId = server, liked = true)
        }
        File(paths.downloads, "index.json").writeText(Gson().toJson(tracks))
        val playlists = tracks.map { DownloadedCollection("playlist-${it.id}", "playlist", it.title, "", "", listOf(it.id), it.serverId) }
        File(paths.downloads, "collections.json").writeText(Gson().toJson(playlists))

        container {
            settingsStore.setOfflineMode(true)
            offline.await { it }
            val library = withContext(Dispatchers.Main) { LibraryViewModel(this@container) }
            try {
                val all = library.state.await { !it.loading && it.views.isNotEmpty() && it.likedSongCount > 0 }
                assertEquals(listOf("all", "library", "spotify"), all.views.map { it.id })
                assertEquals("all", all.likedId)
                assertEquals(2, all.likedSongCount)
                assertEquals(tracks.map { it.id }.toSet(), all.songs.map { it.id }.toSet())
                assertEquals(tracks.map { it.albumId }.toSet(), all.albums.map { it.id }.toSet())
                assertEquals(tracks.map { it.artistId }.toSet(), all.artists.map { it.id }.toSet())
                assertEquals(playlists.map { it.id }.toSet(), all.playlists.map { it.id }.toSet())

                withContext(Dispatchers.Main) { library.selectView("spotify") }
                val spotify = library.state.await { !it.loading && it.view == "spotify" && it.likedSongCount == 1 }
                assertEquals("spotify", spotify.likedId)
                assertEquals(listOf("spotify"), spotify.songs.map { it.id })
                withContext(Dispatchers.Main) { library.selectView("all") }
                library.state.await { !it.loading && it.view == "all" && it.likedSongCount == 2 }
            } finally {
                library.viewModelScope.cancel()
            }
        }
    }

    @Test fun whoFollowsThePlayingCoverKeepsTheThemeThatDoesIt() = container {
        suspend fun style() = settingsStore.uiPrefs.first().themeStyle
        keepFollowedLook()
        assertEquals(ThemeStyle.LIGHTS, style())
        desktopSettings.setAccentFollowsPlaying(true)
        keepFollowedLook()
        assertEquals(ThemeStyle.AURORA, style())
        // a theme that was picked is never changed
        settingsStore.setThemeStyle(ThemeStyle.LIGHTS)
        keepFollowedLook()
        assertEquals(ThemeStyle.LIGHTS, style())
        settingsStore.setThemeStyle(ThemeStyle.PAPER)
        keepFollowedLook()
        assertEquals(ThemeStyle.PAPER, style())
    }

    @Test fun localSessionSurvivesARestart() {
        val local = Session("On this device", "Local Library", "", "local", ServerType.LOCAL)
        container {
            sessionReady.await { it != null }
            applySession(local)
            assertTrue(backend is LocalBackend)
            assertTrue(isLocal)
            assertEquals(true, sessionReady.value)
            assertEquals(local.accountKey(), currentAccountKey())
            accountEpoch.await { it == 1 }
        }
        assertTrue(paths.settingsFile.isFile)
        container {
            assertEquals(true, sessionReady.await { it != null })
            assertTrue(backend is LocalBackend)
            assertEquals(0, accountEpoch.value)
            assertEquals(listOf(local), settingsStore.savedSessions.first())
        }
    }

    @Test fun localSignInReplacesOlderLocalSpellings() = container {
        sessionReady.await { it != null }
        val legacy = Session("On this device", "Local library", "", "local", ServerType.LOCAL)
        settingsStore.addSavedSession(legacy)
        settingsStore.addSavedSession(subsonic)
        applySession(authenticator.local())
        assertEquals(listOf(subsonic, AccountAuthenticator.LOCAL_SESSION), settingsStore.savedSessions.first())
    }

    @Test fun credentialsAndTheQueueStayOutOfPlainRoamingFiles() {
        val secret = Session("http://127.0.0.1:9", "alice", "pepper-salt-9", "secret-token-42")
        File(paths.roaming.apply { mkdirs() }, "queue_state.json")
            .writeText("""{"subsonic|alice":{"tracks":[{"id":"s1","streamUrl":"http://127.0.0.1:9/rest/stream.view?t=secret"}]}}""")
        container {
            sessionReady.await { it != null }
            applySession(secret)
            assertEquals("s1", queueStore.get("subsonic|alice")?.tracks?.single()?.id)
        }
        val settings = paths.settingsFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("secret-token-42" in settings)
        assertFalse("pepper-salt-9" in settings)
        assertFalse(File(paths.roaming, "queue_state.json").exists())
        assertTrue(File(paths.local, "queue_state.json").isFile)
        container { assertEquals(secret.takeIf { HostPlatform.isWindows }, settingsStore.session.first()) }
    }

    @Test fun switchingAccountsRebuildsTheBackendAndBumpsTheEpoch() = container {
        sessionReady.await { it != null }
        applySession(subsonic)
        assertTrue(backend is SubsonicBackend)
        val epoch = accountEpoch.await { it == 1 }
        switchSession(authenticator.local())
        assertTrue(backend is LocalBackend)
        accountEpoch.await { it == epoch + 1 }
        assertEquals(2, settingsStore.savedSessions.first().size)
        forgetSavedSession(authenticator.local())
        assertEquals(false, sessionReady.value)
        assertNull(backend)
        assertEquals(listOf(subsonic), settingsStore.savedSessions.first())
    }

    @Test fun unsupportedAccountsHaveNoBackend() = container {
        val spotify = Session("https://api.spotify.com", "me", "refresh", "access", ServerType.SPOTIFY)
        sessionReady.await { it != null }
        applySession(spotify)
        assertNull(backend)
        assertEquals(false, sessionReady.value)
        assertEquals(spotify, unsupportedAccount.value)
        signOut()
        // the session collector can still be publishing the spotify switch
        unsupportedAccount.await { it == null }
        assertNull(settingsStore.session.first())
    }

    @Test fun unifiedLibraryAndOfflineFollowSettings() = container {
        sessionReady.await { it != null }
        applySession(subsonic)
        settingsStore.setOfflineMode(true)
        offline.await { it }
        settingsStore.setUnifiedLibrary(true)
        awaitBackend { it is MergedBackend }
        libraryReload.await { it > 0 }
        switchSession(authenticator.local())
        offline.await { !it }
    }

    @Test fun storedUnifiedLibraryIsMergedFromTheFirstReadyBackend() {
        container {
            sessionReady.await { it != null }
            applySession(authenticator.local())
            settingsStore.setUnifiedLibrary(true)
            awaitBackend { it is MergedBackend }
        }
        container {
            assertEquals(true, sessionReady.await { it != null })
            assertTrue(backend is MergedBackend)
        }
    }

    @Test fun musicFoldersFeedTheFolderLibrary() = container {
        val music = File(temp.root, "Music").apply { mkdirs() }
        TestAssets.file("gapless.mp3").copyTo(File(music, "gapless.mp3"))
        sessionReady.await { it != null }
        applySession(authenticator.local())
        val reload = libraryReload.value
        desktopSettings.addMusicFolder(music.path)
        folderLibrary.revision.await { it > 0 }
        assertEquals(listOf(desktopFileUri(File(music, "gapless.mp3").path)), folderLibrary.songs.map { it.streamUrl })
        libraryReload.await { it > reload }
        assertEquals(1, repository.allLibrarySongs(cap = 10).size)
    }

    // the queue keeps the address of the file
    @Test fun aQueuedSongStreamsAgainWhenItsDownloadIsDeleted() {
        paths.createDirectories()
        val audio = temp.newFile("song.mp3").apply { writeText("audio") }
        val identity = PlaybackSourceIdentity.fromSession(subsonic, "")
        File(paths.downloads, "index.json").writeText(Gson().toJson(listOf(DownloadedSong("42", "River", "Singer", "Album", "", "", 0,
            audio.path, "", serverId = subsonic.server, playbackSource = identity))))
        container {
            sessionReady.await { it != null }
            applySession(subsonic)
            val queued = localCopy(Song("42", "River", "Singer", "Album", "", 0, streamUrl = "${subsonic.server}/rest/stream.view?id=42", playbackSource = identity))!!
            assertEquals(desktopFileUri(audio.path), streamResolver.resolve(queued).url)
            assertTrue(repository.removeDownload("42"))
            assertFalse(audio.exists())
            val address = streamResolver.resolve(queued).url
            assertTrue(address, address.startsWith("${subsonic.server}/rest/stream.view?id=42&format=raw"))
        }
    }

    @Test fun downloadsSaveTheServerCoverBehindArtworkUris() {
        val cover = ByteArrayOutputStream().also {
            ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB).apply { setRGB(1, 1, 0x3366ff) }, "png", it)
        }.toByteArray()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                    "/rest/getCoverArt.view" -> MockResponse().setBody(Buffer().write(cover))
                    "/rest/stream.view" -> MockResponse().setBody("audio")
                    else -> MockResponse().setResponseCode(404)
                }
            }
            server.start()
            val request = ArtworkRequest("Lunar Tide", "Nocturne", "", server.url("/rest/getCoverArt.view?id=al-1").toString(), 0)
            val artwork = "content://${ArtworkUrls.AUTHORITY}/v1/" +
                Base64.getUrlEncoder().withoutPadding().encodeToString(Gson().toJson(request).toByteArray())
            val song = Song(id = "s1", title = "Midnight Bloom", artist = "Lunar Tide", album = "Nocturne", artworkUrl = artwork,
                durationSec = 214, streamUrl = server.url("/rest/stream.view?id=s1").toString())
            container {
                assertEquals(request, ArtworkUrls.decode(artwork))
                assertTrue(downloadManager.downloadCollection("al-1", "album", "Nocturne", "Lunar Tide", artwork, listOf(song)))
                downloadManager.states.await { it["s1"] == DownloadState.Done }
                val collection = downloadManager.collections.await { it.isNotEmpty() }.single()
                assertArrayEquals(cover, File(downloadManager.get("s1")!!.coverPath).readBytes())
                assertArrayEquals(cover, File(collection.coverPath).readBytes())
            }
        }
    }

    @Test fun followedPlaylistDownloadsCurrentTracksAndLaterEditsWithoutOpeningItsPage() {
        MockWebServer().use { server ->
            val playlists = mapOf("p1" to CopyOnWriteArrayList(listOf("s1")), "p2" to CopyOnWriteArrayList<String>())
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = requireNotNull(request.requestUrl)
                    val payload = when (url.encodedPath) {
                        "/rest/getPlaylist.view" -> {
                            val id = url.queryParameter("id")
                            val members = playlists[id] ?: return MockResponse().setResponseCode(404)
                            val entries = members.joinToString(",") { """{"id":"$it","title":"$it"}""" }
                            ""","playlist":{"id":"$id","name":"$id","songCount":${members.size},"entry":[$entries]}"""
                        }
                        "/rest/updatePlaylist.view" -> {
                            val members = playlists[url.queryParameter("playlistId")] ?: return MockResponse().setResponseCode(404)
                            members.addAll(url.queryParameterValues("songIdToAdd").filterNotNull())
                            ""
                        }
                        "/rest/stream.view" -> return MockResponse().setBody("audio-${url.queryParameter("id")}")
                        else -> return MockResponse().setResponseCode(404)
                    }
                    return MockResponse().setHeader("Content-Type", "application/json")
                        .setBody("""{"subsonic-response":{"status":"ok"$payload}}""")
                }
            }
            server.start()
            container {
                sessionReady.await { it != null }
                val account = subsonic.copy(server = server.url("/").toString().trimEnd('/'))
                applySession(account)
                settingsStore.setPlaylistAutoDownload(account.accountKey(), "p1", true)
                downloadManager.downloads.await { "s1" in it }
                assertTrue(repository.addToPlaylist("p1", listOf("s2")))
                val saved = downloadManager.downloads.await { "s2" in it }
                assertEquals("audio-s2", File(saved.getValue("s2").audioPath).readText())
                downloadManager.collections.await { lists -> lists.any { it.id == "p1" && it.trackIds == listOf("s1", "s2") } }

                settingsStore.setOfflineMode(true)
                offline.await { it }
                playlists.getValue("p1").add("s3")
                settingsStore.setOfflineMode(false)
                downloadManager.downloads.await { "s3" in it }

                settingsStore.setPlaylistAutoDownload(account.accountKey(), "p1", false)
                assertTrue(repository.addToPlaylist("p1", listOf("s4")))
                assertTrue(repository.addToPlaylist("p2", listOf("other")))
                settingsStore.setPlaylistAutoDownload(account.accountKey(), "p2", true)
                val after = downloadManager.downloads.await { "other" in it }
                assertEquals(setOf("s1", "s2", "s3", "other"), after.keys)
                assertEquals(listOf("s1", "s2", "s3"), downloadManager.collections.value.single { it.id == "p1" }.trackIds)
                assertTrue(after.values.all { File(it.audioPath).isFile })
            }
        }
    }

    @Test fun deletingDownloadsAlsoEndsTheAutomaticOnes() = container {
        sessionReady.await { it != null }
        val spotify = Session("https://open.spotify.com", "Maren", "", "token", ServerType.SPOTIFY, "maren")
        settingsStore.setPlaylistAutoDownload(subsonic.accountKey(), "p1", true)
        settingsStore.setPlaylistAutoDownload(spotify.accountKey(), "p2", true)
        storage.removeDownloads(subsonic.server)
        assertEquals(listOf("p2"), settingsStore.autoDownloadPlaylists.first().map { it.id })
        storage.removeDownloads()
        assertTrue(settingsStore.autoDownloadPlaylists.first().isEmpty())
    }

    @Test fun backupRestoresProfileAndHistory() = container {
        settingsStore.setLocalProfile(LocalProfile("Maren"))
        playHistory.record(Song("s1", "Midnight Bloom", "Lunar Tide", "Nocturne", "", 214), 1_000L)
        val backup = backupManager.export(1L)
        settingsStore.setLocalProfile(LocalProfile())
        playHistory.clear()
        assertTrue(backupManager.import(backup))
        assertEquals("Maren", settingsStore.localProfile.first().name)
        assertEquals(listOf("s1"), playHistory.snapshot().map { it.songId })
    }

    private val target = RatingTarget(RatingKind.SONG, FakeBrainz.TIDEWATER, "Tidewater", "Mara Quinn")
    private val login = MusicBrainzAccount("alice", "access", "refresh", Long.MAX_VALUE)

    @Test fun withoutALoginNothingIsAskedAndNoFileIsMade() = FakeBrainz().use { brainz ->
        container(brainz.web) {
            sessionReady.await { it != null }
            assertFalse(ratings.accounts.value.any)
            delay(1_000)
        }
        assertEquals(emptyList<String>(), brainz.ratings())
        assertEquals(emptyList<String>(), listOf("ratings.json", "rating_accounts.json", "musicbrainz_stars.json", "listenbrainz_feelings.json").filter { File(paths.local, it).exists() })
    }

    @Test fun aRatingGivenOfflineIsSentAtTheNextStart() = FakeBrainz().use { brainz ->
        brainz.online = false
        container(brainz.web) {
            settingsStore.saveMusicBrainz(login)
            ratings.accounts.await { it.musicBrainz == "alice" }
            // closed right away, so it has to be saved on the way out
            ratings.rate(target, 4)
        }
        assertEquals(emptyMap<String, Int>(), brainz.stars.toMap())
        brainz.online = true
        container(brainz.web) {
            withTimeout(10_000) { while (brainz.stars[target.mbid] != 4) delay(10) }
            ratings.state(target).await { it.stars == 4 && !it.starsWaiting }
        }
    }

    @Test fun ratingsAreInTheBackup() = FakeBrainz().use { brainz ->
        container(brainz.web) {
            settingsStore.saveMusicBrainz(login)
            ratings.accounts.await { it.musicBrainz == "alice" }
            ratings.rate(target, 4)
            val backup = backupManager.export(1L)
            ratings.saved.forgetStars()
            assertTrue(backupManager.import(backup))
            assertEquals(mapOf(target.mbid to 4), ratings.saved.saved.value.stars)
        }
    }

    @Test fun closingWaitsForALoginThatIsBeingRenewed() = FakeBrainz().use { brainz ->
        val asked = CountDownLatch(1)
        brainz.renewing = { asked.countDown(); Thread.sleep(1_500) }
        container(brainz.web) {
            settingsStore.saveMusicBrainz(login.copy(expiresAt = 0), "id" to "secret")
            scope.launch { musicBrainzLogin.token() }
            withContext(Dispatchers.IO) { assertTrue(asked.await(10, TimeUnit.SECONDS)) }
        }
        container(brainz.web) { assertEquals("new-refresh", settingsStore.musicBrainz.first().refreshToken) }
    }

    @Test fun closingNeverWaitsLongerThanQuittingAllows() = FakeBrainz().use { brainz ->
        val asked = CountDownLatch(1)
        val end = CountDownLatch(1)
        brainz.renewing = { asked.countDown(); end.await(30, TimeUnit.SECONDS) }
        val container = DesktopContainer(paths, web = brainz.web)
        runBlocking {
            container.settingsStore.saveMusicBrainz(login.copy(expiresAt = 0), "id" to "secret")
            container.scope.launch { container.musicBrainzLogin.token() }
            withContext(Dispatchers.IO) { assertTrue(asked.await(10, TimeUnit.SECONDS)) }
        }
        val started = System.nanoTime()
        container.close()
        val took = (System.nanoTime() - started) / 1_000_000
        // the shutdown hook runs after that
        container.saveForShutdown()
        val again = (System.nanoTime() - started) / 1_000_000 - took
        end.countDown()
        container.closeAndJoin()
        assertTrue("$took ms", took in 4_000..6_500)
        assertTrue("waited $again ms more", again < 1_000)
    }

    @Test fun aComputerThatShutsDownKeepsTheLoginThatIsBeingRenewed() = FakeBrainz().use { brainz ->
        val asked = CountDownLatch(1)
        brainz.renewing = { asked.countDown(); Thread.sleep(700) }
        container(brainz.web) {
            settingsStore.saveMusicBrainz(login.copy(expiresAt = 0), "id" to "secret")
            scope.launch { musicBrainzLogin.token() }
            withContext(Dispatchers.IO) {
                assertTrue(asked.await(10, TimeUnit.SECONDS))
                saveForShutdown()
            }
            assertEquals("new-refresh", settingsStore.musicBrainz.first().refreshToken)
        }
    }

    @Test fun aMusicBrainzLoginThatWontLastIsSaidOnce() = FakeBrainz().use { brainz ->
        suspend fun DesktopContainer.toldAfterSigningIn(): List<String> {
            val told = CopyOnWriteArrayList<String>()
            scope.launch(start = CoroutineStart.UNDISPATCHED) { sourceErrors.collect { told += it } }
            sessionReady.await { it != null }
            delay(300)
            assertEquals("not before a sign-in", emptyList<String>(), told)
            settingsStore.saveMusicBrainz(login)
            delay(1_000)
            settingsStore.saveMusicBrainz(login.copy(token = "renewed"))
            delay(300)
            return told
        }
        container(brainz.web, KeyringNotice { true }) { assertEquals(listOf(appString(R.string.keyring_missing)), toldAfterSigningIn()) }
        container(brainz.web, KeyringNotice { false }) { assertEquals(emptyList<String>(), toldAfterSigningIn()) }
    }

    @Test fun theBrowserShowsTheTextsOfTheApp() = FakeBrainz().use { brainz ->
        container(brainz.web) {
            var page = ""
            val outcome = musicBrainzLogin.signIn("id", "secret") { address ->
                scope.launch(Dispatchers.IO) { OkHttpClient().newCall(Request.Builder().url(FakeBrainz.agreed(address)).build()).execute().use { page = it.body!!.string() } }
            }
            assertEquals(MusicBrainzSignIn.DONE, outcome)
            assertEquals("alice", ratings.accounts.await { it.musicBrainz != null }.musicBrainz)
            withTimeout(5_000) { while (page.isEmpty()) delay(10) }
            assertTrue(page, appString(R.string.musicbrainz_page_connected) in page && appString(R.string.musicbrainz_page_connected_text) in page)
        }
    }
}
