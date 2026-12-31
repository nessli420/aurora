package com.aurora.music.ui.rating

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.platform.UriHandler
import com.aurora.music.R
import com.aurora.music.data.MusicBrainzAccount
import com.aurora.music.data.MusicBrainzSignIn
import com.aurora.music.data.PlayerStyle
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingMatch
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.ratingSubject
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.audio.decode.TestAssets
import com.aurora.music.desktop.audio.decode.taggedFlac
import com.aurora.music.desktop.ui.Shortcut
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.shell.ShellFixtures
import com.aurora.music.ui.shell.ShellPlayer
import com.aurora.music.ui.shell.ShellScene
import com.aurora.music.ui.testing.edt
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import javax.imageio.ImageIO
import kotlin.concurrent.thread

// the whole app with its own rating center, matcher and clients; only the internet is a fake
class RatingInAppTest {
    @get:Rule val temp = TemporaryFolder()

    private val brainz = FakeBrainz()
    private val rate = appString(R.string.rate_menu_rate)

    @After fun stop() = brainz.close()

    // an album of two files, of which one knows its recording
    private fun music(): File = temp.newFolder("Music").also { folder ->
        val cover = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(6, 6, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()
        fun song(title: String, vararg more: String) = File(folder, "$title.flac").writeBytes(
            taggedFlac(TestAssets.file("lowbits-24.flac").readBytes(), listOf("TITLE=$title", "ARTIST=Mara Quinn", "ALBUM=Low Winter Sun", *more), cover))
        song("Tidewater", "MUSICBRAINZ_TRACKID=${FakeBrainz.TIDEWATER}")
        song("Slack Water")
    }

    private suspend fun DesktopContainer.signedIn(refreshToken: String = "refresh") {
        settingsStore.saveMusicBrainz(MusicBrainzAccount("alice", if (refreshToken.isEmpty()) "" else "access", refreshToken, Long.MAX_VALUE), "saved-id" to "saved-secret")
    }

    private fun app(player: ShellPlayer = ShellPlayer(), browser: UriHandler? = null, seed: suspend DesktopContainer.() -> Unit, test: (ShellScene) -> Unit) =
        ShellScene("rating", player, web = brainz.web, browser = browser, seed = { applySession(authenticator.local()); seed() }).use(test)

    private fun ShellScene.await(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!check()) { if (System.currentTimeMillis() > until) error("$what never came, shown: ${labels().map { it.first }}, asked: ${brainz.asked}"); settle(100) }
    }

    // the newest layer comes last, so a dialog wins over the page below it; it takes no clicks for the first half second
    private fun ShellScene.at(text: String): Offset { await(text) { shows(text) }; settle(600); return labels().last { it.first == text }.second }
    private fun ShellScene.tap(text: String, button: PointerButton = PointerButton.Primary) = at(text).let { click(it.x, it.y, button) }

    @Test fun fromTheMenuOfASongToTheStarsOnTheAlbumPage() = music().let { folder ->
        app(seed = { signedIn(); desktopSettings.addMusicFolder(folder.path); folderLibrary.refresh() }) { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.await("the library") { scene.container.folderLibrary.songs.size == 2 }
            edt { scene.nav.navigate(Routes.detail("album", scene.container.folderLibrary.songs.first().albumId)) }
            scene.awaitRoute(Routes.DETAIL)
            assertEquals("a page alone asks for nothing", emptyList<String>(), brainz.ratings())

            scene.tap("Tidewater", PointerButton.Secondary)
            scene.await("the match") { scene.container.ratings.known(scene.container.folderLibrary.songs.single { it.title == "Tidewater" }.ratingSubject()) != null }
            assertEquals("found by the id in its file, without a search", listOf("GET musicbrainz.org/ws/2/recording/${FakeBrainz.TIDEWATER}"), brainz.ratings())
            scene.tap(rate)
            scene.tap(appString(R.string.rating_yours))
            scene.await("the rating of the song") { brainz.stars[FakeBrainz.TIDEWATER] == 3 }

            scene.tap(appString(R.string.text_album_dfb4c9))
            scene.await("the album") { scene.shows(appString(R.string.rating_hint)) }
            scene.tap(appString(R.string.rating_yours))
            scene.await("the rating of the album") { brainz.stars[FakeBrainz.ALBUM] == 3 }
            scene.await("nothing waiting") { scene.shows(appString(R.string.rating_saved)) }
            scene.shot("sheet")
            // beside the dialog
            scene.click(4f, 4f)
            scene.await("the stars on the page") { scene.shows(appString(R.string.rate_menu_yours, 3)) }
            assertFalse(scene.shows(appString(R.string.rating_yours)))
            scene.shot("album")
        }
    }

    @Test fun aSoundtrackRatedFromOneOfItsSongsHasItsStarsOnThePageBehind() {
        val folder = temp.newFolder("Music")
        for ((title, artist) in listOf("Tidewater" to "Mara Quinn", "Slack Water" to "Kestrel & Vane")) File(folder, "$title.flac").writeBytes(taggedFlac(TestAssets.file("lowbits-24.flac").readBytes(),
            listOf("TITLE=$title", "ARTIST=$artist", "ALBUM=Harbour Nights", "ALBUMARTIST=Various Artists", "MUSICBRAINZ_TRACKID=${FakeBrainz.TIDEWATER}"), ByteArray(0)))
        app(seed = { signedIn(); desktopSettings.addMusicFolder(folder.path); folderLibrary.refresh() }) { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.await("the library") { scene.container.folderLibrary.songs.size == 2 }
            edt { scene.nav.navigate(Routes.detail("album", scene.container.folderLibrary.songs.first().albumId)) }
            scene.awaitRoute(Routes.DETAIL)
            scene.tap("Tidewater", PointerButton.Secondary)
            scene.tap(rate)
            scene.tap(appString(R.string.text_album_dfb4c9))
            // musicbrainz lists it under nobody who sings on it, so it asks, and takes no second click of a double click
            scene.at("Harbour Nights \u00b7 2016")
            scene.settle(800)
            scene.tap("Harbour Nights \u00b7 2016")
            scene.tap(appString(R.string.rating_yours))
            scene.await("the rating of the album") { brainz.stars[FakeBrainz.SOUNDTRACK] == 3 }
            scene.await("nothing waiting") { scene.shows(appString(R.string.rating_saved)) }
            scene.click(4f, 4f)
            scene.await("the stars on the page") { scene.shows(appString(R.string.rate_menu_yours, 3)) }
            assertFalse(scene.shows(appString(R.string.rating_yours)))
            scene.shot("soundtrack")
            // a song by somebody else is on the same album, so nobody is asked again
            scene.tap("Slack Water", PointerButton.Secondary)
            scene.tap(rate)
            scene.tap(appString(R.string.text_album_dfb4c9))
            scene.await("the album of the other song") { scene.shows(appString(R.string.rating_saved)) }
            assertFalse(scene.shows(appString(R.string.rating_which)))
        }
    }

    // its long lists have no ids, the song on its own has
    @Test fun aSongOfJellyfinIsFoundByTheIdItsServerTells() = MockWebServer().use { jellyfin ->
        val asked = CopyOnWriteArrayList<String>()
        jellyfin.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                asked += path
                return MockResponse().setHeader("Content-Type", "application/json").setBody(if (path != "/Users/user/Items/s1") """{"Items":[],"TotalRecordCount":0}"""
                    else """{"Id":"s1","Name":"Slack Water","Artists":["Mara Quinn"],"Type":"Audio","ProviderIds":{"MusicBrainzRecording":"${FakeBrainz.TIDEWATER}"}}""")
            }
        }
        val account = Session(jellyfin.url("/").toString().trimEnd('/'), "alice", "", "token", ServerType.JELLYFIN, "user")
        app(seed = { signedIn(); applySession(account) }) { scene ->
            scene.awaitRoute(Routes.HOME)
            val song = Song("s1", "Slack Water", "Mara Quinn", "Low Winter Sun", "", 10).ratingSubject()
            assertEquals(FakeBrainz.TIDEWATER, (runBlocking { scene.container.ratings.find(song) } as RatingMatch.Found).target.mbid)
            assertEquals(listOf("GET musicbrainz.org/ws/2/recording/${FakeBrainz.TIDEWATER}"), brainz.ratings())
            runBlocking { scene.container.ratings.find(song) }
            assertEquals("the server is asked once", 1, asked.count { it.endsWith("/s1") })
        }
    }

    @Test fun aSignedOutAppHasNoRateAndAsksNobody() = music().let { folder ->
        app(seed = { desktopSettings.addMusicFolder(folder.path); folderLibrary.refresh() }) { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.await("the library") { scene.container.folderLibrary.songs.size == 2 }
            edt { scene.nav.navigate(Routes.detail("album", scene.container.folderLibrary.songs.first().albumId)) }
            scene.awaitRoute(Routes.DETAIL)
            scene.tap("Tidewater", PointerButton.Secondary)
            scene.at(appString(R.string.text_play_5d12bd))
            assertFalse(scene.shows(rate))
            assertEquals(emptyList<String>(), brainz.ratings())
        }
    }

    @Test fun aRefusedLoginLeadsFromThePlayerToThePageThatStillHasTheKey() {
        val player = ShellPlayer(ShellFixtures.playing.copy(expanded = true))
        app(player, seed = {
            signedIn(refreshToken = "")
            ratings.choose(ShellFixtures.queue[0].ratingSubject(), RatingTarget(RatingKind.SONG, FakeBrainz.TIDEWATER, "Midnight Bloom", "Lunar Tide"))
        }) { scene ->
            scene.tap(appString(R.string.text_more_4bab2d))
            scene.tap(rate)
            scene.shot("over-the-player")
            scene.at(appString(R.string.rating_refused))
            scene.tap(appString(R.string.rating_connect_again))
            scene.awaitRoute(Routes.SETTINGS_INTEGRATION_MUSICBRAINZ)
            assertFalse(player.state.value.expanded)
            scene.await("the saved key") { scene.shows("saved-id") }
            assertFalse("the sheet is closed", scene.shows(appString(R.string.rating_refused)))
        }
    }

    // listenbrainz can also take the same token again, which changes nothing in the settings
    @Test fun oneTokenOnTheListenBrainzPageSendsTheLoveAndTheListensThatWereRefused() = listOf("new-token", "token").forEach { token ->
        val song = ShellFixtures.queue[0]
        val connected = appString(R.string.text_connected_as_fc3300, "alice")
        val field = appString(R.string.text_user_token_a21883)
        brainz.listenerToken = null
        brainz.feelings.clear()
        brainz.listens.clear()
        app(ShellPlayer(ShellFixtures.playing.copy(expanded = true)), seed = {
            settingsStore.saveListenBrainz("token", "alice")
            ratings.choose(song.ratingSubject(), RatingTarget(RatingKind.SONG, FakeBrainz.TIDEWATER, song.title, song.artist))
        }) { scene ->
            val listens = scene.container.listenBrainz
            scene.tap(appString(R.string.text_more_4bab2d))
            scene.tap(rate)
            scene.tap(appString(R.string.rating_love))
            scene.at(appString(R.string.rating_feeling_refused))
            scene.tap(appString(R.string.rating_connect_again))
            scene.awaitRoute(Routes.SETTINGS_INTEGRATION_LISTENBRAINZ)
            scene.at(field)
            assertFalse("only the love was refused", listens.loginRefused.value)
            assertTrue(scene.shows(appString(R.string.rating_feeling_refused)))
            assertFalse(scene.shows(connected))
            scene.shot("listenbrainz-turned-away")
            scene.navigate(Routes.SETTINGS_INTEGRATIONS)
            scene.at("ListenBrainz")
            assertFalse(scene.shows("alice"))
            scene.navigate(Routes.SETTINGS_INTEGRATION_LISTENBRAINZ)

            listens.scrobble(song, System.currentTimeMillis())
            scene.at(appString(R.string.scrobble_login_refused, "ListenBrainz"))
            brainz.listenerToken = token
            scene.tap(field)
            scene.type(token)
            scene.tap(appString(R.string.text_connect_listenbrainz_fd826c))
            scene.await("the love") { brainz.feelings[FakeBrainz.TIDEWATER] == 1 }
            scene.await("the listen") { brainz.listens == listOf(song.title) }
            scene.await("the page to say so") { scene.shows(connected) }
            assertFalse(scene.shows(field))
            assertFalse(listens.loginRefused.value || scene.container.ratings.accounts.value.listenBrainzRefused)
            scene.navigate(Routes.SETTINGS_INTEGRATIONS)
            scene.at("alice")
        }
    }

    @Test fun everyPlayerLayoutOpensTheSheetOverItself() {
        val song = ShellFixtures.queue[0].ratingSubject()
        for (style in listOf(PlayerStyle.CLASSIC, PlayerStyle.SPOTLIGHT, PlayerStyle.CONSOLE, PlayerStyle.DRIFT, PlayerStyle.COVER)) app(ShellPlayer(ShellFixtures.playing.copy(expanded = true)), seed = {
            signedIn()
            settingsStore.setPlayerStyle(style)
            ratings.choose(song, RatingTarget(RatingKind.SONG, FakeBrainz.TIDEWATER, song.title, song.artist))
        }) { scene ->
            scene.tap(appString(R.string.text_more_4bab2d))
            scene.tap(rate)
            scene.await("the sheet in layout $style") { scene.shows(appString(R.string.rating_yours)) }
            assertTrue("layout $style", scene.player.state.value.expanded)
        }
    }

    // a search typed after the shortcut would rate the song otherwise
    @Test fun aPageOpenedByItsShortcutClosesTheSheet() {
        val song = ShellFixtures.queue[0].ratingSubject()
        val yours = appString(R.string.rating_yours)
        app(ShellPlayer(ShellFixtures.playing), seed = {
            signedIn()
            ratings.choose(song, RatingTarget(RatingKind.SONG, FakeBrainz.TIDEWATER, song.title, song.artist))
        }) { scene ->
            scene.awaitRoute(Routes.HOME)
            for ((shortcut, page) in listOf(Shortcut.SEARCH to Routes.SEARCH, Shortcut.SETTINGS to Routes.SETTINGS)) {
                edt { scene.player.setExpanded(true) }
                scene.tap(appString(R.string.text_more_4bab2d))
                scene.tap(rate)
                scene.await("the sheet") { scene.shows(yours) }
                scene.press(shortcut)
                scene.awaitRoute(page)
                assertFalse("over $page", scene.shows(yours))
                if (shortcut != Shortcut.SEARCH) continue
                scene.type("1979")
                scene.await("what was typed") { scene.shows("1979") }
            }
            assertEquals(emptyMap<String, Int>(), brainz.stars.toMap())
        }
    }

    @Test fun aBrowserThatCannotOpenIsToldAndTheAddressCopied() {
        val none = object : UriHandler { override fun openUri(uri: String) = throw IOException("Cannot run program \"xdg-open\"") }
        app(browser = none, seed = {}) { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.navigate(Routes.SETTINGS_INTEGRATION_MUSICBRAINZ)
            scene.tap(appString(R.string.musicbrainz_create))
            scene.await("the notice") { scene.shows(appString(R.string.link_not_opened)) }
            assertTrue(scene.clipboard.copied?.text.orEmpty().startsWith("https://metabrainz.org/profile/applications"))
            scene.shot("no-browser")
        }
    }

    @Test fun twoSongsOfTheSameNameAreRatedEachForItself() {
        val folder = temp.newFolder("Music")
        FakeBrainz.INTERLUDES.forEachIndexed { i, id ->
            File(folder, "$i.flac").writeBytes(taggedFlac(TestAssets.file("lowbits-24.flac").readBytes(),
                listOf("TITLE=Interlude", "ARTIST=Mara Quinn", "ALBUM=Low Winter Sun", "TRACKNUMBER=${i + 1}", "MUSICBRAINZ_TRACKID=$id"), ByteArray(0)))
        }
        app(seed = { signedIn(); desktopSettings.addMusicFolder(folder.path); folderLibrary.refresh() }) { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.await("the library") { scene.container.folderLibrary.songs.size == 2 }
            edt { scene.nav.navigate(Routes.detail("album", scene.container.folderLibrary.songs.first().albumId)) }
            scene.awaitRoute(Routes.DETAIL)
            for ((i, id) in FakeBrainz.INTERLUDES.withIndex()) {
                scene.await("both songs") { scene.labels().count { it.first == "Interlude" } == 2 }
                scene.labels().filter { it.first == "Interlude" }.sortedBy { it.second.y }[i].second.let { scene.click(it.x, it.y, PointerButton.Secondary) }
                scene.await("its lookup") { "GET musicbrainz.org/ws/2/recording/$id" in brainz.ratings() }
                scene.tap(rate)
                scene.tap(appString(R.string.rating_yours))
                scene.await("the rating of song $i") { brainz.stars[id] == 3 }
                scene.click(4f, 4f)
            }
            assertEquals(FakeBrainz.INTERLUDES.associateWith { 3 }, brainz.stars.toMap())
        }
    }

    @Test fun starsWaitWhileTheSwitchIsOffAndTheAverageCanGo() {
        val song = ShellFixtures.queue[0].ratingSubject()
        val target = RatingTarget(RatingKind.SONG, FakeBrainz.TIDEWATER, song.title, song.artist)
        app(ShellPlayer(ShellFixtures.playing), seed = { signedIn(); ratings.choose(song, target) }) { scene ->
            fun sheet() { edt { scene.player.setExpanded(true) }; scene.tap(appString(R.string.text_more_4bab2d)); scene.tap(rate) }
            fun page() { edt { scene.player.setExpanded(false); scene.nav.navigate(Routes.SETTINGS_INTEGRATION_MUSICBRAINZ) }; scene.awaitRoute(Routes.SETTINGS_INTEGRATION_MUSICBRAINZ) }
            val average = "3.9"
            scene.awaitRoute(Routes.HOME)
            sheet()
            scene.await("the average") { scene.labels().any { average in it.first } }
            scene.settle(600)
            scene.click(4f, 4f)

            page()
            scene.tap(appString(R.string.musicbrainz_send))
            scene.tap(appString(R.string.musicbrainz_average))
            scene.await("the switch") { scene.shows(appString(R.string.musicbrainz_send_off)) }
            assertFalse(scene.shows(appString(R.string.musicbrainz_waiting_to_send)))
            sheet()
            scene.tap(appString(R.string.rating_yours))
            scene.await("the wait") { scene.shows(appString(R.string.rating_waiting)) }
            assertFalse(scene.labels().any { average in it.first })
            scene.click(4f, 4f)

            page()
            scene.await("its number") { scene.shows(appString(R.string.musicbrainz_waiting_to_send)) }
            scene.settle(1_000)
            assertEquals("nothing is sent", emptyMap<String, Int>(), brainz.stars.toMap())
            scene.shot("waiting-to-send")
            scene.tap(appString(R.string.musicbrainz_send))
            scene.await("the rating") { brainz.stars[FakeBrainz.TIDEWATER] == 3 }
            scene.await("the row to go") { !scene.shows(appString(R.string.musicbrainz_waiting_to_send)) }
        }
    }

    // by itself the queue tries again after 15 seconds at the earliest
    @Test fun aWaitingRatingGoesOutWhenTheWindowIsBack() {
        brainz.online = false
        val song = RatingTarget(RatingKind.SONG, FakeBrainz.TIDEWATER, "Tidewater", "Mara Quinn")
        app(seed = { signedIn() }) { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.await("the login") { scene.container.ratings.accounts.value.musicBrainz == "alice" }
            scene.container.ratings.rate(song, 4)
            scene.settle(1_000)
            assertEquals(emptyMap<String, Int>(), brainz.stars.toMap())
            brainz.online = true
            val back = System.nanoTime()
            scene.refocus()
            scene.await("the rating") { brainz.stars[song.mbid] == 4 }
            assertTrue((System.nanoTime() - back) / 1_000_000 < 8_000)
        }
    }

    // here the login itself looks fine, only musicbrainz.org doesn't take it
    @Test fun aLoginThatOnlyMusicBrainzTurnsAwayCanSignInAgainOnThePage() {
        val song = ShellFixtures.queue[0].ratingSubject()
        brainz.takesRatings = false
        val browser = object : UriHandler { override fun openUri(uri: String) { thread { OkHttpClient().newCall(Request.Builder().url(FakeBrainz.agreed(uri)).build()).execute().close() } } }
        app(ShellPlayer(ShellFixtures.playing), browser, seed = { signedIn(); ratings.choose(song, RatingTarget(RatingKind.SONG, FakeBrainz.TIDEWATER, song.title, song.artist)) }) { scene ->
            scene.awaitRoute(Routes.HOME)
            edt { scene.player.setExpanded(true) }
            scene.tap(appString(R.string.text_more_4bab2d))
            scene.tap(rate)
            scene.tap(appString(R.string.rating_yours))
            scene.at(appString(R.string.rating_refused))
            scene.tap(appString(R.string.rating_connect_again))
            scene.awaitRoute(Routes.SETTINGS_INTEGRATION_MUSICBRAINZ)
            scene.at(appString(R.string.musicbrainz_refused))
            assertFalse(scene.container.musicBrainzLogin.refused.value)
            assertFalse(scene.shows(appString(R.string.text_connected_as_fc3300, "alice")))
            // a taller dock leaves the row below the fold
            scene.wheel(700f, 500f, 10f)
            assertTrue(scene.shows(appString(R.string.musicbrainz_waiting_to_send)))
            assertFalse(scene.shows(appString(R.string.musicbrainz_waiting_to_send_summary)))
            scene.wheel(700f, 500f, -10f)
            scene.shot("turned-away")
            scene.navigate(Routes.SETTINGS_INTEGRATIONS)
            scene.at("ListenBrainz")
            assertFalse(scene.shows("alice"))
            scene.navigate(Routes.SETTINGS_INTEGRATION_MUSICBRAINZ)

            brainz.takesRatings = true
            scene.tap(appString(R.string.musicbrainz_sign_in_again))
            scene.await("the rating") {
                // another test on this computer can hold it for a moment
                if (scene.container.musicBrainzConnect.last?.outcome == MusicBrainzSignIn.PORT_TAKEN) scene.tap(appString(R.string.musicbrainz_sign_in_again))
                brainz.stars[FakeBrainz.TIDEWATER] == 3
            }
            scene.await("the page to say so") { scene.shows(appString(R.string.text_connected_as_fc3300, "alice")) }
            assertFalse(scene.shows(appString(R.string.musicbrainz_refused)))
            assertFalse(scene.shows(appString(R.string.musicbrainz_sign_in_again)))
            scene.navigate(Routes.SETTINGS_INTEGRATIONS)
            scene.at("alice")
        }
    }

    @Test fun theLastWaitingRatingLeavesWithoutAZero() {
        val answer = CountDownLatch(1)
        brainz.rating = { answer.await() }
        app(seed = { signedIn() }) { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.await("the login") { scene.container.ratings.accounts.value.musicBrainz == "alice" }
            scene.container.ratings.rate(RatingTarget(RatingKind.SONG, FakeBrainz.TIDEWATER, "Tidewater", "Mara Quinn"), 4)
            scene.navigate(Routes.SETTINGS_INTEGRATION_MUSICBRAINZ)
            scene.at(appString(R.string.musicbrainz_waiting_to_send))
            answer.countDown()
            val numbers = mutableSetOf<String?>()
            val until = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < until) {
                val shown = scene.labels().map { it.first }
                if (appString(R.string.musicbrainz_waiting_to_send) !in shown) break
                numbers += shown.find { it.toIntOrNull() != null }
                scene.settle(1)
            }
            assertFalse(scene.shows(appString(R.string.musicbrainz_waiting_to_send)))
            assertEquals(setOf<String?>("1"), numbers)
        }
    }
}
