package com.aurora.music.ui.screens.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioManager
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.data.AppContainer
import com.aurora.music.localization.appString
import com.aurora.music.playback.StreamVolume
import com.aurora.music.playback.measure.ListeningVolume
import com.aurora.music.playback.measure.SoundTestSetup
import com.aurora.music.playback.measure.soundTestSetup
import com.aurora.music.ui.diagnostics.SoundTestContent
import kotlinx.coroutines.flow.first

@Composable
fun SoundTestScreen(contentPadding: PaddingValues, onBack: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        SettingsTopBar(appString(R.string.sound_test_title), onBack)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
            SoundTestSection()
        }
    }
}

/** The test without a page around it, for a screen that scrolls. */
@Composable
fun SoundTestSection() {
    val context = LocalContext.current
    val container = remember { (context.applicationContext as AuroraApplication).container }
    SoundTestContent({ androidSoundTest(context, container) }, onCopy = { text ->
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText(appString(R.string.sound_test_title), text))
        Toast.makeText(context, appString(R.string.sound_test_copied), Toast.LENGTH_SHORT).show()
    })
}

private suspend fun androidSoundTest(context: Context, container: AppContainer): SoundTestSetup {
    val path = container.signalPath.value; val store = container.settingsStore
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val step = audio.getStreamVolume(AudioManager.STREAM_MUSIC); val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    val share = step.toDouble() / maximum
    // android turns the volume down behind Aurora, only on processed usb Aurora does it
    val usb = path.active && path.output == "Processed USB transport"
    val gain = if (usb) share else StreamVolume(audio).gain(AudioManager.STREAM_MUSIC, step, maximum, store.processingRoutes.current.route.androidDeviceId)
    val listening = ListeningVolume(gain, share, container.listeningLevels.fullScaleDb() ?: Double.NaN)
    val prefs = store.playbackPrefs.first()
    // what runs now decides, a changed choice waits for a restart
    val sixteen = if (path.active && path.output == "Android audio" && path.decoder.format != null) "PCM16" in path.processing.detail else !prefs.preferHighRes && !prefs.bitPerfectUsb
    return store.soundTestSetup(path, if (usb) share else 1.0, listening, systemEffects = true, sixteenBit = sixteen)
}
