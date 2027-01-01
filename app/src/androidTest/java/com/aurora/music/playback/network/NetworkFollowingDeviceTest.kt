package com.aurora.music.playback.network

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** the queue on this side while the receiver goes from one song to the next by itself. */
@OptIn(UnstableApi::class)
class NetworkFollowingDeviceTest {
    @Test fun theQueueFollowsAReceiverThatGoesOnByItself() = runBlocking {
        val released = CopyOnWriteArrayList<String>()
        queue("a", "b", "c", released = released) { player, receiver ->
            val reasons = mutableListOf<Int>()
            onMain { player.addListener(object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { reasons += reason }
            }) }
            lined(receiver, "b")
            receiver.goOn()
            awaitMain("the second song") { player.currentMediaItemIndex == 1 }
            assertEquals(listOf(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO), onMain { reasons.toList() })
            assertTrue(onMain { player.playWhenReady && player.playbackState == Player.STATE_READY && player.currentPosition < 3_000 })
            assertEquals("the first file has done its part", listOf("a"), released.toList())
            lined(receiver, "c")
            receiver.goOn()
            awaitMain("the third song") { player.currentMediaItemIndex == 2 }
            assertEquals("nothing was sent again", listOf("a"), receiver.loaded.toList())
            receiver.position = 20_000; receiver.ended = true
            awaitMain("the end") { player.playbackState == Player.STATE_ENDED }
        }
    }

    @Test fun anEditTakesBackWhatNoLongerComesNext() = runBlocking {
        queue("a", "b", "c", "d") { player, receiver ->
            lined(receiver, "b")
            onMain { player.moveMediaItem(3, 1) }
            awaitMain("taken back") { receiver.next?.first != "b" }
            lined(receiver, "d")
            onMain { player.addMediaItem(1, item("e")) }
            lined(receiver, "e")
            onMain { player.removeMediaItem(1) }
            lined(receiver, "d")
            onMain { player.removeMediaItems(1, 4) }
            awaitMain("nothing is left") { receiver.next == null }
            onMain { player.repeatMode = Player.REPEAT_MODE_ONE; player.addMediaItem(item("f")) }
            delay(1_500)
            assertNull("a song that repeats is followed by none", receiver.next)
            onMain { player.repeatMode = Player.REPEAT_MODE_OFF }
            lined(receiver, "f")
            assertEquals(listOf("a"), receiver.loaded.toList())
            assertEquals(0, onMain { player.currentMediaItemIndex })
        }
    }

    @Test fun aSeekThatComesAfterTheSwitchStillMeansTheSongBefore() = runBlocking {
        queue("a", "b") { player, receiver ->
            lined(receiver, "b")
            onMain { receiver.goOn(); player.seekTo(3_000) }
            awaitMain("the first song is back") { receiver.loaded.toList() == listOf("a", "a") && receiver.playing }
            assertEquals(0, onMain { player.currentMediaItemIndex })
            assertTrue(receiver.position in 3_000..6_000)
            assertNull("and what follows is told again later", receiver.next)
        }
    }

    @Test fun aSongTakenBackTooLateIsReplacedByTheRightOne() = runBlocking {
        queue("a", "b", "c") { player, receiver ->
            lined(receiver, "b")
            receiver.deaf = true
            onMain { player.removeMediaItem(1) }
            delay(300)
            receiver.goOn()
            awaitMain("the right song") { receiver.loaded.toList() == listOf("a", "c") && player.currentMediaItem?.mediaId == "c" && receiver.playing }
        }
    }

    @Test fun skippingUsesTheFileThatWasLinedUp() = runBlocking {
        val rendered = CopyOnWriteArrayList<String>()
        queue("a", "b", "c", rendered = rendered) { player, receiver ->
            lined(receiver, "b")
            onMain { player.seekToNextMediaItem() }
            awaitMain("the second song") { receiver.loaded.toList() == listOf("a", "b") && receiver.playing }
            assertEquals(listOf("a", "b"), rendered.toList())
            assertNull(receiver.next)
        }
    }

    @Test fun nothingIsLinedUpWhileTheMusicStopsAfterThisSong() = runBlocking {
        var stops = false
        queue("a", "b", stops = { stops }) { player, receiver ->
            lined(receiver, "b")
            onMain { stops = true }
            awaitMain("taken back") { receiver.next == null }
            delay(1_500)
            assertNull(receiver.next)
            onMain { stops = false }
            lined(receiver, "b")
            assertEquals(0, onMain { player.currentMediaItemIndex })
        }
    }

    @Test fun aReceiverThatCannotDoItIsSentEachSongInItsTurn() = runBlocking {
        queue("a", "b", follows = false) { player, receiver ->
            receiver.position = 6_000
            awaitMain("asked") { receiver.asked >= 1 }
            receiver.position = 20_000; receiver.ended = true
            awaitMain("the second song") { receiver.loaded.toList() == listOf("a", "b") && player.currentMediaItemIndex == 1 && receiver.playing }
            assertTrue("it isn't asked for ever", receiver.asked <= 3)
        }
    }

    @Test fun aRefusedFormIsMadeAgainInASimplerOne() = runBlocking {
        val rendered = CopyOnWriteArrayList<String>()
        queue("a", "b", rendered = rendered, maxBits = 16) { player, receiver ->
            assertEquals(listOf("a", "a"), rendered.toList())
            assertEquals(16, onMain { player.sent }!!.audio.bits)
            lined(receiver, "b")
            assertEquals("the next song goes in the right form at once", listOf("a", "a", "b"), rendered.toList())
            assertNull(onMain { player.playerError })
        }
    }

    private suspend fun lined(receiver: Following, id: String) {
        receiver.position = 6_000
        awaitMain("$id is lined up") { receiver.next?.first == id }
    }

    private suspend fun queue(vararg ids: String, follows: Boolean = true, maxBits: Int = 24, rendered: MutableList<String> = mutableListOf(),
        released: MutableList<String> = mutableListOf(), stops: () -> Boolean = { false }, block: suspend (NetworkQueuePlayer, Following) -> Unit) {
        val receiver = Following(follows, maxBits)
        val player = onMain { NetworkQueuePlayer(receiver, { item ->
            rendered += item.mediaId
            NetworkMedia("http://127.0.0.1/${item.mediaId}/${rendered.size}", "audio/wav", 20_000, "Test", 1,
                SharedAudio("audio/wav", 48_000, receiver.bits, 2)) { released += item.mediaId }
        }, stopsAfterSong = stops) { _, _, _ -> } }
        try {
            onMain { player.setMediaItems(ids.map(::item)); player.prepare(); player.play() }
            awaitMain("the first song") { receiver.playing && player.playbackState == Player.STATE_READY }
            block(player, receiver)
        } finally { player.shutdown(); onMain { player.release() } }
    }

    private class Following(private val follows: Boolean, private val maxBits: Int) : NetworkReceiver {
        override val name = "Test receiver"
        override val kind = "Test"
        override val host = "127.0.0.1"
        val loaded = CopyOnWriteArrayList<String>()
        @Volatile var bits = 24
        @Volatile var next: Pair<String, String>? = null
        @Volatile var url: String? = null
        @Volatile var playing = false
        @Volatile var ended = false
        // what is taken back arrives too late
        @Volatile var deaf = false
        @Volatile var asked = 0
        private var base = 0L
        private var since = 0L
        var position: Long
            @Synchronized get() = base + if (playing) SystemClock.elapsedRealtime() - since else 0
            @Synchronized set(value) { base = value; since = SystemClock.elapsedRealtime() }

        fun goOn() { url = checkNotNull(next).second; next = null; position = 0 }
        override suspend fun load(item: MediaItem, media: NetworkMedia, positionMs: Long) {
            if (media.audio.bits > maxBits) throw UnplayableSongException("Test receiver takes $maxBits bits.")
            loaded += item.mediaId
            url = media.url; next = null; playing = false; ended = false; position = positionMs
        }
        override suspend fun refuse(media: NetworkMedia, error: Exception?): Boolean {
            if (media.audio.bits <= maxBits) return false
            bits = maxBits
            return true
        }
        override suspend fun follow(item: MediaItem?, media: NetworkMedia?): Boolean {
            if (item == null || media == null) { if (!deaf) next = null; return true }
            asked++
            if (follows) next = item.mediaId to media.url
            return follows
        }
        override suspend fun playing(value: Boolean) { position = position; playing = value }
        override suspend fun seek(positionMs: Long) { position = positionMs }
        override suspend fun volume(value: Float) = Unit
        override suspend fun status() = NetworkReceiverState(playing && !ended, position, 20_000, ended, .3f,
            playing.takeIf { !ended }, url = url)
        override suspend fun stop() { playing = false }
    }

    private fun item(id: String) = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(id).build()).build()
    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main.immediate) { block() }
    private suspend fun awaitMain(stage: String, condition: () -> Boolean) {
        try { withTimeout(8_000) { while (!onMain(condition)) delay(25) } }
        catch (error: TimeoutCancellationException) { throw AssertionError("Timed out: $stage", error) }
    }
}
