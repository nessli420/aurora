package com.aurora.music.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.aurora.music.data.routes.DeviceEqResult
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.data.routes.ProcessingRouteKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class SoundSwitchTest {
    private val directory = Files.createTempDirectory("aurora-sound-switch-").toFile()
    private val scopes = mutableListOf<CoroutineScope>()

    private fun open(name: String = "a"): SettingsStore {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        return SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(directory, "$name.preferences_pb") }, directory, directory)
    }

    // the app is gone and comes back with what is on the disk
    private suspend fun reopen(): SettingsStore { scopes.last().let { it.cancel(); it.coroutineContext.job.join() }; return open() }

    @After fun clean() { scopes.forEach { it.cancel() }; directory.deleteRecursively() }

    private val points = listOf(ParamBand(1_000f, 2f, 1f))
    private suspend fun SettingsStore.everything() = processingSettings.first() to reverbPrefs.first()

    @Test fun offAndOnBringBackTheOwnEqualizerAndEveryPartBesideIt() = runBlocking {
        var store = open()
        store.setDspMode(DspMode.CUSTOM); store.setDspParametric(points); store.setDspCrossfeed(0.4f); store.setDspLimiterEnabled(true)
        store.setReverb(ReverbPrefs(enabled = true, mix = 0.3f)); store.setMono(true); store.setDspConvIr("ir.wav", "Room"); store.setDspConvEnabled(true)
        val before = store.everything()
        assertEquals(SoundState(true, SoundEngine.OWN, true), store.soundState().first())
        store.setSoundOn(false)
        store = reopen()
        val off = store.processingSettings.first()
        assertEquals(SoundState(false, SoundEngine.OWN, false), store.soundState().first())
        assertEquals(DspMode.OFF, off.audio.dspMode)
        assertFalse(off.audio.dspConvEnabled || off.playback.monoAudio || store.reverbPrefs.first().enabled)
        assertEquals(points, off.audio.dspParametric)
        store.setSoundOn(false)
        store.setSoundOn(true)
        assertEquals(before, store.everything())
    }

    @Test fun theRackComesBackAsTheRack() = runBlocking {
        var store = open()
        store.setProcessingRack(ProcessingRack.recommended(AudioPrefs()).copy(enabled = true)).getOrThrow()
        val rack = store.processingRack.first()
        store.setSoundOn(false)
        store = reopen()
        assertFalse(store.processingRack.first().enabled)
        assertEquals(SoundState(false, SoundEngine.RACK, false), store.soundState().first())
        store.setSoundOn(true)
        assertEquals(rack, store.processingRack.first())
        assertEquals(SoundState(true, SoundEngine.RACK, true), store.soundState().first())
        store.useSoundEngine(SoundEngine.OWN)
        assertFalse(store.processingRack.first().enabled)
        assertEquals(SoundState(true, SoundEngine.OWN, true), store.soundState().first())
    }

    @Test fun systemEffectsCountOnlyWhereThereAreSome() = runBlocking {
        val store = open()
        assertEquals(SoundState(), store.soundState(true).first())
        store.setBassBoost(300)
        assertEquals(SoundState(true, SoundEngine.SYSTEM, true), store.soundState(true).first())
        assertEquals(SoundState(), store.soundState(false).first())
        store.setSoundOn(false, true)
        assertEquals(DspMode.OFF, store.audioPrefs.first().dspMode)
        store.setSoundOn(true, true)
        assertEquals(DspMode.SYSTEM to 300, store.audioPrefs.first().run { dspMode to bassBoost })
        store.setBassBoost(0)
        assertEquals(SoundState(false, SoundEngine.SYSTEM, false), store.soundState(true).first())
        // nothing is set, so on has to start something that can be heard
        store.setSoundOn(true, true)
        assertTrue(store.audioPrefs.first().eqEnabled)
    }

    @Test fun onlyWhatWasOnComesBack() = runBlocking {
        val store = open()
        store.setReverb(ReverbPrefs(enabled = true))
        assertEquals(SoundState(true, SoundEngine.OWN, false), store.soundState().first())
        store.setSoundOn(false)
        store.setSoundOn(true)
        assertTrue(store.reverbPrefs.first().enabled)
        assertEquals(DspMode.SYSTEM, open("b").audioPrefs.first().dspMode)
        assertEquals(SoundState(true, SoundEngine.OWN, false), store.soundState().first())
    }

    @Test fun aPartTurnedOnWhileOffKeepsTheRestForLater() = runBlocking {
        val store = open()
        store.setDspMode(DspMode.CUSTOM); store.setMono(true)
        store.setSoundOn(false)
        store.setReverb(ReverbPrefs(enabled = true))
        assertEquals(SoundState(true, SoundEngine.OWN, false), store.soundState().first())
        store.setSoundOn(false)
        store.setSoundOn(true)
        assertEquals(SoundState(true, SoundEngine.OWN, true), store.soundState().first())
        assertTrue(store.reverbPrefs.first().enabled && store.playbackPrefs.first().monoAudio)
    }

    @Test fun theFirstOnStartsTheOwnEqualizer() = runBlocking {
        val store = open()
        store.setSoundOn(false)
        assertEquals(DspMode.SYSTEM, store.audioPrefs.first().dspMode)
        store.setSoundOn(true)
        assertEquals(SoundState(true, SoundEngine.OWN, true), store.soundState().first())
    }

    @Test fun aDeviceEqDoesNotTurnTheSoundOnAgain() = runBlocking {
        val store = open()
        val key = "android:1:" + "a".repeat(64)
        store.processingRoutes.publish(ProcessingRoute(ProcessingRouteKind.ANDROID, key, "DAC"))
        store.bindEqToCurrentOutput("HD 600", -3f, points).getOrThrow()
        store.setProcessingRack(ProcessingRack.recommended(AudioPrefs()).copy(enabled = true)).getOrThrow()
        store.setSoundOn(false)
        assertEquals(DeviceEqResult.NOT_APPLIED, store.applyEqBindingIfEnabled(store.eqBindings.first().single()))
        assertFalse(store.soundState().first().on)
        store.setSoundOn(true)
        assertEquals(SoundEngine.RACK, store.soundState().first().engine)
    }

    @Test fun theHeadphoneCorrectionGoesOffAndComesBackWithTheRest() = runBlocking {
        val store = open()
        store.processingRoutes.publish(ProcessingRoute(ProcessingRouteKind.ANDROID, "android:1:" + "a".repeat(64), "DAC"))
        store.setHeadphoneCorrection(HeadphoneCorrection("HD 600", ParsedEq(-3f, points))).getOrThrow()
        assertEquals(SoundState(true, SoundEngine.OWN, false), store.soundState().first())
        val before = store.headphoneCorrections.first()
        store.setSoundOn(false)
        assertFalse(store.soundState().first().on)
        assertEquals(before.copy(enabled = false), store.headphoneCorrections.first())
        store.setSoundOn(true)
        assertEquals(before, store.headphoneCorrections.first())
        // one that was off for comparing stays off
        store.setDspMode(DspMode.CUSTOM); store.setHeadphoneCorrectionsEnabled(false).getOrThrow()
        store.setSoundOn(false); store.setSoundOn(true)
        assertFalse(store.headphoneCorrections.first().enabled)
    }

    // a slider starts the sound with nobody to catch a full disk
    @Test fun startingTheSoundOnAFullDiskIsToldAndDoesNotThrow() = runBlocking {
        var told = 0
        val full = object : DataStore<Preferences> {
            override val data = flowOf(emptyPreferences())
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences { transform(emptyPreferences()); throw IOException("full") }
        }
        SettingsStore(full, directory, directory) { told++ }.useSoundEngine(SoundEngine.OWN)
        assertEquals(1, told)
    }

    @Test fun aBackupTakenWhileOffStillKnowsWhatWasOn() = runBlocking {
        val store = open()
        store.setDspMode(DspMode.CUSTOM); store.setReverb(ReverbPrefs(enabled = true))
        store.setSoundOn(false)
        val other = open("b")
        other.restoreBackupPrefs(store.exportPrefs()).getOrThrow()
        other.setSoundOn(true)
        assertEquals(SoundState(true, SoundEngine.OWN, true), other.soundState().first())
        assertTrue(other.reverbPrefs.first().enabled)
    }

    @Test fun aCorrectionThatWentOffWithTheRestIsSaidToWait() = runBlocking {
        val store = open()
        val key = "android:11:" + "a".repeat(64)
        store.processingRoutes.publish(ProcessingRoute(ProcessingRouteKind.ANDROID, key, "DAC"))
        store.setDspMode(DspMode.CUSTOM); store.setDspParametric(points)
        store.setHeadphoneCorrection(HeadphoneCorrection("HD 600", ParsedEq(-3f, listOf(ParamBand(200f, 2f, 1f))), "AutoEQ"), key).getOrThrow()
        assertFalse(store.soundState().first().correctionWaits)
        store.setSoundOn(false)
        assertTrue(store.soundState().first().correctionWaits)
        store.setSoundOn(true)
        assertTrue(store.headphoneCorrections.first().enabled)
        assertFalse(store.soundState().first().correctionWaits)
        // switched off on its own it waits for nothing
        store.setHeadphoneCorrectionsEnabled(false).getOrThrow()
        assertFalse(store.soundState().first().correctionWaits)
    }
}
