package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.PaddingValues
import com.aurora.music.R
import com.aurora.music.data.Preservation
import com.aurora.music.data.SignalPath
import com.aurora.music.playback.loudness.LoudnessWatch
import com.aurora.music.ui.screens.settings.SignalPathScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Test
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor

class SignalPathScreenTest {
    @Test fun saysTheVerdictFollowsThePathAndCopiesTheReport() {
        val path = MutableStateFlow(SignalPath())
        val events = mutableListOf<String>()
        val watch = LoudnessWatch()
        audioPage(page = { SignalPathScreen(PaddingValues(), path, watch, LoudnessWatch(), onBack = { events += "back" }, onOpenOutput = { events += "output" }, onOpenTest = { events += "test" }) }) {
            shows(R.string.text_nothing_playing_13ae37)
            press(R.string.text_audio_output_2b89cc)
            press(R.string.sound_test_title)
            assertEquals(listOf("output", "test"), events)

            path.value = AudioFixtures.activePath
            shows(R.string.audio_path_changed)
            reach(R.string.text_loudness_59e6cf)
            until("the loudness is measured") { watch.watched.first() }
            path.value = AudioFixtures.activePath.copy(preservation = Preservation.PRESERVED)
            reach(R.string.audio_path_unchanged)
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
