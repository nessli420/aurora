package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import com.aurora.music.R
import com.aurora.music.data.SignalPath
import com.aurora.music.localization.appString
import com.aurora.music.ui.screens.settings.ConvolutionLibraryScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ConvolutionLibraryScreenTest {
    @Test fun aResponseIsOpenedUsedAndPrepared() {
        val events = mutableListOf<String>()
        audioPage({
            importImpulse(AudioFixtures.impulseWav().inputStream(), "Studio room.wav").getOrThrow()
            importImpulse(AudioFixtures.impulseWav(4_096, 44_100).inputStream(), "Headphone HRIR.wav").getOrThrow()
        }, { ConvolutionLibraryScreen(PaddingValues(), MutableStateFlow(SignalPath()), onBack = { events += "back" }) }) { store ->
            press("Studio room")
            ui.waitUntil("preview", 20_000) { ui.onAllNodes(hasText(appString(R.string.audio_ir_use)) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            press(R.string.audio_ir_use)
            until("selected") { store.audioPrefs.first().dspConvIrPath == store.impulseLibrary.first().first { it.name == "Studio room" }.sourcePath }
            shows(R.string.audio_in_use)
            press(R.string.text_prepare_impulse_828a45)
            press(R.string.text_cancel_77dfd2)
            icon(appString(R.string.text_back_b52b36))
            shows("Headphone HRIR")
            shows(R.string.text_original_selected_634e39)
            icon(appString(R.string.text_back_b52b36))
            assertEquals(listOf("back"), events)
            until("both stay") { store.impulseLibrary.first().map { it.name } == listOf("Studio room", "Headphone HRIR") }
        }
    }
}
