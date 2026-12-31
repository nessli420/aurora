package com.aurora.music.mix

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.aurora.music.playback.DspParams
import com.aurora.music.playback.PrecisionAudioSink
import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.AudioStreamFormat
import com.aurora.music.playback.engine.ChannelLayout
import com.aurora.music.playback.engine.LookaheadLimiter
import com.aurora.music.playback.engine.PrecisionDspCoeffBuilder
import com.aurora.music.playback.engine.PrecisionDspCoefficients
import com.aurora.music.playback.engine.PrecisionEffectsKernel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference

/** The equalizer, balance and limiter of one song of a mix, in 64 bits from the decoder to the float stereo it passes on. */
@UnstableApi
class MixEffectsSink(delegate: AudioSink) : ForwardingAudioSink(delegate) {
    private class Prepared(val params: DspParams, val rate: Int, val coefficients: PrecisionDspCoefficients?)
    private class Stream(val format: Format, val bufferSize: Int, val channels: IntArray?)
    private val prepared = AtomicReference(Prepared(DspParams(), 0, null))
    private var stream: Stream? = null
    private var pending: Stream? = null
    private var kernel: PrecisionEffectsKernel? = null
    private var limiter: LookaheadLimiter? = null
    private var block: AudioBlock? = null
    private val output = ByteBuffer.allocateDirect(BLOCK_FRAMES * 8).order(ByteOrder.LITTLE_ENDIAN).apply { limit(0) }
    private var outputUs = 0L
    // PrecisionAudioSink can say no after it has read all of [output], and takes what follows for the same buffer until it is asked again
    private var refused = false
    // the frames the limiter gives before the first real one, they are left out so nothing shifts
    private var lead = 0
    // where the input goes on, which the frames still in the limiter lie before
    private var nextUs = 0L
    private var left = NOT_ENDING
    private var source: ByteBuffer? = null
    private var sourceStart = 0

    /** The audio thread only ever reads one finished set of coefficients. */
    fun update(params: DspParams) = prepare { Prepared(params, it.rate, if (it.rate > 0) PrecisionDspCoeffBuilder.build(params, it.rate) else null) }

    private inline fun prepare(change: (Prepared) -> Prepared) {
        while (true) { val before = prepared.get(); if (prepared.compareAndSet(before, change(before))) return }
    }

    override fun supportsFormat(format: Format): Boolean = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format): Int = when {
        format.sampleMimeType != MimeTypes.AUDIO_RAW -> super.getFormatSupport(format)
        format.channelCount in 1..2 && PrecisionAudioSink.bytesPerSample(format.pcmEncoding) > 0 -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        else -> AudioSink.SINK_FORMAT_UNSUPPORTED
    }

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        if (inputFormat.sampleMimeType != MimeTypes.AUDIO_RAW || inputFormat.channelCount !in 1..2 ||
            inputFormat.sampleRate !in 8_000..768_000 || PrecisionAudioSink.bytesPerSample(inputFormat.pcmEncoding) == 0)
            throw AudioSink.ConfigurationException("Unsupported decoded PCM format", inputFormat)
        val next = Stream(inputFormat, specifiedBufferSize, outputChannels?.copyOf())
        if (stream == null) apply(next) else pending = next
    }

    private fun apply(next: Stream) {
        val format = next.format
        super.configure(format.buildUpon().setPcmEncoding(C.ENCODING_PCM_FLOAT).setChannelCount(2).build(), next.bufferSize, null)
        pending = null
        val changed = stream?.format?.sampleRate != format.sampleRate
        stream = next
        if (!changed) return
        prepare { Prepared(it.params, format.sampleRate, PrecisionDspCoeffBuilder.build(it.params, format.sampleRate)) }
        val stereo = AudioStreamFormat(format.sampleRate, ChannelLayout.STEREO)
        kernel = PrecisionEffectsKernel(stereo)
        limiter = LookaheadLimiter(format.sampleRate, CEILING_DB)
        block = AudioBlock(stereo, BLOCK_FRAMES)
        restart()
    }

    private fun restart() {
        kernel?.reset()
        limiter?.reset()
        lead = limiter?.latencyFrames ?: 0
        left = NOT_ENDING
        output.clear().limit(0)
        refused = false
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        pending?.let { if (!drain()) return false; apply(it) }
        if (left != NOT_ENDING && !drain()) return false
        val format = checkNotNull(stream) { "Audio sink is not configured" }.format
        val stride = PrecisionAudioSink.bytesPerSample(format.pcmEncoding) * format.channelCount
        require(buffer.remaining() % stride == 0) { "Incomplete PCM frame" }
        if (source !== buffer) { source = buffer; sourceStart = buffer.position() }
        val owned = checkNotNull(block)
        while (true) {
            if (!write()) return false
            if (!buffer.hasRemaining()) { source = null; return true }
            val frames = minOf(BLOCK_FRAMES, buffer.remaining() / stride)
            nextUs = presentationTimeUs + (buffer.position() - sourceStart) / stride * 1_000_000L / format.sampleRate
            owned.begin(frames)
            for (i in 0 until frames) {
                val first = PrecisionAudioSink.read(buffer, format.pcmEncoding)
                owned.samples[i * 2] = first
                owned.samples[i * 2 + 1] = if (format.channelCount == 2) PrecisionAudioSink.read(buffer, format.pcmEncoding) else first
            }
            prepared.get().coefficients?.let { checkNotNull(kernel).process(owned, it) }
            limit(owned)
        }
    }

    // passes a block through the limiter and puts what comes out of it where it belongs in time
    private fun limit(owned: AudioBlock) {
        val limiter = checkNotNull(limiter)
        val rate = owned.format.sampleRate
        limiter.process(owned.samples, owned.frameCount)
        val dropped = minOf(lead, owned.frameCount)
        outputUs = nextUs + (dropped - limiter.latencyFrames) * 1_000_000L / rate
        lead -= dropped
        nextUs += owned.frameCount * 1_000_000L / rate
        output.clear()
        for (i in dropped * 2 until owned.sampleCount) output.putFloat(owned.samples[i].toFloat())
        output.flip()
    }

    private fun write(): Boolean {
        if (output.hasRemaining() || refused) refused = !super.handleBuffer(output, outputUs, 1)
        return !refused
    }

    /** Plays the last frames, which are still in the limiter when the input ends. */
    private fun drain(): Boolean {
        val owned = block ?: return true
        if (!write()) return false
        val delay = checkNotNull(limiter).latencyFrames
        if (left == NOT_ENDING) left = if (lead < delay) delay else 0
        while (left > 0) {
            owned.begin(minOf(left, BLOCK_FRAMES))
            owned.samples.fill(0.0)
            left -= owned.frameCount
            limit(owned)
            if (!write()) return false
        }
        restart()
        return true
    }

    override fun playToEndOfStream() {
        if (!held || drain()) super.playToEndOfStream()
    }

    private val held: Boolean get() = output.hasRemaining() || left > 0 || lead < (limiter?.latencyFrames ?: 0)

    override fun isEnded(): Boolean = !held && super.isEnded()

    override fun hasPendingData(): Boolean = output.hasRemaining() || super.hasPendingData()

    override fun flush() {
        super.flush()
        source = null
        restart()
    }

    override fun reset() {
        super.reset()
        source = null
        stream = null
        pending = null
        kernel = null
        limiter = null
        block = null
        restart()
    }

    private companion object {
        const val BLOCK_FRAMES = 256
        const val CEILING_DB = -0.5
        const val NOT_ENDING = -1
    }
}
