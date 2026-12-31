package com.aurora.music.data.ir

import com.aurora.music.data.ProcessingPresetBundle
import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.engine.SamplePrecision
import com.aurora.music.playback.engine.BandlimitedResampler
import com.aurora.music.playback.engine.ConvolutionSpectra
import com.aurora.music.playback.engine.PrecisionConvolver
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.abs

object ImpulseLibraryFiles {
    const val NORMALIZED_PEAK = 0.8912509381337456

    fun importOriginal(file: File, name: String, sourceName: String, nowMs: Long): Result<ImpulseLibraryEntry> = runCatching {
        val loaded = load(file)
        ImpulseLibraryCodec.validate(ImpulseLibraryEntry(UUID.randomUUID().toString(), name, sourceName,
            file.canonicalPath, loaded.sha256, loaded.metadata, nowMs))
    }

    fun validateAsset(entry: ImpulseLibraryEntry, prepared: Boolean): Result<File> = runCatching {
        selected(entry, prepared).file
    }

    fun prepare(entry: ImpulseLibraryEntry, destination: File, preparation: ImpulsePreparation): Result<ImpulseLibraryEntry> = runCatching {
        val source = selected(entry, false)
        val samples = preparedSamples(source, preparation)
        val target = destination.canonicalFile
        require(target != source.file.canonicalFile && entry.prepared?.path?.let { target != File(it).canonicalFile } != false) {
            "The prepared copy must use a new file."
        }
        require(target.createNewFile()) { "The prepared file already exists." }
        try {
            writeFloatWav(target, samples)
            val loaded = load(target)
            ImpulseLibraryCodec.validate(entry.copy(prepared = ImpulsePreparedAsset(target.path,
                loaded.sha256, loaded.metadata, preparation)))
        } catch (failure: Throwable) {
            target.delete()
            throw failure
        }
    }

    fun preview(entry: ImpulseLibraryEntry, prepared: Boolean = false, bins: Int = 128): Result<ImpulsePreview> = runCatching {
        val loaded = selected(entry, prepared)
        waveform(loaded.metadata, loaded.impulse.matrixChannels(), bins)
    }

    fun previewPrepared(entry: ImpulseLibraryEntry, preparation: ImpulsePreparation, bins: Int = 128): Result<ImpulsePreview> = runCatching {
        val samples = preparedSamples(selected(entry, false), preparation)
        waveform(samples.metadata, samples.channels, bins)
    }

    fun estimate(metadata: ImpulseMetadata, targetSampleRate: Int, blockSize: Int = 1024): ImpulseResourceEstimate {
        ImpulseLibraryCodec.validateMetadata(metadata)
        require(targetSampleRate in 8_000..768_000) { "Invalid output sample rate." }
        require(blockSize in 16..4096 && blockSize and (blockSize - 1) == 0) { "Invalid convolution block size." }
        val frames = BandlimitedResampler.impulseFrames(metadata.frames, metadata.sampleRate, targetSampleRate).coerceAtLeast(1)
        // four paths take the room of two stereo stages in a rack
        val longest = PrecisionConvolver.MAX_IR_FRAMES / if (metadata.channels == 4) 2 else 1
        return ImpulseResourceEstimate(targetSampleRate, frames, frames <= longest,
            frames * maxOf(2, metadata.channels) * 8, ConvolutionSpectra.bytes(frames, metadata.channels, blockSize),
            BandlimitedResampler.impulseDelayFrames(metadata.sampleRate, targetSampleRate))
    }

    private data class Loaded(val file: File, val sha256: String, val metadata: ImpulseMetadata, val impulse: ImpulseResponse)
    private data class PreparedSamples(val metadata: ImpulseMetadata, val channels: List<DoubleArray>, val delayFrames: Int)

    private fun selected(entry: ImpulseLibraryEntry, prepared: Boolean): Loaded {
        ImpulseLibraryCodec.validate(entry)
        val variant = if (prepared) requireNotNull(entry.prepared) { "Prepare a copy first." } else null
        val path = variant?.path ?: entry.sourcePath
        val expectedHash = variant?.sha256 ?: entry.sourceSha256
        val expectedMetadata = variant?.metadata ?: entry.sourceMetadata
        val loaded = load(File(path))
        require(loaded.sha256 == expectedHash) { "The impulse file has changed." }
        require(loaded.metadata == expectedMetadata) { "Impulse metadata does not match its file." }
        if (variant != null) {
            val expected = preparedSamples(selected(entry, false), variant.preparation)
            // ln, exp, sin and cos differ in their last bits between a phone and a computer
            val calculated = variant.preparation.run { minimumPhase || softEdges || normalization == ImpulseNormalization.LOUDEST_TONE_0_DB }
            val tolerance = if (calculated) loaded.metadata.peak * 1e-5 else 0.0
            require(abs(expected.metadata.peak - loaded.metadata.peak) <= tolerance && expected.metadata.copy(peak = loaded.metadata.peak) == loaded.metadata &&
                expected.delayFrames == loaded.impulse.alignmentFrames && expected.channels.zip(loaded.impulse.matrixChannels()).all { (a, b) ->
                    a.size == b.size && a.indices.all { abs(a[it] - b[it]) <= tolerance }
                }) { "The prepared copy does not match its source and trim." }
        }
        return loaded
    }

    private fun load(file: File): Loaded {
        require(file.isFile && file.length() in 44..ImpulseLibraryCodec.MAX_WAV_BYTES) { "Impulse file is missing or exceeds 64 MiB." }
        val sha256 = checksum(file)
        ProcessingPresetBundle.validateImpulseResponse(file)
        val impulse = ImpulseResponse.loadWavResult(file).getOrThrow()
        val metadata = ImpulseMetadata(impulse.sampleRate, impulse.sourceChannels, impulse.frameCount,
            impulse.sourcePrecision, impulse.sourceValidBits, peak(impulse.matrixChannels()))
        ImpulseLibraryCodec.validateMetadata(metadata)
        require(checksum(file) == sha256) { "The impulse file changed while reading." }
        return Loaded(file, sha256, metadata, impulse)
    }

    private fun checksum(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= ImpulseLibraryCodec.MAX_WAV_BYTES) { "Impulse file exceeds 64 MiB." }
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun preparedSamples(source: Loaded, preparation: ImpulsePreparation): PreparedSamples {
        ImpulseLibraryCodec.validatePreparation(preparation, source.metadata)
        val originals = source.impulse.matrixChannels()
        val trimmed = originals.map { it.copyOfRange(preparation.startFrame, preparation.endFrameExclusive) }
        if (preparation.softEdges) ImpulseShaping.soften(originals, trimmed, preparation.startFrame, source.metadata.sampleRate)
        val phased = when {
            !preparation.minimumPhase -> trimmed
            preparation.keepTiming && trimmed.size == 4 -> ImpulseShaping.minimumPhase(trimmed, source.metadata.sampleRate)
            else -> trimmed.map(MinimumPhaseImpulse::convert)
        }
        val channels = phased.map { path -> DoubleArray(path.size + preparation.delayFrames).also { path.copyInto(it, preparation.delayFrames) } }
        val maximum = peak(channels)
        val gain = when (preparation.normalization) {
            ImpulseNormalization.NONE -> 1.0
            ImpulseNormalization.PEAK_MINUS_1_DB -> {
                require(maximum > 0.0) { "Cannot normalize a silent trim." }
                NORMALIZED_PEAK / maximum
            }
            ImpulseNormalization.LOUDEST_TONE_0_DB -> {
                require(maximum > 0.0) { "Cannot normalize a silent trim." }
                1.0 / ImpulseShaping.loudestTone(channels)
            }
        }
        for (channel in channels) for (i in channel.indices) channel[i] = (channel[i] * gain).toFloat().toDouble()
        val metadata = source.metadata.copy(frames = channels.first().size, precision = SamplePrecision.FLOAT_32,
            validBits = 24, peak = peak(channels))
        ImpulseLibraryCodec.validateMetadata(metadata)
        val inheritedDelay = if (!preparation.minimumPhase &&
            source.impulse.alignmentFrames in preparation.startFrame until preparation.endFrameExclusive)
            source.impulse.alignmentFrames - preparation.startFrame else 0
        return PreparedSamples(metadata, channels, inheritedDelay + preparation.delayFrames)
    }

    private fun peak(channels: List<DoubleArray>): Double {
        var maximum = 0.0
        for (channel in channels) for (sample in channel) maximum = maxOf(maximum, abs(sample))
        return maximum
    }

    private fun waveform(metadata: ImpulseMetadata, channels: List<DoubleArray>, bins: Int): ImpulsePreview {
        require(bins in 1..1024) { "Choose between 1 and 1,024 waveform bins." }
        val count = minOf(bins, metadata.frames)
        fun channel(samples: DoubleArray): List<ImpulseWaveformBin> = List(count) { index ->
            val from = index * samples.size / count
            val until = (index + 1) * samples.size / count
            var min = samples[from]
            var max = min
            for (i in from + 1 until until) { min = minOf(min, samples[i]); max = maxOf(max, samples[i]) }
            ImpulseWaveformBin(min, max)
        }
        return if (channels.size == 4) ImpulsePreview(metadata, channel(channels[0]), channel(channels[3]),
            channel(channels[1]), channel(channels[2]))
        else ImpulsePreview(metadata, channel(channels[0]), channel(channels.last()))
    }

    private fun writeFloatWav(file: File, samples: PreparedSamples) {
        val metadata = samples.metadata
        val alignment = metadata.channels * 4
        val bytes = metadata.frames * alignment
        val alignmentBytes = if (samples.delayFrames > 0) 12 else 0
        val header = ByteBuffer.allocate(44 + alignmentBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x46464952); putInt(36 + alignmentBytes + bytes); putInt(0x45564157)
            putInt(0x20746d66); putInt(16); putShort(3); putShort(metadata.channels.toShort())
            putInt(metadata.sampleRate); putInt(metadata.sampleRate * alignment); putShort(alignment.toShort()); putShort(32)
            if (alignmentBytes > 0) { putInt(0x4c447561); putInt(4); putInt(samples.delayFrames) }
            putInt(0x61746164); putInt(bytes)
        }
        file.outputStream().buffered().use { output ->
            output.write(header.array())
            val buffer = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
            for (i in samples.channels.first().indices) {
                for (channel in samples.channels) buffer.putFloat(channel[i].toFloat())
                if (buffer.remaining() < alignment) { output.write(buffer.array(), 0, buffer.position()); buffer.clear() }
            }
            if (buffer.position() > 0) output.write(buffer.array(), 0, buffer.position())
        }
    }
}
