package com.aurora.music.ui.screens.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.aurora.music.data.ParamBand
import com.aurora.music.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class EqDraftTest {
    private val directory = Files.createTempDirectory("aurora-eq-draft-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(directory, "a.preferences_pb") }, directory, directory)

    @After fun clean() { scope.cancel(); directory.deleteRecursively() }

    private fun points(gain: Float) = listOf(ParamBand(1_000f, gain, 1f))

    @Test fun aDraftOutlivesItsWriteAndTheLastOneIsSavedOnLeave() = runBlocking {
        var writes = 0
        val draft = EqDraft(store) { writes++ }
        val job = launch { draft.run() }

        draft.bands.value = points(2f)
        store.audioPrefs.first { it.dspParametric == points(2f) }
        assertEquals(points(2f), draft.bands.value)
        draft.bands.first { it == null }
        assertEquals(1, writes)

        draft.graphic.value = 0 to List(10) { 1f }
        delay(LIVE_WRITE_MS * 3)
        draft.bands.value = points(3f)
        job.cancelAndJoin()
        assertEquals(points(3f), store.audioPrefs.first().dspParametric)
        assertEquals(List(10) { 1f }, store.audioPrefs.first().dspGraphicBands)
        assertEquals(3, writes)
    }
}
