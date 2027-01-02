package com.aurora.music.desktop.audio

import com.aurora.music.desktop.natives.AudioDevice
import com.aurora.music.desktop.natives.AudioDevices
import com.aurora.music.desktop.natives.DeviceEvent
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.desktop.natives.OutputStatus
import com.aurora.music.desktop.natives.OutputTap
import com.aurora.music.desktop.natives.SystemNative
import com.aurora.music.desktop.natives.WasapiNative
import com.aurora.music.desktop.natives.WasapiOutput
import com.aurora.music.desktop.platform.HostPlatform
import com.aurora.music.playback.proof.ProofPoint

interface AudioOutput : AutoCloseable {
    val id: Long
    val deviceId: String?
    val exclusive: Boolean
    val sampleRate: Int
    val encoding: OutputEncoding
    /** It keeps the markers of dop going by itself, and dsd silence between them, whatever is written or not. */
    val dop: Boolean get() = false
    fun write(bytes: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int
    fun resume()
    fun pause()
    fun flush()
    fun status(): OutputStatus
    /** where the bit-perfect check can look at an exclusive stream, null where it can't yet. */
    val proofPoint: ProofPoint? get() = null
    /** records what goes out from now on. not for the thread that writes, and null when there is nothing to compare or it is closed. */
    fun openProof(bytes: Int): OutputTap? = null
}

interface OutputBackend {
    val exclusiveAvailable: Boolean get() = true
    fun devices(): List<AudioDevice>
    fun mixRate(deviceId: String?): Int?
    fun supportsExclusive(deviceId: String?, sampleRate: Int, encoding: OutputEncoding): Boolean
    fun exclusiveUnavailableReason(deviceId: String?): String? = null
    fun open(deviceId: String?, exclusive: Boolean, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput
    /** The format in which [deviceId] takes dop at this rate, null when it can't be told. Asked from any thread. */
    fun dopEncoding(deviceId: String?, sampleRate: Int): OutputEncoding? = null
    /** An exclusive stream that takes dop and nothing else, in just this format. */
    fun openDop(deviceId: String?, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput = throw UnsupportedOperationException("No DSD output")
    /** the id an output for [deviceId] gives once it is open, or null for one that stays nameless. */
    fun reportedId(deviceId: String?, exclusive: Boolean, devices: List<AudioDevice>): String? = deviceId ?: devices.firstOrNull { it.isDefault }?.id
    /** For how long it is worth asking again after [error], because another program may be about to let go of the device. */
    fun busyMs(error: Exception): Long = 0
    fun listen(listener: (DeviceEvent) -> Unit): AutoCloseable
    /** Whether [deviceId] was unplugged; asked when its stream broke off. An empty or failed listing says nothing. */
    fun isGone(deviceId: String): Boolean = runCatching { devices() }.getOrDefault(emptyList()).let { found -> found.isNotEmpty() && found.none { it.id == deviceId } }
    fun keepAwake(enabled: Boolean)
    /** The player and a mix each have their own hold, as one may start before the other has let go. */
    fun keepAwake(enabled: Boolean, holder: Any) = keepAwake(enabled)
    fun hardwareVolume(deviceId: String): HardwareVolume? = null
}

class WasapiAudioOutput(private val output: WasapiOutput) : AudioOutput {
    override val id: Long get() = output.id
    override val deviceId: String? get() = output.deviceId
    override val exclusive: Boolean get() = output.exclusive
    override val sampleRate: Int get() = output.sampleRate
    override val encoding: OutputEncoding get() = output.encoding
    override val dop: Boolean get() = output.dop
    override fun write(bytes: ByteArray, offset: Int, length: Int, timeoutMs: Int) = output.write(bytes, offset, length, timeoutMs)
    override fun resume() = output.resume()
    override fun pause() = output.pause()
    override fun flush() = output.flush()
    override fun status() = output.status()
    override val proofPoint: ProofPoint get() = ProofPoint.WASAPI
    override fun openProof(bytes: Int) = output.watch(bytes)
    override fun close() = output.close()
}

fun defaultOutputBackend(): OutputBackend = when {
    HostPlatform.isWindows -> WasapiBackend
    HostPlatform.isLinux -> LinuxOutputBackend.instance
    else -> JavaSoundBackend
}

fun outputApis(): String = when {
    HostPlatform.isWindows -> "WASAPI"
    HostPlatform.isLinux && LinuxOutputBackend.instance.exclusiveAvailable -> "Java Sound · ALSA"
    else -> "Java Sound"
}

fun outputApi(exclusive: Boolean): String = when {
    HostPlatform.isWindows -> "WASAPI"
    exclusive -> "ALSA"
    else -> "Java Sound"
}

/** The formats with room for a marker and 16 bits. */
val DOP_ENCODINGS = listOf(OutputEncoding.S24_IN_32, OutputEncoding.S32, OutputEncoding.S24)

object WasapiBackend : OutputBackend {
    private val awake = AwakeHolds { SystemNative.keepAwake(it) }

    override fun devices() = AudioDevices.list()
    override fun mixRate(deviceId: String?) = AudioDevices.mixFormat(deviceId)?.sampleRate
    override fun supportsExclusive(deviceId: String?, sampleRate: Int, encoding: OutputEncoding) =
        AudioDevices.supportsExclusive(deviceId, sampleRate, encoding)
    override fun open(deviceId: String?, exclusive: Boolean, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput =
        WasapiAudioOutput(WasapiOutput.open(deviceId, exclusive, sampleRate = sampleRate, encoding = encoding, bufferMs = bufferMs))
    override fun dopEncoding(deviceId: String?, sampleRate: Int) = DOP_ENCODINGS.firstOrNull { supportsExclusive(deviceId, sampleRate, it) }
    override fun openDop(deviceId: String?, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput =
        WasapiAudioOutput(WasapiOutput.open(deviceId, exclusive = true, sampleRate = sampleRate, encoding = encoding, bufferMs = bufferMs, dop = true))
    override fun listen(listener: (DeviceEvent) -> Unit) = AudioDevices.addListener(listener)
    override fun keepAwake(enabled: Boolean) = keepAwake(enabled, this)
    override fun keepAwake(enabled: Boolean, holder: Any) = awake.hold(holder, enabled)
    override fun hardwareVolume(deviceId: String): HardwareVolume = WasapiHardwareVolume(deviceId)
}

class WasapiHardwareVolume(private val deviceId: String) : HardwareVolume {
    override fun read(): HardwareLevel? = WasapiNative.hardwareVolume(deviceId)?.takeIf { it.size >= 6 }?.let {
        HardwareLevel(it[0].toDouble(), it[1].toDouble(), it[3].toDouble(), it[4] != 0f, it[5] != 0f)
    }

    override fun write(db: Double, mute: Boolean) = WasapiNative.setHardwareVolume(deviceId, db.toFloat(), mute) >= 0
}
