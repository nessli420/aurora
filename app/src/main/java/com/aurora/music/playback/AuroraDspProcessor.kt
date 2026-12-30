package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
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

/**
 * Media3's current compatibility boundary remains PCM16 stereo (Sonic/silence skipping follow it).
 * The reusable effects kernel and its coefficients/histories are binary64; this adapter does not
 * claim to preserve high-resolution decoder samples already narrowed by DefaultAudioSink.
 */
@UnstableApi
class AuroraDspProcessor : BaseAudioProcessor() {
    @Volatile var enabled: Boolean = false
    /** Observed processing of the active format, independent of Media3's pending isActive value. */
    @Volatile var processingActive: Boolean = false
        private set

    private data class Prepared(
        val params: DspParams = DspParams(),
        val activeRate: Int = 0,
        val pendingRate: Int = 0,
        val active: PrecisionDspCoefficients? = null,
        val pending: PrecisionDspCoefficients? = null,
    )
    private class Processing(val kernel: PrecisionEffectsKernel, val limiter: LookaheadLimiter?) {
        val block = AudioBlock(kernel.format, 256)
        // the frames the limiter gives before the first real one, they are left out so nothing shifts
        var lead = 0
        val held: Int get() = (limiter?.latencyFrames ?: 0) - lead
        init { reset() }
        fun reset() { kernel.reset(); limiter?.reset(); lead = limiter?.latencyFrames ?: 0 }
    }

    private val prepared = AtomicReference(Prepared())
    private var activeProcessing: Processing? = null
    private var pendingProcessing: Processing? = null

    /** Control-thread preparation; the audio callback only reads one immutable publication. */
    fun update(p: DspParams) {
        val snapshot = p.copy(graphic = p.graphic.copyOf(), graphicFreqs = p.graphicFreqs.copyOf(),
            parametric = p.parametric.toList())
        while (true) {
            val previous = prepared.get()
            val active = if (previous.activeRate > 0) PrecisionDspCoeffBuilder.build(snapshot, previous.activeRate) else null
            val pending = if (previous.pendingRate == previous.activeRate) active
                else if (previous.pendingRate > 0) PrecisionDspCoeffBuilder.build(snapshot, previous.pendingRate) else null
            if (prepared.compareAndSet(previous, previous.copy(params = snapshot, active = active, pending = pending))) return
        }
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val supported = inputAudioFormat.channelCount == 2 && inputAudioFormat.encoding == C.ENCODING_PCM_16BIT &&
            inputAudioFormat.sampleRate in 8_000..768_000
        val pendingRate = if (supported) inputAudioFormat.sampleRate else 0
        // a limiter is switched and set at the start of a stream
        val params = prepared.get().params
        pendingProcessing = if (supported) Processing(PrecisionEffectsKernel(AudioStreamFormat(pendingRate, ChannelLayout.STEREO)),
            if (enabled && params.limiterEnabled) LookaheadLimiter(pendingRate, params.limiterCeilingDb.toDouble()) else null) else null
        while (true) {
            val previous = prepared.get()
            val pending = if (pendingRate == previous.activeRate) previous.active
                else if (pendingRate > 0) PrecisionDspCoeffBuilder.build(previous.params, pendingRate) else null
            if (prepared.compareAndSet(previous, previous.copy(pendingRate = pendingRate, pending = pending))) break
        }
        // Do not replace coefficients, smoothing or histories of the still-draining active format.
        return if (supported) inputAudioFormat else AudioFormat.NOT_SET
    }

    override fun onFlush() {
        processingActive = false
        activeProcessing = pendingProcessing
        activeProcessing?.reset()
        while (true) {
            val previous = prepared.get()
            if (prepared.compareAndSet(previous, previous.copy(activeRate = previous.pendingRate, active = previous.pending))) break
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return // Media3 may pass the shared EMPTY_BUFFER while draining.
        val output = replaceOutputBuffer(remaining)
        val processing = activeProcessing
        val coefficients = prepared.get().active
        if (processing == null || coefficients == null || !enabled && processing.limiter == null) {
            processingActive = false
            output.put(inputBuffer)
            output.flip()
            return
        }
        require(remaining % 4 == 0) { "Incomplete stereo PCM16 frame" }
        processingActive = true
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        output.order(ByteOrder.LITTLE_ENDIAN)
        val block = processing.block
        while (inputBuffer.hasRemaining()) {
            val frames = minOf(inputBuffer.remaining() / 4, block.capacityFrames)
            block.begin(frames)
            var i = 0
            while (i < frames * 2) block.samples[i++] = inputBuffer.short / 32768.0
            if (enabled) processing.kernel.process(block, coefficients)
            write(processing, output)
        }
        output.flip()
    }

    private fun write(processing: Processing, output: ByteBuffer) {
        val block = processing.block
        processing.limiter?.process(block.samples, block.frameCount)
        val dropped = minOf(processing.lead, block.frameCount)
        processing.lead -= dropped
        for (i in dropped * 2 until block.sampleCount) output.putShort(toLegacyPcm16(block.samples[i]))
    }

    // the last frames are still in the limiter when the input ends
    override fun getOutput(): ByteBuffer {
        val processing = activeProcessing
        if (super.isEnded() && processing != null && processing.held > 0) {
            var left = processing.held + processing.lead
            val output = replaceOutputBuffer(processing.held * 4).order(ByteOrder.LITTLE_ENDIAN)
            while (left > 0) {
                val frames = minOf(left, processing.block.capacityFrames)
                processing.block.begin(frames)
                processing.block.samples.fill(0.0)
                write(processing, output)
                left -= frames
            }
            output.flip()
            processing.reset()
        }
        return super.getOutput()
    }

    override fun isEnded(): Boolean = super.isEnded() && (activeProcessing?.held ?: 0) == 0

    override fun onReset() {
        processingActive = false
        activeProcessing = null
        pendingProcessing = null
        while (true) {
            val previous = prepared.get()
            if (prepared.compareAndSet(previous, Prepared(params = previous.params))) break
        }
    }

    private fun toLegacyPcm16(sample: Double): Short {
        // Preserve the existing endpoint convention and nearest rounding (ties toward +infinity).
        val value = sample * 32767.0
        return when {
            value >= 32767.0 -> 32767
            value <= -32768.0 -> -32768
            else -> Math.round(value).toInt()
        }.toShort()
    }
}
