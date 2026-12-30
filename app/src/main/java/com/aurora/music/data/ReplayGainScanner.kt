package com.aurora.music.data

import android.content.Context
import android.net.Uri
import android.os.Process
import com.aurora.music.model.Song
import com.aurora.music.playback.loudness.GainTagReader
import com.aurora.music.playback.loudness.GainTags
import com.aurora.music.playback.loudness.LoudnessScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.Executors

/** Levels of the songs on this phone, whose media store leaves out replaygain tags. */
fun androidLoudnessScanner(context: Context, scope: CoroutineScope, library: LocalLibrary, store: ReplayGainStore): LoudnessScanner {
    val worker = Executors.newSingleThreadExecutor { task ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "aurora-loudness")
    }.asCoroutineDispatcher()
    // songs of a chosen folder can often be read only through its grant
    fun source(song: Song) = if (File(song.path).canRead()) song.path else CueClip.source(song.streamUrl)
    fun <T> open(song: Song, use: (FileInputStream) -> T): T? = try {
        val source = source(song)
        if (!source.startsWith("content://")) FileInputStream(source).use(use)
        else context.contentResolver.openFileDescriptor(Uri.parse(source), "r")?.use { file -> FileInputStream(file.fileDescriptor).use(use) }
    } catch (_: Exception) { null }
    return LoudnessScanner(scope, worker, store, object : LoudnessScanner.Files {
        override suspend fun songs(): List<Song> { library.ensureComplete(); return library.songs }
        override fun stamp(song: Song): Long = File(song.path).let { it.lastModified() xor (it.length() shl 1) }.takeIf { it != 0L }
            ?: open(song) { it.channel.size() } ?: 0
        override fun tags(song: Song): GainTags? = open(song) { GainTagReader.read(it.channel) }
        override fun decode(song: Song, active: () -> Boolean, into: LoudnessScanner.Sink): Boolean {
            var channels = 2
            var samples = DoubleArray(0)
            return AudioDecoder.decode(source(song), { rate, count -> channels = count; into.format(rate, count) }, { pcm, length ->
                if (samples.size < length) samples = DoubleArray(length)
                for (i in 0 until length) samples[i] = pcm[i] / 32768.0
                into.add(samples, length / channels)
            }, isCancelled = { !active() }, context = context)
        }
        override suspend fun changed() { library.ensureComplete() }
    })
}
