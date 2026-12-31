package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.SignalPath
import com.aurora.music.desktop.player.volumeGain
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.localization.appString
import com.aurora.music.playback.measure.ListeningVolume
import com.aurora.music.playback.measure.SoundTestSetup
import com.aurora.music.playback.measure.soundTestSetup
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.diagnostics.SoundTestContent
import kotlinx.coroutines.flow.StateFlow
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import kotlin.math.log10

/** what the engine turns the samples down by, and what its loudness stages go by. only an exclusive output is calibrated. */
internal fun testVolume(path: SignalPath, gain: Double, fullScaleDb: Double?): Pair<Double, ListeningVolume> {
    // a dac that turns itself down gets the samples as they are
    val software = if (gain > 0 && "DAC hardware volume" in path.device.detail) 1.0 else gain
    val known = fullScaleDb?.takeIf { path.active && software > 0 && path.output.endsWith(" exclusive") }
    return software to ListeningVolume(gain, fullScaleDb = if (known == null) Double.NaN else known + 20 * log10(software))
}

@Composable
fun SoundTestScreen(contentPadding: PaddingValues, signalPath: StateFlow<SignalPath>, volume: StateFlow<Float>, onBack: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        SettingsTopBar(appString(R.string.sound_test_title), onBack)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
            SoundTestSection(signalPath, volume)
        }
    }
}

/** The test without a page around it, for a screen that scrolls. */
@Composable
fun SoundTestSection(signalPath: StateFlow<SignalPath>, volume: StateFlow<Float>) {
    val container = LocalDesktopContainer.current
    var copied by remember { mutableStateOf(false) }
    val setup: suspend () -> SoundTestSetup = {
        copied = false
        val path = signalPath.value
        val (software, listening) = testVolume(path, volumeGain(volume.value).toDouble(), container.listeningLevels.fullScaleDb())
        container.settingsStore.soundTestSetup(path, software, listening)
    }
    SoundTestContent(setup, onCopy = { text ->
        copied = runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) }.isSuccess
    })
    if (copied) Text(appString(R.string.sound_test_copied), Modifier.padding(horizontal = settingsSide(), vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
}
