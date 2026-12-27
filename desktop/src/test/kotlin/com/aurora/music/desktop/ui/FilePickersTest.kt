package com.aurora.music.desktop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FilePickersTest {
    @get:Rule val temp = TemporaryFolder()

    private fun saved(typed: String, suggested: String) = FilePickers.withEnding(File(temp.root, typed), suggested).name

    @Test fun aNameTypedWithoutAnEndingGetsTheOneOfTheFile() {
        assertEquals("december.zip", saved("december", "aurora-backup.zip"))
        assertEquals("My mix vol. 2.m3u8", saved("My mix vol. 2", "Liked songs.m3u8"))
        assertEquals("a dot inside the name is no ending", "Room 21.12.wav", saved("Room 21.12", "Room.wav"))
    }

    @Test fun filesAreOfferedByTheirEndingInAnyCase() {
        assertEquals(listOf("a.zip", "b.ZIP"), listOf("a.zip", "b.ZIP", "c.txt", "zip").filter { FilePickers.matches(it, listOf("zip", "json")) })
    }

    @Test fun anEndingTypedOnPurposeStays() {
        assertEquals("december.ZIP", saved("december.ZIP", "aurora-backup.zip"))
        assertEquals("list.m3u", saved("list.m3u", "Liked songs.m3u8"))
        assertEquals("notes", saved("notes", "notes"))
    }

    @Test fun anExistingFileIsNotReplacedUnderANameNobodyWasAskedAbout() {
        val kept = temp.newFile("december.zip")
        val asked = mutableListOf<Pair<String, String?>>()
        val answers = ArrayDeque(listOf(File(temp.root, "december"), kept))
        val target = FilePickers.saveTarget("aurora-backup.zip") { name, folder -> asked += name to folder; answers.removeFirst() }
        assertEquals(kept, target)
        assertEquals(listOf("aurora-backup.zip" to null, "december.zip" to temp.root.path), asked)

        answers += File(temp.root, "december")
        assertNull("closing the second dialog saves nothing", FilePickers.saveTarget("aurora-backup.zip") { _, _ -> answers.removeFirstOrNull() })
    }
}
