package com.aurora.music.playback

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.data.routes.ProcessingRouteKind
import com.aurora.music.data.routes.RouteIdentity
import com.aurora.music.data.routes.OutputDeviceCategory

@UnstableApi
class ConfirmedAudioRoute(private val context: Context, private val changed: () -> Unit = {}) {
    @Volatile var track: AudioTrack? = null
        private set
    private val handler = Handler(Looper.getMainLooper())
    private val listener = AudioRouting.OnRoutingChangedListener { routing ->
        if (routing === track) changed()
    }
    val provider = DefaultAudioSink.AudioTrackProvider { configuration, attributes, session ->
        DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(configuration, attributes, session).also(::watch)
    }

    fun watch(created: AudioTrack) {
        synchronized(this) {
            track?.let { runCatching { it.removeOnRoutingChangedListener(listener) } }
            track = created
            created.addOnRoutingChangedListener(listener, handler)
        }
        handler.post { if (track === created) changed() }
    }

    fun snapshot(): ProcessingRoute {
        val device = runCatching { track?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }?.routedDevice }.getOrNull()
            ?: return ProcessingRoute(ProcessingRouteKind.UNKNOWN, label = "Output Unconfirmed", detail = "Waiting for AudioTrack routing.")
        return describe(context, device, "Confirmed by AudioTrack.")
    }

    /** The rates of the device a track plays on, or of the one [preferredId] will lead to while there is none. */
    fun supportedSampleRates(preferredId: Int): IntArray {
        val confirmed = runCatching { track?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }?.routedDevice }.getOrNull()
        return ExpectedOutput.rates((confirmed ?: ExpectedOutput.device(context, preferredId))?.sampleRates)
    }

    fun close() = synchronized(this) {
        track?.let { runCatching { it.removeOnRoutingChangedListener(listener) } }
        track = null
    }

    companion object {
        // media3 makes room for eight times the speed, seconds in which every change is heard late. this is enough for four times
        val trackBuffer = DefaultAudioSink.AudioTrackBufferSizeProvider { least, encoding, mode, frame, rate, bitrate, _ ->
            maxOf(least * 4, DefaultAudioSink.AudioTrackBufferSizeProvider.DEFAULT.getBufferSizeInBytes(least, encoding, mode, frame, rate, bitrate, 1.0))
        }

        private val USB_TYPES = setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_USB_HEADSET)

        private fun audioUsbDevice(context: Context): android.hardware.usb.UsbDevice? = runCatching {
            (context.getSystemService(Context.USB_SERVICE) as UsbManager).deviceList.values.filter { candidate ->
                candidate.deviceClass == UsbConstants.USB_CLASS_AUDIO ||
                    (0 until candidate.interfaceCount).any { candidate.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_AUDIO }
            }.singleOrNull()
        }.getOrNull()

        fun describe(context: Context, device: AudioDeviceInfo, detail: String): ProcessingRoute {
            val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val outputs = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrDefault(emptyList())
            val address = if (android.os.Build.VERSION.SDK_INT >= 28) device.address.orEmpty() else ""
            val label = device.productName?.toString()?.trim()?.take(120)?.ifBlank { null } ?: "Android output"
            val builtIn = device.type in setOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE)
            val unique = outputs.count { it.type == device.type &&
                (if (android.os.Build.VERSION.SDK_INT >= 28) it.address.orEmpty() else "") == address } == 1
            val serial = if (device.type in USB_TYPES) usbIdentity(context) else null
            val key = RouteIdentity.key(device.type, address, builtIn, unique, serial)
            val legacy = "${device.type}:${device.productName}"
                .takeIf { outputs.count { it.type == device.type && it.productName.toString() == device.productName.toString() } == 1 }
            return ProcessingRoute(ProcessingRouteKind.ANDROID, key, label,
                if (key == null) "Output identity is unavailable. Select presets manually." else detail, legacy,
                category(device.type), device.id)
        }

        // reading the serial needs usb permission, a dac without one is identified by its model ids
        fun usbIdentity(context: Context): String? {
            val device = audioUsbDevice(context) ?: return null
            val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
            if (!runCatching { manager.hasPermission(device) }.getOrDefault(false)) return null
            val serial = runCatching { device.serialNumber?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
            return listOfNotNull(device.vendorId, device.productId, serial).joinToString(":")
        }

        // aurora's own usb output keyed like android's route for the same dac so one binding covers both
        fun nativeRoute(context: Context, label: String, detail: String, bypassesProcessing: Boolean): ProcessingRoute {
            val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val android = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in USB_TYPES } }
                .getOrDefault(emptyList()).singleOrNull()
            val key = usbIdentity(context)?.let { RouteIdentity.key(android?.type ?: AudioDeviceInfo.TYPE_USB_HEADSET, "", false, true, it) }
            val name = audioUsbDevice(context)?.productName?.trim()?.take(120)?.ifBlank { null }
            return ProcessingRoute(ProcessingRouteKind.NATIVE_USB, key, name?.let { "$it · $label" } ?: label, detail,
                android?.let { "${it.type}:${it.productName}" }, OutputDeviceCategory.USB, bypassesProcessing = bypassesProcessing)
        }

        private fun category(type: Int): OutputDeviceCategory = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> OutputDeviceCategory.SPEAKER
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> OutputDeviceCategory.EARPIECE
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> OutputDeviceCategory.HEADPHONES
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST -> OutputDeviceCategory.BLUETOOTH
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> OutputDeviceCategory.HDMI
            in USB_TYPES -> OutputDeviceCategory.USB
            else -> OutputDeviceCategory.OTHER
        }
    }
}
