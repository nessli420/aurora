package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy

class RestoredShuffleTest {
    // like exoplayer, which has a random order from the start and adds the songs it gets to that
    private var order: ShuffleOrder = ShuffleOrder.DefaultShuffleOrder(0, 7)
    private var shuffled = false
    private val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, args ->
        when (method.name) {
            "getMediaItemCount" -> order.length
            "getShuffleModeEnabled" -> shuffled
            "setShuffleModeEnabled" -> { shuffled = args[0] as Boolean; null }
            "setShuffleOrder" -> { order = args[0] as ShuffleOrder; null }
            else -> error("unexpected ${method.name}")
        }
    } as ExoPlayer

    @Test fun aShuffledQueueComesBackInItsSavedOrder() {
        LocalShuffleQueue { player }.setShuffle(1, List(8) { "$it" })
        order = order.cloneAndInsert(0, 8)
        // a widget button moves on before the player has reported the new queue
        assertEquals(List(7) { it + 1 } + C.INDEX_UNSET, List(8, order::getNextIndex))
        assertEquals(listOf(C.INDEX_UNSET) + List(7) { it }, List(8, order::getPreviousIndex))
    }
}
