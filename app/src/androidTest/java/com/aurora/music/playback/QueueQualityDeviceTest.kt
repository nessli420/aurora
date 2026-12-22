package com.aurora.music.playback

import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.Session
import com.aurora.music.data.SubsonicBackend
import com.aurora.music.data.androidFileUri
import com.aurora.music.data.openUri
import com.aurora.music.data.remote.SubsonicClient
import com.aurora.music.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** A queue that was started on wi-fi follows the limit for mobile data. */
class QueueQualityDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun songsAroundThePlayingOneChangeAndThatOnePlaysOn() = runBlocking(Dispatchers.Main) {
        var limit = 0
        val source = SubsonicBackend(SubsonicClient(Session("https://music.invalid", "alice", "salt", "token")), { limit }, { it })
        val directory = File(context.cacheDir, "queue-quality-${UUID.randomUUID()}").apply { mkdirs() }
        val repository = MusicRepository({ source }, DownloadManager(directory, ::androidFileUri, context::openUri))
        val player = ExoPlayer.Builder(context).build()
        try {
            val songs = (0 until 300).map { i ->
                Song("$i", "Song $i", "Artist", "Album", "", 200, bitrateKbps = if (i % 2 == 0) 900 else 64, streamUrl = source.streamUrl("$i", 0, true))
            } + Song("radio:1", "Station", "", "", "", 0, streamUrl = "https://radio.invalid/live")
            player.setMediaItems(songs.map { songMediaItem(it, repository) }, 150, 42_000)
            fun addresses() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).localConfiguration!!.uri.toString() }
            assertEquals(songs.map { it.streamUrl }, addresses())
            var changes = 0
            player.addListener(object : Player.Listener {
                override fun onTimelineChanged(timeline: Timeline, reason: Int) { changes++ }
            })

            limit = 96
            refreshQueue(repository) { player }
            assertEquals(songs.map { it.id }, (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId })
            assertEquals(songs.mapIndexed { i, song -> if (i == 150) song.streamUrl else repository.refreshed(song).streamUrl }, addresses())
            assertTrue("maxBitRate=96" in addresses()[0] && "format=raw" !in addresses()[0])
            assertTrue("format=raw" in addresses()[1])
            assertEquals(150, player.currentMediaItemIndex)
            assertEquals(42_000L, player.currentPosition)
            assertTrue("$changes changes", changes in 1..4)

            limit = 0
            refreshQueue(repository) { player }
            assertEquals(songs.map { it.streamUrl }, addresses())
        } finally {
            player.release()
            directory.deleteRecursively()
        }
    }
}
