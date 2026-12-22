package com.aurora.music.mix

import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

class MixFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val store by lazy { MixStore(temp.root) }
    private val folder get() = File(temp.root, "mixes")

    private fun mix(name: String) = MixProject(name = name, clips = listOf(MixClip(song = Song("1", "One", "Artist", "Album", "", 60))))

    private suspend fun fails(block: suspend () -> Unit): Exception = try {
        block()
        throw AssertionError("nothing went wrong")
    } catch (e: Exception) { e }

    @Test fun savedMixesComeBack() = runBlocking {
        assertTrue(store.list("me").isEmpty())
        val first = mix("First"); val second = mix("Second")
        store.save("me", first)
        store.save("me", second)
        store.save("me", first.copy(name = "First again"))
        assertEquals(listOf("Second", "First again"), store.list("me").map { it.name })
        assertTrue(store.list("somebody else").isEmpty())
        store.delete("me", second.id)
        assertEquals(listOf("First again"), store.list("me").map { it.name })
    }

    @Test fun mixesThatCannotBeReadRightNowAreLeftAlone() = runBlocking {
        // another program's lock only stops readers there
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val saved = mix("Saved")
        store.save("me", saved)
        val file = folder.listFiles()!!.single()
        val before = file.readBytes()
        RandomAccessFile(file, "rw").use { held ->
            held.channel.lock().use {
                assertTrue(fails { store.list("me") } is IOException)
                assertTrue(fails { store.save("me", mix("Another")) } is IOException)
                assertTrue(fails { store.delete("me", saved.id) } is IOException)
            }
        }
        assertArrayEquals(before, file.readBytes())
        assertEquals(listOf(file), folder.listFiles()!!.toList())
        assertEquals(listOf("Saved"), store.list("me").map { it.name })
    }

    @Test fun aDamagedFileIsKeptBesideTheNewOne() = runBlocking {
        store.save("me", mix("Saved"))
        val file = folder.listFiles()!!.single()
        for (damaged in listOf(file.readText().dropLast(20), "", "[]", """{"version":1,"projects":7}""")) {
            file.writeText(damaged)
            fails { store.list("me") }
            fails { store.delete("me", "any") }
            assertEquals(damaged, file.readText())
            store.save("me", mix("New"))
            assertEquals(listOf("New"), store.list("me").map { it.name })
            assertEquals(damaged, File(folder, file.name + ".damaged").readText())
        }
    }

    @Test fun aFinishedFileTakesThePlaceOfOneThatWasLeftOver() {
        val target = temp.newFile("vocals.wav").apply { writeText("left over") }
        val fresh = temp.newFile("vocals.pending").apply { writeText("finished") }
        assertTrue(fresh.replace(target))
        assertEquals("finished", target.readText())
        assertFalse(fresh.exists())
        assertFalse("nothing to move", fresh.replace(target))
        assertEquals("finished", target.readText())
    }
}
