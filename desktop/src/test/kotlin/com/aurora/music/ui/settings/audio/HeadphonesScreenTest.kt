package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.AutoEqRepository
import com.aurora.music.data.DspMode
import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.ParamBand
import com.aurora.music.data.ParsedEq
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.SQUIG_INSTANCES
import com.aurora.music.data.SQUIG_TARGETS
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SignalPath
import com.aurora.music.data.SquigEqRepository
import com.aurora.music.data.remote.SquigClient
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.data.routes.ProcessingRouteKind
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.player.RulePublisher
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.correction.HeadphonesPage
import com.aurora.music.ui.screens.settings.EqualizerScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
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
class HeadphonesScreenTest {
    private val dac = ProcessingRoute(ProcessingRouteKind.ANDROID, RulePublisher.routeKey("dac"), "DAC")
    private val speaker = ProcessingRoute(ProcessingRouteKind.ANDROID, RulePublisher.routeKey("speaker"), "Speaker")
    private val band = ParamBand(1000f, 2f, 1f)
    private val old = HeadphoneCorrection("Old phones", ParsedEq(-3f, listOf(band)), "AutoEQ · someone")
    private val model = "Sennheiser HD 600"

    // both libraries on this computer, so a search never leaves it
    private class Web(private val phoneBook: () -> MockResponse, private val preset: () -> MockResponse) : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = when {
            request.path!!.endsWith("phone_book.json") -> phoneBook()
            request.path!!.startsWith("/data/") -> MockResponse().setBody((0..40).joinToString("\n") { i -> "${20 * Math.pow(1000.0, i / 40.0)} ${if (request.path!!.contains("Target")) 80 else 80 + i / 8.0}" })
            else -> preset()
        }
    }

    private class Page(val test: SkikoComposeUiTest, val environment: AccountEnvironment) {
        val store: SettingsStore get() = environment.container.settingsStore
        fun shows(text: String) = test.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        fun until(done: () -> Boolean) = test.waitUntil(timeoutMillis = 20_000) { done() }
        fun wait(text: String) = until { shows(text) }
        // a model has a row for each place that measured it, the first one will do
        fun press(text: String) {
            val shown = hasText(text) and !hasSetTextAction()
            test.onNode(hasScrollToNodeAction()).performScrollToNode(shown)
            test.onAllNodes(shown)[0].performScrollTo().performClick()
        }
        fun type(text: String) { test.onNode(hasSetTextAction()).performTextReplacement(text) }
        fun <T> stored(read: suspend SettingsStore.() -> T, done: (T) -> Boolean) = until { done(runBlocking { store.read() }) }
        fun corrections() = runBlocking { store.headphoneCorrections.first() }
        fun openRows() = test.onAllNodes(SemanticsMatcher("open") { it.config.getOrNull(SemanticsActions.OnClick)?.label == appString(R.string.text_hide_34d8b6) }).fetchSemanticsNodes().size
        fun rows(text: String) = test.onAllNodes(hasText(text) and !hasSetTextAction()).fetchSemanticsNodes().size
    }

    private val site = """[{"name":"Moondrop","phones":[{"name":"HD 600 Aria","file":"Aria"}]}]"""
    private val bands = "Preamp: -4 dB\nFilter 1: ON PK Fc 100 Hz Gain 4 dB Q 1\nFilter 2: ON PK Fc 3000 Hz Gain -2 dB Q 1"

    private fun page(phoneBook: () -> MockResponse = { MockResponse().setBody(site) }, preset: () -> MockResponse = { MockResponse().setBody(bands) },
        seed: suspend DesktopContainer.() -> Unit = { settingsStore.processingRoutes.publish(dac) }, waiting: String? = null, untouched: Boolean = false, height: Float = 2400f, block: Page.(MockWebServer) -> Unit) = MockWebServer().use { server ->
        server.dispatcher = Web(phoneBook, preset)
        val url = server.url("/").toString().trimEnd('/')
        AccountEnvironment { settingsStore.setSquigBaseUrl(url); seed() }.use { environment ->
            val http = OkHttpClient()
            val library = AutoEqRepository(http, "$url/library", "$url/speakers")
            val squig = SquigEqRepository(SquigClient(http), { url }, { SQUIG_TARGETS[0].second })
            runSkikoComposeUiTest(size = Size(840f, height)) {
                setContent { environment.Content { HeadphonesPage(environment.container.settingsStore, library, squig, waiting, PaddingValues(), onBack = {}, untouched = untouched) } }
                Page(this, environment).run { wait(appString(R.string.headphones_find)); block(server) }
            }
        }
    }

    @Test fun threeTapsFindAndUseAHeadphone() = page {
        test.onNode(hasSetTextAction()).assertIsFocused()
        // an example fills the field, a result opens, the button uses it
        press("HD 600")
        wait(model)
        press(model)
        wait(appString(R.string.headphones_use))
        assertTrue(corrections().devices.isEmpty())
        press(appString(R.string.headphones_use))
        stored({ headphoneCorrections.first() }) { all -> all.enabled && all.devices.map { it.deviceKey to it.correction.name } == listOf(dac.key to model) }
        wait(appString(R.string.audio_in_use))
        wait(appString(R.string.headphones_used_on, "DAC"))
        assertFalse("the list closes", shows(appString(R.string.headphones_use)))
        assertTrue(corrections().devices.single().correction.source.startsWith("AutoEQ · "))
        assertTrue(runBlocking { store.audioPrefs.first() }.dspParametric.isEmpty())
    }

    @Test fun undoBringsBackTheCorrectionFromBefore() = page(seed = {
        settingsStore.processingRoutes.publish(dac)
        settingsStore.setHeadphoneCorrection(old, dac.key).getOrThrow()
        settingsStore.setHeadphoneCorrectionsEnabled(false).getOrThrow()
    }) {
        wait(old.name)
        test.onAllNodes(hasSetTextAction() and isFocused()).fetchSemanticsNodes().let { assertTrue("no keyboard over a correction", it.isEmpty()) }
        type(model)
        until { rows(model) > 0 }
        press(model)
        wait(appString(R.string.headphones_use))
        press(appString(R.string.headphones_use))
        stored({ headphoneCorrections.first() }) { it.enabled && it.devices.single().correction.name == model }
        wait(appString(R.string.text_undo_39fc72))
        test.onNodeWithText(appString(R.string.text_undo_39fc72)).performClick()
        stored({ headphoneCorrections.first() }) { !it.enabled && it.devices.single().correction.name == old.name }
        wait(old.name)
    }

    @Test fun oneSwitchComparesAndRemoveCanBeUndone() = page(seed = {
        settingsStore.processingRoutes.publish(dac)
        settingsStore.setHeadphoneCorrection(old, dac.key).getOrThrow()
    }) {
        wait(old.name)
        assertTrue(shows(old.source))
        press(appString(R.string.correction_play))
        stored({ headphoneCorrections.first() }) { !it.enabled && it.devices.size == 1 }
        press(appString(R.string.text_remove_e96390))
        stored({ headphoneCorrections.first() }) { it.devices.isEmpty() }
        wait(appString(R.string.text_undo_39fc72))
        test.onNodeWithText(appString(R.string.text_undo_39fc72)).performClick()
        stored({ headphoneCorrections.first() }) { it.devices.size == 1 }
    }

    @Test fun theLibraryShowsWhileTheWebStillSearches() {
        val answer = CountDownLatch(1)
        page(phoneBook = { answer.await(20, TimeUnit.SECONDS); MockResponse().setBody(site) }) {
            type("hd 600")
            wait(model)
            wait(appString(R.string.headphones_searching))
            answer.countDown()
            wait("Moondrop HD 600 Aria")
            assertFalse(shows(appString(R.string.headphones_searching)))
            // a chip only filters
            press(appString(R.string.headphones_kind_over))
            until { !shows("Moondrop HD 600 Aria") && shows(model) }
            press(appString(R.string.headphones_kind_in))
            until { shows("Moondrop HD 600 Aria") && !shows(model) }
        }
    }

    @Test fun offlineLeavesTheLibraryAndTriesAgain() {
        var down = true
        page(phoneBook = { if (down) MockResponse().setResponseCode(503) else MockResponse().setBody(site) }) {
            type("hd 600")
            wait(appString(R.string.headphones_web_failed))
            assertTrue(shows(model))
            down = false
            press(appString(R.string.headphones_retry))
            wait("Moondrop HD 600 Aria")
            assertFalse(shows(appString(R.string.headphones_web_failed)))
        }
    }

    @Test fun aSearchThatWasReplacedChangesNothing() {
        val replaced = CountDownLatch(1)
        var asked = 0
        page(phoneBook = { if (++asked == 1) { replaced.await(20, TimeUnit.SECONDS); MockResponse().setResponseCode(503) } else MockResponse().setBody(site).setBodyDelay(500, TimeUnit.MILLISECONDS) }) {
            type("ar")
            until { asked == 1 }
            type("aria hd 600")
            test.waitForIdle()
            replaced.countDown()
            until { assertFalse("a failure of the first search", shows(appString(R.string.headphones_web_failed))); shows("Moondrop HD 600 Aria") }
            assertEquals(2, asked)
        }
    }

    @Test fun openingAnotherResultClosesTheFirst() = page {
        type("hd 600")
        wait("Moondrop HD 600 Aria")
        press(model)
        until { openRows() == 1 && shows(appString(R.string.headphones_use)) }
        press("Moondrop HD 600 Aria")
        until { openRows() == 1 && shows(appString(R.string.headphones_use)) }
        press(appString(R.string.headphones_use))
        stored({ headphoneCorrections.first() }) { it.devices.singleOrNull()?.correction?.let { c -> c.name == "Moondrop HD 600 Aria" && c.source.endsWith(SQUIG_TARGETS[0].first) } == true }
    }

    @Test fun aCurveThatCannotBeLoadedTriesAgainInItsRow() {
        var down = true
        page(preset = { if (down) MockResponse().setResponseCode(500) else MockResponse().setBody(bands) }) {
            type("sennheiser hd 600")
            wait(model)
            press(model)
            wait(appString(R.string.headphones_load_failed))
            assertFalse(shows(appString(R.string.headphones_use)))
            down = false
            press(appString(R.string.headphones_retry))
            wait(appString(R.string.headphones_use))
        }
    }

    @Test fun nothingFoundOffersAnImport() = page {
        type("zzqq")
        wait(appString(R.string.headphones_none, "zzqq"))
        press(appString(R.string.correction_import))
        wait(appString(R.string.text_eq_text_7e59d7))
    }

    @Test fun anUnknownOutputExplainsItselfAndTakesNothing() = page(seed = {}) {
        type("sennheiser hd 600")
        wait(model)
        assertTrue(shows(appString(R.string.headphones_play_first)))
        press(model)
        wait(appString(R.string.headphones_use))
        test.onNodeWithText(appString(R.string.headphones_use)).assertIsNotEnabled()
        store.processingRoutes.publish(dac)
        until { !shows(appString(R.string.headphones_play_first)) }
        press(appString(R.string.headphones_use))
        stored({ headphoneCorrections.first() }) { it.devices.singleOrNull()?.deviceKey == dac.key }
    }

    @Test fun anotherOutputIsSaidBeforeItIsUsed() = page {
        type("sennheiser hd 600")
        wait(model)
        press(model)
        wait(appString(R.string.correction_output, "DAC"))
        store.processingRoutes.publish(speaker)
        wait(appString(R.string.headphones_output_changed, "Speaker"))
        press(appString(R.string.headphones_use))
        stored({ headphoneCorrections.first() }) { it.devices.singleOrNull()?.deviceKey == speaker.key }
    }

    @Test fun saysWhyNothingIsHeardAndTurnsTheSoundOn() = page(seed = {
        settingsStore.processingRoutes.publish(dac)
        settingsStore.setDspMode(DspMode.CUSTOM)
        settingsStore.setHeadphoneCorrection(old, dac.key).getOrThrow()
        settingsStore.setSoundOn(false)
    }) {
        wait(appString(R.string.headphones_sound_off))
        press(appString(R.string.sound_turn_on))
        stored({ headphoneCorrections.first() }) { it.enabled }
        until { !shows(appString(R.string.headphones_sound_off)) }
        assertFalse(shows(appString(R.string.correction_bypassed)))
    }

    @Test fun musicThatGoesPastTheProcessingIsSaid() = page(untouched = true) { wait(appString(R.string.correction_bypassed)) }

    @Test fun otherOutputsCanBeRemoved() = page(seed = {
        settingsStore.processingRoutes.publish(speaker)
        settingsStore.setHeadphoneCorrection(old, speaker.key).getOrThrow()
        settingsStore.processingRoutes.publish(dac)
    }) {
        wait(appString(R.string.correction_others))
        val remove = "${appString(R.string.text_remove_e96390)}: Speaker"
        test.onNodeWithContentDescription(remove).performScrollTo().performClick()
        stored({ headphoneCorrections.first() }) { it.devices.isEmpty() }
        until { !shows(appString(R.string.correction_others)) }
    }

    @Test fun aResultCanGoIntoTheEqualizerInstead() = page {
        press(appString(R.string.text_more_4bab2d))
        wait(appString(R.string.headphones_into_equalizer))
        press(appString(R.string.headphones_into_equalizer))
        type("sennheiser hd 600")
        wait(model)
        press(model)
        wait(appString(R.string.headphones_use_equalizer))
        press(appString(R.string.headphones_use_equalizer))
        stored({ audioPrefs.first() }) { it.dspParametric.size == 2 && it.dspPreampDb == -4f }
        assertTrue(corrections().devices.isEmpty())
        wait(appString(R.string.text_undo_39fc72))
        test.onNodeWithText(appString(R.string.text_undo_39fc72)).performClick()
        stored({ audioPrefs.first() }) { it.dspParametric.isEmpty() && it.dspPreampDb == 0f }
        stored({ activeEqProfile.first() }) { it.isEmpty() }
    }

    @Test fun aProfileOnTopOfACorrectionIsSaidAndCanBeCleared() = page(seed = {
        settingsStore.processingRoutes.publish(dac)
        settingsStore.setHeadphoneCorrection(old, dac.key).getOrThrow()
        settingsStore.applyLegacyEqProfile("HD 650", ParsedEq(-5f, listOf(band))).getOrThrow()
    }) {
        wait(appString(R.string.headphones_both))
        press(appString(R.string.correction_play))
        until { !shows(appString(R.string.headphones_both)) }
        press(appString(R.string.correction_play))
        wait(appString(R.string.headphones_both))
        press(appString(R.string.text_clear_719ea3))
        stored({ audioPrefs.first() }) { it.dspParametric.isEmpty() && it.dspPreampDb == 0f }
        until { !shows(appString(R.string.headphones_both)) }
        assertEquals(old.name, corrections().devices.single().correction.name)
    }

    @Test fun aLoadedProfileMovesOutOfTheEqualizer() = page(seed = {
        settingsStore.processingRoutes.publish(dac)
        settingsStore.applyLegacyEqProfile("HD 650", ParsedEq(-3f, listOf(band))).getOrThrow()
    }) {
        press(appString(R.string.correction_from_equalizer))
        stored({ headphoneCorrections.first() }) { it.devices.singleOrNull()?.correction?.name == "HD 650" }
        stored({ audioPrefs.first() }) { it.dspParametric.isEmpty() }
        wait(appString(R.string.text_undo_39fc72))
        test.onNodeWithText(appString(R.string.text_undo_39fc72)).performClick()
        stored({ audioPrefs.first() }) { it.dspParametric == listOf(band) && it.dspPreampDb == -3f }
        assertTrue(corrections().devices.isEmpty())
    }

    @Test fun theOlderSwitchOnlyShowsWhenItIsUsed() {
        val switch = appString(R.string.text_auto_switch_per_output_66f8bf)
        page { press(appString(R.string.text_more_4bab2d)); wait(appString(R.string.correction_import)); assertFalse(shows(switch)) }
        page(seed = {
            settingsStore.processingRoutes.publish(dac)
            settingsStore.bindEqToCurrentOutput("HD 650", -3f, listOf(band)).getOrThrow()
        }) {
            press(appString(R.string.text_more_4bab2d))
            wait(switch)
            press(appString(R.string.correction_from_devices))
            stored({ headphoneCorrections.first() }) { it.devices.singleOrNull()?.correction?.name == "HD 650" }
            stored({ eqBindings.first() }) { it.isEmpty() }
        }
    }

    @Test fun targetAndDatabaseAreKept() = page {
        press(appString(R.string.headphones_choices))
        press(SQUIG_TARGETS[1].first)
        stored({ squigTarget.first() }) { it == SQUIG_TARGETS[1].second }
        press(SQUIG_INSTANCES[1].first)
        stored({ squigBaseUrl.first() }) { it == SQUIG_INSTANCES[1].second }
    }

    @Test fun anImportFollowsTheOutputOnlyAfterSayingSo() = page {
        press(appString(R.string.text_more_4bab2d))
        press(appString(R.string.correction_import))
        wait(appString(R.string.text_eq_text_7e59d7))
        test.onNodeWithText(appString(R.string.text_eq_text_7e59d7)).performTextReplacement(bands)
        test.onNodeWithText(appString(R.string.text_preview_f1fbb2)).performClick()
        wait(appString(R.string.correction_use))
        store.processingRoutes.publish(speaker)
        test.onNodeWithText(appString(R.string.correction_use)).performClick()
        wait(appString(R.string.headphones_output_changed, "Speaker"))
        assertTrue(corrections().devices.isEmpty())
        test.onNodeWithText(appString(R.string.correction_use)).performClick()
        stored({ headphoneCorrections.first() }) { all -> all.devices.map { it.deviceKey } == listOf(speaker.key) }
    }

    @Test fun theDeviceEqSaysThatItWaitsForTheRack() = AccountEnvironment {
        settingsStore.setProcessingRack(ProcessingRack.recommended(AudioPrefs()).copy(enabled = true)).getOrThrow()
        settingsStore.processingRoutes.publish(dac)
        settingsStore.bindEqToCurrentOutput("HD 600", -3f, listOf(band)).getOrThrow()
    }.use { environment ->
        val waiting = appString(R.string.eq_waits_for_rack, "HD 600")
        runSkikoComposeUiTest(size = Size(840f, 2400f)) {
            setContent { environment.Content { EqualizerScreen(PaddingValues(), MutableStateFlow(SignalPath()), onBack = {}) {} } }
            Page(this, environment).run {
                wait(waiting)
                press(appString(R.string.sound_use_simple))
                wait("HD 600")
                assertFalse(shows(waiting))
            }
        }
    }
}
