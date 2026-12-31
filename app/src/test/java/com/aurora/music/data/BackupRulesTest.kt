package com.aurora.music.data

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class BackupRulesTest {
    private fun rules(file: String, section: String): Set<String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/xml/$file")).getElementsByTagName(section).item(0) as Element
        val nodes = root.getElementsByTagName("exclude")
        return (0 until nodes.length).map { nodes.item(it) as Element }.filter { it.getAttribute("domain") == "file" }.mapTo(HashSet()) { it.getAttribute("path").trimEnd('/') }
    }

    // android drops the whole backup, settings and playlists too, once it is over 25 MB
    @Test fun songsAndModelsStayOutOfTheCloudBackup() {
        val large = setOf("downloads", "separation-models", "sonic-analysis-v3", "sonic-analysis-v4", "sonic-index-v3", "sonic-index-v4", "extension-index", "lyrics-fonts", "ai-dj-model", "ai-dj-voice", "ai-dj-speaker")
        assertTrue(rules("backup_rules.xml", "full-backup-content").containsAll(large))
        assertTrue(rules("data_extraction_rules.xml", "cloud-backup").containsAll(large))
        // what a listener made is what the backup is for
        for (kept in listOf("mixes", "local_store.json", "guest_likes.json", "resume_points.json"))
            assertTrue(kept, kept !in rules("backup_rules.xml", "full-backup-content") && kept !in rules("data_extraction_rules.xml", "cloud-backup"))
    }
}
