package com.aurora.music.mix

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import com.aurora.music.data.AudioDecoder
import com.aurora.music.data.CueClip
import com.aurora.music.data.UnusableAudio
import com.aurora.music.data.diskBytes
import com.aurora.music.data.streamAnswers
import com.aurora.music.model.Song
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*

/**
 * Reads a playable source into bounded waveform/energy bins. No library download or retained audio.
 * [resolve] gives the address of a song's audio, or puts the audio into the file it is handed and gives that one's path.
 */
class MixAnalyzer(private val context: Context, private val resolve: suspend (Song, File) -> String?,
    private val onAnalyzed: (String, String, FloatArray) -> Unit = { _, _, _ -> }) {
    // Durable, account-scoped fingerprints are shared by Sonic Discovery and automatic mixes.
    private val directory = File(context.filesDir, "sonic-analysis-v4").apply { mkdirs() }
    // up to 4.1.0 many songs were taken for a little too fast or half as fast; that serves until they are measured again
    private val earlier = File(context.filesDir, "sonic-analysis-v3")
    private val fetched = File(context.cacheDir, "mix-analysis.pending")
    private val lock = Mutex() // one decoder/network analysis at a time, leaving playback resources free
    private val foreground = AtomicInteger()
    private class Yielded : Exception()
    private fun file(account: String, song: Song, folder: File = directory) = AtomicFile(File(folder,
        java.security.MessageDigest.getInstance("SHA-256").digest("$account|${song.id}|${song.durationSec}${CueClip.mark(song.streamUrl)}".toByteArray())
            .joinToString("") { "%02x".format(it) } + ".json"))

    /** What is known of a song so far, also from an earlier version. */
    suspend fun cached(account: String, song: Song): MixAnalysis? = withContext(Dispatchers.IO) {
        read(file(account, song)) ?: read(file(account, song, earlier))
    }
    /** What a mix or a radio is made from. Only a song nothing is known of is measured for it, the others wait for the next scan. */
    suspend fun known(account: String, song: Song, onProgress: (Float) -> Unit): MixAnalysis =
        cached(account, song) ?: analyze(account, song, onProgress = onProgress)
    /** Whether the song has been measured by this version. */
    fun has(account: String, song: Song) = file(account, song).baseFile.isFile
    fun bytes(): Long = directory.diskBytes() + earlier.diskBytes()
    fun clear() { directory.listFiles()?.forEach { it.delete() }; earlier.deleteRecursively() }
    private fun read(f: AtomicFile): MixAnalysis? = runCatching {
        val json = JSONObject(String(f.readFully(), Charsets.UTF_8))
        val peaks = json.getJSONArray("peaks")
        MixAnalysis(FloatArray(peaks.length()) { peaks.getDouble(it).toFloat() }.asList(), json.getDouble("seconds").toFloat(),
            json.getDouble("bpm").toFloat(), json.getDouble("confidence").toFloat(), json.getDouble("rms").toFloat(),
            json.getJSONArray("sonic").floats(), beatOffset = json.optDouble("beatOffset", 0.0).toFloat(),
            audibleStart = json.optDouble("audibleStart", 0.0).toFloat(), audibleEnd = json.getDouble("audibleEnd").toFloat(),
            lastBeat = json.optDouble("lastBeat", json.optDouble("beatOffset", 0.0)).toFloat())
    }.getOrNull()

    // only the scan passes its low-priority dispatcher, and its track gives way to any other caller
    suspend fun analyze(account: String, song: Song, background: CoroutineDispatcher? = null, onProgress: (Float) -> Unit): MixAnalysis {
        withContext(Dispatchers.IO) { read(file(account, song)) }?.let { onAnalyzed(account, song.id, it.sonic.toFloatArray()); return it }
        if (background == null) foreground.incrementAndGet()
        try { return decode(account, song, background, onProgress) }
        catch (_: Yielded) {
            while (foreground.get() > 0) delay(200)
            return analyze(account, song, background, onProgress)
        } finally { if (background == null) foreground.decrementAndGet() }
    }

    private suspend fun decode(account: String, song: Song, background: CoroutineDispatcher?, onProgress: (Float) -> Unit): MixAnalysis = lock.withLock {
        withContext(background ?: Dispatchers.IO) {
            val cache = file(account, song)
            read(cache)?.let { onAnalyzed(account, song.id, it.sonic.toFloatArray()); return@withContext it }
            val url = resolve(song, fetched).orEmpty()
            require(url.isNotBlank()) { "This song has no playable source. Reconnect to its library and try again." }
            val job = currentCoroutineContext()[Job]!!
            var gaveWay = false
            fun yielding(): Boolean { if (background != null && foreground.get() > 0) gaveWay = true; return gaveWay }
            fun failure(e: Exception) = if (background != null && opens(url)) UnusableAudio(e.message.orEmpty()) else e
            val deadline = android.os.SystemClock.elapsedRealtime() + 180_000
            var sr = 44100
            var channels = 2
            var frames = 0L
            var square = 0.0
            var samples = 0L
            var slice = 882
            val maxBins = 180_000 // bounded: one hour; longer tracks can still be mixed manually
            val peaks = ArrayList<Float>()
            val energy = ArrayList<Float>()
            var binFrames = 0
            var binPeak = 0f
            var binSquare = 0.0
            var lastProgress = -1
            var sonicSamples = FloatArray(0)
            var sonicCount = 0
            val complete = try { AudioDecoder.decode(url, { rate, ch ->
                sr = rate; channels = ch.coerceAtLeast(1); sonicSamples = FloatArray(sr * 30)
                slice = (sr * 0.02f).toInt().coerceAtLeast(1)
            }, { pcm, length ->
                var i = 0
                while (i + channels <= length && peaks.size < maxBins) {
                    var frameSquare = 0f
                    var mono = 0f
                    repeat(channels) { channel ->
                        val value = pcm[i + channel] / 32768f
                        binPeak = max(binPeak, abs(value)); frameSquare += value * value
                        mono += value
                    }
                    if (sonicCount < sonicSamples.size) sonicSamples[sonicCount++] = mono / channels
                    binSquare += frameSquare / channels; square += frameSquare / channels; samples++
                    i += channels; frames++; binFrames++
                    if (binFrames >= slice) {
                        peaks.add(binPeak); energy.add(sqrt(binSquare / binFrames).toFloat())
                        binFrames = 0; binPeak = 0f; binSquare = 0.0
                    }
                }
                val percent = ((frames.toDouble() / sr / song.durationSec.coerceAtLeast(1)) * 100).toInt().coerceIn(0, 99)
                if (percent != lastProgress) { lastProgress = percent; onProgress(percent / 100f) }
            }, { !job.isActive || yielding() || peaks.size >= maxBins || android.os.SystemClock.elapsedRealtime() >= deadline }, context) ||
                peaks.size >= maxBins } finally { fetched.delete() }
            job.ensureActive()
            if (!complete && yielding()) throw Yielded()
            if (!complete) throw failure(IllegalStateException("Analysis could not finish this stream. Retry on a stable connection; manual mixing is available."))
            if (samples <= sr) throw failure(IllegalStateException("Not enough decodable audio to analyze."))
            if (binFrames > 0) { peaks.add(binPeak); energy.add(sqrt(binSquare / binFrames).toFloat()) }
            val sliceSec = slice.toDouble() / sr
            val tempo = TempoMeter.measure(energy, sliceSec)
            val sonic = com.aurora.music.data.SonicFeatures.analyzeSamples(sonicSamples, sonicCount, sr) { !job.isActive }
                ?: error("Not enough audio for Sonic discovery.")
            if (tempo.bpm > 0) sonic[sonic.lastIndex] = ((tempo.bpm - 60) / 120).coerceIn(0f, 1f)
            val threshold = max(0.001f, (energy.maxOrNull() ?: 0f) * 0.015f)
            val firstAudible = (energy.indexOfFirst { it > threshold }.coerceAtLeast(0) * sliceSec).toFloat()
            val lastAudible = ((energy.indexOfLast { it > threshold } + 1).coerceAtLeast(1) * sliceSec).toFloat().coerceAtMost(frames.toFloat() / sr)
            // Persist at 10 waveform points/sec, retaining transient peaks across channels.
            val waveform = FloatArray((peaks.size + 4) / 5) { c -> (c * 5 until min(peaks.size, c * 5 + 5)).maxOf { peaks[it] } }.asList()
            val result = MixAnalysis(waveform, frames.toFloat() / sr, tempo.bpm, tempo.confidence,
                (20 * log10(sqrt(square / samples).coerceAtLeast(1e-8))).toFloat(), sonic.toList(),
                beatOffset = tempo.firstBeat, audibleStart = firstAudible, audibleEnd = lastAudible, lastBeat = tempo.lastBeat)
            val json = JSONObject().put("peaks", JSONArray(waveform)).put("seconds", result.seconds)
                .put("bpm", result.bpm).put("confidence", result.confidence).put("rms", result.rmsDb)
                .put("sonic", JSONArray(result.sonic)).put("beatOffset", result.beatOffset).put("lastBeat", result.lastBeat)
                .put("audibleStart", firstAudible).put("audibleEnd", lastAudible)
            val out = cache.startWrite()
            try { out.write(json.toString().toByteArray()); cache.finishWrite(out) }
            catch (t: Throwable) { cache.failWrite(out); throw t }
            // a track of a cue sheet was measured as its whole album then, under the name of any other song
            file(account, song.copy(streamUrl = CueClip.source(song.streamUrl)), earlier).delete()
            onAnalyzed(account, song.id, sonic)
            onProgress(1f)
            result
        }
    }

    // the scan does not try a song again soon whose source opens but cannot be analysed; a lost connection says nothing about the song
    private fun opens(url: String): Boolean = runCatching {
        val source = CueClip.source(url)
        when {
            source.startsWith("http") -> streamAnswers(source)
            source.startsWith("content:") -> context.contentResolver.openFileDescriptor(Uri.parse(source), "r")!!.use { true }
            else -> File(Uri.parse(source).path ?: source).canRead()
        }
    }.getOrDefault(false)

    private fun JSONArray.floats() = (0 until length()).map { getDouble(it).toFloat() }
}
