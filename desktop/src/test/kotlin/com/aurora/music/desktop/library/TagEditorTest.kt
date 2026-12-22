package com.aurora.music.desktop.library

import com.aurora.music.data.AudioTags
import com.aurora.music.data.Chromaprint
import com.aurora.music.desktop.audio.decode.FfmpegDecoder
import com.aurora.music.desktop.audio.decode.TestAssets
import com.aurora.music.desktop.audio.decode.decodeAll
import com.aurora.music.desktop.audio.decode.encodedTone
import com.aurora.music.desktop.audio.decode.png
import kotlinx.coroutines.runBlocking
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import kotlin.concurrent.thread

class TagEditorTest {
    @get:Rule val temp = TemporaryFolder()

    private val tags = AudioTags(title = "Night Signal", artist = "Aurora & Friends", album = "Ünïcode Album", albumArtist = "Aurora",
        genre = "Synthwave", year = "2026", trackNumber = "7")

    private fun roundTrip(fixture: String) = roundTrip(TestAssets.file(fixture).copyTo(temp.newFile(fixture), overwrite = true))

    private fun roundTrip(file: File) = runBlocking {
        val before = FfmpegDecoder.open(file.path).use { decodeAll(it) }
        val editor = TagEditor()
        assertTrue(editor.write(file.path, tags, png()))
        assertEquals(tags, editor.read(file.path))
        val probed = FfmpegDecoder.probe(file)
        assertEquals("Night Signal", probed.tags.title)
        assertEquals("Aurora & Friends", probed.tags.artist)
        assertEquals("Ünïcode Album", probed.tags.album)
        assertEquals(7, probed.tags.track)
        assertNotNull(probed.cover)
        val after = FfmpegDecoder.open(file.path).use { decodeAll(it) }
        assertTrue(before.contentEquals(after))
        assertFalse(temp.root.listFiles().orEmpty().any { it.name.startsWith(".aurora-tags-") })

        assertTrue(editor.write(file.path, tags.copy(genre = "", year = ""), null))
        val cleared = editor.read(file.path)!!
        assertEquals("", cleared.genre)
        assertEquals("", cleared.year)
        assertEquals("Night Signal", cleared.title)
    }

    @Test fun writesFlacTagsWithoutTouchingTheAudio() = roundTrip("lowbits-24.flac")

    @Test fun writesMp3TagsWithoutTouchingTheAudio() = roundTrip("gapless.mp3")

    @Test fun writesM4aTagsWithoutTouchingTheAudio() = roundTrip(encodedTone(temp.newFile("tone.m4a"), "ipod", "aac"))

    @Test fun fieldsNobodyEditedKeepAllTheirValues() = runBlocking {
        val editor = TagEditor()
        for (fixture in listOf("lowbits-24.flac", "gapless.mp3")) {
            val file = TestAssets.file(fixture).copyTo(temp.newFile(fixture), overwrite = true)
            val several = mapOf(FieldKey.ARTIST to listOf("Aurora", "Friends"), FieldKey.GENRE to listOf("Ambient", "Drone"))
            AudioFileIO.read(file).apply {
                val tag = tagOrCreateAndSetDefault
                several.forEach { (key, values) -> tag.deleteField(key); values.forEach { tag.addField(key, it) } }
                commit()
            }
            assertTrue(editor.write(file.path, editor.read(file.path)!!.copy(title = "Fixed")))
            val tag = AudioFileIO.read(file).tag
            assertEquals("Fixed", tag.getFirst(FieldKey.TITLE))
            several.forEach { (key, values) -> assertEquals(fixture, values, tag.getAll(key)) }
        }
    }

    @Test fun aSongSomebodyLooksAtIsSavedAMomentLater() = runBlocking {
        val file = TestAssets.file("lowbits-24.flac").copyTo(temp.newFile("scanned.flac"), overwrite = true)
        val open = FileInputStream(file)
        val reader = thread { Thread.sleep(300); open.close() }
        assertTrue(TagEditor().write(file.path, tags))
        reader.join()
        assertEquals(tags, TagEditor().read(file.path))
    }

    @Test fun missingFilesFailCleanly() = runBlocking {
        val editor = TagEditor()
        assertFalse(editor.write(temp.root.resolve("missing.flac").path, tags))
        assertEquals(null, editor.read(temp.root.resolve("missing.flac").path))
    }

    @Test fun fingerprintsADecodedFile() {
        val fingerprint = Chromaprint.fingerprint(TestAssets.file("lowbits-24.flac").path)
        assertTrue(fingerprint.orEmpty().startsWith("AQA"))
    }
}
