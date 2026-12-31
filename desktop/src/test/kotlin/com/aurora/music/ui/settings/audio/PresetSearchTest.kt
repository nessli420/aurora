package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.ParamBand
import com.aurora.music.data.ParsedEq
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.SQUIG_INSTANCES
import com.aurora.music.data.SQUIG_TARGETS
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SignalPath
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.data.routes.ProcessingRouteKind
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.player.RulePublisher
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.settings.EqualizerScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalTestApi::class)
class PresetSearchTest {
    private val phones = """[{"name":"Sennheiser","phones":[{"name":"HD 600","file":"HD 600"}]}]"""
    private val failed get() = appString(R.string.text_could_not_load_presets_try_another_search_8452dd)

    // the searches of this test stay on this computer
    private fun DesktopContainer.awaitSite(url: String) {
        val site = javaClass.getDeclaredField("squigBase").apply { isAccessible = true }.get(this) as StateFlow<*>
        runBlocking { withTimeout(20_000) { site.first { it == url } } }
    }

    private fun SkikoComposeUiTest.shows(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun SkikoComposeUiTest.press(text: String) = onNodeWithText(text).performScrollTo().performClick()

    private fun SkikoComposeUiTest.open(environment: AccountEnvironment) {
        setContent {
            environment.Content {
                EqualizerScreen(PaddingValues(), MutableStateFlow(SignalPath()), onBack = {}, onOpenLoudness = {}, onOpenProcessingPresets = {}, onOpenProcessingRack = {}, onOpenImpulses = {})
            }
        }
        // once open, the panel names it a second time
        press(appString(R.string.correction_title))
        waitForIdle()
    }

    private fun presets(server: MockWebServer, block: SkikoComposeUiTest.() -> Unit) {
        val url = server.url("/").toString().trimEnd('/')
        AccountEnvironment { settingsStore.setSquigBaseUrl(url) }.use { environment ->
            environment.container.awaitSite(url)
            runSkikoComposeUiTest(size = Size(840f, 1000f)) {
                open(environment)
                press(appString(R.string.text_live_squig_link_308ef5))
                waitForIdle()
                block()
            }
        }
    }

    @Test fun theDeviceEqSaysThatItWaitsForTheRack() = AccountEnvironment {
        settingsStore.setProcessingRack(ProcessingRack.recommended(AudioPrefs()).copy(enabled = true)).getOrThrow()
        settingsStore.processingRoutes.publish(ProcessingRoute(ProcessingRouteKind.ANDROID, RulePublisher.routeKey("dac"), "DAC"))
        settingsStore.bindEqToCurrentOutput("HD 600", -3f, listOf(ParamBand(1000f, 2f, 1f))).getOrThrow()
    }.use { environment ->
        val waiting = appString(R.string.eq_waits_for_rack, "HD 600")
        runSkikoComposeUiTest(size = Size(840f, 1000f)) {
            setContent {
                environment.Content {
                    EqualizerScreen(PaddingValues(), MutableStateFlow(SignalPath()), onBack = {}, onOpenLoudness = {}, onOpenProcessingPresets = {}, onOpenProcessingRack = {}, onOpenImpulses = {})
                }
            }
            waitUntil(timeoutMillis = 20_000) { shows(waiting) }
            onNodeWithText(appString(R.string.text_use_standard_settings_4e6ed9)).performClick()
            waitUntil(timeoutMillis = 20_000) { shows("HD 600") }
            assertFalse(shows(waiting))
        }
    }

    private fun <T> SkikoComposeUiTest.stored(store: SettingsStore, read: suspend SettingsStore.() -> T, done: (T) -> Boolean) =
        waitUntil(timeoutMillis = 20_000) { done(runBlocking { store.read() }) }

    @Test fun theLibraryOfAndroidIsHereToo() = AccountEnvironment().use { environment ->
        runSkikoComposeUiTest(size = Size(840f, 2400f)) {
            open(environment)
            onNodeWithText(appString(R.string.text_search_brand_or_model_673f49)).performTextReplacement("Sennheiser HD 600")
            waitUntil(timeoutMillis = 20_000) { shows("Sennheiser HD 600") && onAllNodesWithText("Sennheiser HD 600").fetchSemanticsNodes().size > 1 }
        }
    }

    @Test fun squigLinkKeepsItsSiteAndTarget() = AccountEnvironment().use { environment ->
        runSkikoComposeUiTest(size = Size(840f, 1000f)) {
            open(environment)
            press(appString(R.string.text_live_squig_link_308ef5))
            press(SQUIG_INSTANCES[1].first)
            stored(environment.container.settingsStore, { squigBaseUrl.first() }) { it == SQUIG_INSTANCES[1].second }
            press(SQUIG_TARGETS[1].first)
            stored(environment.container.settingsStore, { squigTarget.first() }) { it == SQUIG_TARGETS[1].second }
        }
    }

    @Test fun oneSwitchComparesWithAndWithoutTheCorrection() = AccountEnvironment {
        settingsStore.processingRoutes.publish(ProcessingRoute(ProcessingRouteKind.ANDROID, RulePublisher.routeKey("dac"), "DAC"))
        settingsStore.setHeadphoneCorrection(HeadphoneCorrection("HD 600", ParsedEq(-3f, listOf(ParamBand(1000f, 2f, 1f))), "AutoEQ")).getOrThrow()
    }.use { environment ->
        val store = environment.container.settingsStore
        runSkikoComposeUiTest(size = Size(840f, 1000f)) {
            open(environment)
            waitUntil(timeoutMillis = 20_000) { shows("HD 600 · AutoEQ") }
            press(appString(R.string.correction_play))
            stored(store, { headphoneCorrections.first() }) { !it.enabled && it.devices.size == 1 }
            press(appString(R.string.text_remove_e96390))
            stored(store, { headphoneCorrections.first() }) { it.devices.isEmpty() }
            assertTrue(runBlocking { store.audioPrefs.first() }.dspParametric.isEmpty())
        }
    }

    @Test fun anImportFollowsTheOutputOnlyAfterSayingSo() = AccountEnvironment().use { environment ->
        val store = environment.container.settingsStore
        val dac = ProcessingRoute(ProcessingRouteKind.ANDROID, RulePublisher.routeKey("dac"), "DAC")
        val speaker = dac.copy(key = RulePublisher.routeKey("speaker"), label = "Speaker", correctionKey = RulePublisher.routeKey("speaker"))
        store.processingRoutes.publish(dac)
        runSkikoComposeUiTest(size = Size(840f, 2400f)) {
            open(environment)
            press(appString(R.string.correction_import))
            onNodeWithText(appString(R.string.text_eq_text_7e59d7)).performTextReplacement("Preamp: -3 dB\nFilter: ON PK Fc 1000 Hz Gain 2 dB Q 1")
            onNodeWithText(appString(R.string.text_preview_f1fbb2)).performClick()
            waitUntil(timeoutMillis = 20_000) { shows(appString(R.string.correction_use)) }
            store.processingRoutes.publish(speaker)
            onNodeWithText(appString(R.string.correction_use)).performClick()
            waitUntil(timeoutMillis = 20_000) { shows("The output changed. Try again.") }
            assertTrue(runBlocking { store.headphoneCorrections.first() }.devices.isEmpty())
            onNodeWithText(appString(R.string.correction_use)).performClick()
            stored(store, { headphoneCorrections.first() }) { all -> all.devices.map { it.deviceKey } == listOf(speaker.key) }
        }
    }

    @Test fun aSiteThatCannotBeReachedSaysSo() = MockWebServer().use { server ->
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody(phones))
        presets(server) {
            onNodeWithText(appString(R.string.text_search_live_iem_measurements_24a92f)).performTextReplacement("hd 600")
            waitUntil(timeoutMillis = 20_000) { shows(failed) }
            onNodeWithText("hd 600").performTextReplacement("hd 60")
            waitUntil(timeoutMillis = 20_000) { shows("Sennheiser HD 600") }
            assertFalse(shows(failed))
        }
    }

    @Test fun aSearchThatWasReplacedChangesNothing() = MockWebServer().use { server ->
        val replaced = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (server.requestCount > 1) return MockResponse().setBody(phones).setBodyDelay(500, TimeUnit.MILLISECONDS)
                replaced.await(20, TimeUnit.SECONDS)
                return MockResponse().setResponseCode(503)
            }
        }
        presets(server) {
            mainClock.autoAdvance = false
            fun until(done: () -> Boolean) = waitUntil(timeoutMillis = 20_000) { mainClock.advanceTimeBy(48); done() }
            onNodeWithText(appString(R.string.text_search_live_iem_measurements_24a92f)).performTextReplacement("hd")
            until { server.requestCount == 1 }
            onNodeWithText("hd").performTextReplacement("hd 600")
            until { shows("hd 600") }
            mainClock.advanceTimeBy(1_000)
            replaced.countDown()
            // the first search fails while the second one waits, and only the second one has something to say
            until { assertFalse("a failure of the first search", shows(failed)); shows("Sennheiser HD 600") }
            assertEquals(2, server.requestCount)
        }
    }
}
