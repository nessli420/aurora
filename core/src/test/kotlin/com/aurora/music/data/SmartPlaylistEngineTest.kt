package com.aurora.music.data

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SmartPlaylistEngineTest {
    private val root = Files.createTempDirectory("aurora-smart").toFile()
    private val history = PlayHistoryStore(root)
    private val engine = SmartPlaylistEngine(history, DownloadManager(root, { "file://$it" }, { null }))
    private val prefix = mergeNamespace(Session("https://one.invalid", "me", "salt", "token", ServerType.SUBSONIC, "me")) + MERGE_NAMESPACE_SEP
    private val now = System.currentTimeMillis()

    private fun song(id: String, title: String = "Harbour", artist: String = "Odile") = Song(id, title, artist, "Album", "", 200)
    private fun rule(field: String, op: String, value: String) = SmartPlaylist("p", "Rule", rules = listOf(SmartRule(field, op, value)))
    private fun titles(playlist: SmartPlaylist, vararg songs: Song) = engine.evaluate(playlist, songs.toList()).map { it.title }

    @Test fun playsStayWithASongWhenMergingIsSwitched() {
        history.record(song("7", "Slow Tide"), now - 60 * 86_400_000L)
        repeat(3) { history.record(song("42"), now - (20 - it) * 3_600_000L) }
        repeat(2) { history.record(song(prefix + "42"), now - (10 - it) * 3_600_000L) }

        for (id in listOf("42", prefix + "42")) {
            assertEquals(listOf("Harbour"), titles(rule("playCount", "is", "5"), song(id)))
            assertEquals(5, countPlays(history.snapshot()).playsOf(song(id)))
            assertEquals(emptyList<String>(), titles(rule("lastPlayedDays", "gt", "30"), song(id)))
        }
        assertEquals(listOf("Slow Tide"), titles(rule("lastPlayedDays", "gt", "30"), song(prefix + "7", "Slow Tide"), song("42")))
        val mostPlayed = SmartPlaylist("p", "Most", sortBy = "playCount", descending = true)
        assertEquals(listOf("Harbour", "Slow Tide"), titles(mostPlayed, song(prefix + "7", "Slow Tide"), song(prefix + "42")))
    }

    @Test fun anotherServersSongWithTheSameNumberHasItsOwnPlays() {
        repeat(3) { history.record(song("42"), now - (20 - it) * 3_600_000L) }
        assertEquals(0, countPlays(history.snapshot()).playsOf(song(prefix + "42", "Another Song", "Somebody")))
        assertTrue(titles(rule("playCount", "gt", "0"), song(prefix + "42", "Another Song", "Somebody")).isEmpty())
    }
}
