package com.aurora.music.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.aurora.music.data.routes.DeviceEqResult
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.data.routes.ProcessingRouteKind
import com.aurora.music.data.routes.RouteApplicationStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AutoEqControllerTest {
    private val directory = Files.createTempDirectory("aurora-device-eq-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val data = PreferenceDataStoreFactory.create(scope = scope) { File(directory, "settings.preferences_pb") }
    private val store = SettingsStore(data, directory, directory)
    private val binding = EqBinding("android:1:" + "a".repeat(64), "DAC", "HD 600", -3f, listOf(ParamBand(1000f, 2f, 1f)))
    private val rack = ProcessingRack.recommended(AudioPrefs()).copy(enabled = true)

    @After fun clean() { scope.cancel(); directory.deleteRecursively() }

    private suspend fun connect() {
        store.processingRoutes.publish(ProcessingRoute(ProcessingRouteKind.ANDROID, binding.deviceKey, "DAC"))
        store.upsertEqBinding(binding)
        store.setAutoEqAutoSwitch(true)
    }

    private suspend fun AutoEqController.awaitStatus(wanted: (RouteApplicationStatus) -> Boolean) = withTimeout(20_000) { status.first(wanted) }

    @Test fun aDeviceEqWaitsForTheRackAndIsAppliedWhenItGoesOff() = runBlocking {
        store.setDspPreamp(-1f)
        store.setDspParametric(listOf(ParamBand(200f, 1f, 1f)))
        store.setProcessingRack(rack).getOrThrow()
        connect()
        val controller = AutoEqController(store, scope)
        val waiting = controller.awaitStatus { it.waitingEq == "HD 600" }
        assertTrue(waiting.message, "waiting" in waiting.message && !waiting.message.startsWith("Applied"))
        assertEquals(-1f, store.audioPrefs.first().dspPreampDb)
        assertEquals(listOf(200f), store.audioPrefs.first().dspParametric.map { it.freqHz })
        assertEquals("", store.activeEqProfile.first())

        store.setProcessingRack(rack.copy(enabled = false)).getOrThrow()
        assertNull(controller.awaitStatus { it.message == "Applied HD 600." }.waitingEq)
        assertEquals(-3f, store.audioPrefs.first().dspPreampDb)
        assertEquals(listOf(1000f), store.audioPrefs.first().dspParametric.map { it.freqHz })

        // the rack goes on and off again as often as you like
        store.setProcessingRack(rack).getOrThrow()
        controller.awaitStatus { it.waitingEq == "HD 600" }
        assertEquals(rack.name, store.processingRack.first().name)
        store.setProcessingRack(rack.copy(enabled = false)).getOrThrow()
        controller.awaitStatus { it.message == "Applied HD 600." }
        Unit
    }

    @Test fun aSilentRackIsNotSwitchedOn() = runBlocking {
        store.setProcessingRack(rack).getOrThrow()
        data.edit { it[SettingsKeys.DSP_MODE] = DspMode.OFF }
        connect()
        assertEquals(DeviceEqResult.RACK_IS_ON, store.applyEqBindingIfEnabled(binding, store.processingRoutes.current))
        assertEquals(DspMode.OFF, store.audioPrefs.first().dspMode)
        assertTrue(store.processingRack.first().enabled)
    }

    @Test fun anEqChangedByHandStillHoldsTheDeviceEqBack() = runBlocking {
        connect()
        store.setDspPreamp(-1f)
        assertEquals(DeviceEqResult.NOT_APPLIED, store.applyEqBindingIfEnabled(binding, store.processingRoutes.current))
        assertEquals(-1f, store.audioPrefs.first().dspPreampDb)
    }
}
