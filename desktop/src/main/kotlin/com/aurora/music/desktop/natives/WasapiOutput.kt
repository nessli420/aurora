package com.aurora.music.desktop.natives

import com.aurora.music.playback.proof.ProofReader
import java.io.IOException
import java.nio.ByteBuffer

open class OutputException(message: String, val deviceInvalidated: Boolean) : IOException(message)

class WasapiException(val hresult: Int) : OutputException("WASAPI error 0x%08X".format(hresult), hresult == DEVICE_INVALIDATED) {
    companion object {
        const val DEVICE_INVALIDATED = 0x88890004.toInt()
        const val DEVICE_IN_USE = 0x8889000A.toInt()
        const val CLOSED = 0x80070006.toInt()
    }
}

data class OutputStatus(
    val framesPlayed: Long,
    val framesBuffered: Long,
    // null when the api doesn't tell
    val underruns: Long?,
    val playing: Boolean,
    val deviceInvalidated: Boolean,
    val exclusive: Boolean,
    val lastError: Int,
    val latencyMicros: Long,
    val positionNanos: Long,
    val deviceBufferFrames: Int,
    val ringFrames: Int,
    // the system did not let the output thread go before others, which alsa asks for itself
    val realtimeRefused: Boolean = false,
)

/** what an output hands on, for the bit-perfect check. */
interface OutputTap : ProofReader {
    /** from [frame] on, counted over all that was written since the output was opened. only from the thread that writes; false if there was no room. */
    fun mark(frame: Long, epoch: Int, song: Int): Boolean
    fun stop()
}

private class WasapiTap(private val stream: Long, private val id: Long) : OutputTap {
    override fun read(into: ByteBuffer) = WasapiNative.readTap(id, into)
    override fun takeBroken() = WasapiNative.takeTapBroken(id)
    override val closed: Boolean get() = WasapiNative.tapClosed(id)
    override fun mark(frame: Long, epoch: Int, song: Int) = WasapiNative.markTap(id, frame, epoch, song)
    override fun stop() = WasapiNative.unwatch(stream, id)
}

class WasapiOutput private constructor(
    val id: Long,
    val exclusive: Boolean,
    val sampleRate: Int,
    val channels: Int,
    val encoding: OutputEncoding,
    val dop: Boolean,
) : AutoCloseable {
    val frameBytes: Int = channels * encoding.bytesPerSample
    val deviceId: String? = WasapiNative.streamDevice(id)

    @Volatile
    var closed = false
        private set

    fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, timeoutMs: Int = -1): Int =
        checked(WasapiNative.write(handle(), bytes, offset, length, timeoutMs))

    fun resume() { checked(WasapiNative.resume(handle())) }

    fun pause() { checked(WasapiNative.pause(handle())) }

    fun flush() { checked(WasapiNative.flush(handle())) }

    fun status(): OutputStatus {
        val values = WasapiNative.status(handle()) ?: throw WasapiException(WasapiException.CLOSED)
        val flags = values[3].toInt()
        return OutputStatus(
            framesPlayed = values[0],
            framesBuffered = values[1],
            underruns = values[2],
            playing = flags and 1 != 0,
            deviceInvalidated = flags and 8 != 0,
            exclusive = flags and 16 != 0,
            lastError = values[4].toInt(),
            latencyMicros = values[5],
            positionNanos = values[6],
            deviceBufferFrames = values[7].toInt(),
            ringFrames = values[8].toInt(),
        )
    }

    /** null in shared mode, where windows mixes the samples, for dop and once it is closed. */
    fun watch(bytes: Int): OutputTap? = WasapiNative.watch(id, bytes).takeIf { it > 0 }?.let { WasapiTap(id, it) }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        WasapiNative.close(id)
    }

    private fun handle(): Long {
        check(!closed) { "WASAPI output is closed." }
        return id
    }

    private fun checked(result: Int): Int {
        if (result < 0) throw WasapiException(result)
        return result
    }

    companion object {
        fun open(
            deviceId: String? = null,
            exclusive: Boolean = false,
            sampleRate: Int,
            encoding: OutputEncoding = OutputEncoding.F32,
            channels: Int = 2,
            bufferMs: Int = 400,
            dop: Boolean = false,
        ): WasapiOutput {
            val handle = WasapiNative.open(deviceId, exclusive, sampleRate, channels, encoding.ordinal, bufferMs, dop)
            if (handle <= 0) throw WasapiException(handle.toInt())
            return WasapiOutput(handle, exclusive, sampleRate, channels, encoding, dop)
        }
    }
}
