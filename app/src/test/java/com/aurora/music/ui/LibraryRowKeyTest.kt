package com.aurora.music.ui

import com.aurora.music.ui.screens.library.rowKey
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryRowKeyTest {
    private fun keys(ids: List<Pair<String, String>>) = ids.mapIndexed { i, (kind, id) -> rowKey(kind, id, i) }

    @Test fun aRowKeepsItsKeyWhenAnotherComesInAboveIt() {
        val rows = listOf("folder" to "f", "playlist" to "7", "album" to "7")
        assertEquals(keys(rows), keys(listOf("playlist" to "new") + rows).drop(1))
    }

    @Test fun rowsWithoutAnIdNeverShareAKey() {
        val rows = listOf("album" to "", "album" to "", "artist" to "", "album" to "1")
        assertEquals(rows.size, keys(rows).toSet().size)
    }
}
