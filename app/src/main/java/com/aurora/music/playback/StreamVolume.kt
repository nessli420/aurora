package com.aurora.music.playback

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.aurora.music.playback.loudness.VolumeSteps

/** The gain of a volume step on the output that plays, as android applies it. */
internal class StreamVolume(private val audio: AudioManager) {
    private data class Asked(val stream: Int, val step: Int, val maximum: Int, val deviceId: Int?)
    private var asked: Asked? = null
    private var gain = 1.0

    fun gain(stream: Int, step: Int, maximum: Int, deviceId: Int?): Double {
        val now = Asked(stream, step, maximum, deviceId)
        if (now != asked) { gain = VolumeSteps.gain(step, maximum, decibels(now)); asked = now }
        return gain
    }

    private fun decibels(now: Asked): Float? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        // some phones and outputs refuse to answer
        return runCatching {
            val type = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == now.deviceId }?.type ?: AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            audio.getStreamVolumeDb(now.stream, now.step, type)
        }.getOrNull()
    }
}
