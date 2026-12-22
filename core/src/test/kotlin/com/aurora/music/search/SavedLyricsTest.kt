package com.aurora.music.search

import com.aurora.music.data.LyricLine
import com.aurora.music.data.Lyrics
import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SavedLyricsTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, SAVED_LYRICS) }
    private fun song(title: String, artist: String = "Queen", path: String = "") = Song(title, title, artist, "", "", 100, path = path)
    private fun lyrics(vararg lines: String) = Lyrics(lines.map { LyricLine(-1, it) }, false, "test")

    @Test fun linesAreFoundAgainAfterARestart() {
        SavedLyrics(file).add(song("Bohemian Rhapsody"), lyrics("Is this the real life?", "Is this just fantasy?", "Caught in a landslide"))
        val saved = SavedLyrics(file)
        assertEquals(LyricMatch("Bohemian Rhapsody", "Queen", "Caught in a landslide"), saved.find("caught in a land").single())
        assertEquals("Is this the real life?", saved.find("the real life is this just").single().line)
        assertTrue(saved.find("aught in a").isEmpty())
        assertTrue(saved.find("").isEmpty())
    }

    @Test fun aPhraseComesBeforeScatteredWords() {
        val saved = SavedLyrics(file)
        saved.add(song("Scattered"), lyrics("we love", "all the night", "and I will"))
        saved.add(song("Phrase"), lyrics("I will love all"))
        assertEquals(listOf("Phrase", "Scattered"), saved.find("I will love").map { it.title })
    }

    @Test fun aLineTypedAsItIsNeverFindsScatteredWords() {
        val saved = SavedLyrics(file)
        saved.add(song("Scattered"), lyrics("letters in the rain", "its over", "better before"))
        assertEquals(1, saved.find("let it be").size)
        assertTrue(saved.find("let it be", scattered = false).isEmpty())
        assertEquals(1, saved.find("in the rain its", scattered = false).size)
    }

    @Test fun languagesWithoutSpacesAreFoundInsideALine() {
        val saved = SavedLyrics(file)
        saved.add(song("Kimi"), lyrics("遠く離れて", "君の名前を呼ぶ"))
        saved.add(song("Rak"), lyrics("ฉันรักเธอมาก"))
        assertEquals("君の名前を呼ぶ", saved.find("名前を呼ぶ").single().line)
        assertEquals("ฉันรักเธอมาก", saved.find("รักเธอ").single().line)
        assertEquals("Kimi", saved.find("離れ 名前 呼ぶ").single().title)
    }

    @Test fun theSameLyricsAreStoredOnce() {
        val saved = SavedLyrics(file)
        repeat(3) { saved.add(song("One"), lyrics("just the one")) }
        assertEquals(1, file.readLines().size)
        saved.add(song("One"), lyrics("changed"))
        assertTrue(SavedLyrics(file).find("just the one").isEmpty())
    }

    @Test fun filesAreReadOnceAndAgainWhenChanged() = runBlocking {
        val audio = folder.newFile("track.mp3")
        val words = File(folder.root, "track.lrc").apply { writeText("[00:01.00]Hello from the file") }
        val copy = folder.newFile("copy.mp3")
        val songs = listOf(song("Track", path = audio.path), song("Track", path = copy.path))
        val saved = SavedLyrics(file, 0)
        saved.scan(songs)
        assertEquals("Hello from the file", saved.find("from the file").single().line)
        val rows = file.readLines().size
        saved.scan(songs)
        SavedLyrics(file, 0).scan(songs)
        assertEquals(rows, file.readLines().size)
        words.writeText("[00:01.00]Goodbye instead"); words.setLastModified(words.lastModified() + 5_000)
        saved.scan(songs)
        assertEquals(1, saved.find("goodbye").size)
        assertEquals(2, saved.version.value)
    }
}
