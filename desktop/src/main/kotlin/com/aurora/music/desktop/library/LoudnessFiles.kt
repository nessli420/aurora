package com.aurora.music.desktop.library

import com.aurora.music.desktop.audio.decode.FfmpegDecoder
import com.aurora.music.desktop.audio.decode.openSong
import com.aurora.music.desktop.audio.gainTags
import com.aurora.music.model.Song
import com.aurora.music.playback.loudness.GainTags
import com.aurora.music.playback.loudness.LoudnessScanner
import java.io.File

/** The songs of the music folders for the loudness scan, which measures what is heard: the stereo mix. */
internal class LoudnessFiles(private val library: FolderLibrary) : LoudnessScanner.Files {
    override suspend fun songs(): List<Song> { library.ensureLoaded(); return library.songs }
    override fun stamp(song: Song): Long = File(song.path).let { it.lastModified() xor (it.length() shl 1) }
    override fun tags(song: Song): GainTags? = runCatching { FfmpegDecoder.probe(File(song.path)).tags.gainTags }.getOrNull()?.takeIf { it.known }
    override fun decode(song: Song, active: () -> Boolean, into: LoudnessScanner.Sink): Boolean = openSong(song.path).use { decoder ->
        val samples = DoubleArray(FRAMES * 2)
        into.format(decoder.info.sampleRate, 2, decoder.info.downmix?.rise ?: 1.0)
        while (active()) {
            val frames = decoder.read(samples, FRAMES)
            if (frames < 0) return true
            into.add(samples, frames)
        }
        false
    }
    override suspend fun changed() = library.takeLevels()

    private companion object { const val FRAMES = 8192 }
}
