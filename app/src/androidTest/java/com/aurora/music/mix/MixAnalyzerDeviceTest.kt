package com.aurora.music.mix

import android.content.ContextWrapper
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.data.CueClip
import com.aurora.music.data.SonicEngine
import com.aurora.music.data.SonicFeatures
import com.aurora.music.data.SonicStore
import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Songs measured on the phone, some of them by an earlier version. */
class MixAnalyzerDeviceTest {
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root by lazy { File(target.cacheDir, "analysis-${System.nanoTime()}").apply { mkdirs() } }
    private val context by lazy {
        object : ContextWrapper(target) {
            override fun getFilesDir() = root
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        }
    }

    @After fun clean() { root.deleteRecursively() }

    /** A tone struck with every beat, or at random where the tempo is 0. */
    private fun song(id: String, bpm: Double, seconds: Int = 24): Song {
        val rate = 22_050
        val random = Random(7)
        var struck = 0.0
        var next = 0.0
        val file = File(root, "$id.wav")
        file.outputStream().buffered().use { out ->
            fun le(value: Int, bytes: Int) = repeat(bytes) { out.write(value ushr (8 * it) and 255) }
            out.write("RIFF".toByteArray()); le(rate * seconds * 2 + 36, 4); out.write("WAVEfmt ".toByteArray()); le(16, 4)
            le(1, 2); le(1, 2); le(rate, 4); le(rate * 2, 4); le(2, 2); le(16, 2); out.write("data".toByteArray()); le(rate * seconds * 2, 4)
            for (i in 0 until rate * seconds) {
                if (i >= next * rate) { struck = next; next += if (bpm > 0) 60 / bpm else .2 + random.nextDouble() }
                val since = i.toDouble() / rate - struck
                le((sin(2 * PI * 330 * since) * (0.1 + 0.8 * exp(-since * 20)) * 20_000).toInt(), 2)
            }
        }
        return Song(id, "Song $id", "Aurora QA", "", "", seconds, streamUrl = file.toURI().toString())
    }

    /** The files 4.1.0 left behind for a song: what it measured, still without a last beat, and the entry in the index. */
    private fun measuredBy410(song: Song, bpm: Int): File {
        fun file(folder: String, name: String) = File(File(root, folder).apply { mkdirs() },
            MessageDigest.getInstance("SHA-256").digest(name.toByteArray()).joinToString("") { "%02x".format(it) } + ".json")
        val sonic = (0 until SonicFeatures.DIMS).joinToString(",", "[", "]") { "0.${it + 10}" }
        file("sonic-index-v4/" + file("sonic-index-v4", "acct").nameWithoutExtension, song.id).writeText("""{"id":"${song.id}","vector":$sonic}""")
        return file("sonic-analysis-v3", "acct|${song.id}|${song.durationSec}").apply {
            writeText("""{"peaks":[0.38,0.41],"seconds":24,"bpm":$bpm,"confidence":0.62,"rms":-14.2,"sonic":$sonic,"beatOffset":0.02,"audibleStart":0,"audibleEnd":24}""")
        }
    }

    private val read = mutableListOf<String>()
    private val walks = AtomicInteger()
    private fun start(songs: List<Song>): Pair<MixAnalyzer, SonicEngine> {
        val store = SonicStore(context).apply { selectAccount("acct") }
        val analyzer = MixAnalyzer(context, { song, _ -> read += song.id; song.streamUrl }) { account, id, vector -> store.put(id, vector, account) }
        return analyzer to SonicEngine(store, { walks.incrementAndGet(); songs }, { "acct" }, analyzer)
    }

    private fun scan(engine: SonicEngine): List<String> {
        read.clear()
        walks.set(0)
        engine.scan()
        val until = SystemClock.elapsedRealtime() + 60_000
        while (walks.get() == 0 || engine.progress.value.running) {
            assertTrue("the scan does not end", SystemClock.elapsedRealtime() < until)
            SystemClock.sleep(20)
        }
        return read.toList()
    }

    private fun known(analyzer: MixAnalyzer, songs: List<Song>) = runBlocking { songs.associate { it.id to analyzer.known("acct", it) {} } }

    @Test fun whatAnEarlierVersionMeasuredServesUntilTheSongIsMeasuredAgain() {
        val songs = listOf(song("a", 120.0), song("b", 124.0))
        val album = song("album", 120.0, 30)
        val track = album.copy(id = "track", durationSec = 24, streamUrl = CueClip(album.streamUrl, 5_000, 29_000).url)
        // a beat was always a whole number of 20 ms long, and a track of a cue sheet was measured as its whole album
        val old = listOf(measuredBy410(songs[0], 120), measuredBy410(songs[1], 125), measuredBy410(track, 60))

        val (analyzer, engine) = start(songs + track)
        val before = AutoMixPlanner.plan("Mix", songs, known(analyzer, songs)).clips[1]
        assertTrue(before.transitionNote, before.transitionNote.contains("tempo matched"))
        assertEquals(120f / 125f, before.speed, .001f)
        assertEquals("a mix does not wait for them to be measured again", emptyList<String>(), read)
        assertNull("the album does not pass for its track", runBlocking { analyzer.cached("acct", track) })
        assertEquals(listOf("a", "b", "track"), scan(engine))
        assertEquals(0, engine.progress.value.failed)
        assertTrue("the old files are left behind", old.none { it.exists() })
        val measured = known(analyzer, songs + track)
        assertEquals(124f, measured.getValue("b").bpm, .1f)
        assertEquals(24f, measured.getValue("track").seconds, .1f)
        assertEquals(120f / 124f, AutoMixPlanner.plan("Mix", songs, measured).clips[1].speed, .001f)
        assertEquals("the next start has nothing left to do", emptyList<String>(), scan(start(songs + track).second))
    }

    @Test fun aSongWithoutABeatHasAKeyButNoTempo() = runBlocking {
        val songs = listOf(song("free", 0.0), song("pulse", 124.0))
        val (_, engine) = start(songs)
        scan(engine)
        assertEquals(listOf(0, 124), songs.map { engine.keyInfo(it)!!.bpm })
        assertTrue(engine.keyInfo(songs[0])!!.name.isNotEmpty())
    }

    @Test fun aSongOutOfReachKeepsWhatIsKnownOfIt() = runBlocking {
        val song = Song("a", "Song a", "Aurora QA", "", "", 24, streamUrl = File(root, "unplugged.wav").toURI().toString())
        val old = measuredBy410(song, 120)
        val (analyzer, engine) = start(listOf(song))
        assertEquals(120f, analyzer.known("acct", song) {}.bpm, 0f)
        assertNotNull("whoever has it measured again hears why it failed", runCatching { analyzer.analyze("acct", song) {} }.exceptionOrNull()?.message)
        scan(engine)
        assertEquals("the scan knows better", 1, engine.progress.value.failed)
        assertNotNull(analyzer.cached("acct", song))
        assertEquals(old.length(), analyzer.bytes())
        analyzer.clear()
        assertEquals(0L, analyzer.bytes())
        assertNull(analyzer.cached("acct", song))
    }
}
