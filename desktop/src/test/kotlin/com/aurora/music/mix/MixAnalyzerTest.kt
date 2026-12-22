package com.aurora.music.mix

import com.aurora.music.data.SonicEngine
import com.aurora.music.data.SonicFeatures
import com.aurora.music.data.SonicStore
import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.desktop.audio.eventually
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

class MixAnalyzerTest {
    @get:Rule val temp = TemporaryFolder()

    private fun song(id: String, file: File) = Song(id, "Song $id", "Artist", "Album", "", 40, streamUrl = desktopFileUri(file.path))

    // forty seconds of a chord pulsing at its own tempo, or at random where that is 0, so each track has a key, a beat and a sound of its own
    private fun track(name: String, bpm: Double, chord: List<Double>): File {
        val rate = 22050
        val random = java.util.Random(name.hashCode().toLong())
        var struck = 0.0
        var next = 0.0
        return temp.newFile("$name.wav").apply {
            writeBytes(wavBytes(rate, 1, 16, rate * 40) { frame, _ ->
                val t = frame.toDouble() / rate
                if (frame >= next) { struck = next; next += rate * if (bpm > 0) 60 / bpm else 0.2 + random.nextDouble() }
                val pulse = kotlin.math.exp(-(frame - struck) / (rate * 0.08))
                val tone = chord.sumOf { f -> kotlin.math.sin(2 * Math.PI * f * t) + 0.3 * kotlin.math.sin(4 * Math.PI * f * t) } / chord.size
                ((tone * (0.35 + 0.65 * pulse) + random.nextGaussian() * 0.01) * 12000).toInt()
            })
        }
    }

    @Test fun analyzesAndCachesRealAudio() = runBlocking {
        val store = SonicStore(temp.root)
        var resolved = 0
        val analyzer = MixAnalyzer(temp.root, { song -> resolved++; ResolvedStream(song.streamUrl) }) { account, id, vector -> store.put(id, vector, account) }
        store.selectAccount("acct")
        val flac = song("flac", track("pulse", 120.0, listOf(261.63, 329.63, 392.0)))
        val progress = mutableListOf<Float>()
        val result = analyzer.analyze("acct", flac) { progress += it }
        assertTrue(result.seconds > 1f)
        assertEquals(SonicFeatures.DIMS, result.sonic.size)
        assertTrue(result.peaks.isNotEmpty())
        assertTrue(result.audibleEnd > result.audibleStart)
        assertEquals(1f, progress.last())
        assertTrue(store.has("flac", "acct"))

        val again = analyzer.analyze("acct", flac) {}
        assertEquals(result.peaks, again.peaks)
        assertEquals(listOf(result.bpm, result.beatOffset, result.lastBeat), listOf(again.bpm, again.beatOffset, again.lastBeat))
        assertEquals(1, resolved)
        assertNotNull(analyzer.cached("acct", flac))

        val reopened = SonicStore(temp.root)
        reopened.selectAccount("acct")
        assertTrue(reopened.has("flac", "acct"))
        assertEquals(SonicFeatures.DIMS, reopened.get("flac", "acct")!!.size)
    }

    private fun measuredBy410(song: Song, bpm: Float) = measuredBy410(temp.root, "acct", song, bpm)

    @Test fun whatAnEarlierVersionMeasuredServesUntilTheSongIsMeasuredAgain() {
        val chord = listOf(261.63, 329.63, 392.0)
        val songs = listOf(song("a", track("a", 120.0, chord)), song("b", track("b", 124.0, chord)))
        // a beat was always a whole number of 20 ms long
        val old = listOf(measuredBy410(songs[0], 120f), measuredBy410(songs[1], 125f))
        val read = mutableListOf<String>()
        val walks = AtomicInteger()
        fun start(): Pair<MixAnalyzer, SonicEngine> {
            val store = SonicStore(temp.root).apply { selectAccount("acct") }
            val analyzer = MixAnalyzer(temp.root, { read += it.id; ResolvedStream(it.streamUrl) }) { account, id, vector -> store.put(id, vector, account) }
            return analyzer to SonicEngine(store, { walks.incrementAndGet(); songs }, { "acct" }, analyzer)
        }
        fun scan(engine: SonicEngine): List<String> {
            read.clear()
            walks.set(0)
            engine.scan()
            eventually(60_000) { walks.get() > 0 && !engine.progress.value.running }
            return read.toList()
        }
        fun known(analyzer: MixAnalyzer) = runBlocking { songs.associate { it.id to analyzer.known("acct", it) {} } }

        val (analyzer, engine) = start()
        val before = AutoMixPlanner.plan("Mix", songs, known(analyzer)).clips[1]
        assertTrue(before.transitionNote, before.transitionNote.contains("tempo matched"))
        assertEquals(120f / 125f, before.speed, 0.001f)
        assertEquals("a mix does not wait for them to be measured again", emptyList<String>(), read)
        assertEquals(listOf("a", "b"), scan(engine))
        assertTrue("the old files are left behind", old.none { it.exists() })
        assertEquals(124f, known(analyzer).getValue("b").bpm, 0.1f)
        assertEquals(120f / 124f, AutoMixPlanner.plan("Mix", songs, known(analyzer)).clips[1].speed, 0.001f)
        assertEquals("the next start has nothing left to do", emptyList<String>(), scan(start().second))
    }

    @Test fun aSongOutOfReachKeepsWhatIsKnownOfIt() = runBlocking {
        val song = song("a", File(temp.root, "unplugged.wav"))
        val old = measuredBy410(song, 120f)
        val analyzer = MixAnalyzer(temp.root, { error("offline") })
        assertEquals(120f, analyzer.known("acct", song) {}.bpm, 0f)
        assertNotNull("whoever has it measured again hears why it failed", runCatching { analyzer.analyze("acct", song) {} }.exceptionOrNull()?.message)
        val engine = SonicEngine(SonicStore(temp.root), { listOf(song) }, { "acct" }, analyzer)
        engine.scan()
        eventually(5_000) { engine.progress.value.failed == 1 }
        assertEquals(old.length(), analyzer.bytes())
        analyzer.clear()
        assertEquals(0L, analyzer.bytes())
        assertNull(analyzer.cached("acct", song))
    }

    @Test fun aSongWithoutABeatHasAKeyButNoTempo() = runBlocking {
        val store = SonicStore(temp.root).apply { selectAccount("acct") }
        val analyzer = MixAnalyzer(temp.root, { ResolvedStream(it.streamUrl) }) { account, id, vector -> store.put(id, vector, account) }
        val songs = listOf(song("free", track("free", 0.0, listOf(261.63, 329.63, 392.0))), song("pulse", track("pulse", 124.0, listOf(261.63, 329.63, 392.0))))
        songs.forEach { analyzer.analyze("acct", it) {} }
        val engine = SonicEngine(store, { songs }, { "acct" }, analyzer)
        assertEquals(listOf("C" to 0, "C" to 124), songs.map { song -> engine.keyInfo(song)!!.let { it.name to it.bpm } })
    }

    @Test fun radioAndKeysComeFromAnalyzedTracks() = runBlocking {
        val store = SonicStore(temp.root)
        store.selectAccount("acct")
        val analyzer = MixAnalyzer(temp.root, { ResolvedStream(it.streamUrl) }) { account, id, vector -> store.put(id, vector, account) }
        val library = listOf(song("a", track("a", 120.0, listOf(261.63, 329.63, 392.0))), song("b", track("b", 124.0, listOf(261.63, 329.63, 392.0))),
            song("c", track("c", 90.0, listOf(233.08, 277.18, 349.23))))
        library.forEach { analyzer.analyze("acct", it) {} }
        val engine = SonicEngine(store, { library }, { "acct" }, analyzer)
        assertNotNull(engine.keyInfo(library.first()))
        val radio = engine.buildRadio(library.first())
        assertEquals("a", radio.first().id)
        assertTrue(radio.size >= 2)
    }
}

/** The files 4.1.0 left behind for a song: what it measured, still without a last beat, and the entry in the index. */
internal fun measuredBy410(root: File, account: String, song: Song, bpm: Float): File {
    fun file(folder: String, name: String) = File(root, folder).apply { mkdirs() }
        .resolve(MessageDigest.getInstance("SHA-256").digest(name.toByteArray()).joinToString("") { "%02x".format(it) } + ".json")
    val sonic = (0 until SonicFeatures.DIMS).joinToString(",", "[", "]") { "0.${it + 10}" }
    file("sonic-index-v4/" + file("sonic-index-v4", account).nameWithoutExtension, song.id).writeText("""{"id":"${song.id}","vector":$sonic}""")
    return file("sonic-analysis-v3", "$account|${song.id}|${song.durationSec}").apply {
        writeText("""{"peaks":[0.38,0.41],"seconds":40.0,"bpm":$bpm,"confidence":0.62,"rms":-14.2,"sonic":$sonic,"beatOffset":0.02,"audibleStart":0.0,"audibleEnd":40.0}""")
    }
}
