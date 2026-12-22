package com.aurora.music.desktop.connect

import com.aurora.music.data.CollectionShuffle
import com.aurora.music.desktop.player.song
import com.aurora.music.playback.network.endpoint.ConnectSession
import com.aurora.music.playback.network.endpoint.PairedRenderer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemotePlayerControllerTest {
    @Test fun whatIsStartedOnTheOtherDeviceIsToldApartFromTheNextSong() {
        // a scope that has ended sends nothing
        val scope = CoroutineScope(Job().apply { cancel() })
        val peer = PairedRenderer("id", "Kitchen", "https://127.0.0.1:1", "ab".repeat(32), "client", "t".repeat(43))
        ConnectSession(peer, scope).use { session ->
            RemotePlayerController(session, scope, File("unused")) {}.use { player ->
                val songs = listOf(song("a"), song("b"))
                fun counts(what: () -> Unit): Boolean {
                    val before = player.starts.next()
                    what()
                    return !player.starts.isLast(before)
                }
                assertTrue(counts { player.playAll(songs) })
                assertTrue(counts { player.playCollection("album", "a", songs, 1, songs.size, CollectionShuffle.OFF) })
                assertTrue(counts { player.shufflePlay(songs) })
                assertTrue(counts { player.jumpTo(1) })
                assertFalse(counts { player.next() })
                assertFalse(counts { player.togglePlay() })
                assertFalse(counts { player.addToQueue(songs) })
            }
        }
    }
}
