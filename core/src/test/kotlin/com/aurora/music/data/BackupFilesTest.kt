package com.aurora.music.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import kotlin.concurrent.thread

class BackupFilesTest {
    @get:Rule val temp = TemporaryFolder()

    // windows doesn't replace a file that an antivirus or the search indexer has open
    @Test fun aFileSomebodyLooksAtIsReplacedAMomentLater() {
        val file = temp.newFile("index.json").apply { writeText("old") }
        val open = FileInputStream(file)
        val reader = thread { Thread.sleep(150); open.close() }
        persistBackupFileAtomically(file, "new".toByteArray())
        reader.join()
        assertEquals("new", file.readText())
        assertEquals(listOf("index.json"), temp.root.list()!!.toList())
    }

    @Test fun aFileThatCannotBeReplacedIsReportedAndLeftAlone() {
        val folder = temp.newFolder("index.json")
        File(folder, "taken").writeText("old")
        assertThrows(IOException::class.java) { persistBackupFileAtomically(folder, "new".toByteArray()) }
        assertEquals("old", File(folder, "taken").readText())
        assertEquals(listOf("index.json"), temp.root.list()!!.toList())
    }
}
