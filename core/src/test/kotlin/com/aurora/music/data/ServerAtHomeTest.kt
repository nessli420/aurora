package com.aurora.music.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

/** What decides whether the library stays open on a connection without internet. */
class ServerAtHomeTest {
    @get:Rule val folder = TemporaryFolder()

    private val asked = mutableListOf<ServerType>()
    private val navidrome = Session("https://navidrome.invalid", "alice", "salt", "token")
    private val base = SubsonicBackend(com.aurora.music.data.remote.SubsonicClient(navidrome), { 0 }, { it })

    private fun source(type: ServerType, answer: () -> Boolean): MediaBackend = object : MediaBackend by base {
        override val session = navidrome.copy(server = "https://${type.name.lowercase()}.invalid", type = type, userId = "alice")
        override suspend fun ping(): Boolean { synchronized(asked) { asked += type }; return answer() }
    }

    private fun answers(backend: MediaBackend?) = runBlocking {
        MusicRepository({ backend }, DownloadManager(folder.newFolder(), { "file://$it" }, { null }), { true }).ownServerAnswers()
    }

    @Test fun onlyAServerThatAnswersCounts() {
        assertTrue(answers(source(ServerType.SUBSONIC) { true }))
        assertFalse(answers(source(ServerType.JELLYFIN) { false }))
        assertFalse(answers(source(ServerType.AUDIOBOOKSHELF) { throw IOException("no route") }))
        assertFalse(answers(null))
    }

    // the device's own files need no server, and a streaming service can't be on the same network
    @Test fun otherSourcesAreNotEvenAsked() {
        for (type in listOf(ServerType.LOCAL, ServerType.YOUTUBE_MUSIC, ServerType.SPOTIFY, ServerType.SOUNDCLOUD, ServerType.APPLE_MUSIC, ServerType.EXTENSION))
            assertFalse(type.name, answers(source(type) { true }))
        assertEquals(emptyList<ServerType>(), asked)
    }

    @Test fun oneOfAMergedLibraryIsEnough() {
        val merged = MergedBackend(listOf(source(ServerType.LOCAL) { true }, source(ServerType.YOUTUBE_MUSIC) { true },
            source(ServerType.PLEX) { throw IOException("elsewhere") }, source(ServerType.SUBSONIC) { true }), navidrome)
        assertTrue(answers(merged))
        assertEquals(setOf(ServerType.PLEX, ServerType.SUBSONIC), asked.toSet())
    }
}
