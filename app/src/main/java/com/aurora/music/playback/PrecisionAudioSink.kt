package com.aurora.music.playback

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.aurora.music.playback.engine.AUDIO_TIME_UNSET
import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.AudioStreamFormat
import com.aurora.music.playback.engine.ChannelLayout
import com.aurora.music.playback.engine.PcmBoundary
import com.aurora.music.playback.engine.PcmEncoding
import com.aurora.music.playback.engine.BandlimitedResampler
import com.aurora.music.playback.engine.OutputDither
import com.aurora.music.playback.engine.OutputDitherMode
import com.aurora.music.playback.engine.OutputRateDecision
import com.aurora.music.playback.engine.OutputRateMode
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.OutputRateNegotiator
import com.aurora.music.playback.engine.ResamplerQuality
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Processes decoder PCM before Media3's ordinary processor chain can narrow it to PCM16.
 * Eligible mono and stereo streams reach the delegate as stereo float32. What the engine can't take, and every stream
 * once a float AudioTrack was refused or without [floatOutput], reaches the PCM16 processors of the delegate.
 * The delegate must enable AudioTrack playback parameters and, for [floatOutput], float output.
 * One owned output buffer bounds backpressure and survives retries.
 */
@UnstableApi
class PrecisionAudioSink(
    delegate: AudioSink,
    private val processor: PrecisionBlockProcessor,
    private val afterMeter: PcmLevelMeter,
    private val outputRatePolicy: () -> OutputRatePolicy = { OutputRatePolicy() },
    private val supportedOutputRates: () -> IntArray = { intArrayOf() },
    private val floatOutput: Boolean = true,
    // the engine inside the delegate that takes over where this one can't play
    private val compatibility: PrecisionBlockProcessor? = null,
) : ForwardingAudioSink(delegate) {
    @Volatile var precisionActive: Boolean = false
        private set
    @Volatile var fallbackReason: String? = null
        private set
    @Volatile var configuredOutputEncoding: Int = Format.NO_VALUE
        private set
    @Volatile var configuredOutputSampleRate: Int = Format.NO_VALUE
        private set
    @Volatile var rateFallbackReason: String? = null
        private set
    val resamplingLatencyFrames: Int get() = rateConverter?.lookaheadFrames ?: 0
    val resamplerQuality: ResamplerQuality? get() = rateConverter?.quality

    private data class Configuration(
        val format: Format,
        val bufferSize: Int,
        val channelMap: IntArray?,
        val block: AudioBlock?,
        val mono: AudioBlock? = null,
        val sameStream: Boolean = false,
    )

    private var active: Configuration? = null
    private var pending: Configuration? = null
    private var activePrecision = false
    private var floatRefused = false
    private var tunneling = false
    @Volatile private var recheck = false
    private val dither = OutputDither(OutputDither.EARLIER)
    private var sessionId = C.AUDIO_SESSION_ID_UNSET
    private var sourceBuffer: ByteBuffer? = null
    private var sourceStart = 0
    private var sourceTimeUs = C.TIME_UNSET
    private var sourceFrames = 0L
    private var discontinuityPending = false
    private var processorEos = false
    private var streamEnded = false
    private val output = ByteBuffer.allocateDirect(OUTPUT_FRAMES * 2 * 4)
        .order(ByteOrder.LITTLE_ENDIAN).apply { limit(0) }
    private var outputTimeUs = C.TIME_UNSET
    private var meteredOutputBytes = 0
    private var rateConverter: BandlimitedResampler? = null
    private var resampledBlock: AudioBlock? = null
    private var resampleTimeUs = C.TIME_UNSET
    private var resampleFrames = 0L
    private var resampleInputFrames = 0L
    private var delayUs = 0L
    private var delegateUs = AudioSink.CURRENT_POSITION_NOT_SET

    override fun supportsFormat(format: Format): Boolean =
        getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format): Int {
        // This sink promises decoded processing. Advertising compressed passthrough could let
        // the renderer route encoded data around both precision and compatibility effects.
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW) return AudioSink.SINK_FORMAT_UNSUPPORTED
        if (!floatOutput) return super.getFormatSupport(format)
        if (bytesPerSample(format.pcmEncoding) > 0) {
            // This also allows MediaCodecAudioRenderer to request float decoder output. The
            // final path is decided from configure's actual decoded format and trim metadata.
            return AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        }
        return AudioSink.SINK_FORMAT_UNSUPPORTED
    }

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        if (inputFormat.sampleMimeType != MimeTypes.AUDIO_RAW || bytesPerSample(inputFormat.pcmEncoding) == 0 ||
            inputFormat.channelCount !in 1..32 || inputFormat.sampleRate <= 0) {
            throw AudioSink.ConfigurationException("Unsupported decoded PCM format", inputFormat)
        }
        val supported = inputFormat.channelCount <= 2 && inputFormat.sampleRate in 8_000..768_000
        val block = if (supported) AudioBlock(AudioStreamFormat(inputFormat.sampleRate, ChannelLayout.STEREO), INPUT_FRAMES) else null
        val mono = if (supported && inputFormat.channelCount == 1)
            AudioBlock(AudioStreamFormat(inputFormat.sampleRate, ChannelLayout.MONO), INPUT_FRAMES) else null
        val next = Configuration(inputFormat, specifiedBufferSize, outputChannels?.copyOf(), block, mono)
        pending = next
        // There cannot be old wrapper data on the first configuration. Later configurations
        // remain pending until old output and the old convolver's valid partial block drain.
        if (active == null) activatePending()
    }

    /** The output changed, or the policy for its rate did: the next buffer looks whether the stream still has the right rate. */
    fun renegotiate() { recheck = true }

    /** A song starts with the next buffer, and is metered from where it comes out of the processing. */
    fun songStarts() {
        val rate = active?.format?.sampleRate ?: 0
        val delay = (processor.outputDelayFrames + resamplingLatencyFrames).toLong()
        afterMeter.songStarts(if (rate > 0) delay * configuredOutputSampleRate / rate else 0, withFormat = pending != null)
    }

    private fun rateFor(format: Format): OutputRateDecision {
        val policy = outputRatePolicy()
        return ExpectedOutput.trackRate(OutputRateNegotiator.choose(format.sampleRate, policy,
            if (policy.mode == OutputRateMode.FOLLOW_SOURCE) intArrayOf() else supportedOutputRates()))
    }

    private fun reason(configuration: Configuration): String? = when {
        !floatOutput -> "16-bit output is selected"
        configuration.block == null -> "Precision processing requires mono or stereo PCM at a supported sample rate"
        pcmEncoding(configuration.format.pcmEncoding) == null -> "This PCM encoding uses the compatibility processor path"
        configuration.channelMap?.contentEquals(IntArray(configuration.format.channelCount) { it }) == false ->
            "Channel mapping requires the compatibility processor path"
        floatRefused -> "This output did not open a float32 AudioTrack"
        tunneling -> "Tunneled playback uses the compatibility output path"
        else -> null
    }

    private fun activatePending() {
        val next = pending ?: return
        val why = reason(next)
        val precision = why == null
        // media3 throws something that ends the app here, and this path can't convert rates
        if (!precision && next.format.sampleRate > ExpectedOutput.MAX_TRACK_RATE)
            throw AudioSink.ConfigurationException("Android takes at most ${ExpectedOutput.MAX_TRACK_RATE} Hz without high-resolution output.", next.format)
        val encoding = if (precision) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT
        val rate = if (precision) rateFor(next.format)
            else OutputRateDecision(next.format.sampleRate,
                if (outputRatePolicy().mode != OutputRateMode.FOLLOW_SOURCE) "Rate conversion requires precision output." else null)
        val delegateFormat = next.format.buildUpon().setPcmEncoding(encoding).apply {
            setSampleRate(rate.sampleRate)
            if (precision) setChannelCount(2)
            // the wrapper has trimmed already, and the middle of a stream has nothing to trim
            if (precision || next.sameStream) { setEncoderDelay(0); setEncoderPadding(0) }
        }.build()
        super.configure(delegateFormat, next.bufferSize, if (precision) null else next.channelMap)
        configuredOutputSampleRate = rate.sampleRate
        rateFallbackReason = rate.fallbackReason
        rateConverter = if (precision && rate.sampleRate != next.format.sampleRate)
            BandlimitedResampler(next.format.sampleRate, rate.sampleRate, quality = outputRatePolicy().resampler) else null
        resampledBlock = rateConverter?.let { AudioBlock(AudioStreamFormat(rate.sampleRate, ChannelLayout.STEREO), OUTPUT_FRAMES) }
        resampleFrames = 0; resampleInputFrames = 0; resampleTimeUs = C.TIME_UNSET
        if (precision) {
            processor.configure(next.format.sampleRate)
            afterMeter.configure(C.ENCODING_PCM_FLOAT, 2, rate.sampleRate)
        } else {
            processor.flush()
            afterMeter.reset()
        }
        active = next
        pending = null
        activePrecision = precision
        // PCM16 also uses the owned buffer (a byte-exact copy). This preserves frame offsets
        // when a live precision-to-compatibility transition splits one decoder buffer.
        precisionActive = false
        configuredOutputEncoding = encoding
        fallbackReason = why.takeIf { floatOutput }
        processorEos = false
        streamEnded = false
        if (!next.sameStream) {
            sourceBuffer = null
            sourceFrames = 0
            resetResampler()
        }
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (!advanceBoundary()) return false
        val configuration = checkNotNull(active) { "Audio sink is not configured" }
        if (sourceBuffer !== buffer) {
            check(sourceBuffer == null) { "A pending decoder buffer must be retried before another buffer" }
            sourceBuffer = buffer
            sourceStart = buffer.position()
            sourceTimeUs = presentationTimeUs
        }
        val stride = bytesPerSample(configuration.format.pcmEncoding) * configuration.format.channelCount
        require(stride > 0 && buffer.remaining() % stride == 0) { "Incomplete PCM frame" }
        var iterations = 0
        while (iterations++ < MAX_BLOCKS_PER_CALL) {
            if (!writeOutput()) return false
            if (activePrecision && takeProcessorOutput()) continue
            if (!buffer.hasRemaining()) {
                sourceBuffer = null
                return true
            }
            val timeUs = addFrames(sourceTimeUs, (buffer.position() - sourceStart).toLong() / stride,
                configuration.format.sampleRate)
            if (activePrecision) {
                val block = checkNotNull(configuration.block)
                val frames = minOf(INPUT_FRAMES, buffer.remaining() / stride)
                block.begin(frames, toBlockTime(timeUs), sourceFrames)
                val before = buffer.position()
                val decoded = configuration.mono?.apply { begin(frames) } ?: block
                PcmBoundary.decode(buffer, checkNotNull(pcmEncoding(configuration.format.pcmEncoding)), decoded)
                if (decoded !== block) for (i in 0 until block.sampleCount) block.samples[i] = decoded.samples[i / 2]
                if (!processor.queueInput(block)) {
                    // queueInput's false contract leaves the block unprocessed/unconsumed.
                    buffer.position(before)
                    return false
                }
                precisionActive = true
                sourceFrames += frames
            } else {
                val frames = minOf(INPUT_FRAMES, buffer.remaining() / stride,
                    output.capacity() / (configuration.format.channelCount * 2))
                require(frames > 0) { "Unsupported PCM channel count" }
                output.clear()
                convertToPcm16(buffer, configuration.format, frames)
                output.flip()
                outputTimeUs = timeUs
                meteredOutputBytes = 0
                sourceFrames += frames
            }
        }
        return false // Bound callback work even if a decoder supplies an unusually large buffer.
    }

    /** Finish old wrapper data before the delegate sees a new format or discontinuity. */
    private fun advanceBoundary(): Boolean {
        if (recheck) {
            recheck = false
            val now = active
            if (now != null && pending == null && activePrecision) {
                val rate = rateFor(now.format)
                rateFallbackReason = rate.fallbackReason
                if (rate.sampleRate != configuredOutputSampleRate) pending = now.copy(sameStream = true)
            }
        }
        if (pending == null && !discontinuityPending) return true
        if (!drainProcessor(ringOut = pending?.continues(active) == false)) return false
        if (pending != null) activatePending()
        if (discontinuityPending) {
            super.handleDiscontinuity()
            processor.flush()
            processorEos = false
            streamEnded = false
            sourceBuffer = null
            sourceFrames = 0
            discontinuityPending = false
            resetResampler()
        }
        return true
    }

    private fun Configuration.continues(previous: Configuration?): Boolean = sameStream || previous?.format?.let {
        it.pcmEncoding == format.pcmEncoding && it.sampleRate == format.sampleRate && it.channelCount == format.channelCount
    } == true

    private fun takeProcessorOutput(): Boolean {
        val converter = rateConverter
        if (converter != null) {
            val converted = checkNotNull(resampledBlock)
            var attempts = 0
            while (attempts++ < MAX_BLOCKS_PER_CALL) {
                val frames = converter.readOutput(converted.samples, 0, OUTPUT_FRAMES)
                if (frames > 0) {
                    converted.begin(frames, toBlockTime(addFrames(resampleTimeUs, resampleFrames, configuredOutputSampleRate)), resampleFrames)
                    resampleFrames += frames
                    return encodeOutput(converted)
                }
                val block = processor.getOutput()
                if (block == null) {
                    if (processorEos && processor.isEnded && !converter.isEnded) {
                        converter.queueEndOfInput()
                        val tail = converter.readOutput(converted.samples, 0, OUTPUT_FRAMES)
                        if (tail > 0) {
                            converted.begin(tail, toBlockTime(addFrames(resampleTimeUs, resampleFrames, configuredOutputSampleRate)), resampleFrames)
                            resampleFrames += tail
                            return encodeOutput(converted)
                        }
                    }
                    return false
                }
                if (resampleTimeUs == C.TIME_UNSET && block.presentationTimeUs != AUDIO_TIME_UNSET)
                    resampleTimeUs = block.presentationTimeUs - resampleInputFrames * 1_000_000L / block.format.sampleRate
                check(converter.queueInput(block.samples, 0, block.frameCount) == block.frameCount)
                resampleInputFrames += block.frameCount
            }
            return false
        }
        return processor.getOutput()?.let(::encodeOutput) ?: false
    }

    private fun encodeOutput(block: AudioBlock): Boolean {
        check(block.frameCount <= OUTPUT_FRAMES && block.format.channelCount == 2)
        output.clear()
        PcmBoundary.encode(block, PcmEncoding.FLOAT_32_LE, output)
        output.flip()
        outputTimeUs = if (block.presentationTimeUs == AUDIO_TIME_UNSET) C.TIME_UNSET else block.presentationTimeUs
        meteredOutputBytes = 0
        return output.hasRemaining()
    }

    // what fits 16 bits is passed on as it is, whatever carried it, and only the rest needs the noise
    private fun convertToPcm16(input: ByteBuffer, format: Format, frames: Int) {
        val samples = frames * format.channelCount
        val start = input.position()
        var exact = true
        for (i in 0 until samples) { val v = read(input, format.pcmEncoding) * 32768.0; if (v != Math.rint(v)) exact = false }
        input.position(start)
        val mode = outputRatePolicy().ditherMode(PcmEncoding.SIGNED_16_LE)
        // the shaped kind keeps the errors of two channels
        val noise = if (exact) null else
            dither.select(if (format.channelCount > 2 && mode == OutputDitherMode.NOISE_SHAPED) OutputDitherMode.TPDF else mode)
        active?.block?.let { noise?.prepare(it.format, PcmEncoding.SIGNED_16_LE) }
        for (i in 0 until samples) {
            val value = read(input, format.pcmEncoding)
            val level = if (noise != null) noise.quantize(value, 32768.0, i % format.channelCount)
                else Math.round(value * 32768.0).coerceIn(-32768L, 32767L)
            output.putShort(level.toInt().toShort())
        }
    }

    private fun writeOutput(): Boolean {
        if (!output.hasRemaining()) return true
        val accepted = try { super.handleBuffer(output, outputTimeUs, 1) } catch (failure: AudioSink.InitializationException) {
            if (!activePrecision) throw failure
            leaveFloat()
            return false
        }
        if (activePrecision) {
            // An unusual partial-byte write is measured when its whole frame has completed.
            val completeBytes = output.position() / 8 * 8
            if (completeBytes > meteredOutputBytes) {
                afterMeter.observe(output, meteredOutputBytes, completeBytes,
                    addFrames(outputTimeUs, meteredOutputBytes.toLong() / 8, configuredOutputSampleRate))
                meteredOutputBytes = completeBytes
            }
        }
        if (accepted) {
            // A delegate may recover from a stalled AudioTrack by flushing and accepting the
            // buffer without advancing through every byte. Respect its acceptance result.
            output.clear().limit(0)
        }
        return accepted
    }

    // nothing of the current buffer was heard yet, so it is played again from its start
    private fun leaveFloat() {
        floatRefused = true
        output.clear().limit(0)
        meteredOutputBytes = 0
        resetResampler()
        sourceBuffer?.position(sourceStart)
        if (pending == null) pending = active?.copy(sameStream = true)
        activatePending()
    }

    private fun drainProcessor(ringOut: Boolean): Boolean {
        if (!writeOutput()) return false
        if (!activePrecision) return true
        if (!processorEos) { processor.queueEndOfStream(drainTail = pending?.sameStream != true, ringOut); processorEos = true }
        var iterations = 0
        while (iterations++ < MAX_BLOCKS_PER_CALL) {
            if (!takeProcessorOutput()) return processor.isEnded && (rateConverter?.isEnded != false)
            if (!writeOutput()) return false
        }
        return false
    }

    override fun playToEndOfStream() {
        if (!advanceBoundary() || !drainProcessor(ringOut = true)) return
        streamEnded = true
        super.playToEndOfStream()
    }

    override fun isEnded(): Boolean = streamEnded && !output.hasRemaining() &&
        (!activePrecision || processor.isEnded && rateConverter?.isEnded != false) && super.isEnded()

    // a part-filled block and the resampler's delay wait for more input, so they only count once the stream is ending
    override fun hasPendingData(): Boolean = output.hasRemaining() || (activePrecision && processorEos &&
        (processor.hasPendingData || (rateConverter?.bufferedFrames ?: 0) > 0)) || super.hasPendingData()

    // the delay comes before any change of speed, so it is as long in media time at every speed
    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val position = super.getCurrentPositionUs(sourceEnded)
        val rate = active?.format?.sampleRate ?: return position
        if (position == AudioSink.CURRENT_POSITION_NOT_SET) return position
        val wanted = ((if (activePrecision) processor else compatibility)?.outputDelayFrames ?: 0) * 1_000_000L / rate
        // a delay that comes in holds the position until the sound is there, it never goes back
        delayUs = if (delegateUs == AudioSink.CURRENT_POSITION_NOT_SET) wanted else minOf(wanted, delayUs + maxOf(0L, position - delegateUs))
        delegateUs = position
        return position - delayUs
    }

    override fun handleDiscontinuity() { discontinuityPending = true }

    private fun clearBufferedState() {
        output.clear().limit(0)
        meteredOutputBytes = 0
        sourceBuffer = null
        sourceStart = 0
        sourceTimeUs = C.TIME_UNSET
        sourceFrames = 0
        processorEos = false
        streamEnded = false
        discontinuityPending = false
        precisionActive = false
        delayUs = 0
        delegateUs = AudioSink.CURRENT_POSITION_NOT_SET
        processor.flush()
        resetResampler()
        dither.reset()
        afterMeter.reset()
    }

    private fun resetResampler() {
        rateConverter?.reset()
        // a new choice of filter starts with the next seek
        rateConverter = rateConverter?.let { if (it.quality == outputRatePolicy().resampler) it else BandlimitedResampler(it.sourceRate, it.targetRate, quality = outputRatePolicy().resampler) }
        resampleFrames = 0; resampleInputFrames = 0; resampleTimeUs = C.TIME_UNSET
    }

    override fun flush() { super.flush(); clearBufferedState() }

    override fun reset() {
        super.reset()
        clearBufferedState()
        processor.reset()
        active = null
        pending = null
        activePrecision = false
        floatRefused = false
        configuredOutputEncoding = Format.NO_VALUE
        configuredOutputSampleRate = Format.NO_VALUE
        rateFallbackReason = null
        rateConverter = null; resampledBlock = null
        fallbackReason = null
    }

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        val changes = super.getAudioAttributes() != audioAttributes
        super.setAudioAttributes(audioAttributes)
        if (changes && !tunneling) clearBufferedState()
    }

    override fun setAudioSessionId(audioSessionId: Int) {
        // The delegate can allocate a session id internally after receiving UNSET. A later
        // UNSET request may therefore flush it even though our last requested id is unchanged.
        val changes = sessionId != audioSessionId || audioSessionId == C.AUDIO_SESSION_ID_UNSET && active != null
        sessionId = audioSessionId
        super.setAudioSessionId(audioSessionId)
        if (changes) clearBufferedState()
    }

    override fun enableTunnelingV21() {
        super.enableTunnelingV21()
        if (!tunneling) {
            tunneling = true
            clearBufferedState()
            if (pending == null) pending = active?.copy(sameStream = true)
        }
    }

    override fun disableTunneling() {
        super.disableTunneling()
        if (tunneling) {
            tunneling = false
            clearBufferedState()
            if (pending == null) pending = active?.copy(sameStream = true)
        }
    }

    override fun release() { clearBufferedState(); processor.reset(); super.release() }

    companion object {
        private const val INPUT_FRAMES = 256
        private const val OUTPUT_FRAMES = 1024
        private const val MAX_BLOCKS_PER_CALL = 64

        private fun pcmEncoding(encoding: Int): PcmEncoding? = when (encoding) {
            C.ENCODING_PCM_16BIT -> PcmEncoding.SIGNED_16_LE
            C.ENCODING_PCM_24BIT -> PcmEncoding.SIGNED_24_LE
            C.ENCODING_PCM_32BIT -> PcmEncoding.SIGNED_32_LE
            C.ENCODING_PCM_FLOAT -> PcmEncoding.FLOAT_32_LE
            else -> null
        }

        fun bytesPerSample(encoding: Int): Int = when (encoding) {
            C.ENCODING_PCM_8BIT -> 1
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }

        /** one sample, full scale is [-1, 1). */
        fun read(input: ByteBuffer, encoding: Int): Double {
            var bits = 0
            val bytes = bytesPerSample(encoding)
            val bigEndian = encoding == C.ENCODING_PCM_16BIT_BIG_ENDIAN || encoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN ||
                encoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN
            for (i in 0 until bytes) bits = bits or ((input.get().toInt() and 255) shl (if (bigEndian) 32 - (i + 1) * 8 else 32 - (bytes - i) * 8))
            return when (encoding) {
                C.ENCODING_PCM_FLOAT -> Float.fromBits(bits).let { if (it.isFinite()) it.toDouble() else 0.0 }
                C.ENCODING_PCM_8BIT -> (bits xor Int.MIN_VALUE) / 2147483648.0
                else -> bits / 2147483648.0
            }
        }

        private fun toBlockTime(timeUs: Long): Long = if (timeUs == C.TIME_UNSET) AUDIO_TIME_UNSET else timeUs
        private fun addFrames(timeUs: Long, frames: Long, rate: Int): Long =
            if (timeUs == C.TIME_UNSET || rate <= 0) C.TIME_UNSET else timeUs + frames * 1_000_000L / rate
    }
}
