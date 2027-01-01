package com.aurora.music.playback.network.audio

import android.content.Context
import android.media.AudioFormat
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.CueClip
import com.aurora.music.data.DspMode
import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.ProcessingPlaybackPrefs
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingSnapshot
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.AudioStreamFormat
import com.aurora.music.playback.engine.ChannelLayout
import com.aurora.music.playback.engine.PcmBoundary
import com.aurora.music.playback.engine.PcmEncoding
import com.aurora.music.playback.engine.ProductionSerialRack
import com.aurora.music.playback.network.PcmForm
import com.aurora.music.playback.network.SharedAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.UUID

/** [SONG]: only this one can't be made ready, [CONNECTION]: it may work in a moment, [SETUP]: no other song would do either. */
enum class RenderingProblem { SONG, CONNECTION, SETUP }

/** [asWave]: the file itself is of no use to a receiver, but a wav made of it is. */
class NetworkRenderingException(message: String, val problem: RenderingProblem = RenderingProblem.SONG, val asWave: Boolean = false) : Exception(message)

data class RenderedNetworkAudio(
    val file: File,
    val durationMs: Long,
    val sourceFrames: Long,
    val sourceSampleRate: Int,
    val graphLatencyFrames: Int,
    val graphTailFrames: Int,
    val processingSummary: String,
    val modified: Boolean,
    val form: PcmForm = PcmForm.SAFE,
) {
    val audio: SharedAudio get() = form.audio
    val sampleRate: Int get() = form.sampleRate
    val bits: Int get() = form.bits
    val channels: Int get() = audio.channels
    val mimeType: String get() = form.mimeType
}

@OptIn(UnstableApi::class)
object ProcessedNetworkRenderer {
    val drySnapshot: ProcessingSnapshot get() = ProcessingSnapshot(
        AudioPrefs(dspMode = DspMode.OFF, dspConvEnabled = false), ProcessingPlaybackPrefs(),
        rack = ProcessingRack(),
    )

    /** whether every sample would come out as it went in, so the song's own file says the same. */
    fun leavesUntouched(snapshot: ProcessingSnapshot, impulses: Map<String, ImpulseResponse>, legacyImpulse: ImpulseResponse?,
        relativeVolume: Double, volumeFraction: Double, inputGain: Double, reverb: ReverbPrefs, correction: HeadphoneCorrection?): Boolean {
        if (snapshot.audio.dspMode == DspMode.SYSTEM || reverb.enabled || inputGain != 1.0) return false
        val graph = runCatching {
            ProductionSerialRack.compile(rackOf(snapshot), PcmForm.SAFE.sampleRate, legacyImpulse, impulses, relativeVolume, correction, volumeFraction = volumeFraction)
        }.getOrNull()
        return graph != null && graph.convolutionUnavailableReason == null && !graph.processingChangesSamples
    }

    private fun rackOf(snapshot: ProcessingSnapshot) = if (snapshot.audio.dspMode == DspMode.CUSTOM && snapshot.rack.enabled) snapshot.rack
        else ProcessingRack.legacy(snapshot.audio, snapshot.playback.monoAudio).copy(enabled = true)

    /** Throws [NetworkAudioSizeException] for a song that turns out too long. */
    suspend fun render(
        context: Context,
        mediaItem: MediaItem,
        dataSourceFactory: DataSource.Factory,
        snapshot: ProcessingSnapshot,
        impulses: Map<String, ImpulseResponse> = emptyMap(),
        legacyImpulse: ImpulseResponse? = null,
        relativeVolume: Double = 1.0,
        inputGain: Double = 1.0,
        outputDirectory: File = File(context.cacheDir, "network-audio"),
        // the part of the file to keep, for a cue sheet's track
        clip: CueClip? = null,
        // its measured room comes out of [impulses]
        reverb: ReverbPrefs = ReverbPrefs(),
        correction: HeadphoneCorrection? = null,
        // how far the receiver's volume is up, where that isn't its gain
        volumeFraction: Double = Double.NaN,
        // picks the form for a rate, the bits worth keeping and a length in ms, 0 when that isn't known
        choose: (Int, Int, Long) -> PcmForm = { _, _, _ -> PcmForm.SAFE },
        onProgress: (Long) -> Unit = {},
    ): RenderedNetworkAudio {
        var published: File? = null
        try {
            return withContext(Dispatchers.IO) {
                val coroutine = currentCoroutineContext()
                val started = System.nanoTime()
                val checkCancelled = {
                    coroutine.ensureActive()
                    if (System.nanoTime() - started > 600_000_000_000L) throw NetworkRenderingException("Audio preparation timed out.")
                }
                if (snapshot.audio.dspMode == DspMode.SYSTEM)
                    throw NetworkRenderingException("Use Custom DSP or Off for processed output.", RenderingProblem.SETUP)
                if (!relativeVolume.isFinite() || relativeVolume !in 0.0..1.0 || !inputGain.isFinite() || inputGain !in 0.0..16.0) {
                    throw NetworkRenderingException("Invalid network output volume.")
                }
                NetworkSourceCopy.validate(mediaItem)
                if (!outputDirectory.isDirectory && !outputDirectory.mkdirs())
                    throw NetworkRenderingException("Audio storage is unavailable.", RenderingProblem.SETUP)
                val id = UUID.randomUUID().toString()
                val source = File(outputDirectory, "$id.source")
                val partial = File(outputDirectory, "$id.partial")
                val destination = File(outputDirectory, "$id.wav")
                var complete = false
                try {
                    NetworkSourceCopy.copy(mediaItem, dataSourceFactory, source, checkCancelled)
                    checkCancelled()
                    val result = decode(source, partial, snapshot, impulses, legacyImpulse, relativeVolume, volumeFraction, inputGain, clip, reverb, correction, choose, checkCancelled, onProgress)
                    checkCancelled()
                    if (!partial.renameTo(destination)) throw NetworkRenderingException("Processed audio could not be saved.")
                    published = destination
                    complete = true
                    result.copy(file = destination)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: NetworkRenderingException) {
                    throw failure
                } catch (failure: NetworkAudioSizeException) {
                    throw failure
                } catch (failure: Exception) {
                    throw NetworkSourceCopy.failed(failure, "The track could not be decoded or processed.")
                } finally {
                    source.delete()
                    partial.delete()
                    if (!complete) destination.delete()
                }
            }
        } catch (cancelled: CancellationException) {
            published?.delete()
            throw cancelled
        }
    }

    private fun decode(
        source: File, destination: File, snapshot: ProcessingSnapshot,
        impulses: Map<String, ImpulseResponse>, legacyImpulse: ImpulseResponse?,
        relativeVolume: Double, volumeFraction: Double, inputGain: Double, clip: CueClip?, reverb: ReverbPrefs, correction: HeadphoneCorrection?,
        choose: (Int, Int, Long) -> PcmForm, checkCancelled: () -> Unit, onProgress: (Long) -> Unit,
    ): RenderedNetworkAudio {
        var writer: NetworkWaveWriter? = null
        try {
            val rack = rackOf(snapshot)
            var processor: NetworkPcmProcessor? = null
            var decoded: AudioBlock? = null
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            var graph: ProductionSerialRack? = null
            var plan: NetworkOutputPlan? = null
            var form = PcmForm.SAFE
            var lengthMs = 0L
            val policy = snapshot.playback.outputRatePolicy
            fun configure(rate: Int, channels: Int, sampleEncoding: Int, delay: Int = 0, padding: Int = 0, codedBits: Int = 0) {
                if (processor != null) throw NetworkRenderingException("Tracks that change audio format cannot be rendered.")
                if (rate !in 8_000..192_000 || channels !in 1..2) {
                    throw NetworkRenderingException("Processed output supports mono or stereo audio up to 192 kHz.")
                }
                encoding = sampleEncoding
                if (encoding != AudioFormat.ENCODING_PCM_8BIT && pcmEncoding(encoding) == null) {
                    throw NetworkRenderingException("The decoded sample format is unsupported.")
                }
                if (delay !in 0..131072 || padding !in 0..131072) throw NetworkRenderingException("The track has unsupported gapless metadata.")
                val prepared = try { ProductionSerialRack.compile(rack, rate, legacyImpulse, impulses, relativeVolume, correction, volumeFraction = volumeFraction) }
                catch (_: Exception) { throw NetworkRenderingException("The processing graph is unavailable at this sample rate.") }
                if (prepared.convolutionUnavailableReason != null)
                    throw NetworkRenderingException("An impulse response is unavailable.", RenderingProblem.SETUP)
                graph = prepared
                val processed = prepared.processingChangesSamples || reverb.enabled || inputGain != 1.0
                val bits = if (encoding == AudioFormat.ENCODING_PCM_8BIT) 8 else codedBits.takeIf { it > 0 } ?: checkNotNull(pcmEncoding(encoding)).integerBits
                val partMs = if (clip == null) lengthMs else (clip.endMs ?: lengthMs) - clip.startMs
                form = choose(rate, NetworkOutputPlan.bits(bits, processed), partMs.coerceAtLeast(0))
                val chosen = NetworkOutputPlan(rate, bits, channels, processed, form, policy)
                plan = chosen
                val outputWriter = NetworkWaveWriter(destination, form.sampleRate, dither = chosen.dither, encoding = form.encoding, raw = form.raw)
                writer = outputWriter
                val frames = if (clip == null) 0L..Long.MAX_VALUE
                    else clip.startMs * rate / 1000 until (clip.endMs?.let { it * rate / 1000 } ?: Long.MAX_VALUE)
                processor = NetworkPcmProcessor(prepared, outputWriter, inputGain, delay, padding, checkCancelled, frames, reverb, impulses,
                    policy.resampler)
                decoded = AudioBlock(AudioStreamFormat(rate, if (channels == 1) ChannelLayout.MONO else ChannelLayout.STEREO), 256)
            }
            fun accept(buffer: ByteBuffer) {
                val block = checkNotNull(decoded)
                val pcm = pcmEncoding(encoding)
                val stride = block.format.channelCount * (pcm?.bytesPerSample ?: 1)
                if (buffer.remaining() % stride != 0) throw NetworkRenderingException("The decoded audio has an incomplete frame.")
                while (buffer.hasRemaining()) {
                    checkCancelled()
                    block.begin(minOf(block.capacityFrames, buffer.remaining() / stride))
                    if (pcm != null) PcmBoundary.decode(buffer, pcm, block)
                    else for (index in 0 until block.sampleCount) block.samples[index] = ((buffer.get().toInt() and 255) - 128) / 128.0
                    checkNotNull(processor).append(block)
                }
                onProgress(checkNotNull(processor).sourceFrames * 1000 / block.format.sampleRate)
            }
            val wave = NetworkWaveSource.inspect(source)
            if (wave != null) {
                lengthMs = wave.dataBytes / wave.frameBytes * 1000 / wave.sampleRate
                configure(wave.sampleRate, wave.channels, when (wave.encoding) {
                    PcmEncoding.SIGNED_16_LE -> AudioFormat.ENCODING_PCM_16BIT
                    PcmEncoding.SIGNED_24_LE -> AudioFormat.ENCODING_PCM_24BIT_PACKED
                    PcmEncoding.SIGNED_32_LE -> AudioFormat.ENCODING_PCM_32BIT
                    PcmEncoding.FLOAT_32_LE -> AudioFormat.ENCODING_PCM_FLOAT
                    PcmEncoding.FLOAT_64_LE -> FLOAT_64
                    null -> AudioFormat.ENCODING_PCM_8BIT
                })
                RandomAccessFile(source, "r").use { input ->
                    input.seek(wave.dataOffset)
                    val bytes = ByteArray(4096 * wave.frameBytes)
                    var remaining = wave.dataBytes
                    while (remaining > 0 && processor?.complete != true) {
                        checkCancelled()
                        val count = minOf(remaining, bytes.size.toLong()).toInt()
                        input.readFully(bytes, 0, count)
                        accept(ByteBuffer.wrap(bytes, 0, count))
                        remaining -= count
                    }
                }
            } else {
                NetworkCompressedDecoder.decode(source, checkCancelled, { format, bits ->
                    configure(format.sampleRate, format.channelCount, format.pcmEncoding,
                        format.encoderDelay.coerceAtLeast(0), format.encoderPadding.coerceAtLeast(0), bits)
                }, ::accept, { length ->
                    lengthMs = length
                    // or most of an hour would be rendered for nothing first
                    if (clip == null && !NetworkWaveWriter.fits(length)) throw NetworkAudioSizeException()
                }) { processor?.complete == true }
            }
            val rendered = processor ?: throw NetworkRenderingException("The track contains no audio.")
            if (rendered.sourceFrames == 0L) throw NetworkRenderingException("The track contains no audio.")
            rendered.finish()
            val prepared = checkNotNull(graph)
            val rate = prepared.format.sampleRate
            val made = checkNotNull(plan)
            return RenderedNetworkAudio(destination, checkNotNull(writer).framesWritten * 1000 / form.sampleRate,
                rendered.sourceFrames, rate, rendered.graphLatencyFrames, rendered.graphTailFrames,
                prepared.correction?.let { "$it → " }.orEmpty() + prepared.description + reverbSummary(reverb, rendered.measuredRoomLoaded) + made.summary,
                made.changed, form)
        } finally { runCatching { writer?.close() } }
    }

    private fun reverbSummary(reverb: ReverbPrefs, measured: Boolean): String = when {
        !reverb.enabled -> ""
        !reverb.concertPrefs.enabled -> " → Reverb"
        measured -> " → Concert venue in a measured room"
        reverb.concertPrefs.roomImpulse != null -> " → Concert venue in the modelled room, the measured one is unavailable"
        else -> " → Concert venue"
    }

    private fun pcmEncoding(value: Int): PcmEncoding? = when (value) {
        AudioFormat.ENCODING_PCM_16BIT -> PcmEncoding.SIGNED_16_LE
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> PcmEncoding.SIGNED_24_LE
        AudioFormat.ENCODING_PCM_32BIT -> PcmEncoding.SIGNED_32_LE
        AudioFormat.ENCODING_PCM_FLOAT -> PcmEncoding.FLOAT_32_LE
        FLOAT_64 -> PcmEncoding.FLOAT_64_LE
        else -> null
    }
    private const val FLOAT_64 = -64
}
