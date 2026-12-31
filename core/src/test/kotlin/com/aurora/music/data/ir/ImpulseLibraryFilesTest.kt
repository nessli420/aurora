package com.aurora.music.data.ir

import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.engine.ConvolutionTailMode
import com.aurora.music.playback.engine.BandlimitedResampler
import com.aurora.music.playback.engine.SamplePrecision
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

class ImpulseLibraryFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun trueStereoImportPreparationAndExportKeepAllMatrixPaths() {
        val source = floats(floatArrayOf(.8f, .2f, -.3f, .4f, .1f, -.1f, .05f, -.2f), 4)
        val original = source.readBytes()
        val entry = imported(source)
        assertEquals(4, entry.sourceMetadata.channels)
        val preview = ImpulseLibraryFiles.preview(entry).getOrThrow()
        assertEquals(2, preview.leftToRight.size)
        assertEquals(2, preview.rightToLeft.size)
        val destination = File(folder.root, "matrix-prepared.wav")
        val prepared = ImpulseLibraryFiles.prepare(entry, destination, ImpulsePreparation(0, 2, delayFrames = 3)).getOrThrow()
        val decoded = ImpulseResponse.loadWavResult(destination).getOrThrow()
        assertTrue(decoded.trueStereo)
        assertEquals(5, decoded.frameCount)
        assertEquals(3, decoded.alignmentFrames)
        assertEquals(.2f.toDouble(), decoded.preciseLeftToRight!![3], 0.0)
        assertEquals(-.3f.toDouble(), decoded.preciseRightToLeft!![3], 0.0)
        assertEquals(.4f.toDouble(), decoded.preciseRight[3], 0.0)
        assertEquals(prepared.prepared!!.metadata, ImpulseLibraryFiles.preview(prepared, true).getOrThrow().metadata)
        assertArrayEquals(original, source.readBytes())
    }

    @Test fun minimumPhaseMatrixKeepsNegativeCrossPathsAndMonoCancellation() {
        val source = floats(FloatArray(16 * 4).apply {
            this[7 * 4] = .5f; this[7 * 4 + 1] = -.5f
            this[7 * 4 + 2] = -.5f; this[7 * 4 + 3] = .5f
        }, 4)
        val output = File(folder.root, "minimum-matrix.wav")
        val prepared = ImpulseLibraryFiles.prepare(imported(source), output,
            ImpulsePreparation(0, 16, minimumPhase = true, delayFrames = 3)).getOrThrow()
        assertTrue(ImpulseLibraryFiles.validateAsset(prepared, true).isSuccess)
        val impulse = ImpulseResponse.loadWavResult(output).getOrThrow()
        assertEquals(3, impulse.alignmentFrames)
        assertEquals(.5, impulse.preciseLeft[3], 1e-12)
        assertEquals(-.5, impulse.preciseLeftToRight!![3], 1e-12)
        assertEquals(-.5, impulse.preciseRightToLeft!![3], 1e-12)
        assertEquals(.5, impulse.preciseRight[3], 1e-12)
        val convolver = impulse.createConvolver(48_000, 16)
        val mono = DoubleArray(7 * 2) { (it / 2 - 3) / 8.0 }
        assertEquals(7, convolver.queueInput(mono, 0, 7))
        convolver.queueEndOfInput(ConvolutionTailMode.FULL)
        val block = DoubleArray(32)
        var frames = 0
        while (!convolver.isEnded) {
            val count = convolver.readOutput(block, 0, 16)
            assertTrue(count > 0)
            repeat(count * 2) { assertEquals("matrix cancellation sample ${frames * 2 + it}", 0.0, block[it], 1e-14) }
            frames += count
        }
        assertEquals(7 + impulse.frameCount - 1, frames)
    }

    @Test fun preparationPreservesTrimmedInheritedAlignmentUntilMinimumPhaseRemovesIt() {
        val source = imported(floats(FloatArray(16).apply { this[3] = .5f }, 1))
        val delayedFile = File(folder.root, "delayed-original.wav")
        ImpulseLibraryFiles.prepare(source, delayedFile, ImpulsePreparation(0, 16, delayFrames = 8)).getOrThrow()
        val delayed = imported(delayedFile)
        fun prepare(name: String, options: ImpulsePreparation): com.aurora.music.playback.ImpulseResponse {
            val output = File(folder.root, name)
            val prepared = ImpulseLibraryFiles.prepare(delayed, output, options).getOrThrow()
            assertTrue(ImpulseLibraryFiles.validateAsset(prepared, true).isSuccess)
            return ImpulseResponse.loadWavResult(output).getOrThrow()
        }
        val preserved = prepare("preserved.wav", ImpulsePreparation(2, 20, delayFrames = 4))
        assertEquals(10, preserved.alignmentFrames)
        assertEquals(22, preserved.frameCount)
        assertEquals(.5, preserved.preciseLeft[13], 0.0)
        val minimum = prepare("minimum.wav", ImpulsePreparation(2, 20, minimumPhase = true, delayFrames = 4))
        assertEquals(4, minimum.alignmentFrames)
        assertEquals(.5, minimum.preciseLeft[4], 1e-12)
        assertTrue(minimum.preciseLeft.filterIndexed { i, _ -> i != 4 }.all { kotlin.math.abs(it) < 1e-12 })
        val trimmed = prepare("past-delay.wav", ImpulsePreparation(10, 20, delayFrames = 2))
        assertEquals(2, trimmed.alignmentFrames)
        assertEquals(.5, trimmed.preciseLeft[3], 0.0)
        val beforeArrival = prepare("before-delay.wav", ImpulsePreparation(0, 5, delayFrames = 2))
        assertEquals(2, beforeArrival.alignmentFrames)
        assertTrue(beforeArrival.preciseLeft.all { it == 0.0 })
    }

    @Test fun importKeepsExactPcm32SourceBytesAndPrecision() {
        val bytes = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(1_073_741_825).putInt(-1_073_741_825).putInt(1).putInt(-1).array()
        val file = wav(bytes, 32, 2, 1)
        val original = file.readBytes()
        val entry = ImpulseLibraryFiles.importOriginal(file, "Exact", "source.wav", 123).getOrThrow()
        assertEquals(SamplePrecision.PCM_SIGNED_32, entry.sourceMetadata.precision)
        assertEquals(32, entry.sourceMetadata.validBits)
        assertEquals(2, entry.sourceMetadata.channels)
        assertEquals(1_073_741_825 / 2147483648.0, entry.sourceMetadata.peak, 0.0)
        assertArrayEquals(original, file.readBytes())
        assertNull(entry.prepared)
        assertEquals(file.canonicalFile, ImpulseLibraryFiles.validateAsset(entry, false).getOrThrow().canonicalFile)
    }

    @Test fun monoPreparationRetainsMonoAndTheOriginalSampleRate() {
        val source = floats(floatArrayOf(.25f, -.5f, .75f, .125f), 1, 96_000)
        val entry = imported(source)
        val output = File(folder.root, "prepared.wav")
        val result = ImpulseLibraryFiles.prepare(entry, output, ImpulsePreparation(1, 3)).getOrThrow()
        assertEquals(1, result.sourceMetadata.channels)
        assertEquals(1, result.prepared!!.metadata.channels)
        assertEquals(96_000, result.prepared.metadata.sampleRate)
        assertEquals(2, result.prepared.metadata.frames)
        val decoded = ImpulseResponse.loadWavResult(output).getOrThrow()
        assertEquals(1, decoded.sourceChannels)
        assertArrayEquals(doubleArrayOf(-.5, .75), decoded.preciseLeft, 0.0)
        assertArrayEquals(decoded.preciseLeft, decoded.preciseRight, 0.0)
        assertEquals(44 + 2 * 4L, output.length())
    }

    @Test fun stereoTrimIsSynchronousAndJointNormalizationPreservesRelativeLevels() {
        val source = floats(floatArrayOf(1f, -1f, .25f, -.5f, -.125f, .0625f, .75f, .5f), 2)
        val original = source.readBytes()
        val entry = imported(source)
        val options = ImpulsePreparation(1, 3, ImpulseNormalization.PEAK_MINUS_1_DB)
        val preview = ImpulseLibraryFiles.previewPrepared(entry, options).getOrThrow()
        val destination = File(folder.root, "prepared.wav")
        val result = ImpulseLibraryFiles.prepare(entry, destination, options).getOrThrow()
        val decoded = ImpulseResponse.loadWavResult(destination).getOrThrow()
        val gain = ImpulseLibraryFiles.NORMALIZED_PEAK / .5
        assertArrayEquals(doubleArrayOf((.25 * gain).toFloat().toDouble(), (-.125 * gain).toFloat().toDouble()), decoded.preciseLeft, 0.0)
        assertArrayEquals(doubleArrayOf((-.5 * gain).toFloat().toDouble(), (.0625 * gain).toFloat().toDouble()), decoded.preciseRight, 0.0)
        assertEquals(result.prepared!!.metadata, preview.metadata)
        assertEquals(preview, ImpulseLibraryFiles.preview(result, true).getOrThrow())
        assertEquals(entry.sourceMetadata, result.sourceMetadata)
        assertEquals(entry.sourceSha256, result.sourceSha256)
        assertArrayEquals(original, source.readBytes())
    }

    @Test fun floatPreparationExplicitlyRoundsPcm32WithoutChangingTheOriginal() {
        val bytes = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(1_073_741_825).putInt(1).array()
        val source = wav(bytes, 32, 1, 1)
        val entry = imported(source)
        val output = File(folder.root, "copy.wav")
        val prepared = ImpulseLibraryFiles.prepare(entry, output, ImpulsePreparation(0, 2)).getOrThrow()
        assertEquals(SamplePrecision.FLOAT_32, prepared.prepared!!.metadata.precision)
        assertEquals(.5, ImpulseResponse.loadWavResult(output).getOrThrow().preciseLeft[0], 0.0)
        assertEquals(1_073_741_825 / 2147483648.0, ImpulseResponse.loadWavResult(source).getOrThrow().preciseLeft[0], 0.0)
    }

    @Test fun rejectsSilentNormalizationButAllowsAnUnnormalizedSilentCopy() {
        val source = floats(floatArrayOf(0f, 0f), 1)
        val entry = imported(source)
        val output = File(folder.root, "silent.wav")
        assertTrue(ImpulseLibraryFiles.prepare(entry, output, ImpulsePreparation(0, 2, ImpulseNormalization.PEAK_MINUS_1_DB)).isFailure)
        assertFalse(output.exists())
        assertTrue(ImpulseLibraryFiles.previewPrepared(entry, ImpulsePreparation(0, 2, ImpulseNormalization.PEAK_MINUS_1_DB)).isFailure)
        assertEquals(0.0, ImpulseLibraryFiles.prepare(entry, output, ImpulsePreparation(0, 2)).getOrThrow().prepared!!.metadata.peak, 0.0)
    }

    @Test fun selectionAndExportValidationRejectChangedFilesAndForgedMetadata() {
        val source = floats(floatArrayOf(.5f, -.25f), 1)
        val entry = imported(source)
        assertTrue(ImpulseLibraryFiles.validateAsset(entry.copy(sourceMetadata = entry.sourceMetadata.copy(peak = .25)), false).isFailure)
        RandomAccessFile(source, "rw").use { it.seek(44); it.writeInt(Integer.reverseBytes(.25f.toRawBits())) }
        assertTrue(ImpulseLibraryFiles.validateAsset(entry, false).isFailure)
        assertTrue(ImpulseLibraryFiles.preview(entry).isFailure)
        assertTrue(ImpulseLibraryFiles.prepare(entry, File(folder.root, "copy.wav"), ImpulsePreparation(0, 1)).isFailure)
    }

    @Test fun neverOverwritesAnOriginalOrExistingPreparedFile() {
        val source = floats(floatArrayOf(.25f, -.5f), 1)
        val original = source.readBytes()
        val entry = imported(source)
        assertTrue(ImpulseLibraryFiles.prepare(entry, source, ImpulsePreparation(0, 1)).isFailure)
        val output = folder.newFile("existing.wav").apply { writeText("Keep this file") }
        assertTrue(ImpulseLibraryFiles.prepare(entry, output, ImpulsePreparation(0, 1)).isFailure)
        assertEquals("Keep this file", output.readText())
        assertArrayEquals(original, source.readBytes())
    }

    @Test fun rejectsPreparedSamplesWithValidHashAndMetadataButFalseProvenance() {
        val entry = imported(floats(floatArrayOf(.5f, -.25f, .125f), 1))
        val changed = imported(floats(floatArrayOf(.5f, .25f, -.125f), 1))
        assertEquals(entry.sourceMetadata, changed.sourceMetadata)
        assertTrue(ImpulseLibraryFiles.validateAsset(changed, false).isSuccess)
        val forged = entry.copy(prepared = ImpulsePreparedAsset(changed.sourcePath, changed.sourceSha256,
            changed.sourceMetadata, ImpulsePreparation(0, 3)))
        val validated = ImpulseLibraryCodec.validate(forged)
        val failure = ImpulseLibraryFiles.validateAsset(validated, true).exceptionOrNull()
        assertEquals("The prepared copy does not match its source and trim.", failure?.message)
        assertTrue(ImpulseLibraryFiles.preview(validated, true).isFailure)
    }

    @Test fun minimumPhaseCopyFromAnotherMachineIsAcceptedDespiteItsLastBits() {
        val random = kotlin.random.Random(3)
        val source = floats(FloatArray(256) { (random.nextFloat() - .5f) * (256 - it) / 256 }, 1)
        for (normalization in ImpulseNormalization.entries) {
            val copy = ImpulseLibraryFiles.prepare(imported(source), File(folder.root, "$normalization.wav"),
                ImpulsePreparation(0, 256, normalization, minimumPhase = true)).getOrThrow()
            val samples = ImpulseResponse.loadWavResult(File(copy.prepared!!.path)).getOrThrow().preciseLeft
            val loudest = samples.indices.maxBy { kotlin.math.abs(samples[it]) }
            fun changed(index: Int, change: (Float) -> Float): ImpulseLibraryEntry {
                val file = folder.newFile()
                val bytes = File(copy.prepared.path).readBytes()
                val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val at = bytes.size - samples.size * 4 + index * 4
                assertEquals(samples[index].toFloat(), data.getFloat(at), 0f)
                data.putFloat(at, change(data.getFloat(at)))
                file.writeBytes(bytes)
                val peak = ImpulseResponse.loadWavResult(file).getOrThrow().preciseLeft.maxOf { kotlin.math.abs(it) }
                return copy.copy(prepared = copy.prepared.copy(path = file.canonicalPath,
                    sha256 = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
                    metadata = copy.prepared.metadata.copy(peak = peak)))
            }
            for (index in listOf(loudest, 100)) ImpulseLibraryFiles.validateAsset(changed(index, Math::nextUp), true).getOrThrow()
            // filters with a very deep stop band end up this far apart
            val apart = kotlin.math.abs(samples[loudest]).toFloat() * 3e-6f
            ImpulseLibraryFiles.validateAsset(changed(100) { it + apart }, true).getOrThrow()
            assertEquals("The prepared copy does not match its source and trim.",
                ImpulseLibraryFiles.validateAsset(changed(100) { it + .001f }, true).exceptionOrNull()?.message)
        }
    }

    @Test fun waveformBinsRetainExtremaAndCoverEverySample() {
        val source = floats(floatArrayOf(.1f, -.2f, .3f, -.4f, .5f), 1)
        val entry = imported(source)
        val preview = ImpulseLibraryFiles.preview(entry, bins = 2).getOrThrow()
        assertEquals(listOf(ImpulseWaveformBin(-.2f.toDouble(), .1f.toDouble()),
            ImpulseWaveformBin(-.4f.toDouble(), .5)), preview.left)
        assertEquals(preview.left, preview.right)
        assertEquals(5, ImpulseLibraryFiles.preview(entry, bins = 128).getOrThrow().left.size)
        assertTrue(ImpulseLibraryFiles.preview(entry, bins = 0).isFailure)
        assertTrue(ImpulseLibraryFiles.preview(entry, bins = 1025).isFailure)
    }

    @Test fun resourceEstimateFollowsRuntimeResamplingAndStereoPartitionCosts() {
        val metadata = ImpulseMetadata(48_000, 1, 524_288, SamplePrecision.FLOAT_32, 24, .5)
        val exact = ImpulseLibraryFiles.estimate(metadata, 96_000)
        assertEquals(1_048_716L, exact.targetFrames)
        assertFalse(exact.supported)
        assertEquals(70, exact.resamplingDelayFrames)
        assertEquals(exact.targetFrames * 16, exact.decodedBytes)
        // spectra and history take little more than what they hold
        assertTrue(exact.partitionBytes in exact.targetFrames * 48..exact.targetFrames * 58)
        assertTrue(ImpulseLibraryFiles.estimate(metadata, 48_000).supported)
        assertFalse(ImpulseLibraryFiles.estimate(metadata, 192_000).supported)
        assertTrue(ImpulseLibraryFiles.estimate(metadata.copy(channels = 4), 48_000).supported)
        assertFalse(ImpulseLibraryFiles.estimate(metadata.copy(channels = 4, frames = 524_289), 48_000).supported)
        assertEquals(70L, ImpulseLibraryFiles.estimate(metadata.copy(frames = 1), 8_000).targetFrames)
        assertEquals(735L, ImpulseLibraryFiles.estimate(metadata.copy(frames = 480), 44_100).targetFrames)
    }

    @Test fun resourceEstimateRoundsHalfFramesLikeTheRuntimeResampler() {
        val metadata = ImpulseMetadata(48_000, 1, 240, SamplePrecision.FLOAT_32, 24, .5)
        val estimate = ImpulseLibraryFiles.estimate(metadata, 44_100)
        val converted = BandlimitedResampler.resampleImpulse(DoubleArray(240).apply { this[0] = .5 }, 48_000, 44_100)
        assertEquals(515L, estimate.targetFrames)
        assertEquals(converted.size.toLong(), estimate.targetFrames)
    }

    @Test fun rejectsInvalidTrimsNonfiniteSamplesUnsupportedRatesAndMissingVariants() {
        val entry = imported(floats(floatArrayOf(.5f, -.25f), 1))
        for (options in listOf(ImpulsePreparation(1, 1), ImpulsePreparation(-1, 1), ImpulsePreparation(0, 3))) {
            assertTrue(ImpulseLibraryFiles.prepare(entry, File(folder.root, "invalid.wav"), options).isFailure)
        }
        assertTrue(ImpulseLibraryFiles.validateAsset(entry, true).isFailure)
        assertTrue(ImpulseLibraryFiles.importOriginal(floats(floatArrayOf(Float.NaN), 1), "Bad", "bad.wav", 1).isFailure)
        assertTrue(ImpulseLibraryFiles.importOriginal(floats(floatArrayOf(.5f), 1, 768_000), "Bad", "bad.wav", 1).isFailure)
    }

    @Test fun sourceAndPreparedFrameLimitsAreIndependent() {
        val source = floats(FloatArray(262_145) { if (it == 0) .5f else 0f }, 1)
        val entry = imported(source)
        assertEquals(262_145, entry.sourceMetadata.frames)
        assertTrue(ImpulseLibraryFiles.prepare(entry, File(folder.root, "long.wav"), ImpulsePreparation(0, 262_145, minimumPhase = true)).isFailure)
        val copy = ImpulseLibraryFiles.prepare(entry, File(folder.root, "bounded.wav"), ImpulsePreparation(0, 262_144)).getOrThrow()
        assertEquals(262_144, copy.prepared!!.metadata.frames)
        assertEquals(262_145, ImpulseLibraryFiles.prepare(entry, File(folder.root, "whole.wav"), ImpulsePreparation(0, 262_145)).getOrThrow().prepared!!.metadata.frames)
    }

    private fun made(source: ImpulseLibraryEntry, options: ImpulsePreparation): ImpulseResponse {
        val output = File(folder.root, UUID.randomUUID().toString() + ".wav")
        val copy = ImpulseLibraryFiles.prepare(source, output, options).getOrThrow()
        assertTrue(ImpulseLibraryFiles.validateAsset(copy, true).isSuccess)
        return ImpulseResponse.loadWavResult(output).getOrThrow()
    }

    @Test fun minimumPhaseKeepsTheTimeBetweenTheFourPaths() {
        val random = java.util.Random(8)
        // two speakers in a room: the far ear hears each one later and duller
        val delays = intArrayOf(40, 53, 51, 42)
        val samples = FloatArray(4_000 * 4)
        for (path in 0..3) {
            var dull = 0.0
            for (i in 0 until 3_900 - delays[path]) {
                val x = if (i == 0) 1.0 else if (i < 90) 0.0 else random.nextGaussian() * .05 * kotlin.math.exp(-i / 700.0)
                dull += (if (path == 0 || path == 3) .9 else .45) * (x - dull)
                samples[(i + delays[path]) * 4 + path] = (dull * .8).toFloat()
            }
        }
        val source = imported(floats(samples, 4))
        fun arrivals(options: ImpulsePreparation) = made(source, options).matrixChannels().map { path ->
            path.indexOfFirst { kotlin.math.abs(it) > path.maxOf { x -> kotlin.math.abs(x) } * .3 }
        }
        assertEquals("without it all of them start at once", listOf(0, 0, 0, 0), arrivals(ImpulsePreparation(0, 4_000, minimumPhase = true)))
        assertEquals(listOf(0, 13, 11, 2), arrivals(ImpulsePreparation(0, 4_000, minimumPhase = true, keepTiming = true)))
        assertEquals(listOf(5, 18, 16, 7), arrivals(ImpulsePreparation(0, 4_000, minimumPhase = true, delayFrames = 5, keepTiming = true)))
    }

    @Test fun cutEndsAreFadedAndUncutOnesAreLeftAlone() {
        val samples = FloatArray(48_000) { (.5 * kotlin.math.sin(it * .3 + 1)).toFloat() }
        val source = imported(floats(samples, 1))
        val plain = made(source, ImpulsePreparation(10_000, 30_000)).preciseLeft
        assertEquals("as cut before", samples[10_000].toDouble(), plain[0], 0.0)
        val soft = made(source, ImpulsePreparation(10_000, 30_000, softEdges = true)).preciseLeft
        assertTrue(kotlin.math.abs(soft.first()) < 1e-3 && kotlin.math.abs(soft.last()) < 1e-4)
        assertArrayEquals(plain.copyOfRange(48, 20_000 - 480), soft.copyOfRange(48, 20_000 - 480), 0.0)
        assertArrayEquals(made(source, ImpulsePreparation(0, 48_000)).preciseLeft, made(source, ImpulsePreparation(0, 48_000, softEdges = true)).preciseLeft, 0.0)
        // the direct sound right behind the cut stays whole
        val direct = FloatArray(4_000).also { it[100] = 1f; it[101] = -.4f; it[2_000] = .2f }
        val close = made(imported(floats(direct, 1)), ImpulsePreparation(99, 4_000, softEdges = true)).preciseLeft
        assertEquals(1.0, close[1], 0.0)
        assertEquals((-.4f).toDouble(), close[2], 0.0)
    }

    @Test fun theLoudestToneComesOutAsLoudAsItWentIn() {
        val random = java.util.Random(12)
        for (channels in listOf(1, 2, 4)) {
            val source = imported(floats(FloatArray(700 * channels) { (random.nextGaussian() * .2 * kotlin.math.exp(-it / channels / 90.0)).toFloat() }, channels))
            val paths = made(source, ImpulsePreparation(0, 700, ImpulseNormalization.LOUDEST_TONE_0_DB)).matrixChannels()
            fun gain(path: DoubleArray, w: Double) = kotlin.math.hypot(path.indices.sumOf { path[it] * kotlin.math.cos(it * w) }, path.indices.sumOf { path[it] * kotlin.math.sin(it * w) })
            val loudest = (0..6_000).maxOf { step ->
                val gains = paths.map { gain(it, Math.PI * step / 6_000) }
                if (channels == 4) maxOf(gains[0] + gains[2], gains[1] + gains[3]) else gains.max()
            }
            assertEquals("$channels channels", 0.0, 20 * kotlin.math.log10(loudest), .01)
        }
        val silent = imported(floats(FloatArray(64), 1))
        assertTrue(ImpulseLibraryFiles.previewPrepared(silent, ImpulsePreparation(0, 64, ImpulseNormalization.LOUDEST_TONE_0_DB)).isFailure)
    }

    private fun imported(file: File) = ImpulseLibraryFiles.importOriginal(file, "Test", "original.wav", 1).getOrThrow()

    private fun floats(samples: FloatArray, channels: Int, rate: Int = 48_000): File {
        val payload = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach(payload::putFloat)
        return wav(payload.array(), 32, channels, 3, rate)
    }

    private fun wav(payload: ByteArray, bits: Int, channels: Int, format: Int, rate: Int = 48_000): File {
        val align = channels * bits / 8
        val buffer = ByteBuffer.allocate(44 + payload.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x46464952); putInt(36 + payload.size); putInt(0x45564157)
            putInt(0x20746d66); putInt(16); putShort(format.toShort()); putShort(channels.toShort())
            putInt(rate); putInt(rate * align); putShort(align.toShort()); putShort(bits.toShort())
            putInt(0x61746164); putInt(payload.size); put(payload)
        }
        return folder.newFile().apply { writeBytes(buffer.array()) }
    }
}
