package com.aurora.music.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.aurora.music.data.routes.DeviceEqResult
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.data.routes.ProcessingRouteKind
import com.aurora.music.data.routes.RouteIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class HeadphoneCorrectionTest {
    private val directory = Files.createTempDirectory("aurora-corrections-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = open("settings")
    private val band = ParamBand(1000f, 2f, 1f)
    private val hd600 = HeadphoneCorrection("HD 600", ParsedEq(-3f, listOf(band)), "AutoEQ")
    private val dacKey = "android:11:" + "a".repeat(64)
    private val phoneKey = "android:2:" + "b".repeat(64)
    private val dac = ProcessingRoute(ProcessingRouteKind.ANDROID, dacKey, "DAC")
    private val phone = ProcessingRoute(ProcessingRouteKind.ANDROID, phoneKey, "Phone")

    private fun open(name: String) = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(directory, "$name.preferences_pb") }, directory, directory)
    @After fun clean() { scope.cancel(); directory.deleteRecursively() }

    private suspend fun loadDeviceEq() {
        val binding = EqBinding(dacKey, "DAC", "HD 600", -3f, listOf(band))
        store.processingRoutes.publish(dac)
        store.upsertEqBinding(binding)
        store.setAutoEqAutoSwitch(true)
        assertEquals(DeviceEqResult.APPLIED, store.applyEqBindingIfEnabled(binding, store.processingRoutes.current))
    }

    private suspend fun loadMatchedEq() {
        store.processingRoutes.publish(dac)
        store.setDspParametric(listOf(band))
        store.setDspPreamp(-3f)
        store.setDspEqCurve(EqCurve.MATCHED)
        store.setActiveEqProfile("Mine")
    }

    @Test fun aDeviceEqKeepsTheCurveItWasSavedWith() = runBlocking {
        loadMatchedEq()
        store.bindEqToCurrentOutput("Mine", -3f, listOf(band)).getOrThrow()
        store.upsertEqBinding(EqBinding(phoneKey, "Phone", "HD 600", -3f, listOf(band)))
        val bindings = store.eqBindings.first()
        suspend fun curveOn(route: ProcessingRoute): EqCurve {
            store.processingRoutes.publish(route)
            assertEquals(DeviceEqResult.APPLIED, store.applyEqBindingIfEnabled(bindings.single { it.deviceKey == route.key }, store.processingRoutes.current))
            return store.audioPrefs.first().dspEqCurve
        }
        assertEquals(EqCurve.COMPATIBLE, curveOn(phone))
        assertEquals(EqCurve.MATCHED, curveOn(dac))
        store.useEqBindingsAsCorrections().getOrThrow()
        assertEquals(mapOf(dacKey to EqCurve.MATCHED, phoneKey to EqCurve.COMPATIBLE),
            store.headphoneCorrections.first().devices.associate { it.deviceKey to it.correction.curve })
    }

    @Test fun anEqualizerThatBecomesACorrectionKeepsItsCurve() = runBlocking {
        loadMatchedEq()
        store.useActiveEqAsCorrection().getOrThrow()
        assertEquals(EqCurve.MATCHED, store.pinnedCorrection.first().playing!!.curve)
    }

    @Test fun onlyAnotherCurveIsWrittenDownAndNoneMeansTheUsualOne() {
        val usual = HeadphoneCorrections(devices = listOf(DeviceCorrection(dacKey, "DAC", hd600)))
        val matched = HeadphoneCorrections(devices = listOf(DeviceCorrection(dacKey, "DAC", hd600.copy(curve = EqCurve.MATCHED))))
        assertFalse(HeadphoneCorrectionCodec.encode(usual).contains("curve"))
        for (value in listOf(usual, matched)) assertEquals(value, HeadphoneCorrectionCodec.decode(HeadphoneCorrectionCodec.encode(value)).getOrThrow())
        assertTrue(HeadphoneCorrectionCodec.decode(HeadphoneCorrectionCodec.encode(matched).replace("MATCHED", "OTHER")).isFailure)
        assertEquals(EqCurve.COMPATIBLE, com.google.gson.Gson().fromJson("{\"deviceKey\":\"a\"}", EqBinding::class.java).curve)
    }

    @Test fun aCorrectionBelongsToItsOutputAndLeavesTheEqualizerAlone() = runBlocking {
        store.setDspPreamp(-1f)
        store.setDspParametric(listOf(ParamBand(200f, 1f, 1f)))
        val own = store.audioPrefs.first()
        store.processingRoutes.publish(dac)
        store.setHeadphoneCorrection(hd600).getOrThrow()
        assertEquals(hd600, store.pinnedCorrection.first().playing)
        assertEquals(own, store.audioPrefs.first())
        assertEquals("", store.activeEqProfile.first())

        store.setHeadphoneCorrectionsEnabled(false).getOrThrow()
        assertNull(store.pinnedCorrection.first().playing)
        store.setHeadphoneCorrectionsEnabled(true).getOrThrow()
        store.processingRoutes.publish(phone)
        assertNull(store.pinnedCorrection.first().correction)
        store.processingRoutes.publish(dac)
        assertEquals(hd600, store.pinnedCorrection.first().playing)
        store.removeHeadphoneCorrection(dacKey).getOrThrow()
        assertNull(store.pinnedCorrection.first().correction)
    }

    @Test fun directUsbPlaysWithoutIt() = runBlocking {
        store.processingRoutes.publish(dac)
        store.setHeadphoneCorrection(hd600).getOrThrow()
        store.processingRoutes.publish(dac.copy(kind = ProcessingRouteKind.NATIVE_USB, bypassesProcessing = true))
        assertEquals(PinnedCorrection(hd600, true), store.pinnedCorrection.first())
        assertNull(store.pinnedCorrection.first().playing)
    }

    @Test fun anOutputWithoutAnIdentityTakesNone() = runBlocking {
        store.processingRoutes.publish(ProcessingRoute(ProcessingRouteKind.ANDROID, null, "Bluetooth"))
        assertTrue(store.setHeadphoneCorrection(hd600).isFailure)
        assertEquals(HeadphoneCorrections(), store.headphoneCorrections.first())
    }

    @Test fun theOutputMusicWouldStartOnCountsUntilOneIsConfirmed() = runBlocking {
        val monitor = store.processingRoutes
        monitor.expect(phone)
        assertEquals(phone, monitor.heard.first())
        monitor.publish(dac)
        assertEquals(dac, monitor.heard.first())
        monitor.publish(ProcessingRoute(ProcessingRouteKind.IDLE, null, "Idle"))
        assertEquals(phone, monitor.heard.first())
        val speaker = ProcessingRoute(ProcessingRouteKind.CAST, null, "Kitchen", correctionKey = RouteIdentity.receiver("cast", "Kitchen"))
        monitor.publish(speaker)
        store.setHeadphoneCorrection(hd600).getOrThrow()
        assertEquals(listOf(speaker.correctionKey), store.headphoneCorrections.first().devices.map { it.deviceKey })
    }

    @Test fun deviceEqsBecomeCorrectionsOnlyWhenAsked() = runBlocking {
        loadDeviceEq()
        store.upsertEqBinding(EqBinding(phoneKey, "Phone", "Speaker", -2f, listOf(band)))
        assertEquals("nothing moves by itself", HeadphoneCorrections(), store.headphoneCorrections.first())

        store.setHeadphoneCorrectionsEnabled(false).getOrThrow()
        store.useEqBindingsAsCorrections().getOrThrow()
        assertEquals(setOf("HD 600", "Speaker"), store.headphoneCorrections.first().devices.map { it.correction.name }.toSet())
        assertEquals(emptyList<EqBinding>(), store.eqBindings.first())
        assertEquals(ParsedEq(-3f, listOf(band)), store.pinnedCorrection.first().playing?.eq)
        val audio = store.audioPrefs.first()
        assertEquals("the same filters never run twice", 0f to emptyList<ParamBand>(), audio.dspPreampDb to audio.dspParametric)
    }

    @Test fun anEqualizerOfYourOwnStaysWhenDeviceEqsMove() = runBlocking {
        store.upsertEqBinding(EqBinding(dacKey, "DAC", "HD 600", -3f, listOf(band)))
        store.setDspParametric(listOf(ParamBand(200f, 1f, 1f)))
        store.useEqBindingsAsCorrections().getOrThrow()
        assertEquals(listOf(200f), store.audioPrefs.first().dspParametric.map { it.freqHz })
    }

    @Test fun theLoadedProfileMovesOutOfTheEqualizer() = runBlocking {
        loadDeviceEq()
        store.useActiveEqAsCorrection().getOrThrow()
        assertEquals(HeadphoneCorrection("HD 600", ParsedEq(-3f, listOf(band))), store.pinnedCorrection.first().playing)
        assertEquals(emptyList<ParamBand>(), store.audioPrefs.first().dspParametric)
        assertEquals("", store.activeEqProfile.first())
        assertEquals(emptyList<EqBinding>(), store.eqBindings.first())
    }

    @Test fun aPresetOfTheOutputDoesNotBringTheMovedFiltersBack() = runBlocking {
        val ways = listOf<Pair<String, suspend SettingsStore.() -> Result<Unit>>>("button" to { useActiveEqAsCorrection() },
            "same preset" to { setHeadphoneCorrection(hd600) }, "device eqs" to { useEqBindingsAsCorrections() })
        for ((way, move) in ways) for (playing in listOf(true, false)) {
            val store = open("$way $playing")
            val routes = store.processingRoutes
            routes.publish(dac)
            store.applyLegacyEqProfile("HD 600", hd600.eq).getOrThrow()
            val preset = store.saveProcessingPreset("DAC").getOrThrow()
            store.bindCurrentRoute(preset.id, "").getOrThrow()
            assertEquals("DAC", store.applyRoutePreset(routes.current, preset.id).getOrThrow()?.presetName)
            store.upsertEqBinding(EqBinding(dacKey, "DAC", "HD 600", -3f, listOf(band)))
            val idle = ProcessingRoute(ProcessingRouteKind.IDLE, null, "Idle")
            if (!playing) { routes.expect(dac); routes.publish(idle) }

            store.move().getOrThrow()
            routes.publish(idle)
            routes.publish(dac)
            assertNull("$way $playing", store.applyRoutePreset(routes.current, preset.id).getOrThrow())
            assertEquals(way, 0f to emptyList<ParamBand>(), store.audioPrefs.first().run { dspPreampDb to dspParametric })
            assertEquals(way, hd600.eq, store.pinnedCorrection.first().playing?.eq)
        }
    }

    @Test fun aCorrectionThatIsAlreadyInTheEqualizerLeavesIt() = runBlocking {
        // the way an older version saved it
        val old = band.copy(filterId = null, enabled = null, order = null)
        loadDeviceEq()
        store.upsertEqBinding(EqBinding(dacKey, "DAC", "HD 600", -3f, listOf(old)))
        store.upsertEqBinding(EqBinding(phoneKey, "Phone", "HD 600", -3f, listOf(band)))
        store.setHeadphoneCorrection(hd600).getOrThrow()
        assertEquals(0f to emptyList<ParamBand>(), store.audioPrefs.first().run { dspPreampDb to dspParametric })
        assertEquals("", store.activeEqProfile.first())
        assertEquals("another output keeps its own", listOf(phoneKey), store.eqBindings.first().map { it.deviceKey })

        store.setDspParametric(listOf(band, band.copy(freqHz = 200f)))
        store.setDspPreamp(-3f)
        store.setActiveEqProfile("HD 600")
        store.setHeadphoneCorrection(hd600).getOrThrow()
        assertEquals("bands edited since are the listener's own", 2, store.audioPrefs.first().dspParametric.size)
    }

    @Test fun aCorrectionLoadedIntoTheEqualizerLeavesTheOutput() = runBlocking {
        store.processingRoutes.publish(phone)
        store.setHeadphoneCorrection(hd600).getOrThrow()
        store.processingRoutes.publish(dac)
        store.setHeadphoneCorrection(hd600).getOrThrow()
        store.applyLegacyEqProfile("HD 600", hd600.eq).getOrThrow()
        assertEquals("the same filters never run twice", listOf(phoneKey), store.headphoneCorrections.first().devices.map { it.deviceKey })
        assertEquals(hd600.eq.bands, store.audioPrefs.first().dspParametric)

        store.setHeadphoneCorrection(hd600.copy(name = "HD 650", eq = ParsedEq(-2f, listOf(band)))).getOrThrow()
        store.applyLegacyEqProfile("HD 600", hd600.eq).getOrThrow()
        assertEquals("others stay", "HD 650", store.pinnedCorrection.first().playing?.name)
    }

    @Test fun aCorrectionPickedForAnotherOutputIsRefused() = runBlocking {
        store.processingRoutes.expect(dac)
        store.setHeadphoneCorrection(hd600, dacKey).getOrThrow()
        store.processingRoutes.publish(dac.copy(detail = "Confirmed"))
        store.setHeadphoneCorrection(hd600, dacKey).getOrThrow()
        store.processingRoutes.publish(phone)
        assertEquals("The output changed. Try again.", store.setHeadphoneCorrection(hd600, dacKey).exceptionOrNull()?.message)
        assertTrue(store.setHeadphoneCorrection(hd600, "").isFailure)
        assertEquals(listOf(dacKey), store.headphoneCorrections.first().devices.map { it.deviceKey })
    }

    @Test fun aBackupKeepsThem() = runBlocking {
        store.processingRoutes.publish(dac)
        store.setHeadphoneCorrection(hd600).getOrThrow()
        val other = open("other")
        other.restoreBackupPrefs(store.exportPrefs()).getOrThrow()
        assertEquals(store.headphoneCorrections.first(), other.headphoneCorrections.first())
        assertTrue(other.restoreBackupPrefs(PrefsBackup(strings = mapOf(HeadphoneCorrectionCodec.PREFERENCE_KEY to "{}"))).isFailure)
        assertEquals(1, other.headphoneCorrections.first().devices.size)
    }

    @Test fun codecKeepsEveryFilterAndRefusesWhatItCannotPlay() {
        val many = List(HeadphoneCorrectionCodec.MAX_FILTERS - 2) { ParamBand(20f + it * 300f, (it % 7 - 3).toFloat(), .7f, it % 3) }
        val gain = ParamBand(1000f, 0f, 1f, FilterType.CUSTOM_BIQUAD.code, coefficients = listOf(.5, 0.0, 0.0, 0.0, 0.0))
        val all = HeadphoneCorrections(false, listOf(DeviceCorrection(dacKey, "DAC", HeadphoneCorrection("Mine", ParsedEq(-6.5f, many, listOf(gain), listOf(band)), "squig.link"))))
        val encoded = HeadphoneCorrectionCodec.encode(all)
        assertEquals(all, HeadphoneCorrectionCodec.decode(encoded).getOrThrow())
        assertEquals(HeadphoneCorrections(), HeadphoneCorrectionCodec.decode(null).getOrThrow())
        for (broken in listOf("", "[]", encoded.replace("\"version\":1", "\"version\":2"), encoded.replace("\"name\":\"Mine\"", "\"name\":\"\""),
            encoded.replace("-6.5", "-600"), encoded.dropLast(1))) assertTrue(broken.take(80), HeadphoneCorrectionCodec.decode(broken).isFailure)
        for (invalid in listOf(hd600.copy(name = " "), hd600.copy(eq = ParsedEq(0f, emptyList())), hd600.copy(eq = ParsedEq(0f, List(65) { band }))))
            assertTrue(runCatching { HeadphoneCorrectionCodec.validate(invalid) }.isFailure)
        assertFalse(HeadphoneCorrectionCodec.validate(hd600.copy(name = "A\nB")).name.contains('\n'))
    }

    @Test fun allOfThemGoBackToWhatTheyWere() = runBlocking {
        store.processingRoutes.publish(dac)
        store.setHeadphoneCorrection(hd600, dacKey).getOrThrow()
        store.setHeadphoneCorrectionsEnabled(false).getOrThrow()
        val before = store.headphoneCorrections.first()
        store.setHeadphoneCorrection(hd600.copy(name = "HD 650"), dacKey).getOrThrow()
        assertTrue(store.headphoneCorrections.first().enabled)
        store.setHeadphoneCorrections(before).getOrThrow()
        assertEquals(before, store.headphoneCorrections.first())
    }
}
