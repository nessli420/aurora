package com.aurora.music.ui.auth

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aurora.music.R
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.accountKey
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.localization.appString
import com.aurora.music.ui.screens.auth.LoginAttempts
import com.aurora.music.ui.screens.auth.SignInScreen
import com.aurora.music.ui.testing.differsFrom
import com.aurora.music.ui.testing.saveTo
import com.aurora.music.ui.testing.distinctColors
import com.aurora.music.viewmodel.AuthStep
import com.aurora.music.viewmodel.AuthViewModel
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.jetbrains.skia.Image
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class SignInScreenTest {
    private val music = createTempDirectory("aurora-music").toFile()
    private val albums = File(music, "Albums")
    private val opened = mutableListOf<String>()
    private lateinit var vm: AuthViewModel

    @After fun tearDown() { music.deleteRecursively() }

    @Composable
    private fun SignIn() {
        val container = LocalDesktopContainer.current
        val model: AuthViewModel = viewModel { AuthViewModel(container) }
        SideEffect { vm = model }
        val state by model.state.collectAsState()
        val folders by model.musicFolders.collectAsState()
        val saved by container.settingsStore.savedSessions.collectAsState(emptyList())
        val uris = object : UriHandler { override fun openUri(uri: String) { opened += uri } }
        CompositionLocalProvider(LocalUriHandler provides uris) {
            SignInScreen(
                state = state, onSelectType = model::selectType, onScheme = model::onScheme, onHost = model::onHost,
                onUsername = model::onUsername, onPassword = model::onPassword, onBack = model::back,
                canContinueServer = model.canContinueServer, onContinueServer = model::continueToCredentials,
                canSubmit = model.canSubmit, onSignIn = { model.signIn {} }, onLocal = model::signInLocal,
                musicFolders = folders, onAddFolder = model::addMusicFolder, onRemoveFolder = model::removeMusicFolder,
                savedSessions = saved, onUseSaved = { model.useSaved(it) },
            )
        }
    }

    private fun scene(name: String, seed: suspend com.aurora.music.desktop.DesktopContainer.() -> Unit = {}) =
        AccountScene(name, width = 1100, seed = seed) { SignIn() }

    @Test fun localFoldersAreManagedAndSignInAsTheLocalLibrary() {
        scene("sign-in", seed = { desktopSettings.setMusicFolders(listOf(music.path, albums.path)) }).use { scene ->
            val type = scene.shot("-type")
            assertTrue(type.distinctColors() > 20)
            scene.click(549f, 283f)
            assertEquals(AuthStep.FOLDERS, vm.state.value.step)
            assertEquals(ServerType.LOCAL, vm.state.value.type)
            assertTrue(scene.shot("-folders").differsFrom(type))
            scene.click(842f, 507f)
            assertEquals(listOf(music.path), scene.await(read = { desktopSettings.musicFolders.first() }) { it.size == 1 })
            scene.shot("-folders-one")
            scene.click(254f, 270f)
            assertEquals(AuthStep.TYPE, vm.state.value.step)
            scene.click(549f, 283f)
            scene.click(549f, 628f)
            val session = scene.await(read = { settingsStore.session.first() }) { it != null }!!
            assertEquals(ServerType.LOCAL, session.type)
            scene.await(read = { sessionReady.value }) { it == true }
            assertTrue(scene.container.isLocal)
        }
    }

    @Test fun localContinueNeedsAFolder() {
        scene("sign-in-no-folders").use { scene ->
            scene.click(549f, 283f)
            assertEquals(AuthStep.FOLDERS, vm.state.value.step)
            scene.shot()
            scene.click(549f, 608f)
            scene.settle(300)
            assertNull(kotlinx.coroutines.runBlocking { scene.container.settingsStore.session.first() })
            assertFalse(vm.state.value.loading)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun navidromeSignInShowsErrorsThenConnects() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
            val address = server.url("/")
            AccountEnvironment().use { environment ->
                runSkikoComposeUiTest(size = Size(1100f, 900f)) {
                    setContent { environment.Content { SignIn() } }
                    onNodeWithText("Navidrome").performClick()
                    assertEquals(ServerType.SUBSONIC, vm.state.value.type)
                    onNodeWithText(appString(R.string.text_continue_2e0262)).assertIsNotEnabled()
                    onNodeWithText("${address.scheme}://").performClick()
                    onNodeWithText(appString(R.string.text_server_address_b06792))
                        .performTextReplacement("${address.host}:${address.port}")
                    onNodeWithText(appString(R.string.text_continue_2e0262)).performClick()
                    assertEquals(AuthStep.CREDENTIALS, vm.state.value.step)
                    val credentials = Image.makeFromBitmap(captureToImage().asSkiaBitmap())
                        .saveTo(accountShots, "sign-in-navidrome-credentials")
                    onNodeWithText(appString(R.string.text_username_84c290)).performTextReplacement("mara")
                    val password = onNodeWithText(appString(R.string.text_password_8be3c9))
                    password.performTextReplacement("wrong")
                    assertEquals(ServerType.SUBSONIC, vm.state.value.type)
                    assertEquals("${address.scheme}://", vm.state.value.scheme)
                    val connect = onNodeWithText(appString(R.string.text_connect_b65463))
                    connect.performClick()
                    waitUntil(timeoutMillis = 5_000) { !vm.state.value.loading && vm.state.value.error != null }
                    val message = appString(R.string.text_wrong_username_or_password_85b465)
                    assertEquals(message, vm.state.value.error)
                    onNodeWithText(message).assertIsDisplayed()
                    val error = Image.makeFromBitmap(captureToImage().asSkiaBitmap())
                        .saveTo(accountShots, "sign-in-navidrome-error")
                    assertTrue(error.differsFrom(credentials))
                    assertEquals("/rest/ping.view", server.takeRequest().requestUrl!!.encodedPath)

                    password.performTextReplacement("secret")
                    connect.performClick()
                    waitUntil(timeoutMillis = 5_000) { !vm.state.value.loading && vm.state.value.password.isEmpty() }
                    val session = kotlinx.coroutines.runBlocking { environment.container.settingsStore.session.first() }!!
                    assertEquals(ServerType.SUBSONIC, session.type)
                    assertEquals(address.toString().trimEnd('/'), session.server)
                    assertEquals("mara", session.username)
                    assertEquals("", vm.state.value.password)
                    assertEquals("/rest/ping.view", server.takeRequest().requestUrl!!.encodedPath)
                }
            }
        }
    }

    @Test fun plexAsksOnlyForATokenAndLinksToHelp() {
        scene("sign-in-plex").use { scene ->
            scene.click(549f, 589f)
            assertEquals(ServerType.PLEX, vm.state.value.type)
            vm.onHost("https://plex.local:32400")
            assertEquals("https://", vm.state.value.scheme)
            assertEquals("plex.local:32400", vm.state.value.host)
            scene.settle()
            scene.click(549f, 627f)
            assertEquals(AuthStep.CREDENTIALS, vm.state.value.step)
            scene.shot()
            assertFalse(vm.canSubmit)
            vm.onPassword("token")
            assertTrue(vm.canSubmit)
            scene.click(331f, 577f)
            assertEquals(listOf("https://support.plex.tv/articles/204059436-finding-an-authentication-token-x-plex-token/"), opened)
            scene.click(825f, 426f)
            assertEquals(AuthStep.SERVER, vm.state.value.step)
        }
    }

    // these two dropped the https:// and then asked the server without encryption
    @Test fun aPastedAddressSetsTheSchemeForEveryServer() {
        AccountEnvironment().use { environment ->
            val model = AuthViewModel(environment.container)
            try {
                for (type in listOf(ServerType.SUBSONIC, ServerType.JELLYFIN, ServerType.PLEX, ServerType.AUDIOBOOKSHELF)) {
                    model.reset()
                    model.selectType(type)
                    model.onHost("https://music.example.com/server")
                    assertEquals("$type", "https://" to "music.example.com/server", model.state.value.scheme to model.state.value.host)
                    model.onHost("music.example.com")
                    assertEquals("$type", "https://" to "music.example.com", model.state.value.scheme to model.state.value.host)
                }
            } finally {
                model.viewModelScope.cancel()
            }
        }
    }

    // an open sign-in window belongs to the step on the page, and closed when the main window was made narrower
    @OptIn(ExperimentalTestApi::class)
    @Test fun aStepStaysOpenWhenThePageCrossesIntoTheOtherLayout() {
        AccountEnvironment().use { environment ->
            runSkikoComposeUiTest(size = Size(1400f, 900f)) {
                var width by mutableStateOf(1300.dp)
                setContent { environment.Content { Box(Modifier.requiredWidth(width)) { SignIn() } } }
                runOnIdle { vm.selectType(ServerType.YOUTUBE_MUSIC) }
                onNodeWithText(appString(R.string.text_connection_details_ab30a5)).performClick()
                val open = appString(R.string.text_hide_connection_details_64711a)
                onNodeWithText(open).assertExists()
                for (next in listOf(1000.dp, 1300.dp)) {
                    width = next
                    waitForIdle()
                    onNodeWithText(open).assertExists("closed at $next")
                }
                // it still follows what happens on the page
                runOnIdle { vm.back() }
                onNodeWithText(open).assertDoesNotExist()
                onNodeWithText("Navidrome").assertExists()
            }
        }
    }

    // a login that failed was never tried again, and opening the window anew starts the whole sign-in over
    @Test fun aLoginIsTriedOnceAndOnceMoreAfterAReload() {
        val attempts = LoginAttempts()
        assertTrue(attempts.isNew("token"))
        attempts.made("token")
        assertFalse(attempts.isNew("token"))
        assertTrue(attempts.isNew("another account"))
        attempts.again()
        assertTrue(attempts.isNew("token"))
        attempts.made("token")
        assertFalse(attempts.isNew("token"))
    }

    @Test fun savedAccountsExpandAndSwitch() {
        val navidrome = Session("http://nas:4533", "mara", "salt", "token")
        scene("sign-in-saved", seed = {
            settingsStore.addSavedSession(navidrome)
            settingsStore.addSavedSession(Session("spotify", "mara", "", "t", ServerType.SPOTIFY))
        }).use { scene ->
            val collapsed = scene.shot()
            scene.click(549f, 253f)
            assertTrue(scene.shot("-expanded").differsFrom(collapsed))
            scene.click(549f, 326f)
            val session = scene.await(read = { settingsStore.session.first() }) { it != null }!!
            assertEquals(navidrome.accountKey(), session.accountKey())
        }
    }
}
