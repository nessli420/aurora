package com.aurora.music.data

import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FilterOutputStream
import java.util.UUID

@SdkSuppress(minSdkVersion = 29)
class TagEditorDeviceTest {
    private class Killed : Error()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val editor = TagEditor(context)
    private lateinit var uri: Uri
    private lateinit var song: SongAddress

    // a file of its own needs no consent
    @Before fun addSong() {
        uri = requireNotNull(resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "aurora-tags-${UUID.randomUUID()}.flac")
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/flac")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/AuroraTagTest")
        }))
        resolver.openOutputStream(uri)!!.use { out -> instrumentation.context.assets.open("gapless/whole.flac").use { it.copyTo(out) } }
        song = SongAddress(uri.toString(), column(MediaStore.MediaColumns.DATA))
    }

    @After fun removeSong() { resolver.delete(uri, null, null) }

    private fun column(name: String): String =
        resolver.query(uri, arrayOf(name), null, null, null)!!.use { assertTrue("The row is still there", it.moveToFirst()); it.getString(0) }

    private fun sound(): List<Int> {
        var samples = 0
        var hash = 1
        assertTrue(AudioDecoder.decode(song.path, { _, _ -> }, { pcm, length ->
            samples += length
            for (i in 0 until length) hash = hash * 31 + pcm[i]
        }))
        return listOf(samples, hash)
    }

    @Test fun savingTagsKeepsTheRowAndTheSound() = runBlocking {
        val sound = sound()
        val before = requireNotNull(editor.read(song.path))
        val after = before.copy(title = "Edited title", artist = "Edited artist", year = "1999")
        assertTrue(editor.write(song, before, after))
        assertEquals(after, editor.read(song.path))
        assertEquals("Likes and playlists find the song by its row", song.path, column(MediaStore.MediaColumns.DATA))
        assertEquals(sound, sound())
    }

    @Test fun aSaveTheAppWasClosedInIsFinishedAtTheNextStart() {
        val sound = sound()
        val before = requireNotNull(runBlocking { editor.read(song.path) })
        val after = before.copy(title = "Edited title")
        val killed = SongRewriter(File(context.noBackupFilesDir, "tag-edits"), read = { resolver.openInputStream(uri) }, overwrite = {
            object : FilterOutputStream(resolver.openOutputStream(uri, "wt")) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    out.write(b, off, len / 2)
                    throw Killed()
                }
            }
        })
        assertThrows(Killed::class.java) { killed.rewrite(song) { TagFiles.edit(it, before, after) } }
        assertTrue(File(song.path).length() < 5_000)
        assertTrue(song in runBlocking { editor.finishLeftovers() })
        assertEquals(after, runBlocking { editor.read(song.path) })
        assertEquals(sound, sound())
    }
}
