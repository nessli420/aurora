package com.aurora.music.ui

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.PaddingValues
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.aurora.music.AuroraApplication
import com.aurora.music.MainActivity
import com.aurora.music.R
import com.aurora.music.data.Session
import com.aurora.music.localization.appString
import com.aurora.music.playback.PrecisionPlaybackDeviceTest
import com.aurora.music.ui.screens.radio.RadioScreen
import com.aurora.music.viewmodel.PlayerViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class SubsonicRadioDeviceTest {
    private val fixture = PrecisionPlaybackDeviceTest()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Before fun setup() = fixture.keepTargetForegroundForAudioFocus()
    @After fun cleanup() = fixture.removeFixturesAndFinishActivity()

    @Test fun tappingServerStationStartsLivePlayback() = stationPlays("/station.wav")

    // what many stations hand out: a small file that names the stream
    @Test fun aStationPublishedAsAPlaylistFilePlaysItsStream() = stationPlays("/listen.pls")

    private fun stationPlays(published: String) {
        val app = instrumentation.targetContext.applicationContext as AuroraApplication
        val container = app.container
        val store = container.settingsStore
        val originalSession = runBlocking { store.session.first() }
        val originalOffline = runBlocking { store.offlineMode.first() }
        val audio = fixture.tone(44_100, 12).readBytes()
        val stationName = "Navidrome Studio Radio"
        val streamed = AtomicBoolean(false)
        MockWebServer().use { server ->
            server.start()
            val streamUrl = server.url("/station.wav")
            val session = Session(server.url("/music").toString(), "listener", "salt", "test-token")
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = requireNotNull(request.requestUrl)
                    if (url.encodedPath == streamUrl.encodedPath) {
                        streamed.set(true)
                        return MockResponse().setHeader("Content-Type", "audio/wav")
                            .setChunkedBody(Buffer().write(audio), 16_384)
                    }
                    if (url.encodedPath == "/listen.pls") return MockResponse().setHeader("Content-Type", "audio/x-scpls")
                        .setBody("[playlist]\nNumberOfEntries=1\nFile1=$streamUrl\nTitle1=$stationName\nLength1=-1\nVersion=2\n")
                    val payload = if (url.encodedPath == "/music/rest/getInternetRadioStations.view") {
                        if (url.queryParameter("u") != session.username || url.queryParameter("t") != session.token)
                            return MockResponse().setResponseCode(401)
                        ""","internetRadioStations":{"internetRadioStation":[{"id":"55","name":"$stationName","streamUrl":"${server.url(published)}"}]}"""
                    } else ""
                    return MockResponse().setHeader("Content-Type", "application/json")
                        .setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"$payload}}""")
                }
            }
            fixture.withProcessingFixture(0) { controller, _ ->
                val activity = fixture.main {
                    ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<MainActivity>().single()
                }
                val player = fixture.main { ViewModelProvider(app)[PlayerViewModel::class.java] }
                try {
                    runBlocking {
                        store.setOfflineMode(false)
                        container.applySession(session)
                    }
                    fixture.main { activity.setContent { RadioScreen(PaddingValues(), {}, player::play) } }
                    fun visible(label: String): AccessibilityNodeInfo? {
                        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                            if (node.isVisibleToUser && node.text?.toString() == label) return node
                            return (0 until node.childCount).firstNotNullOfOrNull { node.getChild(it)?.let(::find) }
                        }
                        return instrumentation.uiAutomation.rootInActiveWindow?.let(::find)
                    }
                    fixture.await("configured station displayed under Server Stations") {
                        visible(appString(R.string.server_radio_stations)) != null && visible(stationName) != null
                    }
                    var row = requireNotNull(visible(stationName))
                    while (!row.isClickable) row = requireNotNull(row.parent)
                    val started = System.nanoTime()
                    assertTrue(row.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    fixture.await("selected station plays as live radio and produces audio", controller) {
                        val samples = container.signalPath.value.measurements?.before
                        fixture.main {
                            controller.playbackState == Player.STATE_READY && controller.isPlaying &&
                                controller.currentPosition >= 250 && player.state.value.isLive &&
                                player.state.value.current.title == stationName
                        } && samples != null && samples.measuredAtNanos > started && samples.leftRms > 0.01
                    }
                    assertTrue("Fetched audio from the configured stream", streamed.get())
                } finally {
                    fixture.main { controller.stop(); controller.clearMediaItems(); activity.setContentView(View(activity)) }
                    runBlocking {
                        if (originalSession != null) container.applySession(originalSession) else container.signOut()
                        container.forgetSavedSession(session)
                        store.setOfflineMode(originalOffline)
                    }
                }
            }
        }
    }
}
