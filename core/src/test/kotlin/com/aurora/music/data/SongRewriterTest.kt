package com.aurora.music.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.random.Random

class SongRewriterTest {
    @get:Rule val temp = TemporaryFolder()

    private class Killed : Error()

    private val original = Random(1).nextBytes(300_000)
    // the tag at the start grew, so every byte of the audio moved
    private val edited = Random(2).nextBytes(20_000) + original

    private lateinit var song: File
    private lateinit var address: SongAddress
    private val folder get() = File(temp.root, "tag-edits")

    // what each write of the song does, one after the other; afterwards all of them work
    private val writes = ArrayDeque<(File) -> OutputStream?>()
    private var readable = true
    private var opened = 0

    @Before fun setUp() {
        song = File(temp.newFolder("Music"), "Night Signal.flac").apply { writeBytes(original) }
        address = SongAddress("content://media/external/audio/media/7", song.path)
    }

    private fun rewriter(room: Long = 0) = SongRewriter(folder,
        read = { if (readable) File(it.path).inputStream() else null },
        overwrite = {
            opened++
            val write = writes.removeFirstOrNull() ?: { file: File -> FileOutputStream(file) }
            write(File(it.path))
        },
        freeSpace = { room })

    // empties the song like android does and ends after some bytes
    private fun endingAfter(bytes: Int, end: () -> Throwable): (File) -> OutputStream? = { file ->
        object : FilterOutputStream(FileOutputStream(file)) {
            private var left = bytes
            override fun write(b: ByteArray, off: Int, len: Int) {
                out.write(b, off, minOf(len, left))
                if (len > left) throw end()
                left -= len
            }
        }
    }

    private val storageFull = { IOException("No space left on device") }

    private fun save(rewriter: SongRewriter = rewriter()) = rewriter.rewrite(address) { it.writeBytes(edited) }

    private fun killedSave(bytes: Int = 120_000) {
        writes += endingAfter(bytes) { Killed() }
        assertThrows(Killed::class.java) { save() }
        assertTrue(song.length() == bytes.toLong())
    }

    private fun copies() = folder.listFiles().orEmpty().size

    @Test fun aSaveReplacesTheSongAndLeavesNothingBehind() {
        assertTrue(save())
        assertArrayEquals(edited, song.readBytes())
        assertEquals(0, copies())
    }

    @Test fun theCopyKeepsTheExtensionTheTagLibraryNeeds() {
        rewriter().rewrite(address) { assertEquals("flac", it.extension) }
    }

    @Test fun aSaveThatFailsHalfwayGivesTheSongBack() {
        writes += endingAfter(150_000, storageFull)
        assertFalse(save())
        assertArrayEquals(original, song.readBytes())
        assertEquals(0, copies())
        assertTrue(save())
        assertArrayEquals(edited, song.readBytes())
    }

    @Test fun aSongAndroidWontOpenStaysAsItWas() {
        writes += { throw SecurityException("no access") }
        assertFalse(save())
        assertArrayEquals(original, song.readBytes())
        assertEquals(1, opened)
        assertEquals(0, copies())
    }

    @Test fun aSongThatCannotBeGivenBackIsFinishedLater() {
        writes += endingAfter(150_000, storageFull)
        writes += endingAfter(10, storageFull)
        assertFalse(save())
        assertEquals(10, song.length())
        assertEquals(1, copies())

        assertEquals(listOf(address), rewriter().finishLeftovers().finished)
        assertArrayEquals(original, song.readBytes())
        assertEquals(0, copies())
    }

    @Test fun aSaveTheAppWasKilledInIsFinishedAtTheNextStart() {
        killedSave()
        val leftovers = rewriter().finishLeftovers()
        assertEquals(SongRewriter.Leftovers(listOf(address), emptyList()), leftovers)
        assertArrayEquals(edited, song.readBytes())
        assertEquals(0, copies())
    }

    @Test fun aKillRightAfterEmptyingLosesNothingEither() {
        killedSave(bytes = 0)
        rewriter().finishLeftovers()
        assertArrayEquals(edited, song.readBytes())
    }

    @Test fun theNextSaveFinishesTheKilledOneFirst() {
        killedSave()
        val later = Random(3).nextBytes(5_000) + original
        assertTrue(rewriter().rewrite(address) { file ->
            assertArrayEquals(edited, file.readBytes())
            file.writeBytes(later)
        })
        assertArrayEquals(later, song.readBytes())
        assertEquals(0, copies())
    }

    @Test fun aCardPulledOutWhileSavingIsRepairedOnceItIsBack() {
        // the song holds the beginning of the edited copy then, which looks nothing like the original
        writes += { file ->
            endingAfter(30_000) { readable = false; IOException("card removed") }(file)
        }
        writes += { null }
        assertFalse(save())
        assertEquals(SongRewriter.Leftovers(emptyList(), emptyList()), rewriter().finishLeftovers())
        assertEquals(1, copies())

        readable = true
        assertEquals(listOf(address), rewriter().finishLeftovers().finished)
        assertArrayEquals(edited, song.readBytes())
    }

    @Test fun zerosAndOldBlocksAfterAPowerCutCountAsCutOff() {
        killedSave()
        song.appendBytes(ByteArray(50_000))
        rewriter().finishLeftovers()
        assertArrayEquals(edited, song.readBytes())

        killedSave()
        song.appendBytes(Random(9).nextBytes(50_000))
        rewriter().finishLeftovers()
        assertArrayEquals(edited, song.readBytes())
    }

    @Test fun aCutOffSongStaysKeptUntilItMayBeWrittenAgain() {
        killedSave()
        repeat(2) { writes += { throw SecurityException("no access") } }
        assertEquals(listOf(address), rewriter().finishLeftovers().cutOff)
        // copying the cut song now would throw the whole one away
        repeat(2) { writes += { throw SecurityException("no access") } }
        assertFalse(save())
        assertEquals(120_000, song.length())

        assertEquals(listOf(address), rewriter().finishLeftovers().finished)
        assertArrayEquals(edited, song.readBytes())
    }

    @Test fun aSongThatWasNeverEmptiedIsNotCalledCutOff() {
        // tags at the end leave the beginning of the edited copy the same as the song's
        writes += { throw Killed() }
        assertThrows(Killed::class.java) { rewriter().rewrite(address) { it.writeBytes(original.copyOf(250_000) + Random(4).nextBytes(60_000)) } }
        repeat(2) { writes += { throw SecurityException("no access") } }
        assertEquals(emptyList<SongAddress>(), rewriter().finishLeftovers().cutOff)
        assertArrayEquals(original, song.readBytes())
        assertEquals(0, copies())
    }

    @Test fun aSongReplacedInTheMeantimeStays() {
        killedSave()
        val theirs = Random(5).nextBytes(200_000)
        song.writeBytes(theirs)
        rewriter().finishLeftovers()
        assertArrayEquals(theirs, song.readBytes())
        assertEquals(0, copies())
    }

    @Test fun aDeletedSongStaysDeletedAndAMissingCardKeepsTheCopies() {
        killedSave()
        song.delete()
        rewriter().finishLeftovers()
        assertFalse(song.exists())
        assertEquals(0, copies())

        song.writeBytes(original)
        killedSave()
        val away = File(temp.root, "away")
        assertTrue(song.parentFile!!.renameTo(away))
        rewriter().finishLeftovers()
        assertEquals(1, copies())
        assertTrue(away.renameTo(song.parentFile!!))
        rewriter().finishLeftovers()
        assertArrayEquals(edited, song.readBytes())
    }

    @Test fun aSongThatNoLongerFitsIsNotEmptied() {
        assertThrows(IOException::class.java) { save(rewriter(room = 19_999)) }
        assertEquals(0, opened)
        assertArrayEquals(original, song.readBytes())
        assertEquals(0, copies())
        assertTrue(save(rewriter(room = 20_001)))
    }

    @Test fun anEditThatFailsNeverTouchesTheSong() {
        assertThrows(IOException::class.java) { rewriter().rewrite(address) { throw IOException("Audio length changed") } }
        assertEquals(0, opened)
        assertEquals(0, copies())
    }
}
