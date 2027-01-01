package com.aurora.music.desktop.library

import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.model.Song
import com.aurora.music.playback.engine.StereoDownmix
import com.aurora.music.playback.loudness.LoudnessScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LoudnessFilesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun theScanHearsTheStereoAndKnowsWhatTheFoldCanAdd() {
        val scope = CoroutineScope(Job())
        FolderLibrary(temp.newFolder(), folders = { emptyList() }, fileUri = { it }, scope = scope).use { library ->
            for ((channels, rise) in listOf(1 to 1.0, 2 to 1.0, 6 to StereoDownmix(6).rise, 8 to StereoDownmix(8).rise)) {
                val file = temp.newFile().apply { writeBytes(wavBytes(48_000, channels, 16, 20_000) { _, channel -> if (channel == 0) 8_192 else 0 }) }
                val formats = mutableListOf<Triple<Int, Int, Double>>()
                var total = 0
                assertTrue(LoudnessFiles(library).decode(Song(file.path, "", "", "", "", 0, path = file.path), { true }, object : LoudnessScanner.Sink {
                    override fun format(sampleRate: Int, channels: Int, rise: Double) { formats += Triple(sampleRate, channels, rise) }
                    override fun add(samples: DoubleArray, frames: Int) { total += frames }
                }))
                assertEquals(listOf(Triple(48_000, 2, rise)), formats)
                assertEquals(20_000, total)
            }
        }
        scope.cancel()
    }
}
