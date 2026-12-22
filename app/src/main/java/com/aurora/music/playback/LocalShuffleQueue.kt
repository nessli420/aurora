package com.aurora.music.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import com.aurora.music.data.QueueFill

// crossfade swaps decks, so always act on the live one
@UnstableApi
internal class LocalShuffleQueue(private val live: () -> ExoPlayer) {
    var originalOrder: List<String>? = null

    private val waiting = ArrayList<MediaItem>()
    private var waitingFor: String? = null

    fun setShuffle(target: Int, providedOrder: List<String>?) {
        val player = live()
        val enable = when (target) {
            1 -> true
            0 -> false
            else -> !player.shuffleModeEnabled
        }
        if (providedOrder == null && enable == player.shuffleModeEnabled && enable == (originalOrder != null)) return

        if (enable && providedOrder != null) {
            originalOrder = providedOrder
            neutralize(player)
            return
        }
        if (enable) {
            val items = items(player)
            originalOrder = items.map { it.mediaId }
            if (items.size > 1) {
                val current = player.currentMediaItemIndex
                arrange(player, emptyList(), items.filterIndexed { i, _ -> i != current }.shuffled())
            }
            neutralize(player)
        } else {
            val original = providedOrder ?: originalOrder
            if (original != null) {
                val items = items(player)
                val order = restoredOrder(items.map { it.mediaId }, original, player.currentMediaItemIndex) { items[it].queueToken() == null }
                val at = order.indexOf(player.currentMediaItemIndex)
                if (at >= 0) arrange(player, order.subList(0, at).map(items::get), order.subList(at + 1, order.size).map(items::get))
            }
            player.shuffleModeEnabled = false
            originalOrder = null
        }
    }

    // a queue from another device comes in its own order, what shuffle remembers of the old one must not rearrange it
    fun replace(items: List<MediaItem>, start: Int, positionMs: Long) {
        val player = live()
        originalOrder = null
        player.shuffleModeEnabled = false
        player.setMediaItems(items, start, positionMs)
    }

    // takes these songs out of what's still to come, by id, so a reorder in between can't point it at the wrong ones
    fun dropAhead(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val player = live()
        val drop = ids.toHashSet()
        for (i in player.mediaItemCount - 1 downTo player.currentMediaItemIndex + 1) {
            if (player.getMediaItemAt(i).mediaId in drop) player.removeMediaItem(i)
        }
    }

    /**
     * Takes in more songs of a list that is still loading, in the list's own order. While shuffled they are mixed into what is still to come,
     * which rebuilds all of that, so with [more] of them on the way they wait here for those.
     */
    fun fill(items: List<MediaItem>, token: String, before: Boolean, more: Boolean, listed: (MediaItem) -> Boolean = { it.queueToken() == token }) {
        if (waitingFor != token) waiting.clear()
        waitingFor = token
        waiting.addAll(if (before) 0 else waiting.size, items)
        if (more) return
        val songs = waiting.toList()
        waiting.clear()
        val player = live()
        val order = originalOrder ?: return player.addToList(songs, before, listed)
        val ahead = QueueFill.ahead(player.mediaItemCount, player.currentMediaItemIndex) { listed(player.getMediaItemAt(it)) } ?: return
        player.replaceMediaItems(ahead.first, ahead.last + 1, QueueFill.mix(ahead.map(player::getMediaItemAt), songs))
        val ids = songs.map { it.mediaId }
        originalOrder = if (before) ids + order else order + ids
    }

    // the queue itself is in shuffled order, so the player must not shuffle it once more, nor the one an empty player gets next
    private fun neutralize(player: ExoPlayer) {
        player.shuffleModeEnabled = true
        runCatching { player.setShuffleOrder(ShuffleOrder.UnshuffledShuffleOrder(player.mediaItemCount)) }
    }

    private fun items(player: ExoPlayer): List<MediaItem> = List(player.mediaItemCount, player::getMediaItemAt)

    // two timeline changes at most, every change republishes the whole queue
    fun arrange(player: ExoPlayer, before: List<MediaItem>, after: List<MediaItem>) {
        val current = player.currentMediaItemIndex
        if (current + 1 < player.mediaItemCount || after.isNotEmpty()) player.replaceMediaItems(current + 1, player.mediaItemCount, after)
        if (current > 0 || before.isNotEmpty()) player.replaceMediaItems(0, current, before)
    }

    companion object {
        // a copy somebody [added] never takes the place of the list's own song
        fun restoredOrder(queue: List<String>, original: List<String>, current: Int = 0, added: (Int) -> Boolean = { false }): List<Int> {
            val unused = queue.indices.sortedBy(added).groupByTo(HashMap(), queue::get)
            val places = arrayOfNulls<Int>(queue.size)
            original.forEachIndexed { place, id -> unused[id]?.removeFirstOrNull()?.let { places[it] = place } }
            return QueueFill.inOrder(queue.size, current, places::get)
        }
    }
}
