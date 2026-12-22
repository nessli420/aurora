package com.aurora.music.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class StagedExportTest {
    @get:Rule val temp = TemporaryFolder()
    private val file by lazy { File(temp.root, "playlist.m3u8") }

    @Test fun aRestartedAppStillWritesThePlaylist() {
        val text = "#EXTM3U\n" + (1..5_000).joinToString("\n") { "Für Elise $it.flac" }
        StagedExport(file).write(text)

        val picked = ByteArrayOutputStream()
        assertTrue(StagedExport(file).moveTo { picked })
        assertEquals(text, picked.toString("UTF-8"))
        assertFalse(file.exists())
    }

    @Test fun aMissingTextOrAPlaceThatCannotBeWrittenIsAFailure() {
        assertFalse(StagedExport(file).moveTo { ByteArrayOutputStream() })
        StagedExport(file).write("#EXTM3U")
        assertFalse(StagedExport(file).moveTo { null })
        StagedExport(file).write("#EXTM3U")
        assertFalse(StagedExport(file).moveTo { throw IOException("full") })
        assertFalse(file.exists())
    }
}
