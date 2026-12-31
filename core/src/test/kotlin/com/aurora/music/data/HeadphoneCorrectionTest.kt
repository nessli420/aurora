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
}
