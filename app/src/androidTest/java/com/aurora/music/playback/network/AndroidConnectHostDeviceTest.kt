package com.aurora.music.playback.network

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.playback.LocalShuffleQueue
import com.aurora.music.playback.network.endpoint.ConnectCommand
import com.aurora.music.playback.network.endpoint.EndpointRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class AndroidConnectHostDeviceTest {
    @Test fun clearingFromAnotherDeviceOnlyTakesOutWhatFollowsThePlayingSong() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var player: ExoPlayer
        lateinit var host: AndroidConnectHost
        instrumentation.runOnMainSync {
            player = ExoPlayer.Builder(instrumentation.targetContext).build()
            val shuffle = LocalShuffleQueue { player }
            host = AndroidConnectHost(instrumentation.targetContext, { player }, { EndpointRoute() }, { player.shuffleModeEnabled },
                { on -> shuffle.setShuffle(if (on) 1 else 0, null) }, shuffle::replace)
            // never prepared, so nothing has to exist or make a sound
            player.setMediaItems(listOf("a", "b", "c", "d", "e").map { MediaItem.Builder().setMediaId(it).setUri("file:///none/$it.wav").build() }, 2, 1_000)
        }
        try {
            assertTrue(host.status().clearKeepsSong)
            repeat(2) {
                host.execute(ConnectCommand.Clear)
                val status = host.status()
                assertEquals(listOf("a", "b", "c"), status.queue.map { it.id })
                assertEquals("c", status.current?.id)
            }
        } finally {
            instrumentation.runOnMainSync { host.close(); player.release() }
        }
    }
}
