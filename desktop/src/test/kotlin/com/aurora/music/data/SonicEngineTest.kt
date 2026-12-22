package com.aurora.music.data

import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.mix.MixAnalyzer
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SonicEngineTest {
    @get:Rule val temp = TemporaryFolder()

    private fun song(id: String) = Song(id, "Song $id", "Artist", "Album", "", 40, streamUrl = "https://example.invalid/$id")
    private fun analyzer() = MixAnalyzer(temp.root, { error("radio must not decode here") })

    @Test fun radioWithoutOtherVectorsSkipsTheWalkAndTheDecode() = runBlocking {
        val store = SonicStore(temp.root).apply { selectAccount("acct") }
        var walks = 0
        val engine = SonicEngine(store, { walks++; listOf(song("a"), song("b")) }, { "acct" }, analyzer())
        assertTrue(engine.buildRadio(song("a")).isEmpty())
        assertTrue(engine.buildAutoDj(song("a")).isEmpty())
        assertEquals(0, walks)
    }

    @Test fun radioSharesOneWalkUntilTheLibraryChanges() = runBlocking {
        val store = SonicStore(temp.root).apply { selectAccount("acct") }
        val library = listOf("a", "b", "c").map(::song)
        val random = java.util.Random(7)
        library.forEach { s -> store.put(s.id, FloatArray(SonicFeatures.DIMS) { random.nextFloat() }, "acct") }
        var walks = 0
        var generation = 0
        val engine = SonicEngine(store, { walks++; library }, { "acct" }, analyzer(), libraryKey = { generation })
        assertEquals("a", engine.buildRadio(library[0]).first().id)
        assertEquals("b", engine.buildAutoDj(library[1]).first().id)
        assertEquals(1, walks)
        generation++
        assertEquals(3, engine.buildRadio(library[0]).size)
        assertEquals(2, walks)
    }

    @Test fun radioFromAGivenPoolSkipsTheWalk() = runBlocking {
        val store = SonicStore(temp.root).apply { selectAccount("acct") }
        val library = listOf("a", "b", "c").map(::song)
        val random = java.util.Random(7)
        library.forEach { s -> store.put(s.id, FloatArray(SonicFeatures.DIMS) { random.nextFloat() }, "acct") }
        var walks = 0
        val engine = SonicEngine(store, { walks++; library }, { "acct" }, analyzer())
        assertEquals(listOf("a", "b"), engine.buildRadio(library[0], 40, library.take(2) + song("b")).map { it.id })
        assertEquals(0, walks)
    }

    @Test fun theTempoShownForASongIsRounded() = runBlocking {
        val store = SonicStore(temp.root).apply { selectAccount("acct") }
        store.put("a", FloatArray(SonicFeatures.DIMS) { 0.5f }.also { it[SonicFeatures.DIMS - 1] = (119.998f - 60) / 120 }, "acct")
        assertEquals(120, SonicEngine(store, { emptyList() }, { "acct" }, analyzer()).keyInfo(song("a"))!!.bpm)
    }

    private fun stored(songs: List<Song>) = SonicStore(temp.root).apply {
        selectAccount("acct")
        val random = java.util.Random(7)
        songs.forEach { s -> put(s.id, FloatArray(SonicFeatures.DIMS) { random.nextFloat() }, "acct") }
    }

    private fun finished(engine: SonicEngine, scan: () -> Unit) = runBlocking {
        scan()
        withTimeout(120_000) { engine.progress.first { !it.running && it.done == it.total && it.current != "" } }
    }

    @Test fun chaptersOfABookAreNeitherAnalysedNorPlayedBetweenSongs() = runBlocking {
        val songs = listOf("a", "b", "c").map(::song)
        val chapter = song("chapter").copy(spokenPart = SpokenPart("book", durationMs = 60_000))
        val engine = SonicEngine(stored(songs + chapter), { songs + chapter }, { "acct" }, analyzer())
        assertEquals(setOf("a", "b", "c"), engine.buildRadio(songs[0]).map { it.id }.toSet())
        assertEquals(setOf("a", "b", "c"), engine.buildAutoDj(songs[0]).map { it.id }.toSet())
        assertEquals(setOf("a", "b", "c"), engine.buildRadio(songs[0], 40, songs + chapter).map { it.id }.toSet())

        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val scanning = SonicEngine(SonicStore(temp.newFolder()), { songs + chapter }, { "acct" }, MixAnalyzer(temp.root, { asked += it.id; error("offline") }))
        finished(scanning) { scanning.scan() }
        assertEquals(listOf("a", "b", "c"), asked.toList())
    }

    @Test fun autoDjStartsFromASongThatIsNotInTheLibrary() = runBlocking {
        val library = listOf("a", "b", "c").map(::song)
        val found = song("found")
        val set = SonicEngine(stored(library + found), { library }, { "acct" }, analyzer()).buildAutoDj(found).map { it.id }
        assertEquals("found", set.first())
        assertEquals(setOf("found", "a", "b", "c"), set.toSet())
    }

    @Test fun aSongThatCannotBeReadWaitsForTheListener() = runBlocking {
        val broken = song("broken")
        val away = song("away")
        val file = temp.newFile("broken.mp3").apply { writeText("this is no music") }
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val analyzer = MixAnalyzer(temp.root, {
            asked += it.id
            if (it.id == "away") ResolvedStream(desktopFileUri(java.io.File(temp.root, "unplugged/away.mp3").path)) else ResolvedStream(desktopFileUri(file.path))
        })
        val store = stored(emptyList())
        fun scan(automatic: Boolean): List<String> {
            asked.clear()
            val engine = SonicEngine(store, { listOf(broken, away) }, { "acct" }, analyzer)
            finished(engine) { engine.scan(automatic) }
            return asked.toList()
        }
        assertEquals(listOf("broken", "away"), scan(automatic = true))
        // a file that was not there may be back, one that holds no music does not change by itself
        assertEquals(listOf("away"), scan(automatic = true))
        assertEquals(listOf("broken", "away"), scan(automatic = false))
    }
}
