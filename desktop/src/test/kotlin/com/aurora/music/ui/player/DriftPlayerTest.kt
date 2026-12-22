package com.aurora.music.ui.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.data.PlayerStyle
import com.aurora.music.data.Session
import com.aurora.music.data.UiPrefs
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.player.PlayerController
import com.aurora.music.desktop.ui.LocalPlayer
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.player.PlayerScreen
import com.aurora.music.ui.shell.ShellPlayer
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalTestApi::class)
class DriftPlayerTest {
    // over a minute into the second song
    private var state by mutableStateOf(PlayerFixtures.playing.copy(isPlaying = false))
    private val calls = mutableListOf<String>()

    private fun drift(seed: suspend DesktopContainer.() -> Unit = {}, test: ComposeUiTest.() -> Unit) = AccountEnvironment {
        settingsStore.setLrclibEnabled(false)
        seed()
    }.use { environment ->
        val player = object : PlayerController by ShellPlayer(state) { override fun jumpTo(index: Int) { calls += "play $index" } }
        runSkikoComposeUiTest(size = Size(1440f, 900f)) {
            setContent {
                environment.Content(UiPrefs(playerStyle = PlayerStyle.DRIFT)) {
                    CompositionLocalProvider(LocalPlayer provides player) {
                        PlayerScreen(
                            state = state, onCollapse = {}, onTogglePlay = {}, onNext = { calls += "next" }, onPrevious = { calls += "previous" }, onSeek = {},
                            onToggleLike = {}, onToggleShuffle = {}, onCycleRepeat = {}, onOpenSpeedPitch = {}, onGoToAlbum = {}, onGoToArtist = {},
                            onOpenOutput = {}, onOpenSleep = {}, onOpenVisualizer = {}, onOpenSignalPath = {}, onSonicRadio = {}, onAutoDj = {},
                            paneContent = { _, _ -> },
                        )
                    }
                }
            }
            test()
        }
    }

    @Test fun thePreviousCoverPlaysTheSongItShows() = drift {
        onRoot().performMouseInput { click(Offset(1390f, 183f)) }
        waitForIdle()
        assertEquals(listOf("play 0"), calls)
    }

    @Test fun theLastSongsLinesAreGoneWhileTheNextOnesAreLookedUp() {
        val line = "Every heartbeat is a distant drum"
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val lyrics = request.requestUrl?.encodedPath == "/rest/getLyricsBySongId.view"
                    if (lyrics && request.requestUrl?.queryParameter("id") == "q2") { asked.countDown(); answer.await(30, TimeUnit.SECONDS) }
                    val body = if (lyrics) """"lyricsList":{"structuredLyrics":[{"synced":true,"line":[{"start":0,"value":"$line"}]}]}""" else """"version":"1.16.1""""
                    return MockResponse().setBody("""{"subsonic-response":{"status":"ok",$body}}""")
                }
            }
            server.start()
            try {
                drift({
                    sessionReady.first { it != null }
                    applySession(Session(server.url("/").toString().trimEnd('/'), "listener", "salt", "token"))
                }) {
                    waitUntil(timeoutMillis = 20_000) { onAllNodesWithText(line).fetchSemanticsNodes().isNotEmpty() }
                    runOnIdle { state = state.copy(current = PlayerFixtures.queue[2], currentIndex = 2) }
                    waitForIdle()
                    assertTrue(asked.await(20, TimeUnit.SECONDS))
                    onAllNodesWithText(line).assertCountEquals(0)
                }
            } finally {
                answer.countDown()
            }
        }
    }
}
