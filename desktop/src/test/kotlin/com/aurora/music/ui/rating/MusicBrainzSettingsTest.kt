package com.aurora.music.ui.rating

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.aurora.music.R
import com.aurora.music.data.MusicBrainzSignIn
import com.aurora.music.data.RatingCenter
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.SettingsSearch
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.settings.IntegrationSettings
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.localization.StringTable
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.settings.IntegrationsSettingsScreen
import com.aurora.music.ui.screens.settings.ListenBrainzIntegrationScreen
import com.aurora.music.ui.screens.settings.MusicBrainzIntegrationScreen
import com.aurora.music.ui.screens.settings.SettingsSearchIndex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Locale

@OptIn(ExperimentalTestApi::class)
class MusicBrainzSettingsTest {
    private val opened = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val browser = object : UriHandler { override fun openUri(uri: String) { opened += uri } }
    private val clipboard = FakeClipboard()
    private var shown by mutableStateOf(true)
    // android measures nothing while another app covers it
    private var covered by mutableStateOf(false)
    private val onScreen = Modifier.layout { page, limits ->
        if (covered) layout(limits.maxWidth, limits.maxHeight) {} else page.measure(limits).let { layout(it.width, it.height) { it.place(0, 0) } }
    }

    private lateinit var settings: SettingsStore
    private lateinit var ratings: RatingCenter
    private lateinit var signIn: MusicBrainzConnect

    private fun page(login: FakeMusicBrainzLogin, keys: Pair<String, String> = "" to "", height: Float = 1600f, bar: Dp = 0.dp, seed: suspend DesktopContainer.() -> Unit = {}, block: ComposeUiTest.() -> Unit) = AccountEnvironment(seed).use { environment ->
        signIn = MusicBrainzConnect(login, environment.container.scope, environment.container.settingsStore)
        settings = environment.container.settingsStore
        ratings = environment.ratings(login)
        runSkikoComposeUiTest(size = Size(420f, height)) {
            setContent {
                environment.Content {
                    CompositionLocalProvider(LocalUriHandler provides browser, LocalClipboardManager provides clipboard) {
                        Box(onScreen) { if (shown) MusicBrainzIntegrationScreen(PaddingValues(bottom = bar), onBack = {}, signIn, keys, ratings) }
                    }
                }
            }
            block()
        }
    }

    private fun ComposeUiTest.count(text: String) = onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().size
    private fun ComposeUiTest.sees(id: Int, vararg args: Any?) = waitUntil(timeoutMillis = 5_000) { count(appString(id, *args)) > 0 }
    private fun ComposeUiTest.misses(id: Int) = waitUntil(timeoutMillis = 5_000) { count(appString(id)) == 0 }
    private fun ComposeUiTest.tap(id: Int, vararg args: Any?) { sees(id, *args); onNode(hasText(appString(id, *args))).performClick() }
    // the row above it comes with the address of the sign-in and moves it, so a press before that can miss
    private fun ComposeUiTest.cancel() { sees(R.string.musicbrainz_open_again); tap(R.string.text_cancel_77dfd2) }
    private fun ComposeUiTest.field(id: Int) = onNode(hasText(appString(id)) and hasSetTextAction())
    private fun ComposeUiTest.fill(id: String = "an-id", secret: String = "a-secret") {
        sees(R.string.text_client_id_a766cd)
        field(R.string.text_client_id_a766cd).performTextReplacement(id)
        field(R.string.musicbrainz_client_secret).performTextReplacement(secret)
    }

    @Test fun theStepsNameTheFieldsOfTheForm() = page(FakeMusicBrainzLogin()) {
        tap(R.string.musicbrainz_create)
        assertEquals(listOf("https://metabrainz.org/profile/applications/create"), opened)
        listOf("Application Name", "Description", appString(R.string.musicbrainz_why)).forEach { assertEquals(it, 1, count(it)) }
        for ((field, address) in listOf("Homepage" to "https://auroraplayer.lol", "Redirect URIs" to "http://localhost:43879/")) {
            assertEquals(1, count(address))
            tap(R.string.musicbrainz_redirect, field)
            assertEquals(address, clipboard.copied?.text)
            onNode(hasText(appString(R.string.musicbrainz_redirect, field)) and hasContentDescription("$field link copied") and SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)).assertExists()
        }
        tap(R.string.musicbrainz_copy_keys)
        assertEquals("https://metabrainz.org/profile/applications", opened.last())
    }

    @Test fun theIdAndTheSecretAreAskedForFirst() {
        val login = FakeMusicBrainzLogin()
        page(login) {
            tap(R.string.musicbrainz_connect)
            sees(R.string.musicbrainz_keys_missing)
            fill(secret = "")
            misses(R.string.musicbrainz_keys_missing)
            tap(R.string.musicbrainz_connect)
            sees(R.string.musicbrainz_keys_missing)
        }
        assertTrue(login.tries.isEmpty())
    }

    @Test fun aRowOfAsterisksIsNotTheSecret() {
        val login = FakeMusicBrainzLogin()
        page(login) {
            fill(secret = "****************")
            tap(R.string.musicbrainz_connect)
            sees(R.string.musicbrainz_secret_hidden)
        }
        assertTrue(login.tries.isEmpty())
    }

    // android gives a typed id back after it closed the app, and the secret never
    @Test fun theSavedSecretStaysWithItsId() {
        val login = FakeMusicBrainzLogin()
        page(login, "old-id" to "old-secret") {
            sees(R.string.text_client_id_a766cd)
            field(R.string.text_client_id_a766cd).performTextReplacement("new-id")
            tap(R.string.musicbrainz_connect)
            sees(R.string.musicbrainz_keys_missing)
            field(R.string.text_client_id_a766cd).performTextReplacement("old-id")
            tap(R.string.musicbrainz_connect)
            sees(R.string.musicbrainz_waiting)
            waitUntil(timeoutMillis = 5_000) { login.tries.isNotEmpty() }
        }
        assertEquals(listOf("old-id" to "old-secret"), login.tries)
    }

    @Test fun signingInShowsWhoIsConnected() {
        val login = FakeMusicBrainzLogin()
        page(login) {
            fill(" an-id ", "a-secret\n")
            field(R.string.musicbrainz_client_secret).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            field(R.string.musicbrainz_client_secret).performImeAction()
            sees(R.string.musicbrainz_waiting)
            login.answer.complete(MusicBrainzSignIn.DONE)
            sees(R.string.musicbrainz_disconnect)
            sees(R.string.text_connected_as_fc3300, "alex")
            assertEquals(1, count("alex"))
            misses(R.string.musicbrainz_waiting)
            misses(R.string.musicbrainz_connect)
            tap(R.string.musicbrainz_your_ratings)
        }
        assertEquals(listOf("an-id" to "a-secret"), login.tries)
        assertEquals("https://musicbrainz.org/user/alex/ratings", opened.last())
    }

    @Test fun everyOtherOutcomeIsExplained() {
        val login = FakeMusicBrainzLogin()
        page(login) {
            fill()
            mapOf(
                MusicBrainzSignIn.REFUSED to R.string.musicbrainz_not_allowed, MusicBrainzSignIn.WRONG_KEY to R.string.musicbrainz_wrong_key,
                MusicBrainzSignIn.PORT_TAKEN to R.string.musicbrainz_port_taken, MusicBrainzSignIn.TIMED_OUT to R.string.musicbrainz_timed_out,
                MusicBrainzSignIn.OFFLINE to R.string.musicbrainz_offline,
            ).also { assertEquals(MusicBrainzSignIn.entries.toSet() - MusicBrainzSignIn.DONE, it.keys) }.forEach { (outcome, text) ->
                login.answer = CompletableDeferred(outcome)
                tap(R.string.musicbrainz_connect)
                sees(text, "43879")
            }
            // the last message goes once the next try starts, and what was typed stays
            login.answer = CompletableDeferred()
            tap(R.string.musicbrainz_connect)
            sees(R.string.musicbrainz_waiting)
            misses(R.string.musicbrainz_offline)
            waitUntil(timeoutMillis = 5_000) { login.tries.size == 6 }
        }
        assertEquals(List(6) { "an-id" to "a-secret" }, login.tries)
    }

    // on a phone the player and the menu lie over the end of the page
    @Test fun aMessageAndTheRowBelowItStayAboveTheBar() {
        val login = FakeMusicBrainzLogin()
        page(login, height = 760f, bar = 160.dp) {
            fun above(message: Int) {
                sees(message)
                waitForIdle()
                val (said, row) = listOf(message, R.string.musicbrainz_connect).map { onNode(hasText(appString(it))).fetchSemanticsNode() }
                assertTrue("${appString(message)} at ${said.boundsInRoot}", said.boundsInRoot.height >= said.size.height && said.boundsInRoot.top > 60)
                assertTrue("the row ends at ${row.positionInRoot.y + row.size.height}", row.positionInRoot.y + row.size.height <= 600)
            }
            fun connect() = onNode(hasText(appString(R.string.musicbrainz_connect))).performScrollTo().performClick()
            sees(R.string.musicbrainz_connect)
            connect()
            above(R.string.musicbrainz_keys_missing)
            fill()
            connect()
            sees(R.string.musicbrainz_waiting)
            login.answer.complete(MusicBrainzSignIn.WRONG_KEY)
            above(R.string.musicbrainz_wrong_key)

            // the answer comes while the browser still covers the page
            login.answer = CompletableDeferred()
            connect()
            sees(R.string.musicbrainz_waiting)
            onNode(hasText(appString(R.string.musicbrainz_create))).performScrollTo()
            covered = true
            waitForIdle()
            login.answer.complete(MusicBrainzSignIn.REFUSED)
            waitUntil(timeoutMillis = 5_000) { signIn.last?.waiting == false }
            mainClock.advanceTimeBy(1_000)
            waitForIdle()
            covered = false
            above(R.string.musicbrainz_not_allowed)
        }
    }

    @Test fun waitingCanBeCancelledAndStartedAgain() {
        val login = FakeMusicBrainzLogin()
        page(login) {
            fill()
            tap(R.string.musicbrainz_connect)
            tap(R.string.musicbrainz_open_again)
            assertEquals(List(2) { "https://example.com/authorize?try=1" }, opened)
            cancel()
            tap(R.string.musicbrainz_connect)
            waitUntil(timeoutMillis = 5_000) { login.tries.size == 2 }
            cancel()
            sees(R.string.musicbrainz_connect)
            waitUntil(timeoutMillis = 5_000) { login.listening == 0 }
        }
        assertEquals(null, login.name.value)
    }

    // a narrower window takes the page away
    @Test fun signingInGoesOnWithoutThePage() {
        val login = FakeMusicBrainzLogin()
        fun ComposeUiTest.comeBack(during: () -> Unit = {}) { shown = false; waitForIdle(); during(); shown = true }
        page(login) {
            fill()
            tap(R.string.musicbrainz_connect)
            sees(R.string.musicbrainz_open_again)
            comeBack()
            tap(R.string.musicbrainz_open_again)
            assertEquals(List(2) { "https://example.com/authorize?try=1" }, opened)
            comeBack { login.answer.complete(MusicBrainzSignIn.WRONG_KEY) }
            sees(R.string.musicbrainz_wrong_key)
            login.answer = CompletableDeferred()
            tap(R.string.musicbrainz_connect)
            waitUntil(timeoutMillis = 5_000) { login.tries.size == 2 }
            comeBack { login.answer.complete(MusicBrainzSignIn.DONE) }
            sees(R.string.musicbrainz_disconnect)
            assertEquals(1, count("alex"))
        }
        assertEquals(List(2) { "an-id" to "a-secret" }, login.tries)
    }

    // android can end aurora while the browser is in front
    @Test fun aSignInThatAuroraDidNotOutliveIsExplainedAndKeepsItsKey() {
        val gone = FakeMusicBrainzLogin()
        val login = FakeMusicBrainzLogin()
        page(login, seed = {
            MusicBrainzConnect(gone, scope, settingsStore).start("an-id", "a-secret") {}
            withTimeout(5_000) { settingsStore.musicBrainzTry.first { it != null } }
        }) {
            sees(R.string.musicbrainz_timed_out)
            tap(R.string.musicbrainz_connect)
            sees(R.string.musicbrainz_waiting)
            login.answer.complete(MusicBrainzSignIn.REFUSED)
            sees(R.string.musicbrainz_not_allowed)
            waitUntil(timeoutMillis = 5_000) { runBlocking { settings.musicBrainzTry.first() } == null }
            // a cancelled one is over too
            login.answer = CompletableDeferred()
            tap(R.string.musicbrainz_connect)
            waitUntil(timeoutMillis = 5_000) { login.tries.size == 2 }
            assertEquals("an-id" to "a-secret", runBlocking { settings.musicBrainzTry.first() })
            cancel()
            waitUntil(timeoutMillis = 5_000) { runBlocking { settings.musicBrainzTry.first() } == null }
        }
        assertEquals(List(2) { "an-id" to "a-secret" }, login.tries)
    }

    @Test fun aSettingsFileInUseDoesNotStopASignIn() = AccountEnvironment().use { environment ->
        val login = FakeMusicBrainzLogin().apply { answer.complete(MusicBrainzSignIn.DONE) }
        val inUse = object : IntegrationSettings by environment.container.settingsStore {
            override suspend fun setMusicBrainzTry(keys: Pair<String, String>?): Preferences = throw IOException("in use")
        }
        val connect = MusicBrainzConnect(login, environment.container.scope, inUse)
        connect.start("an-id", "a-secret") {}
        runBlocking { withTimeout(5_000) { while (connect.last?.waiting != false) delay(10) } }
        assertEquals(MusicBrainzSignIn.DONE, connect.last?.outcome)
    }

    // the real store on a disk that fails twice each time
    @Test fun aSaveThatFailsIsTriedAgainWhenASignInBeginsAndEnds() = AccountEnvironment().use { environment ->
        val disk = object : DataStore<Preferences> {
            override val data = MutableStateFlow(emptyPreferences())
            @Volatile var failures = 2
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences) = if (failures-- > 0) throw IOException("in use") else transform(data.value).also { data.value = it }
        }
        val store = SettingsStore(disk, environment.root, environment.root)
        val login = FakeMusicBrainzLogin()
        runBlocking {
            MusicBrainzConnect(login, environment.container.scope, store).start("an-id", "a-secret") {}
            withTimeout(5_000) { while (login.listening == 0) delay(10) }
            assertEquals("an-id" to "a-secret", store.musicBrainzTry.first())
            disk.failures = 2
            login.answer.complete(MusicBrainzSignIn.DONE)
            withTimeout(5_000) { store.musicBrainzTry.first { it == null } }
            Unit
        }
    }

    @Test fun aNewTryDoesNotWaitForTheEndOfACancelledOne() {
        val login = FakeMusicBrainzLogin().apply { ended = CompletableDeferred() }
        page(login) {
            fill()
            tap(R.string.musicbrainz_connect)
            waitUntil(timeoutMillis = 5_000) { login.listening == 1 }
            try {
                repeat(2) { round ->
                    cancel()
                    tap(R.string.musicbrainz_connect)
                    sees(R.string.musicbrainz_waiting)
                    waitUntil(timeoutMillis = 5_000) { login.tries.size == round + 2 && login.listening == 1 }
                }
            } finally {
                login.ended.complete(Unit)
            }
            login.answer.complete(MusicBrainzSignIn.DONE)
            sees(R.string.musicbrainz_disconnect)
        }
    }

    @Test fun aLoginWhoseNameCouldNotBeReadCountsAsConnected() = page(FakeMusicBrainzLogin("")) {
        sees(R.string.musicbrainz_disconnect)
        assertEquals(1, count(appString(R.string.text_connected_c2f9b7)))
        sees(R.string.musicbrainz_send)
        listOf(R.string.musicbrainz_get_key, R.string.musicbrainz_connect, R.string.musicbrainz_your_ratings, R.string.musicbrainz_waiting_to_send).forEach { assertEquals(0, count(appString(it))) }
    }

    @Test fun disconnectingFinishesWithoutThePage() {
        val login = FakeMusicBrainzLogin("alex").apply { leave = CompletableDeferred() }
        page(login) {
            sees(R.string.musicbrainz_disconnect_summary)
            misses(R.string.musicbrainz_get_key)
            tap(R.string.musicbrainz_disconnect)
            tap(R.string.musicbrainz_disconnect)
            shown = false
            waitForIdle()
            login.leave.complete(Unit)
            waitUntil(timeoutMillis = 5_000) { login.signedOut == 1 }
            shown = true
            sees(R.string.musicbrainz_get_key)
            sees(R.string.musicbrainz_connect)
        }
        assertEquals(1, login.signedOut)
    }

    @Test fun aRefusedLoginSignsInAgainWithTheSameKey() {
        val login = FakeMusicBrainzLogin("alex", refused = true)
        page(login, "saved-id" to "saved-secret") {
            sees(R.string.musicbrainz_refused)
            sees(R.string.musicbrainz_disconnect)
            tap(R.string.musicbrainz_sign_in_again)
            sees(R.string.musicbrainz_waiting)
            login.answer.complete(MusicBrainzSignIn.DONE)
            misses(R.string.musicbrainz_refused)
            misses(R.string.musicbrainz_sign_in_again)
            sees(R.string.text_connected_c2f9b7)
        }
        assertEquals(listOf("saved-id" to "saved-secret"), login.tries)
    }

    private fun ComposeUiTest.switch(id: Int) = onNode(isToggleable() and hasAnySibling(hasText(appString(id))), useUnmergedTree = true)
    private fun ComposeUiTest.becomes(value: Boolean, setting: Flow<Boolean>) = waitUntil(timeoutMillis = 5_000) { runBlocking { setting.first() } == value }

    @Test fun theSwitchesAreOnAndKeepWhatIsPicked() = page(FakeMusicBrainzLogin("alex")) {
        sees(R.string.text_connected_as_fc3300, "alex")
        sees(R.string.musicbrainz_average_summary)
        for (id in listOf(R.string.musicbrainz_send, R.string.musicbrainz_average)) switch(id).assertIsOn()
        tap(R.string.musicbrainz_send)
        becomes(false, settings.musicBrainzSend)
        sees(R.string.musicbrainz_send_off)
        assertEquals(0, count("alex"))
        switch(R.string.musicbrainz_send).assertIsOff()
        tap(R.string.musicbrainz_average)
        becomes(false, settings.musicBrainzAverage)
        // one says nothing about the other, and both can go back
        tap(R.string.musicbrainz_send)
        becomes(true, settings.musicBrainzSend)
        sees(R.string.text_connected_as_fc3300, "alex")
        switch(R.string.musicbrainz_average).assertIsOff()
        // opened again it is off from the first frame
        shown = false
        waitForIdle()
        shown = true
        sees(R.string.musicbrainz_average)
        switch(R.string.musicbrainz_average).assertIsOff()
    }

    @Test fun yourRatingsCountsEverySongAndAlbumOnce() = page(FakeMusicBrainzLogin("alex")) {
        sees(R.string.musicbrainz_your_ratings_summary)
        ratings.have(songs = 1, albums = 0)
        waitUntil(timeoutMillis = 5_000) { count(appPlural(R.plurals.track_count, 1)) == 1 }
        misses(R.string.musicbrainz_your_ratings_summary)
        ratings.have(songs = 31, albums = 7)
        val both = "${appPlural(R.plurals.track_count, 31)} · ${appPlural(R.plurals.album_count, 7)}"
        waitUntil(timeoutMillis = 5_000) { count(both) == 1 }
        // taken back
        ratings.saved.setStars("SONG-0", 0)
        waitUntil(timeoutMillis = 5_000) { count(appPlural(R.plurals.track_count, 30)) == 1 }
        tap(R.string.musicbrainz_your_ratings)
        assertEquals(listOf("https://musicbrainz.org/user/alex/ratings"), opened)
    }

    @Test fun whatWaitsShowsItsNumberOnlyWhileItWaits() {
        val login = FakeMusicBrainzLogin("alex")
        page(login) {
            sees(R.string.musicbrainz_your_ratings)
            misses(R.string.musicbrainz_waiting_to_send)
            waitUntil(timeoutMillis = 5_000) { ratings.accounts.value.musicBrainz != null }
            repeat(12) { ratings.rate(RatingTarget(RatingKind.SONG, "s$it", "$it", "Mara Quinn"), 4) }
            sees(R.string.musicbrainz_waiting_to_send_summary)
            // one stop for a screen reader
            onNode(hasText(appString(R.string.musicbrainz_waiting_to_send)) and hasText("12")).assertExists()
            // they don't go out by themselves then
            tap(R.string.musicbrainz_send)
            misses(R.string.musicbrainz_waiting_to_send_summary)
            tap(R.string.musicbrainz_send)
            sees(R.string.musicbrainz_waiting_to_send_summary)
            login.refused.value = true
            misses(R.string.musicbrainz_waiting_to_send_summary)
            sees(R.string.musicbrainz_waiting_to_send)
            login.refused.value = false
            login.name.value = null
            misses(R.string.musicbrainz_waiting_to_send)
        }
    }

    @Test fun theListSaysWhoIsConnected() {
        val login = FakeMusicBrainzLogin("alex")
        AccountEnvironment().use { environment ->
            val connect = MusicBrainzConnect(login, environment.container.scope, environment.container.settingsStore)
            runSkikoComposeUiTest(size = Size(840f, 1800f)) {
                var listenBrainz by mutableStateOf(false)
                setContent {
                    environment.Content {
                        if (listenBrainz) ListenBrainzIntegrationScreen(PaddingValues(), onBack = {})
                        else IntegrationsSettingsScreen(PaddingValues(), onBack = {}, onOpenLyrics = {}, onOpenLastfm = {}, onOpenListenBrainz = {}, onOpenArtistInfo = {},
                            onOpenMusicBrainz = { opened += "musicbrainz" }, musicBrainz = connect)
                    }
                }
                waitUntil(timeoutMillis = 5_000) { count("alex") == 1 }
                val others = count(appString(R.string.text_not_connected_8b02f3))
                login.name.value = ""
                waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText(appString(R.string.text_connected_c2f9b7))).fetchSemanticsNodes().size == 1 }
                assertEquals(others, count(appString(R.string.text_not_connected_8b02f3)))
                onNode(hasText("MusicBrainz")).performClick()
                login.refused.value = true
                sees(R.string.musicbrainz_sign_in_again)
                assertEquals("not the same as never connected", others, count(appString(R.string.text_not_connected_8b02f3)))
                connect.start("an-id", "a-secret") {}
                sees(R.string.text_connecting_fd3e79)
                login.answer.complete(MusicBrainzSignIn.DONE)
                waitUntil(timeoutMillis = 5_000) { count("alex") == 1 }
                runBlocking { environment.container.settingsStore.setMusicBrainzSend(false) }
                sees(R.string.text_paused_c7dfb6)
                assertEquals(0, count("alex"))
                listenBrainz = true
                sees(R.string.musicbrainz_love_hate)
            }
        }
        assertEquals(listOf("musicbrainz"), opened)
    }

    @Test fun theSearchFindsThePage() {
        val english = StringTable(Locale.ENGLISH)
        val rows = SettingsSearchIndex.rows.map { SettingsSearch.Candidate(it, english.string(it.title), it.subtitle?.let(english::string).orEmpty()) }
        for (query in listOf("musicbrainz", "connect musicbrainz", "rate songs", "send ratings", "average ratings"))
            assertEquals(query, Routes.SETTINGS_INTEGRATION_MUSICBRAINZ, SettingsSearch.rank(query, rows).firstOrNull()?.route)
        // the northern lights have a setting called just that, it only stands before this page
        assertEquals(listOf(Routes.SETTINGS_APPEARANCE_LIGHTS, Routes.SETTINGS_INTEGRATION_MUSICBRAINZ), SettingsSearch.rank("stars", rows).map { it.route }.distinct().take(2))
    }
}
