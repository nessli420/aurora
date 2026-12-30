package com.aurora.music.data

import com.aurora.music.data.listening.ListeningLevelsTest
import com.aurora.music.data.listening.ListeningLevelStore
import com.aurora.music.data.routes.ProcessingRouteMonitor
import com.sun.nio.file.ExtendedOpenOption
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import kotlin.concurrent.thread

class StoreFilesTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root get() = temporary.root

    private fun waitFor(check: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!check() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue(check())
    }

    @Test fun aFileThatOpensOnTheSecondTryIsLeftWhereItIs() {
        val file = File(root, "store.json").apply { writeText("saved") }
        var tries = 0
        assertEquals("saved", readStoreFile(file) { if (++tries == 1) throw IOException("in use") else it.readText() })
        assertEquals(listOf("store.json"), root.list()!!.toList())
        assertNull(readStoreFile(File(root, "missing.json")) { it.readText() })
    }

    @Test fun everyFileThatCannotBeReadIsKeptUnderItsOwnName() {
        val file = File(root, "store.json")
        for (content in listOf("first", "second")) {
            file.writeText(content)
            assertNull(readStoreFile<String>(file) { throw IllegalStateException("not json") })
            assertFalse(file.exists())
        }
        assertEquals(setOf("first", "second"), unreadableCopies(file).map { it.readText() }.toSet())
        assertEquals(setOf("store.json.unreadable", "store.json.unreadable-2"), root.list()!!.toSet())
    }

    // windows neither reads nor moves a file another program holds open
    @Test fun aFileInUseIsNotReplacedUntilItCouldBePutAside() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val file = File(root, "store.json").apply { writeText("saved") }
        RandomAccessFile(file, "rw").use {
            assertNull(readStoreFile<String>(file) { throw IOException("in use") })
            assertThrows(IOException::class.java) { persistBackupFileAtomically(file, "new".toByteArray()) }
        }
        assertEquals("saved", file.readText())
        persistBackupFileAtomically(file, "new".toByteArray())
        assertEquals("new", file.readText())
        assertEquals("saved", File(root, "store.json.unreadable").readText())
    }

    @Test fun aFileInUseForAMomentIsReadOnceItIsFree() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val file = File(root, "store.json").apply { writeText("saved") }
        file.heldFor(500) { assertEquals("saved", readStoreFile(file) { it.readText() }) }
        assertEquals(listOf("store.json"), root.list()!!.toList())
    }

    @Test fun noStoreReplacesAFileItCouldNotRead() = runBlocking {
        fun broken(name: String) = File(root, name).apply { parentFile.mkdirs(); writeText("{broken") }
        // only metadata is polled, an open file could not be replaced on windows
        fun kept(file: File) {
            waitFor { unreadableCopies(file).isNotEmpty() && file.exists() }
            assertEquals("{broken", unreadableCopies(file).single().readText())
        }

        val local = broken("local_store.json")
        LocalStore(root).setLiked("a", true)
        kept(local)

        val queues = broken("queue_state.json")
        QueueStore(root).apply { save("alice", SavedQueue(listOf(SavedTrack(id = "a", streamUrl = "u")))); flushNow() }
        kept(queues)

        val choices = broken("track_choices.json")
        TrackChoices(root).setHidden("playlist", "mix", "b", true)
        kept(choices)

        val points = broken("resume_points.json")
        ResumePoints(root).apply { record("podcast:ep1", 754, 1800); flushNow() }
        kept(points)

        val levels = broken("levels.json")
        val routes = ProcessingRouteMonitor().also { it.publish(ListeningLevelsTest.route()) }
        val store = ListeningLevelStore(levels, routes)
        assertEquals("Listening calibrations could not be loaded.", store.state.value.error)
        store.setHistoryEnabled(true).getOrThrow()
        kept(levels)
    }

    @Test fun downloadsThatCannotBeListedStayOnRecord() {
        val dir = File(root, "downloads").apply { mkdirs() }
        val index = File(dir, "index.json").apply { writeText("[{broken") }
        val collections = File(dir, "collections.json").apply { writeText("[{broken") }
        val manager = DownloadManager(dir, { "file://$it" }, { null })
        assertTrue(manager.downloads.value.isEmpty() && manager.collections.value.isEmpty())
        assertEquals("[{broken", unreadableCopies(index).single().readText())
        assertEquals("[{broken", unreadableCopies(collections).single().readText())
    }
}

// as another program that lets nobody read, replace or move it
internal fun File.heldFor(millis: Long, block: () -> Unit) {
    val other = FileChannel.open(toPath(), StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_READ, ExtendedOpenOption.NOSHARE_WRITE, ExtendedOpenOption.NOSHARE_DELETE)
    val free = thread { Thread.sleep(millis); other.close() }
    try { block() } finally { free.join() }
}
