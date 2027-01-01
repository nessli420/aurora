package com.aurora.music.desktop.audio.compare

import com.aurora.music.desktop.audio.AudioOutput
import com.aurora.music.desktop.audio.OutputBackend
import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.decode.openSong
import com.aurora.music.desktop.audio.decode.HttpOptions
import com.aurora.music.desktop.audio.decode.SongDecoder
import com.aurora.music.desktop.audio.openShared
import com.aurora.music.playback.compare.ComparisonAudio
import com.aurora.music.playback.compare.ComparisonException
import com.aurora.music.playback.compare.ComparisonLength
import com.aurora.music.playback.compare.ComparisonMixer
import com.aurora.music.playback.compare.ComparisonProblem
import com.aurora.music.playback.compare.ComparisonRender
import com.aurora.music.playback.compare.ComparisonSides
import com.aurora.music.playback.compare.ComparisonSource
import com.aurora.music.playback.measure.ListeningVolume
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

// both sides play the same selection at the output's own rate, rendered before, so switching is instant and sample aligned
object ComparisonRenderer {
    suspend fun prepare(stream: ResolvedStream, startSeconds: Int, sides: ComparisonSides, outputRate: Int,
        volume: ListeningVolume = ListeningVolume(), onProgress: (Float) -> Unit = {}): ComparisonAudio {
        val decoded = withContext(Dispatchers.IO) { decode(stream, startSeconds, outputRate) { onProgress(it * DECODING) } }
        return ComparisonRender.prepare(decoded, outputRate, sides.a, sides.b, volume) { onProgress(DECODING + it * (1 - DECODING)) }
    }

    private const val DECODING = .1f

    // the seconds before the selection settle the processing
    suspend fun decode(stream: ResolvedStream, startSeconds: Int, outputRate: Int, onProgress: (Float) -> Unit = {}): ComparisonSource =
        opened(stream) { decode(it, startSeconds, outputRate, onProgress) }

    suspend fun isDsd(stream: ResolvedStream): Boolean = withContext(Dispatchers.IO) { opened(stream) { it.info.dsdRate > 0 } }

    private suspend fun <T> opened(stream: ResolvedStream, block: suspend (SongDecoder) -> T): T = coroutineScope {
        val interrupt = AtomicBoolean()
        // a read that hangs doesn't see that nobody waits for it
        val watch = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { interrupt.set(true) } }
        try {
            val decoder = openSong(stream.url, HttpOptions(stream.headers, stream.userAgent), interrupt)
            try { block(decoder) } finally { decoder.close() }
        } finally { watch.cancel() }
    }

    private suspend fun decode(decoder: SongDecoder, startSeconds: Int, outputRate: Int, onProgress: (Float) -> Unit): ComparisonSource {
        val rate = decoder.info.sampleRate
        if (rate !in 8_000..384_000) throw ComparisonException(ComparisonProblem.SOURCE_FORMAT)
        val warmup = minOf(startSeconds, ComparisonLength.WARMUP_SECONDS)
        if (startSeconds > warmup) decoder.seek((startSeconds - warmup) * 1000L)
        val wanted = ComparisonLength.frames(rate, outputRate, warmup)
        val data = DoubleArray(wanted * 2)
        var frames = 0
        val block = DoubleArray(4096 * 2)
        while (frames < wanted) {
            currentCoroutineContext().ensureActive()
            val count = decoder.read(block, minOf(4096, wanted - frames))
            if (count < 0) break
            block.copyInto(data, frames * 2, 0, count * 2)
            frames += count
            if (count > 0) onProgress(frames.toFloat() / wanted)
        }
        if (frames < (warmup + 1) * rate) throw ComparisonException(ComparisonProblem.SHORT)
        if (!data.all { it.isFinite() }) throw ComparisonException(ComparisonProblem.SOURCE)
        return ComparisonSource(rate, if (frames == wanted) data else data.copyOf(frames * 2), warmup * rate)
    }
}

// gain is the player's volume, as nothing else turns this output down
class ComparisonPlayback(private val backend: OutputBackend, private val deviceId: String?, private val audio: ComparisonAudio,
    private val gain: () -> Float = { 1f }, private val onInvalidated: (ComparisonProblem) -> Unit) : AutoCloseable {
    private val running = AtomicBoolean(false)
    private val mixer = ComparisonMixer(audio)
    @Volatile private var requestedA = true
    @Volatile private var revision = 0L
    private var worker: Thread? = null
    private val ready = CompletableDeferred<Unit>()
    private val closed = CompletableDeferred<Unit>()
    @Volatile var invalidation: ComparisonProblem? = null
        private set

    fun start() {
        check(running.compareAndSet(false, true))
        worker = Thread({
            var output: AudioOutput? = null
            try {
                output = backend.openShared(deviceId, audio.rate, 100) { !running.get() }
                output.resume()
                val frames = 256
                val block = FloatArray(frames * 2)
                val bytes = ByteBuffer.allocate(block.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                var seen = -1L
                var level = gain()
                ready.complete(Unit)
                while (running.get()) {
                    val next = revision
                    if (next != seen) { mixer.select(requestedA); seen = next }
                    mixer.render(block, frames)
                    bytes.clear()
                    val target = gain()
                    for (i in block.indices) bytes.putFloat(block[i] * (level + (target - level) * (i / 2) / frames))
                    level = target
                    var written = 0
                    while (written < bytes.capacity() && running.get()) {
                        val count = output.write(bytes.array(), written, bytes.capacity() - written, 200)
                        check(count >= 0) { "The output takes no more audio" }
                        written += count
                    }
                }
            } catch (failure: Exception) {
                if (running.get()) { AppLog.w("AuroraComparison", "The output of a comparison failed", failure); invalidate(ComparisonProblem.OUTPUT) }
            } finally {
                output?.let { runCatching { it.pause(); it.flush() }; runCatching { it.close() } }
                if (!ready.isCompleted) ready.completeExceptionally(ComparisonException(invalidation ?: ComparisonProblem.OUTPUT))
                closed.complete(Unit)
            }
        }, "aurora-comparison").apply { isDaemon = true; start() }
    }

    fun select(a: Boolean) { requestedA = a; revision++ }

    suspend fun awaitReady() {
        withTimeoutOrNull(5000) { ready.await(); true } ?: throw ComparisonException(ComparisonProblem.OUTPUT)
    }

    fun whenClosed(action: () -> Unit) {
        closed.invokeOnCompletion { java.awt.EventQueue.invokeLater(action) }
    }

    private fun invalidate(reason: ComparisonProblem) {
        if (running.compareAndSet(true, false)) {
            invalidation = reason
            ready.completeExceptionally(ComparisonException(reason))
            onInvalidated(reason)
        }
    }

    override fun close() {
        running.set(false)
        if (worker == null) closed.complete(Unit)
    }
}
