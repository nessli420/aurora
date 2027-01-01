package com.aurora.music.playback.compare

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.aurora.music.data.LosslessFile
import com.aurora.music.playback.lossless.LosslessReader
import com.aurora.music.playback.lossless.pcmEncoding
import com.aurora.music.playback.measure.ListeningVolume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder

object ComparisonRenderer {
    private const val DECODING = .1f
    private val RATES = 8_000..192_000

    suspend fun prepare(context: Context, uri: Uri, startSeconds: Int, sides: ComparisonSides,
        volume: ListeningVolume = ListeningVolume(), onProgress: (Float) -> Unit = {}): ComparisonAudio {
        val source = withContext(Dispatchers.IO) { decode(context, uri, startSeconds) { onProgress(it * DECODING) } }
        return ComparisonRender.prepare(source, source.rate, sides.a, sides.b, volume) { onProgress(DECODING + it * (1 - DECODING)) }
    }

    private fun need(met: Boolean, problem: ComparisonProblem) { if (!met) throw ComparisonException(problem) }

    suspend fun decode(context: Context, uri: Uri, startSeconds: Int, onProgress: (Float) -> Unit = {}): ComparisonSource {
        runCatching { LosslessFile.open(context, uri.toString()) }.getOrNull()?.use { return selection(it.reader, startSeconds, onProgress) }
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No supported audio track was found.")
            extractor.selectTrack(track)
            val input = extractor.getTrackFormat(track)
            val mime = requireNotNull(input.getString(MediaFormat.KEY_MIME))
            val requestedStartUs = startSeconds * 1_000_000L
            val warmupSeconds = minOf(startSeconds, ComparisonLength.WARMUP_SECONDS)
            val decodeStartUs = requestedStartUs - warmupSeconds * 1_000_000L
            extractor.seekTo(decodeStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var rate = input.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = input.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var encoding = if (input.containsKey(MediaFormat.KEY_PCM_ENCODING)) input.getInteger(MediaFormat.KEY_PCM_ENCODING)
                else AudioFormat.ENCODING_PCM_16BIT
            need(rate in RATES && channels in 1..2, ComparisonProblem.SOURCE_FORMAT)
            var wanted = ComparisonLength.frames(rate, rate, warmupSeconds)
            var data = DoubleArray(wanted * 2)
            var count = 0
            var firstUs = Long.MIN_VALUE
            var lastProgress = System.nanoTime()
            var untilUs = decodeStartUs + wanted * 1_000_000L / rate
            fun accept(buffer: ByteBuffer, timeUs: Long) {
                val bytes = bytesPerSample(encoding)
                need(bytes > 0 && buffer.remaining() % (bytes * channels) == 0, ComparisonProblem.SOURCE_FORMAT)
                buffer.order(ByteOrder.LITTLE_ENDIAN)
                val frames = buffer.remaining() / (bytes * channels)
                for (frame in 0 until frames) {
                    val sampleUs = timeUs + frame * 1_000_000L / rate
                    val left = sample(buffer, encoding)
                    val right = if (channels == 2) sample(buffer, encoding) else left
                    if (sampleUs < decodeStartUs || sampleUs >= untilUs) continue
                    if (firstUs == Long.MIN_VALUE) firstUs = sampleUs
                    // a rounded timestamp can give one frame more
                    if (count == data.size) continue
                    need(left.isFinite() && right.isFinite(), ComparisonProblem.SOURCE)
                    data[count++] = left; data[count++] = right
                }
                onProgress(count.toFloat() / data.size)
            }
            if (mime == "audio/raw") {
                val packet = ByteBuffer.allocateDirect(2 * 1024 * 1024)
                while (extractor.sampleTime in 0 until untilUs) {
                    currentCoroutineContext().ensureActive()
                    packet.clear()
                    val size = extractor.readSampleData(packet, 0)
                    if (size < 0) break
                    packet.position(0); packet.limit(size)
                    accept(packet, extractor.sampleTime)
                    if (!extractor.advance()) break
                }
            } else {
                input.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
                decoder = MediaCodec.createDecoderByType(mime)
                decoder.configure(input, null, null, 0); decoder.start()
                val codec = decoder
                val info = MediaCodec.BufferInfo()
                var inputEnded = false; var outputEnded = false
                while (!outputEnded) {
                    currentCoroutineContext().ensureActive()
                    need(System.nanoTime() - lastProgress < 15_000_000_000L, ComparisonProblem.SLOW)
                    if (!inputEnded) {
                        val index = codec.dequeueInputBuffer(10_000)
                        if (index >= 0) {
                            val buffer = requireNotNull(codec.getInputBuffer(index))
                            val time = extractor.sampleTime
                            val size = if (time < 0 || time >= untilUs) -1 else extractor.readSampleData(buffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEnded = true
                            } else {
                                codec.queueInputBuffer(index, 0, size, time, 0)
                                extractor.advance()
                            }
                            lastProgress = System.nanoTime()
                        }
                    }
                    when (val index = codec.dequeueOutputBuffer(info, 10_000)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            need(count == 0, ComparisonProblem.SOURCE_FORMAT)
                            val output = codec.outputFormat
                            rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            encoding = if (output.containsKey(MediaFormat.KEY_PCM_ENCODING)) output.getInteger(MediaFormat.KEY_PCM_ENCODING)
                                else AudioFormat.ENCODING_PCM_16BIT
                            need(rate in RATES && channels in 1..2, ComparisonProblem.SOURCE_FORMAT)
                            wanted = ComparisonLength.frames(rate, rate, warmupSeconds)
                            data = DoubleArray(wanted * 2)
                            untilUs = decodeStartUs + wanted * 1_000_000L / rate
                        }
                        in 0..Int.MAX_VALUE -> {
                            val buffer = requireNotNull(codec.getOutputBuffer(index))
                            buffer.position(info.offset); buffer.limit(info.offset + info.size)
                            if (info.size > 0) accept(buffer, info.presentationTimeUs)
                            outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            codec.releaseOutputBuffer(index, false)
                            lastProgress = System.nanoTime()
                        }
                    }
                }
            }
            need(count > 0, ComparisonProblem.SHORT)
            val warmup = (((requestedStartUs - firstUs).coerceAtLeast(0) * rate + 500_000) / 1_000_000).toInt()
            need(count / 2 - warmup >= rate, ComparisonProblem.SHORT)
            return ComparisonSource(rate, if (count == data.size) data else data.copyOf(count), warmup)
        } finally {
            decoder?.let { runCatching { it.stop() }; it.release() }
            extractor.release()
        }
    }

    private suspend fun selection(reader: LosslessReader, startSeconds: Int, onProgress: (Float) -> Unit): ComparisonSource {
        val info = reader.info
        need(info.sampleRate in RATES && info.channels in 1..2, ComparisonProblem.SOURCE_FORMAT)
        val warmupSeconds = minOf(startSeconds, ComparisonLength.WARMUP_SECONDS)
        val requested = info.frameAt(startSeconds * 1_000_000L)
        reader.seek(requested - warmupSeconds.toLong() * info.sampleRate)
        val first = reader.frame
        val data = DoubleArray(minOf(ComparisonLength.frames(info.sampleRate, info.sampleRate, warmupSeconds).toLong(), info.frames - first).coerceAtLeast(0).toInt() * 2)
        val bytes = ByteArray(4096 * info.frameBytes)
        var count = 0
        while (count < data.size) {
            currentCoroutineContext().ensureActive()
            val frames = reader.read(bytes)
            if (frames == 0) break
            val buffer = ByteBuffer.wrap(bytes, 0, frames * info.frameBytes).order(ByteOrder.LITTLE_ENDIAN)
            while (buffer.hasRemaining() && count < data.size) {
                val left = sample(buffer, info.pcmEncoding)
                val right = if (info.channels == 2) sample(buffer, info.pcmEncoding) else left
                need(left.isFinite() && right.isFinite(), ComparisonProblem.SOURCE)
                data[count++] = left; data[count++] = right
            }
            onProgress(count.toFloat() / data.size)
        }
        val warmup = (requested - first).coerceAtLeast(0).toInt()
        need(count / 2 - warmup >= info.sampleRate, ComparisonProblem.SHORT)
        return ComparisonSource(info.sampleRate, if (count == data.size) data else data.copyOf(count), warmup)
    }

    private fun bytesPerSample(encoding: Int): Int = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 1
        AudioFormat.ENCODING_PCM_16BIT -> 2
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
        else -> 0
    }

    private fun sample(buffer: ByteBuffer, encoding: Int): Double = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 255) - 128) / 128.0
        AudioFormat.ENCODING_PCM_16BIT -> buffer.short / 32768.0
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
            val value = (buffer.get().toInt() and 255) or ((buffer.get().toInt() and 255) shl 8) or (buffer.get().toInt() shl 16)
            value / 8388608.0
        }
        AudioFormat.ENCODING_PCM_32BIT -> buffer.int / 2147483648.0
        AudioFormat.ENCODING_PCM_FLOAT -> buffer.float.toDouble()
        else -> error("Unsupported decoded PCM encoding.")
    }
}
