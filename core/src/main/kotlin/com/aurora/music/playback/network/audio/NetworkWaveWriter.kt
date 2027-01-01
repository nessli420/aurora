package com.aurora.music.playback.network.audio

import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.PcmBoundary
import com.aurora.music.playback.engine.PcmEncoding
import com.aurora.music.playback.engine.OutputDither
import com.aurora.music.playback.engine.OutputDitherMode
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NetworkAudioSizeException : IllegalArgumentException("Processed audio exceeds the 512 MB limit.")

class NetworkWaveWriter(
    file: File,
    val sampleRate: Int = SAMPLE_RATE,
    private val maxBytes: Long = MAX_BYTES,
    dither: OutputDitherMode = OutputDitherMode.OFF,
    private val encoding: PcmEncoding = PcmEncoding.SIGNED_16_LE,
    // only the samples, high byte first
    private val raw: Boolean = false,
) : Closeable {
    private val output: RandomAccessFile
    private val frameBytes = 2 * encoding.bytesPerSample
    private val headerBytes = if (raw) 0 else headerBytes(encoding.integerBits)
    private val bytes = ByteBuffer.allocate(8192 * frameBytes)
    private val noise = OutputDither().select(dither)
    private var finished = false
    var framesWritten: Long = 0; private set

    init {
        require(encoding == PcmEncoding.SIGNED_16_LE || encoding == PcmEncoding.SIGNED_24_LE)
        require(sampleRate in 8_000..192_000 && maxBytes in headerBytes.toLong()..MAX_BYTES)
        output = RandomAccessFile(file, "rw")
        output.setLength(0)
        if (!raw) output.write(header(0, sampleRate, encoding.integerBits))
    }

    fun write(block: AudioBlock, gain: Double = 1.0) {
        check(!finished)
        require(block.format.sampleRate == sampleRate && block.format.channelCount == 2)
        require(block.frameCount <= 8192 && gain.isFinite() && gain in 0.0..1.0)
        if (headerBytes + (framesWritten + block.frameCount) * frameBytes > maxBytes) throw NetworkAudioSizeException()
        if (gain != 1.0) for (index in 0 until block.sampleCount) block.samples[index] *= gain
        bytes.clear()
        PcmBoundary.encode(block, encoding, bytes, noise)
        if (raw) turnSamples()
        output.write(bytes.array(), 0, bytes.position())
        framesWritten += block.frameCount
    }

    private fun turnSamples() {
        val data = bytes.array()
        val last = encoding.bytesPerSample - 1
        for (at in 0 until bytes.position() step encoding.bytesPerSample) {
            val low = data[at]; data[at] = data[at + last]; data[at + last] = low
        }
    }

    fun finish() {
        check(!finished)
        require(framesWritten > 0) { "The track contains no audio." }
        if (!raw) {
            output.seek(0)
            output.write(header(framesWritten * frameBytes, sampleRate, encoding.integerBits))
        }
        output.fd.sync()
        finished = true
    }

    override fun close() = output.close()

    companion object {
        const val MIME_TYPE = "audio/wav"
        const val SAMPLE_RATE = 48_000
        private const val HEADER_BYTES = 44
        private const val EXTENSIBLE_BYTES = 68
        const val MAX_BYTES = 512L * 1024 * 1024

        /** Whether a song can be rendered whole. One of unknown length (0) only shows on the way. */
        fun fits(durationMs: Long, sampleRate: Int = SAMPLE_RATE, bits: Int = 16): Boolean =
            durationMs / 1000 * sampleRate * (bits / 4) < MAX_BYTES - EXTENSIBLE_BYTES

        // the plain header only tells of 16 bits, more need the extensible one
        private fun headerBytes(bits: Int) = if (bits > 16) EXTENSIBLE_BYTES else HEADER_BYTES

        fun header(dataBytes: Long, sampleRate: Int = SAMPLE_RATE, bits: Int = 16): ByteArray {
            val size = headerBytes(bits)
            val frameBytes = bits / 4
            require(bits == 16 || bits == 24)
            require(dataBytes in 0..MAX_BYTES - size && dataBytes % frameBytes == 0L)
            require(sampleRate in 8_000..192_000)
            return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII)); putInt((dataBytes + size - 8).toInt())
                put("WAVEfmt ".toByteArray(Charsets.US_ASCII)); putInt(size - 28)
                putShort(if (bits > 16) 0xfffe.toShort() else 1); putShort(2); putInt(sampleRate); putInt(sampleRate * frameBytes)
                putShort(frameBytes.toShort()); putShort(bits.toShort())
                if (bits > 16) {
                    // all bits are used, front left and right, and the id of pcm
                    putShort(22); putShort(bits.toShort()); putInt(3)
                    putInt(1); putInt(0x00100000); putInt(0xaa000080.toInt()); putInt(0x719b3800)
                }
                put("data".toByteArray(Charsets.US_ASCII)); putInt(dataBytes.toInt())
            }.array()
        }
    }
}
