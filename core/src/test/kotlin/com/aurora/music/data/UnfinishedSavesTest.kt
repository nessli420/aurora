package com.aurora.music.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class UnfinishedSavesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun aSaveCutShortLeavesNoFileBehindForGood() {
        fun leftover(name: String, ageMs: Long) = temp.newFile(name).apply { setLastModified(System.currentTimeMillis() - ageMs) }
        val old = leftover(".play_history.json-${UUID.randomUUID()}.tmp", 3_600_000)
        val young = leftover(".queue_state.json-${UUID.randomUUID()}.tmp", 0)
        val other = leftover(".hidden.tmp", 3_600_000)
        persistBackupFileAtomically(File(temp.root, "local_store.json"), "{}".toByteArray())
        assertFalse(old.exists())
        assertEquals(setOf(young.name, other.name, "local_store.json"), temp.root.list()!!.toSet())
    }
}
