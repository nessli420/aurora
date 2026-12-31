package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.PaddingValues
import com.aurora.music.R
import com.aurora.music.data.Preservation
import com.aurora.music.data.SignalPath
import com.aurora.music.ui.screens.settings.SignalPathScreen
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor

class SignalPathScreenTest {
    @Test fun saysTheVerdictFollowsThePathAndCopiesTheReport() {
        val path = MutableStateFlow(SignalPath())
        val events = mutableListOf<String>()
        audioPage(page = { SignalPathScreen(PaddingValues(), path, onBack = { events += "back" }, onOpenOutput = { events += "output" }) }) {
            shows(R.string.text_nothing_playing_13ae37)
            press(R.string.text_audio_output_2b89cc)
            assertEquals(listOf("output"), events)

            path.value = AudioFixtures.activePath
            shows(R.string.audio_path_changed)
            path.value = AudioFixtures.activePath.copy(preservation = Preservation.PRESERVED)
            shows(R.string.audio_path_unchanged)
            path.value = AudioFixtures.activePath.copy(preservation = Preservation.UNKNOWN)
            shows(R.string.audio_path_unknown)
            reach(R.string.audio_path_evidence)
            shows("Read from disk")

            path.value = SignalPath()
            shows(R.string.text_nothing_playing_13ae37)
            press(R.string.text_copy_diagnostic_report_7c8feb)
            if (!GraphicsEnvironment.isHeadless())
                assertEquals(SignalPath().toDiagnosticReport(), Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor))
        }
    }
}
