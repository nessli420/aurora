package com.aurora.music.ui.rating

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.MusicBrainzSignIn
import com.aurora.music.data.SettingsSearch
import com.aurora.music.localization.StringTable
import com.aurora.music.localization.appString
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.settings.IntegrationsSettingsScreen
import com.aurora.music.ui.screens.settings.ListenBrainzIntegrationScreen
import com.aurora.music.ui.screens.settings.MusicBrainzIntegrationScreen
import com.aurora.music.ui.screens.settings.SettingsSearchIndex
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

@OptIn(ExperimentalTestApi::class)
class MusicBrainzSettingsTest {
    private val opened = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val browser = object : UriHandler { override fun openUri(uri: String) { opened += uri } }
    private val clipboard = FakeClipboard()
    private var shown by mutableStateOf(true)

    private fun page(login: FakeMusicBrainzLogin, keys: Pair<String, String> = "" to "", block: ComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        val connect = MusicBrainzConnect(login, environment.container.scope)
        runSkikoComposeUiTest(size = Size(420f, 1600f)) {
            setContent {
                environment.Content {
                    CompositionLocalProvider(LocalUriHandler provides browser, LocalClipboardManager provides clipboard) {
                        if (shown) MusicBrainzIntegrationScreen(PaddingValues(), onBack = {}, connect, keys)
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
        }
        assertEquals(List(6) { "an-id" to "a-secret" }, login.tries)
    }

    @Test fun waitingCanBeCancelledAndStartedAgain() {
        val login = FakeMusicBrainzLogin()
        page(login) {
            fill()
            tap(R.string.musicbrainz_connect)
            tap(R.string.musicbrainz_open_again)
            assertEquals(List(2) { "https://example.com/authorize?try=1" }, opened)
            tap(R.string.text_cancel_77dfd2)
            // the fake fails when the next try starts before the last one has let go of the port
            tap(R.string.musicbrainz_connect)
            waitUntil(timeoutMillis = 5_000) { login.tries.size == 2 }
            tap(R.string.text_cancel_77dfd2)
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

    @Test fun aNewTryWaitsForThePortOfEveryCancelledOne() {
        val login = FakeMusicBrainzLogin().apply { free = CompletableDeferred() }
        page(login) {
            fill()
            tap(R.string.musicbrainz_connect)
            waitUntil(timeoutMillis = 5_000) { login.listening == 1 }
            repeat(2) {
                tap(R.string.text_cancel_77dfd2)
                tap(R.string.musicbrainz_connect)
                sees(R.string.musicbrainz_waiting)
            }
            Thread.sleep(200)
            assertEquals(1, login.tries.size)
            login.free.complete(Unit)
            waitUntil(timeoutMillis = 5_000) { login.tries.size == 2 && login.listening == 1 }
        }
    }

    @Test fun aLoginWhoseNameCouldNotBeReadCountsAsConnected() = page(FakeMusicBrainzLogin("")) {
        sees(R.string.musicbrainz_disconnect)
        assertEquals(1, count(appString(R.string.text_connected_c2f9b7)))
        listOf(R.string.musicbrainz_get_key, R.string.musicbrainz_connect, R.string.musicbrainz_your_ratings).forEach { assertEquals(0, count(appString(it))) }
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

    @Test fun theListSaysWhoIsConnected() {
        val login = FakeMusicBrainzLogin("alex")
        AccountEnvironment().use { environment ->
            runSkikoComposeUiTest(size = Size(840f, 1800f)) {
                var listenBrainz by mutableStateOf(false)
                setContent {
                    environment.Content {
                        if (listenBrainz) ListenBrainzIntegrationScreen(PaddingValues(), onBack = {})
                        else IntegrationsSettingsScreen(PaddingValues(), onBack = {}, onOpenLyrics = {}, onOpenLastfm = {}, onOpenListenBrainz = {}, onOpenArtistInfo = {},
                            onOpenMusicBrainz = { opened += "musicbrainz" }, login = login)
                    }
                }
                waitUntil(timeoutMillis = 5_000) { count("alex") == 1 }
                val others = count(appString(R.string.text_not_connected_8b02f3))
                login.name.value = ""
                waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText(appString(R.string.text_connected_c2f9b7))).fetchSemanticsNodes().size == 1 }
                assertEquals(others, count(appString(R.string.text_not_connected_8b02f3)))
                onNode(hasText("MusicBrainz")).performClick()
                login.refused.value = true
                waitUntil(timeoutMillis = 5_000) { count(appString(R.string.text_not_connected_8b02f3)) == others + 1 }
                listenBrainz = true
                sees(R.string.musicbrainz_love_hate)
            }
        }
        assertEquals(listOf("musicbrainz"), opened)
    }

    @Test fun theSearchFindsThePage() {
        val english = StringTable(Locale.ENGLISH)
        val rows = SettingsSearchIndex.rows.map { SettingsSearch.Candidate(it, english.string(it.title), it.subtitle?.let(english::string).orEmpty()) }
        for (query in listOf("musicbrainz", "connect musicbrainz", "rate songs", "stars"))
            assertEquals(query, Routes.SETTINGS_INTEGRATION_MUSICBRAINZ, SettingsSearch.rank(query, rows).firstOrNull()?.route)
    }
}
