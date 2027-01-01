package com.aurora.music.data

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.media3.extractor.VorbisUtil
import com.aurora.music.playback.lossless.LosslessReader
import java.nio.ByteOrder

// synchronous call off the main thread
object AudioDecoder {

    fun interface FormatSink { fun onFormat(sampleRate: Int, channels: Int) }
    // interleaved little-endian 16-bit pcm in android's channel order only the first length shorts are valid
    fun interface PcmSink { fun onPcm(pcm: ShortArray, length: Int) }

    fun decode(
        path: String,
        onFormat: FormatSink,
        onPcm: PcmSink,
        isCancelled: () -> Boolean = { false },
        context: android.content.Context? = null,
    ): Boolean {
        val clip = CueClip.of(path)
        val source = clip?.source ?: path
        runCatching { LosslessFile.open(context, source) }.getOrNull()?.use { own ->
            return try { decodeOwn(own.reader, onFormat, onPcm, isCancelled, clip) } catch (t: Throwable) {
                com.aurora.music.util.AppLog.w("AudioDecoder", "Decode failed: ${t.javaClass.simpleName}")
                false
            }
        }
        val extractor = MediaExtractor()
        return try {
            if (source.startsWith("content://") && context != null) {
                extractor.setDataSource(context, android.net.Uri.parse(source), null)
            } else if (source.startsWith("http://") || source.startsWith("https://")) {
                extractor.setDataSource(source, emptyMap())
            } else extractor.setDataSource(if (source.startsWith("file:")) android.net.Uri.parse(source).path ?: source else source)
            var trackIndex = -1
            var inFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    trackIndex = i; inFormat = f; break
                }
            }
            if (trackIndex < 0 || inFormat == null) return false
            extractor.selectTrack(trackIndex)
            if (clip != null && clip.startMs > 0) extractor.seekTo(clip.startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            decodeTrack(extractor, inFormat, onFormat, onPcm, isCancelled, clip)
        } catch (t: Throwable) {
            com.aurora.music.util.AppLog.w("AudioDecoder", "Decode failed: ${t.javaClass.simpleName}")
            false
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun decodeOwn(reader: LosslessReader, onFormat: FormatSink, onPcm: PcmSink, isCancelled: () -> Boolean, clip: CueClip?): Boolean {
        val info = reader.info
        val end = clip?.endMs?.let { info.frameAt(it * 1000) } ?: info.frames
        if (clip != null) reader.seek(info.frameAt(clip.startMs * 1000))
        val width = info.encoding.bytesPerSample
        val bytes = ByteArray(4096 * info.frameBytes)
        val shorts = ShortArray(4096 * info.channels)
        onFormat.onFormat(info.sampleRate, info.channels)
        while (!isCancelled()) {
            val frames = reader.read(bytes)
            val n = minOf(frames.toLong(), end - (reader.frame - frames)).toInt() * info.channels
            if (frames == 0 || n <= 0) return true
            for (k in 0 until n) {
                val at = k * width
                shorts[k] = if (info.float) {
                    val raw = (0..3).fold(0) { value, i -> value or ((bytes[at + i].toInt() and 255) shl 8 * i) }
                    (Float.fromBits(raw).coerceIn(-1f, 1f) * 32767).toInt().toShort()
                } else ((bytes[at + width - 1].toInt() shl 8) or (bytes[at + width - 2].toInt() and 255)).toShort()
            }
            onPcm.onPcm(shorts, n)
        }
        return false
    }

    /** [order] names the channel that each place takes its samples from, null when they are in place. */
    internal fun reorder(pcm: ShortArray, length: Int, channels: Int, order: IntArray?) {
        if (order == null || order.size != channels) return
        val frame = ShortArray(channels)
        for (at in 0..length - channels step channels) {
            pcm.copyInto(frame, 0, at, at + channels)
            for (place in 0 until channels) pcm[at + place] = frame[order[place]]
        }
    }

    // android's own opus and vorbis decoders give surround in the order of vorbis, which media3 knows too
    private val VORBIS_ORDER_DECODERS = setOf("OMX.google.opus.decoder", "c2.android.opus.decoder", "OMX.google.vorbis.decoder", "c2.android.vorbis.decoder")

    private fun decodeTrack(
        extractor: MediaExtractor,
        inFormat: MediaFormat,
        onFormat: FormatSink,
        onPcm: PcmSink,
        isCancelled: () -> Boolean,
        clip: CueClip?,
    ): Boolean {
        val mime = inFormat.getString(MediaFormat.KEY_MIME) ?: return false
        val endUs = clip?.endMs?.times(1000)
        val codec = MediaCodec.createDecoderByType(mime)
        val vorbisOrder = codec.name in VORBIS_ORDER_DECODERS
        var sampleRate = inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var encoding = android.media.AudioFormat.ENCODING_PCM_16BIT
        var formatReported = false
        return try {
            inFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
            codec.configure(inFormat, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var shorts = ShortArray(0)
            var sawInputEOS = false
            var sawOutputEOS = false
            while (!sawOutputEOS && !isCancelled()) {
                if (!sawInputEOS) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = if (endUs != null && extractor.sampleTime >= endUs) -1 else extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEOS = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx >= 0 -> {
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) sawOutputEOS = true
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            val float = encoding == android.media.AudioFormat.ENCODING_PCM_FLOAT
                            val width = if (float) 4 else 2
                            // of a cue track only its own part of the album file
                            val part = clip?.framesOf(info.presentationTimeUs, info.size / width / channels, sampleRate)
                            val n = if (part == null) info.size / width else (part.last - part.first + 1) * channels
                            outBuf.position(info.offset + (part?.first ?: 0) * channels * width)
                            outBuf.limit(info.offset + info.size)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)
                            if (shorts.size < n) shorts = ShortArray(n)
                            if (float) {
                                val floats = outBuf.asFloatBuffer()
                                for (k in 0 until n) shorts[k] = (floats.get().coerceIn(-1f, 1f) * 32767).toInt().toShort()
                            } else outBuf.asShortBuffer().get(shorts, 0, n)
                            if (n > 0) {
                                if (!formatReported) { onFormat.onFormat(sampleRate, channels); formatReported = true }
                                if (vorbisOrder && channels > 2) reorder(shorts, n, channels, VorbisUtil.getVorbisToAndroidChannelLayoutMapping(channels))
                                onPcm.onPcm(shorts, n)
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val nf = codec.outputFormat
                        runCatching { sampleRate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE) }
                        runCatching { channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                        runCatching { encoding = nf.getInteger(MediaFormat.KEY_PCM_ENCODING) }
                    }
                }
            }
            sawOutputEOS
        } catch (t: Throwable) {
            com.aurora.music.util.AppLog.w("AudioDecoder", "decodeTrack failed: ${t.message}")
            false
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }
}
