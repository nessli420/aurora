package com.aurora.music.desktop.audio

import com.aurora.music.data.PinnedCorrection
import com.aurora.music.data.ProcessingSettings
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.ir.ImpulseLibraryFiles
import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.loudness.GainPolicy
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The listener's sound settings, without what only matters to a queue of songs. */
fun SoundTarget.bindSound(store: SettingsStore, scope: CoroutineScope): Job = scope.launch {
    launch { combine(store.processingSettings, store.pinnedCorrection) { settings, pinned -> settings.chainSettings(pinned) }.collect { applyDsp(it) } }
    bindRooms(this@bindSound, store)
}

fun PlaybackEngine.bindSettings(store: SettingsStore, scope: CoroutineScope): Job = scope.launch {
    launch {
        combine(store.processingSettings, store.outputRatePolicy, store.pinnedCorrection, ::Triple).collect { (settings, policy, pinned) ->
            applyDsp(settings.chainSettings(pinned))
            val playback = settings.playback
            configure(config.copy(
                crossfadeMs = playback.crossfadeSec * 1000,
                crossfadeCurve = playback.crossfadeCurve,
                crossfadeHeadroom = playback.crossfadeHeadroom,
                gapless = playback.gapless,
                replayGain = GainPolicy.of(settings.audio, playback),
                outputRatePolicy = policy,
                hardwareVolume = playback.usbHardwareVolume != false,
            ))
        }
    }
    bindRooms(this@bindSettings, store)
}

private fun ProcessingSettings.chainSettings(pinned: PinnedCorrection) =
    DspChainSettings(audio, playback.monoAudio, rack, GainPolicy.of(audio, playback), pinned.playing)

private fun CoroutineScope.bindRooms(target: SoundTarget, store: SettingsStore) {
    launch {
        store.audioPrefs.map { it.dspConvIrPath }.distinctUntilChanged().flowOn(Dispatchers.Default).collectLatest { path ->
            val loaded = withContext(Dispatchers.IO) {
                if (path.isBlank()) Result.success<ImpulseResponse?>(null) else ImpulseResponse.loadWavResult(File(path))
            }
            loaded.exceptionOrNull()?.let { AppLog.w(TAG, "The selected impulse response could not be loaded", it) }
            target.setLegacyImpulse(loaded.getOrNull(), store.audioPrefs.first().dspConvMakeupDb)
        }
    }
    launch {
        store.reverbPrefs.collect { target.setReverb(it) }
    }
    launch {
        store.engineImpulseAssets.collectLatest { entries ->
            val loaded = withContext(Dispatchers.IO) {
                entries.mapNotNull { entry ->
                    ImpulseLibraryFiles.validateAsset(entry, entry.prepared != null).getOrNull()
                        ?.let { ImpulseResponse.loadWavResult(it).getOrNull() }?.let { entry.id to it }
                }.toMap()
            }
            target.setRackImpulses(loaded)
        }
    }
}

private const val TAG = "AuroraEngineSettings"
