package com.aurora.music.data.updates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StageUpdateTest {
    @get:Rule val temp = TemporaryFolder()

    private val download by lazy { File(temp.root, "shared/updates/Aurora.apk").apply { parentFile!!.mkdirs(); writeText("aurora 3") } }
    private val copy by lazy { File(temp.root, "cache/updates/Aurora.apk") }

    @Test fun whatWasCheckedIsWhatGetsInstalled() {
        val checked = mutableListOf<String>()
        stageUpdate(download, copy) { checked += it.readText() }
        download.writeText("another app")
        assertEquals(listOf("aurora 3"), checked)
        assertEquals("aurora 3", copy.readText())
    }

    @Test fun aCopyThatFailsTheCheckIsNotKept() {
        assertThrows(IllegalStateException::class.java) { stageUpdate(download, copy) { error("wrong signature") } }
        assertFalse(copy.exists())
    }

    @Test fun theCopyOfAnOlderUpdateMakesWayForTheNewOne() {
        copy.apply { parentFile!!.mkdirs(); writeText("aurora 2") }
        stageUpdate(download, copy) { check(it.readText() == "aurora 3") }
        assertEquals("aurora 3", copy.readText())
    }

    @Test fun aCheckedCopyIsNotMadeAgainAtTheNextStart() {
        stageUpdate(download, copy) {}
        download.writeText("another app")
        stageUpdate(download, copy) { check(it.readText() == "aurora 3") }
        assertEquals("aurora 3", copy.readText())
    }

    @Test fun aDownloadThatIsGoneIsNoUpdate() {
        download.delete()
        assertThrows(IllegalStateException::class.java) { stageUpdate(download, copy) { check(it.isFile) } }
        assertFalse(copy.exists())
    }
}
