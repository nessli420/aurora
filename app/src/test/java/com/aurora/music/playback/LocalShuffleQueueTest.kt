package com.aurora.music.playback

import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class LocalShuffleQueueTest {
    @Test fun aQueueFromAnotherDeviceKeepsItsOrderAfterAShuffledOne() {
        var ids = listOf<String>()
        var index = 0
        var position = 0L
        var shuffled = false
        fun ids(items: Any?) = (items as List<*>).map { (it as MediaItem).mediaId }
        val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, args ->
            when (method.name) {
                "getMediaItemCount" -> ids.size
                "getMediaItemAt" -> MediaItem.Builder().setMediaId(ids[args[0] as Int]).build()
                "getCurrentMediaItemIndex" -> index
                "getShuffleModeEnabled" -> shuffled
                "setShuffleModeEnabled" -> { shuffled = args[0] as Boolean; null }
                "setMediaItems" -> { ids = ids(args[0]); index = args[1] as Int; position = args[2] as Long; null }
                "replaceMediaItems" -> {
                    val (from, to) = args[0] as Int to args[1] as Int
                    val put = ids(args[2])
                    ids = ids.take(from) + put + ids.drop(to)
                    if (to <= index) index += put.size - (to - from)
                    null
                }
                "setShuffleOrder" -> null
                else -> error(method.name)
            }
        } as ExoPlayer
        fun items(vararg ids: String) = ids.map { MediaItem.Builder().setMediaId(it).build() }
        val queue = LocalShuffleQueue { player }
        queue.replace(items("a", "b", "c", "d", "e"), 2, 0)
        queue.setShuffle(1, null)
        assertEquals(listOf("a", "b", "c", "d", "e"), queue.originalOrder)
        queue.replace(items("x", "e", "y", "a"), 2, 4_000)
        assertFalse(shuffled)
        assertNull(queue.originalOrder)
        // asking for no shuffle once more must not sort the shared songs to the front
        queue.setShuffle(0, null)
        assertEquals(listOf("x", "e", "y", "a"), ids)
        assertEquals("y", ids[index])
        assertEquals(4_000L, position)
    }

    @Test fun restoresOriginalOrderWithDuplicatesAndTracksAddedWhileShuffled() {
        val queue = listOf("c", "a", "x", "b", "a")
        val original = listOf("a", "b", "removed", "c", "a")
        assertEquals(listOf(1, 3, 0, 4, 2), LocalShuffleQueue.restoredOrder(queue, original))
    }

    @Test fun aCopyPickedToPlayNextStaysNextAndNeverTakesTheListsPlace() {
        val queue = listOf("d", "b", "c", "x", "a", "c", "last")
        val order = LocalShuffleQueue.restoredOrder(queue, listOf("a", "b", "c", "d"), current = 1) { it in listOf(2, 3, 6) }
        assertEquals(listOf(4, 1, 2, 3, 5, 0, 6), order)
    }

    @Test fun restoringAHugeQueueStaysLinear() {
        val original = List(50_000) { "t$it" }
        val queue = original.shuffled()
        val started = System.nanoTime()
        val order = LocalShuffleQueue.restoredOrder(queue, original)
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(original, order.map(queue::get))
        assertTrue("restoring 50k tracks took ${tookMs}ms", tookMs < 2_000)
    }
}
