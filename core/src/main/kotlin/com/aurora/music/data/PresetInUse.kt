package com.aurora.music.data

import com.aurora.music.data.ir.ImpulseLibraryEntry

object PresetInUse {
    // presets that sound like the current settings; impulses compare by content
    fun find(presets: List<ProcessingPreset>, audio: AudioPrefs, playback: PlaybackPrefs, rack: ProcessingRack, impulses: List<ImpulseLibraryEntry> = emptyList()): List<ProcessingPreset> {
        val entries = impulses + presets.flatMap { it.rackImpulseAssets }
        val files = buildMap {
            entries.forEach { entry -> put(entry.sourcePath, entry.sourceSha256); entry.prepared?.let { put(it.path, it.sha256) } }
            presets.forEach { if (it.irSha256.isNotBlank()) put(it.audio.dspConvIrPath, it.irSha256) }
        }
        val responses = entries.associate { it.id to (it.prepared?.sha256 ?: it.sourceSha256) }
        fun sound(audio: AudioPrefs, playback: ProcessingPlaybackPrefs, rack: ProcessingRack) = Triple(
            audio.copy(dspConvIrPath = files[audio.dspConvIrPath] ?: audio.dspConvIrPath), playback,
            rack.takeIf { it.enabled }?.let { on -> on.copy(name = "", nodes = on.nodes.map { it.copy(impulseId = responses[it.impulseId] ?: it.impulseId) }) })
        val now = sound(audio, ProcessingPlaybackPrefs.from(playback), rack)
        return presets.filter { sound(if (it.rack.enabled) it.audio.copy(dspMode = DspMode.CUSTOM) else it.audio, it.playback, it.rack) == now }
    }
}
