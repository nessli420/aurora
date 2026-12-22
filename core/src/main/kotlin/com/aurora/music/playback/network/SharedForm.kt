package com.aurora.music.playback.network

import com.aurora.music.playback.network.audio.NetworkWaveWriter

/** A receiver gets a song's own file, or a wav made here, the only one that can hold processing or a part of an album. */
enum class SharedForm { FILE, WAV }

/** Null when the song can't be sent at all. A cue sheet's track is a [part] of its file, which would play whole. */
fun sharedForm(processed: Boolean, part: Boolean, durationMs: Long): SharedForm? {
    val fits = NetworkWaveWriter.fits(durationMs)
    return when {
        part -> SharedForm.WAV.takeIf { fits }
        processed && fits -> SharedForm.WAV
        else -> SharedForm.FILE
    }
}
