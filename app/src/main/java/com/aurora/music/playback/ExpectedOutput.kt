package com.aurora.music.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.aurora.music.data.OutputRatePolicyCodec
import com.aurora.music.playback.engine.OutputRateDecision

/** Where music goes before a track says so: the chosen device, else what Android would take. */
object ExpectedOutput {
    /** AudioTrack takes no higher rate. */
    const val MAX_TRACK_RATE = 192_000
    private val ANY_RATE = OutputRatePolicyCodec.RATES.filter { it <= MAX_TRACK_RATE }.toIntArray()

    val mediaAttributes: AudioAttributes get() = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

    fun device(context: Context, preferredId: Int): AudioDeviceInfo? = runCatching {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        outputs.firstOrNull { preferredId != 0 && it.id == preferredId }
            ?: (if (Build.VERSION.SDK_INT >= 33) manager.getAudioDevicesForAttributes(mediaAttributes).firstOrNull() else null)
            ?: likely(outputs.map { it.type })?.let { type -> outputs.first { it.type == type } }
    }.getOrNull()

    /** the type Android plays music on when all of [types] are connected. */
    fun likely(types: List<Int>): Int? = types.filter { it in ORDER }.minByOrNull(ORDER::indexOf)

    /** An empty list from Android stands for any rate, null for a device nobody could name. */
    fun rates(reported: IntArray?): IntArray = when {
        reported == null -> intArrayOf()
        reported.isEmpty() -> ANY_RATE
        else -> reported.filter { it <= MAX_TRACK_RATE }.toIntArray()
    }

    /** What a track can have instead of [chosen]: the highest rate of the same family. */
    fun trackRate(chosen: OutputRateDecision): OutputRateDecision {
        if (chosen.sampleRate <= MAX_TRACK_RATE) return chosen
        val rate = if (chosen.sampleRate % 11_025 == 0) 176_400 else MAX_TRACK_RATE
        return OutputRateDecision(rate, "Android takes at most $MAX_TRACK_RATE Hz; using $rate Hz.")
    }

    private val ORDER = listOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_DOCK, AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI_EARC, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
}
