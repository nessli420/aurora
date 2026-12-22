package com.aurora.music.playback

import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class LocalShuffleQueueFillTest {
    private var ids = listOf<String>()
    private var index = 0
    private var shuffled = false
    private var changes = 0

    private val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, args ->
        fun ids(items: Any?) = (items as List<*>).map { (it as MediaItem).mediaId }
        fun put(from: Int, to: Int, items: Any?) {
            changes++
            ids = ids.take(from) + ids(items) + ids.drop(to)
            if (to <= index) index += ids(items).size - (to - from)
        }
        when (method.name) {
            "getMediaItemCount" -> ids.size
            "getMediaItemAt" -> item(ids[args[0] as Int])
            "getCurrentMediaItemIndex" -> index
            "getShuffleModeEnabled" -> shuffled
            "setShuffleModeEnabled" -> { shuffled = args[0] as Boolean; null }
            "addMediaItems" -> { put(args[0] as Int, args[0] as Int, args[1]); null }
            "replaceMediaItems" -> { put(args[0] as Int, args[1] as Int, args[2]); null }
            "setShuffleOrder" -> null
            else -> error(method.name)
        }
    } as ExoPlayer
    private val queue = LocalShuffleQueue { player }

    private fun item(id: String) = MediaItem.Builder().setMediaId(id).build()
    private fun fill(songs: IntRange, before: Boolean = false, more: Boolean = false, token: String = "list") =
        queue.fill(songs.map { item("$it") }, token, before, more) { it.mediaId.toIntOrNull() != null }

    @Test fun inOrderTheRestFollowsTheListAndLeavesWhatWasAddedAlone() {
        ids = listOf("3", "next", "4", "5", "last")
        fill(6..7)
        fill(0..2, before = true)
        assertEquals(listOf("0", "1", "2", "3", "next", "4", "5", "6", "7", "last"), ids)
        assertEquals("the same song plays on", "3", ids[index])
    }

    @Test fun shuffledTheRestIsMixedInAndUnshufflingPutsEverythingInOrder() {
        ids = List(100) { "$it" }
        index = 40
        queue.setShuffle(1, null)
        val now = ids.take(2)
        ids = ids + "last"
        fill(100..999)
        assertEquals("what plays now and next stays", now, ids.take(2))
        assertEquals("last", ids.last())
        assertTrue("songs that came later are among the first", ids.subList(2, 100).count { it.toInt() >= 100 } > 50)
        fill(1_000..1_099, before = true)
        queue.setShuffle(0, null)
        assertEquals((1_000..1_099).map { "$it" } + List(1_000) { "$it" } + "last", ids)
        assertEquals(now.first(), ids[index])
    }

    @Test fun aLargeDeliveryChangesTheQueueOnce() {
        ids = List(100) { "$it" }
        queue.setShuffle(1, null)
        changes = 0
        fill(100..199, more = true)
        fill(200..299, more = true)
        assertEquals(0, changes)
        fill(300..310)
        assertEquals(1, changes)
        assertEquals(311, ids.toSet().size)
        // those before the list come nearest first
        fill(-10..-1, before = true, more = true)
        fill(-20..-11, before = true)
        // shuffle can go off in the middle of one
        fill(311..320, more = true)
        queue.setShuffle(0, null)
        fill(321..330)
        assertEquals((-20..330).map { "$it" }, ids)
    }

    @Test fun whatAnOlderQueueWasStillWaitingForIsDropped() {
        ids = listOf("0", "1")
        fill(2..5, more = true, token = "older")
        fill(6..7)
        assertEquals(listOf("0", "1", "6", "7"), ids)
    }
}
