package com.aurora.music.data

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.aurora.music.ai.DjSonic
import com.aurora.music.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.lang.ref.SoftReference
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal fun streamed(url: String) = listOf("http://", "https://", "aurora-yt:", "aurora-sc:").any(url::startsWith)

/** Stream and local analysis share fingerprints, waveforms and transition timing. */
class SonicEngine(
    private val store: SonicStore,
    private val library: suspend () -> List<Song>,
    private val account: suspend () -> String,
    private val analyzer: com.aurora.music.mix.MixAnalyzer,
    private val libraryKey: (() -> Any)? = null,
    private val canStream: () -> Boolean = { true },
    private val context: Context? = null,
) {
    data class Progress(val running: Boolean = false, val done: Int = 0, val total: Int = 0,
        val current: String = "", val failed: Int = 0, val error: String? = null, val notice: String? = null)
    private class Walk(val key: List<Any>, val at: Long, val songs: Deferred<List<Song>>)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val background = Executors.newSingleThreadExecutor { task ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "aurora-sonic")
    }.asCoroutineDispatcher()
    @Volatile private var job: Job? = null
    @Volatile private var walk: SoftReference<Walk>? = null
    private val _progress = MutableStateFlow(Progress())
    val progress: StateFlow<Progress> = _progress.asStateFlow()
    val analyzedCount: StateFlow<Int> get() = store.count
    // chapters and episodes are no music, and playing one between songs would move the place in the book
    private fun usable(song: Song) = song.streamUrl.isNotBlank() && song.spokenPart == null
    private suspend fun fresh() = library().filter(::usable).distinctBy { it.id }
    // the engine scope owns the walk so a caller's timeout cannot cancel or truncate it
    private suspend fun decodable(): List<Song> {
        val keyOf = libraryKey ?: return fresh()
        val key = listOf(account(), keyOf())
        val w = synchronized(this) {
            walk?.get()?.takeIf { it.key == key && !it.songs.isCancelled && System.nanoTime() - it.at < WALK_NANOS }
                ?: Walk(key, System.nanoTime(), scope.async { fresh() }).also { walk = SoftReference(it) }
        }
        return w.songs.await().also { if (it.isEmpty()) synchronized(this) { if (walk?.get() === w) walk = null } }
    }
    private fun strained(): Boolean {
        val c = context ?: return false
        val power = c.getSystemService(PowerManager::class.java)
        if (power?.isPowerSaveMode == true) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && power != null && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) return true
        val battery = c.getSystemService(BatteryManager::class.java) ?: return false
        return !battery.isCharging && battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 0..15
    }
    // the index also knows songs an earlier version measured, which come up once more
    private fun analysed(song: Song, owner: String) = store.has(song.id, owner) && analyzer.has(owner, song)

    // a song that could not be read lately waits until the listener starts the scan
    fun scan(automatic: Boolean = false) {
        if (job?.isActive == true) return
        val previous = job
        job = scope.launch {
            previous?.join()
            _progress.value = Progress(running = true, current = "Reading library")
            try {
                val owner = account()
                val key = libraryKey?.let { listOf(owner, it()) }
                val all = fresh()
                if (key != null && all.isNotEmpty()) synchronized(this@SonicEngine) {
                    walk = SoftReference(Walk(key, System.nanoTime(), CompletableDeferred(all)))
                }
                val failures = store.failures(owner)
                val unreadable = if (automatic) failures.recent() else emptySet()
                val todo = all.filter { it.id !in unreadable && !analysed(it, owner) }
                _progress.value = Progress(true, total = todo.size)
                var waiting = 0
                for ((i, song) in todo.withIndex()) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    if (strained()) {
                        _progress.value = _progress.value.copy(notice = "Paused while the battery is low or the phone is warm. Tap Analyze library to resume.")
                        break
                    }
                    // streams cost a full download, so they wait for wi-fi instead of failing
                    if (streamed(song.streamUrl) && !canStream()) waiting++
                    else {
                        _progress.value = _progress.value.copy(current = song.title)
                        try { analyzer.analyze(owner, song, background) { } }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) {
                            if (e is UnusableAudio) failures.add(song.id)
                            _progress.value = _progress.value.copy(failed = _progress.value.failed + 1)
                        }
                    }
                    _progress.value = _progress.value.copy(done = i + 1)
                }
                if (waiting > 0 && _progress.value.notice == null)
                    _progress.value = _progress.value.copy(notice = "$waiting streamed tracks wait for Wi-Fi. Tap Analyze library on Wi-Fi to finish.")
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { _progress.value = _progress.value.copy(error = "Could not read the library. Reconnect and retry.") }
            finally { _progress.value = _progress.value.copy(running = false) }
        }
    }
    fun cancel() { job?.cancel() }

    suspend fun buildRadio(seed: Song, count: Int = 40, pool: List<Song>? = null): List<Song> = withContext(Dispatchers.Default) {
        if (store.snapshot().keys.none { it != seed.id }) return@withContext emptyList()
        val byId = (pool?.filter(::usable)?.distinctBy { it.id } ?: decodable()).associateBy { it.id }

        var seedVec = store.get(seed.id)
        if (seedVec == null) {
            seedVec = analyzer.known(account(), seed) { }.sonic.toFloatArray()
        }

        val vectors = store.snapshot().filterKeys { it in byId }
        if (vectors.size < 2) return@withContext emptyList()

        val dims = SonicFeatures.DIMS
        val mean = DoubleArray(dims)
        val std = DoubleArray(dims)
        for (v in vectors.values) for (d in 0 until dims) mean[d] += v[d]
        for (d in 0 until dims) mean[d] /= vectors.size
        for (v in vectors.values) for (d in 0 until dims) { val x = v[d] - mean[d]; std[d] += x * x }
        for (d in 0 until dims) std[d] = sqrt(std[d] / vectors.size).coerceAtLeast(1e-6)

        fun z(v: FloatArray): DoubleArray = DoubleArray(dims) { (v[it] - mean[it]) / std[it] }
        val sz = z(seedVec)

        val ranked = vectors.entries
            .asSequence()
            .filter { it.key != seed.id }
            .map { it.key to cosine(sz, z(it.value)) }
            .sortedByDescending { it.second }
            .take(count)
            .mapNotNull { byId[it.first] }
            .toList()

        if (ranked.isEmpty()) emptyList() else listOf(seed) + ranked
    }

    data class TrackKey(val bpm: Int, val camelot: String, val name: String)

    /** What the player page shows of a song. Its tempo is 0 where no beat was found, there the index only has a rough guess. */
    suspend fun keyInfo(song: Song): TrackKey? = store.get(song.id)?.let { v ->
        val (tonic, major) = estimateKey(v)
        val cam = (if (major) MAJOR_CAM[tonic] else MINOR_CAM[tonic]).toString() + (if (major) "B" else "A")
        TrackKey(analyzer.cached(account(), song)?.bpm?.roundToInt() ?: DjSonic.bpm(v), cam, NOTE_NAMES[tonic] + (if (major) "" else "m"))
    }

    private fun estimateKey(v: FloatArray): Pair<Int, Boolean> {
        val chromaStart = SonicFeatures.DIMS - 1 - 12   // 12 chroma bins precede the tempo dim
        val chroma = DoubleArray(12) { v[chromaStart + it].toDouble() }
        var bestCorr = -2.0; var bestTonic = 0; var bestMajor = true
        for (mode in 0..1) {
            val prof = if (mode == 0) MAJOR_PROFILE else MINOR_PROFILE
            for (r in 0 until 12) {
                val rotated = DoubleArray(12) { chroma[(r + it) % 12] }
                val c = pearson(prof, rotated)
                if (c > bestCorr) { bestCorr = c; bestTonic = r; bestMajor = mode == 0 }
            }
        }
        return bestTonic to bestMajor
    }

    private fun pearson(a: DoubleArray, b: DoubleArray): Double {
        val n = a.size
        var ma = 0.0; var mb = 0.0
        for (i in 0 until n) { ma += a[i]; mb += b[i] }
        ma /= n; mb /= n
        var num = 0.0; var da = 0.0; var db = 0.0
        for (i in 0 until n) { val xa = a[i] - ma; val xb = b[i] - mb; num += xa * xb; da += xa * xa; db += xb * xb }
        val den = kotlin.math.sqrt(da * db)
        return if (den > 0) num / den else 0.0
    }

    private fun camelotCode(v: FloatArray): Int {
        val (tonic, major) = estimateKey(v)
        return (if (major) MAJOR_CAM[tonic] else MINOR_CAM[tonic]) * 10 + (if (major) 1 else 0)
    }

    private fun harmonicScore(a: Int, b: Int): Double {
        val numA = a / 10; val letA = a % 10
        val numB = b / 10; val letB = b % 10
        val diff = kotlin.math.abs(numA - numB)
        val adjacent = diff == 1 || diff == 11   // wheel wraps 12<->1
        return when {
            numA == numB && letA == letB -> 1.0
            numA == numB -> 0.85
            letA == letB && adjacent -> 0.75
            else -> 0.25
        }
    }

    suspend fun buildAutoDj(seed: Song, count: Int = 40): List<Song> = withContext(Dispatchers.Default) {
        if (store.snapshot().keys.none { it != seed.id }) return@withContext emptyList()
        val pool = decodable()
        val byId = (listOf(seed) + pool).associateBy { it.id }
        var seedVec = store.get(seed.id)
        if (seedVec == null) {
            seedVec = analyzer.known(account(), seed) { }.sonic.toFloatArray()
        }
        // the set starts with the seed, also when it is not in the library
        val vectors = store.snapshot().filterKeys { it in byId } + (seed.id to seedVec)
        if (vectors.size < 2) return@withContext emptyList()

        val dims = SonicFeatures.DIMS
        val mean = DoubleArray(dims); val std = DoubleArray(dims)
        for (v in vectors.values) for (d in 0 until dims) mean[d] += v[d]
        for (d in 0 until dims) mean[d] /= vectors.size
        for (v in vectors.values) for (d in 0 until dims) { val x = v[d] - mean[d]; std[d] += x * x }
        for (d in 0 until dims) std[d] = kotlin.math.sqrt(std[d] / vectors.size).coerceAtLeast(1e-6)

        val zmap = HashMap<String, DoubleArray>(vectors.size)
        val bpmMap = HashMap<String, Int>(vectors.size)
        val camMap = HashMap<String, Int>(vectors.size)
        for ((id, v) in vectors) {
            zmap[id] = DoubleArray(dims) { (v[it] - mean[it]) / std[it] }
            bpmMap[id] = DjSonic.bpm(v)
            camMap[id] = camelotCode(v)
        }

        val chosen = ArrayList<String>(count)
        val used = HashSet<String>()
        chosen.add(seed.id); used.add(seed.id)
        var curId = seed.id
        while (chosen.size < count && used.size < vectors.size) {
            val cz = zmap[curId] ?: break
            val cbpm = bpmMap[curId] ?: 120
            val ccam = camMap[curId] ?: 0
            var bestId: String? = null; var bestScore = -1e9
            for ((id, z) in zmap) {
                if (id in used) continue
                val sim = (cosine(cz, z) + 1.0) / 2.0
                val harm = harmonicScore(ccam, camMap[id] ?: 0)
                val tempo = 1.0 - (kotlin.math.abs(cbpm - (bpmMap[id] ?: cbpm)) / 16.0).coerceIn(0.0, 1.0)
                val score = 0.45 * sim + 0.35 * harm + 0.20 * tempo
                if (score > bestScore) { bestScore = score; bestId = id }
            }
            val nb = bestId ?: break
            chosen.add(nb); used.add(nb); curId = nb
        }
        chosen.mapNotNull { byId[it] }
    }

    private fun cosine(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        val den = sqrt(na) * sqrt(nb)
        return if (den > 0) dot / den else 0.0
    }

    private companion object {
        const val WALK_NANOS = 15 * 60 * 1_000_000_000L
        val MAJOR_PROFILE = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
        val MINOR_PROFILE = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)
        val MAJOR_CAM = intArrayOf(8, 3, 10, 5, 12, 7, 2, 9, 4, 11, 6, 1)
        val MINOR_CAM = intArrayOf(5, 12, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10)
        val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    }
}
