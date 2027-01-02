package com.aurora.music.playback.loudness

import com.aurora.music.data.ReplayGainStore
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

class LoudnessScannerTest {
    @get:Rule val folder = TemporaryFolder()
    private val levels = mutableMapOf("/a/1.flac" to -20.0, "/a/2.flac" to -26.0, "/b/1.flac" to -14.0)
    private val tags = mutableMapOf<String, GainTags>()
    private val stamps = mutableMapOf<String, Long>()
    private val broken = mutableSetOf<String>()
    private val decoded = mutableListOf<String>()
    private var changes = 0
    private fun song(path: String) = Song(path, path, "", "", "", 5, albumId = path.substringBeforeLast('/'), path = path)

    private val files = object : LoudnessScanner.Files {
        override suspend fun songs() = levels.keys.map(::song)
        override fun stamp(song: Song) = stamps[song.path] ?: 1
        override fun tags(song: Song) = tags[song.path]
        override fun decode(song: Song, active: () -> Boolean, into: LoudnessScanner.Sink): Boolean {
            decoded += song.path
            into.format(48_000, 2)
            val gain = 10.0.pow(levels.getValue(song.path) / 20)
            into.add(DoubleArray(480_000) { gain * sin(2 * PI * 1000 * (it / 2) / 48_000) }, 240_000)
            return song.path !in broken
        }
        override suspend fun changed() { changes++ }
    }
    private fun scan(store: ReplayGainStore, measure: Boolean = true): LoudnessScanner = runBlocking {
        LoudnessScanner(CoroutineScope(coroutineContext), Dispatchers.Default, store, files).also { (if (measure) it.scan() else it.readTags())!!.join() }
    }

    @Test fun songsAndAlbumsAreMeasuredOnceAndKept() {
        val scanner = scan(ReplayGainStore(folder.root))
        val store = ReplayGainStore(folder.root)
        val first = store.gainsFor("/a/1.flac")!!; val second = store.gainsFor("/a/2.flac")!!
        assertEquals(2f, first.track!!, .1f); assertEquals(8f, second.track!!, .1f)
        assertEquals(first.album!!, second.album!!, 0f); assertEquals(4f, first.album!!, .2f)
        assertEquals(.1f, first.trackPeak!!, .002f); assertEquals(.1f, second.albumPeak!!, .002f)
        assertEquals(LoudnessScanner.Progress(false, 3, 3), scanner.progress.value)
        assertEquals(1, changes)
        decoded.clear(); scan(store)
        assertEquals(emptyList<String>(), decoded); assertEquals(1, changes)
    }

    @Test fun tagsCountMoreThanAMeasurement() {
        tags["/b/1.flac"] = GainTags(-9f, trackPeak = .9f)
        val store = ReplayGainStore(folder.root)
        scan(store, measure = false)
        assertEquals(GainTags(-9f, -9f, .9f, null), store.gainsFor("/b/1.flac"))
        assertNull(store.gainsFor("/a/1.flac")); assertEquals(emptyList<String>(), decoded)
        scan(store)
        assertEquals(listOf("/a/1.flac", "/a/2.flac"), decoded)
        assertEquals(-9f, store.gainsFor("/b/1.flac")!!.track)
    }

    @Test fun aChangedFileAndANewSongAreMeasuredWithTheirAlbum() {
        val store = ReplayGainStore(folder.root); scan(store); decoded.clear()
        levels["/a/1.flac"] = -30.0; stamps["/a/1.flac"] = 2
        scan(store)
        assertEquals(listOf("/a/1.flac", "/a/2.flac"), decoded)
        assertEquals(12f, store.gainsFor("/a/1.flac")!!.track!!, .1f)
    }

    @Test fun aRetaggedFileKeepsItsLevelAndADriveThatIsAwayLosesNothing() {
        val store = ReplayGainStore(folder.root); scan(store); decoded.clear()
        stamps["/a/1.flac"] = 2; stamps["/b/1.flac"] = 0
        scan(store, measure = false)
        assertEquals(2f, store.gainsFor("/a/1.flac")!!.track!!, .1f)
        assertEquals(-4f, store.gainsFor("/b/1.flac")!!.track!!, .1f)
        scan(store)
        assertEquals(listOf("/a/1.flac", "/a/2.flac"), decoded)
        stamps.clear(); decoded.clear(); tags["/b/1.flac"] = GainTags(-9f); stamps["/b/1.flac"] = 3
        scan(store, measure = false)
        assertEquals(-9f, store.gainsFor("/b/1.flac")!!.track)
    }

    @Test fun aSongThatCantBeReadIsNotTriedAgainUntilItChanges() {
        broken += "/b/1.flac"
        val store = ReplayGainStore(folder.root)
        assertEquals(1, scan(store).progress.value.failed)
        assertNull(store.gainsFor("/b/1.flac"))
        decoded.clear(); scan(store); assertEquals(emptyList<String>(), decoded)
        broken.clear(); stamps["/b/1.flac"] = 5
        scan(store); assertEquals(-4f, store.gainsFor("/b/1.flac")!!.track!!, .1f)
    }

    @Test fun gainsOfAnOlderVersionStayUntilTheyAreMeasuredAgain() {
        java.io.File(folder.root, "rg_gains.json").writeText("""{"/b/1.flac":{"track":-5.0,"album":-6.0}}""")
        val store = ReplayGainStore(folder.root)
        scan(store, measure = false)
        assertEquals(GainTags(-5f, -6f), store.gainsFor("/b/1.flac"))
        scan(store)
        assertNotNull("now with a peak", store.gainsFor("/b/1.flac")!!.trackPeak)
    }
}
