package com.aurora.music.playback.loudness

import com.aurora.music.data.ReplayGainStore
import com.aurora.music.data.RgEntry
import com.aurora.music.model.Song
import com.aurora.music.playback.engine.FoldLimiter
import com.aurora.music.playback.engine.StereoDownmix
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Finds the level of every song of a library: what its tags say, and what they leave out is measured. */
class LoudnessScanner(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val store: ReplayGainStore,
    private val files: Files,
) {
    data class Progress(val running: Boolean = false, val done: Int = 0, val total: Int = 0, val current: String = "", val failed: Int = 0)

    interface Files {
        suspend fun songs(): List<Song>
        /** changes whenever the file does, 0 when that can't be told. */
        fun stamp(song: Song): Long
        fun tags(song: Song): GainTags?
        /** Hands the whole song to [into], false when it broke off. */
        fun decode(song: Song, active: () -> Boolean, into: Sink): Boolean
        /** The new levels are saved. */
        suspend fun changed()
    }
    interface Sink {
        /** More than two channels are measured as the stereo they are folded into. [rise] is that of a fold that was made already. */
        fun format(sampleRate: Int, channels: Int, rise: Double = 1.0)
        fun add(samples: DoubleArray, frames: Int)
    }

    private val _progress = MutableStateFlow(Progress())
    val progress: StateFlow<Progress> = _progress.asStateFlow()
    @Volatile private var job: Job? = null

    fun cancel() { job?.cancel() }

    /** Only looks at tags, which takes a moment per song. */
    @Synchronized fun readTags(): Job? = start(measure = false)
    @Synchronized fun scan(): Job? = start(measure = true)

    private fun start(measure: Boolean): Job? {
        val before = job
        if (before?.isActive == true) {
            // a look at the tags gives way to somebody who asks for everything
            if (!measure || _progress.value.running) return null
            before.cancel()
        }
        return scope.launch {
            before?.join()
            run(measure)
        }.also { job = it }
    }

    private suspend fun run(measure: Boolean) {
        // it can take minutes until all songs of a big folder are known
        if (measure) _progress.value = Progress(running = true)
        val changed = HashMap<String, RgEntry>()
        var saved = false
        suspend fun save(least: Int) {
            if (changed.size < least) return
            withContext(NonCancellable + worker) { store.putAll(changed) }
            changed.clear(); saved = true
        }
        try {
            val songs = files.songs().filter { it.path.isNotBlank() }
            var done = 0; var failed = 0
            if (measure) _progress.value = Progress(true, 0, songs.size)
            val albums = songs.groupBy { it.albumId.ifBlank { "album:" + it.album } }.values
            // album by album, so only one album's blocks stay in memory. songs without one may count thousands
            for (album in albums.flatMap { it.byFile().chunked(MAX_ALBUM_TRACKS) }) {
                currentCoroutineContext().ensureActive()
                val stamps = withContext(worker) { album.associate { it.first().path to files.stamp(it.first()) } }
                // a file on a drive that isn't there keeps what is known about it
                val here = album.filter { stamps[it.first().path] != 0L }
                val firsts = here.map { it.first() }
                done += album.sumOf { it.size } - here.sumOf { it.size }
                val old = firsts.associate { it.path to store.get(it.path)?.takeIf { entry -> entry.stamp == 0L || stamps[it.path] == entry.stamp } }
                val entries = HashMap<String, RgEntry>()
                for (song in firsts) {
                    val known = old[song.path]
                    if (known != null && (known.tagged || known.looked)) { entries[song.path] = known; continue }
                    val tags = withContext(worker) { files.tags(song) }
                    val stamp = stamps[song.path] ?: 0
                    entries[song.path] = if (tags != null) RgEntry(tags.track ?: tags.album ?: 0f, tags.album ?: tags.track ?: 0f,
                        tags.trackPeak ?: 0f, tags.albumPeak ?: 0f, tagged = true, looked = true, stamp = stamp)
                    // a changed file keeps its measured level until it is measured again
                    else (known ?: store.get(song.path)?.takeIf { !it.tagged }?.copy(measured = false, failed = false) ?: RgEntry()).copy(looked = true, stamp = stamp)
                }
                if (measure) {
                    val missing = firsts.filter { song -> entries.getValue(song.path).let { !it.tagged && !it.failed && !it.measured } }
                    // one new song changes the level of its whole album
                    val again = if (missing.isEmpty()) emptyList() else firsts.filter { !entries.getValue(it.path).tagged && !entries.getValue(it.path).failed }
                    val blocks = ArrayList<DoubleArray>()
                    var albumPeak = 0.0
                    val rises = HashMap<String, Double>()
                    val measured = HashMap<String, RgEntry>()
                    for ((index, song) in firsts.withIndex()) {
                        if (song in again) {
                            _progress.value = Progress(true, done, songs.size, song.title, failed)
                            val meter = withContext(worker) { measure(song) { isActive } }
                            currentCoroutineContext().ensureActive()
                            val before = entries.getValue(song.path)
                            if (meter == null) { failed++; entries[song.path] = before.copy(failed = true) } else {
                                blocks += meter.blockEnergies; albumPeak = maxOf(albumPeak, meter.played); rises[song.path] = meter.rise
                                measured[song.path] = before.copy(track = gain(meter.integrated), trackPeak = (meter.played / meter.rise).toFloat(), measured = true)
                            }
                        }
                        done += here[index].size
                        _progress.value = Progress(true, done, songs.size, song.title, failed)
                    }
                    val albumGain = gain(LoudnessMeter.integrated(blocks))
                    // a silent track takes the level of its album
                    for ((path, entry) in measured) entries[path] = entry.copy(track = if (entry.track == 0f) albumGain else entry.track,
                        album = albumGain, albumPeak = (albumPeak / rises.getValue(path)).toFloat())
                }
                for ((path, entry) in entries) if (entry != store.get(path)) changed[path] = entry
                save(if (measure) FLUSH_MEASURED else FLUSH_TAGS)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.w(TAG, "The levels could not be scanned", e)
        } finally {
            // what was found stays when it is stopped half way
            save(1)
            if (measure) _progress.value = _progress.value.copy(running = false, current = "")
            if (saved) withContext(NonCancellable) {
                try { files.changed() } catch (e: Exception) { AppLog.w(TAG, "The library could not take the new levels", e) }
            }
        }
    }

    private fun measure(song: Song, active: () -> Boolean): Heard? {
        var heard: Heard? = null
        val whole = try {
            files.decode(song, active, object : Sink {
                override fun format(sampleRate: Int, channels: Int, rise: Double) { if (heard == null) heard = Heard(sampleRate, channels, rise) }
                override fun add(samples: DoubleArray, frames: Int) { heard?.add(samples, frames) }
            })
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            AppLog.w(TAG, "A song could not be measured", e)
            false
        }
        return heard.takeIf { whole }?.apply { end() }
    }

    // the sound as it is played, which is stereo for more than two channels
    private class Heard(rate: Int, channels: Int, rise: Double) {
        private val fold = if (channels > 2) StereoDownmix(channels) else null
        // peaks are kept as of one channel, which the fold lifts again when it is played
        val rise = fold?.rise ?: rise
        private val limiter = if (fold != null) FoldLimiter(rate) else null
        private val meter = LoudnessMeter(rate, if (fold != null) 2 else channels)
        private var stereo = DoubleArray(0)

        val blockEnergies get() = meter.blockEnergies
        val integrated get() = meter.integrated
        val played get() = meter.truePeak

        fun add(samples: DoubleArray, frames: Int) {
            if (fold == null || limiter == null) return meter.add(samples, frames)
            if (stereo.size < frames * 2) stereo = DoubleArray(frames * 2)
            fold.process(samples, 0, frames, stereo)
            limiter.process(stereo, frames)
            measure(frames)
        }

        fun end() {
            if (limiter?.holding != true) return
            if (stereo.size < limiter.delayFrames * 2) stereo = DoubleArray(limiter.delayFrames * 2)
            limiter.end(stereo)
            measure(limiter.delayFrames)
        }

        private fun measure(frames: Int) {
            val from = checkNotNull(limiter).offset
            meter.add(stereo, frames - from, from)
        }
    }

    private fun gain(loudness: Double?): Float = loudness?.let { (LoudnessMeter.REFERENCE_LUFS - it).toFloat() } ?: 0f

    private companion object {
        const val TAG = "Loudness"
        const val MAX_ALBUM_TRACKS = 200
        const val FLUSH_MEASURED = 50
        const val FLUSH_TAGS = 2000
    }
}

// the tracks of a cue sheet share one file and its level, so it is measured once
internal fun List<Song>.byFile(): List<List<Song>> = groupBy { it.path }.values.toList()
