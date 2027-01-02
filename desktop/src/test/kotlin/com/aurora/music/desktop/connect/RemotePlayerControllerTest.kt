package com.aurora.music.desktop.connect

import com.aurora.music.data.CollectionShuffle
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.MusicRepository
import com.aurora.music.desktop.player.song
import com.aurora.music.playback.network.endpoint.ConnectSession
import com.aurora.music.playback.network.endpoint.PairedRenderer
import com.aurora.music.playback.proof.ProofReason
import com.aurora.music.viewmodel.SongQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RemotePlayerControllerTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun whatIsStartedOnTheOtherDeviceIsToldApartFromTheNextSong() {
        // a scope that has ended sends nothing
        val scope = CoroutineScope(Job().apply { cancel() })
        val peer = PairedRenderer("id", "Kitchen", "https://127.0.0.1:1", "ab".repeat(32), "client", "t".repeat(43))
        val repository = MusicRepository({ null }, DownloadManager(folder.newFolder(), { it }, { null }))
        ConnectSession(peer, scope).use { session ->
            RemotePlayerController(session, repository, scope, folder.root) {}.use { player ->
                val songs = listOf(song("a"), song("b"))
                fun counts(what: () -> Unit): Boolean {
                    val before = player.starts.next()
                    what()
                    return !player.starts.isLast(before)
                }
                assertTrue(counts { player.playAll(songs) })
                assertTrue(counts { player.playCollection("album", "a", songs, 1, songs.size, CollectionShuffle.OFF) })
                assertTrue(counts { player.shufflePlay(songs) })
                assertTrue(counts { player.playSongs(SongQueue(songs), songs[1]) })
                assertTrue(counts { player.jumpTo(1) })
                assertFalse(counts { player.next() })
                assertFalse(counts { player.togglePlay() })
                assertFalse(counts { player.addToQueue(songs) })
                // the other device has the samples
                assertEquals(ProofReason.CAST, player.measuredPath.value.proof?.reason)
            }
        }
    }
}
