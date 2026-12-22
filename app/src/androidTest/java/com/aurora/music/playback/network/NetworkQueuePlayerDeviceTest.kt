package com.aurora.music.playback.network

import androidx.annotation.OptIn
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.R
import com.aurora.music.playback.PlaybackService
import com.aurora.music.playback.addToList
import com.aurora.music.playback.network.endpoint.RendererException
import com.aurora.music.playback.queueToken
import com.aurora.music.playback.withExtras
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.UUID

@OptIn(UnstableApi::class)
class NetworkQueuePlayerDeviceTest {
    @Test fun scopedAudioReachesReceiverAndVolumeIsNeverResetOnLoad() = runBlocking {
        fixture { server, file ->
            val receiver = FakeReceiver()
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems(listOf(item("same", "First"), item("same", "Second"))); player.prepare() }
                awaitMain { player.playbackState == Player.STATE_READY }
                assertArrayEquals(file.readBytes(), receiver.captured.single())
                assertTrue(receiver.volumeWrites.isEmpty())
                awaitMain { player.isCommandAvailable(Player.COMMAND_GET_VOLUME) }
                assertEquals(.27f, onMain { player.volume }, .001f)
                onMain { player.play(); player.seekTo(3_500); player.pause() }
                awaitMain { !receiver.playing && receiver.position == 3_500L }
                onMain {
                    player.shuffle(1, listOf("same", "same"))
                    player.shuffle(0, null)
                    assertEquals("First", player.getMediaItemAt(0).mediaMetadata.title.toString())
                    assertEquals("Second", player.getMediaItemAt(1).mediaMetadata.title.toString())
                    player.setVolume(.4f)
                }
                awaitMain { receiver.volumeWrites == listOf(.4f) }
                onMain { player.seekTo(1, 0) }
                awaitMain { receiver.loaded.size == 2 && player.playbackState == Player.STATE_READY }
                assertEquals(listOf(.4f), receiver.volumeWrites)
                onMain { player.clearMediaItems() }
                awaitMain { server.stats.activeGrants == 0 && !receiver.playing }
                assertEquals(0, onMain { player.mediaItemCount })
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun deviceVolumeUsesReceiverStepsAndUnsupportedRoutesRemainFixed() = runBlocking {
        fixture { server, file ->
            val receiver = FakeReceiver().apply { steps = 15; level = 4f / 15 }
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, _ -> } }
            try {
                onMain {
                    assertEquals(DeviceInfo.PLAYBACK_TYPE_REMOTE, player.deviceInfo.playbackType)
                    assertEquals(0, player.deviceInfo.maxVolume)
                    assertFalse(player.isCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS))
                    player.increaseDeviceVolume(0)
                    player.setMediaItem(item("volume")); player.prepare()
                }
                awaitMain("observed receiver device volume") { player.isCommandAvailable(Player.COMMAND_GET_DEVICE_VOLUME) }
                assertTrue(receiver.volumeWrites.isEmpty())
                onMain {
                    assertEquals(15, player.deviceInfo.maxVolume)
                    assertEquals(4, player.deviceVolume)
                    player.increaseDeviceVolume(0)
                }
                awaitMain { receiver.level == 5f / 15 }
                onMain { player.decreaseDeviceVolume(0) }
                awaitMain { receiver.level == 4f / 15 }
                onMain { player.setDeviceVolume(100, 0); player.increaseDeviceVolume(0) }
                awaitMain { receiver.level == 1f && player.deviceVolume == 15 }
                onMain { player.setDeviceVolume(0, 0); player.decreaseDeviceVolume(0) }
                awaitMain { receiver.level == 0f && player.deviceVolume == 0 && player.isDeviceMuted }
                onMain { player.setDeviceVolume(7, 0); player.setDeviceMuted(true, 0) }
                awaitMain { receiver.level == 0f && player.isDeviceMuted }
                onMain { player.setDeviceMuted(false, 0) }
                awaitMain { receiver.level == 7f / 15 && player.deviceVolume == 7 && !player.isDeviceMuted }
                onMain { receiver.volumeSupported = false }
                awaitMain("fixed remote output") {
                    player.deviceInfo.maxVolume == 0 && !player.isCommandAvailable(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS) &&
                        !player.isCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS) &&
                        !player.isCommandAvailable(Player.COMMAND_SET_VOLUME)
                }
                val writes = receiver.volumeWrites.size
                onMain {
                    assertEquals(DeviceInfo.PLAYBACK_TYPE_REMOTE, player.deviceInfo.playbackType)
                    player.setDeviceVolume(10, 0); player.increaseDeviceVolume(0); player.setDeviceMuted(true, 0); player.volume = .9f
                }
                assertEquals(writes, receiver.volumeWrites.size)
                onMain { receiver.volumeSupported = true; receiver.steps = 0 }
                awaitMain { player.isCommandAvailable(Player.COMMAND_GET_VOLUME) }
                assertFalse(onMain { player.isCommandAvailable(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS) })
                assertEquals(0, onMain { player.deviceInfo.maxVolume })
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun seekAndPauseDuringReceiverLoadUseTheLatestIntent() = runBlocking {
        fixture { server, file ->
            val gate = CompletableDeferred<Unit>()
            val entered = CompletableDeferred<Unit>()
            val receiver = FakeReceiver().apply { loadAction = { entered.complete(Unit); gate.await() } }
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItem(item("first")); player.play() }
                entered.await()
                onMain { player.seekTo(4_200); player.pause() }
                gate.complete(Unit)
                awaitMain { player.playbackState == Player.STATE_READY }
                assertEquals(4_200L, receiver.position)
                assertFalse(receiver.playing)
                assertFalse(onMain { player.playWhenReady })
                assertEquals(listOf(4_200L), receiver.seeks)
            } finally { gate.complete(Unit); player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun staleStatusCannotUndoPauseSeekOrBufferingIntent() = runBlocking {
        fixture { server, file ->
            val receiver = FakeReceiver()
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItem(item("first")); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY && receiver.playing }
                val entered = CompletableDeferred<Unit>()
                val gate = CompletableDeferred<Unit>()
                onMain { receiver.statusAction = { entered.complete(Unit); gate.await() } }
                entered.await()
                onMain { player.pause(); player.seekTo(9_000) }
                gate.complete(Unit)
                awaitMain { !receiver.playing && receiver.position == 9_000L }
                assertFalse(onMain { player.playWhenReady })
                assertEquals(9_000L, onMain { player.currentPosition })
                onMain { receiver.statusAction = null; receiver.buffering = true; player.play() }
                awaitMain { player.playbackState == Player.STATE_BUFFERING }
                assertTrue(onMain { player.playWhenReady })
                onMain { receiver.buffering = false }
                awaitMain { player.playbackState == Player.STATE_READY }
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun canceledRenderingCannotLoadAnOldTrackOrLeakItsGrant() = runBlocking {
        fixture { server, file ->
            val receiver = FakeReceiver()
            val entered = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val player = onMain { NetworkQueuePlayer(receiver, { track ->
                if (track.mediaId == "old") withContext(NonCancellable) { entered.complete(Unit); gate.await() }
                shared(server, file)
            }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItem(item("old")); player.play() }
                entered.await()
                onMain { player.setMediaItem(item("new")) }
                gate.complete(Unit)
                awaitMain { player.playbackState == Player.STATE_READY && receiver.loaded.isNotEmpty() }
                assertEquals(listOf("new"), receiver.loaded)
                assertEquals(1, server.stats.activeGrants)
            } finally { gate.complete(Unit); player.shutdown(); onMain { player.release() } }
            assertEquals(0, server.stats.activeGrants)
        }
    }

    @Test fun concurrentShutdownWaitsForLateLoadThenStopsAndRevokes() = runBlocking {
        fixture { server, file ->
            val entered = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val receiver = FakeReceiver().apply {
                loadAction = { withContext(NonCancellable) { entered.complete(Unit); gate.await(); playing = true } }
            }
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, _ -> } }
            onMain { player.setMediaItem(item("first")); player.play() }
            entered.await()
            val first = async { player.shutdown() }
            val second = async { player.shutdown() }
            delay(100)
            assertFalse(first.isCompleted)
            gate.complete(Unit)
            withTimeout(4_000) { first.await(); second.await() }
            assertFalse(receiver.playing)
            assertEquals(0, server.stats.activeGrants)
            assertEquals("stop", receiver.events.last())
            onMain { player.release() }
            awaitMain { receiver.closed }
        }
    }

    @Test fun eosRepeatRecoveryAndUnsupportedVolumeKeepWorking() = runBlocking {
        fixture { server, file ->
            val receiver = FakeReceiver().apply { volumeSupported = false }
            var attempts = 0
            val player = onMain { NetworkQueuePlayer(receiver, {
                if (attempts++ == 0) throw NetworkOutputException("Test source unavailable.")
                shared(server, file)
            }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems(listOf(item("first"), item("second"))) }
                awaitMain { player.playerError != null }
                onMain { player.prepare() }
                awaitMain { player.playbackState == Player.STATE_READY }
                assertFalse(onMain { player.isCommandAvailable(Player.COMMAND_SET_VOLUME) })
                assertTrue(receiver.volumeWrites.isEmpty())
                onMain { player.play(); player.repeatMode = Player.REPEAT_MODE_ONE; receiver.finished = true }
                awaitMain { receiver.loaded.size == 2 }
                assertEquals(listOf("first", "first"), receiver.loaded)
                onMain { player.repeatMode = Player.REPEAT_MODE_OFF; receiver.finished = true }
                awaitMain { receiver.loaded.size == 3 }
                assertEquals("second", receiver.loaded.last())
                onMain { receiver.finished = true }
                awaitMain { player.playbackState == Player.STATE_ENDED }
                onMain { player.play() }
                awaitMain { receiver.loaded.size == 4 && player.playbackState == Player.STATE_READY }
                assertEquals(0L, receiver.position)
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun receiverOwnsWholeQueueAndCachedControlsPreserveDuplicateOccurrences() = runBlocking {
        fixture { server, file ->
            val receiver = FakeQueueReceiver()
            var renders = 0
            val player = onMain { NetworkQueuePlayer(receiver, { renders++; shared(server, file) }) { _, _, _ -> } }
            try {
                onMain {
                    player.repeatMode = Player.REPEAT_MODE_ALL
                    player.setMediaItems(listOf(item("same", "First"), item("same", "Second"), item("third")), 1, 2_200)
                    player.play()
                }
                awaitMain { player.playbackState == Player.STATE_READY }
                assertEquals(3, renders)
                assertEquals(1, receiver.loads)
                assertEquals(3, receiver.ids.distinct().size)
                assertEquals(3, receiver.captured.size)
                assertEquals(0, server.stats.activeGrants)
                assertEquals(1, receiver.index)
                assertEquals(2_200L, receiver.position)
                assertEquals(Player.REPEAT_MODE_ALL, receiver.repeatMode)
                onMain { receiver.index = 2; receiver.position = 700; receiver.repeatMode = Player.REPEAT_MODE_ONE }
                awaitMain("receiver advance and repeat") { player.currentMediaItemIndex == 2 && player.currentPosition in 700L..1_500L && player.repeatMode == Player.REPEAT_MODE_ONE }
                onMain { player.seekTo(0, 900); player.pause() }
                awaitMain("cached seek and pause") { receiver.index == 0 && receiver.position == 900L && !receiver.playing }
                val original = receiver.ids.toList()
                onMain {
                    player.shuffle(1, listOf("same", "same", "third"))
                    player.shuffle(0, null)
                    player.moveMediaItem(2, 0)
                }
                awaitMain("cached shuffle restore and move") { receiver.ids == listOf(original[2], original[0], original[1]) }
                assertEquals("First", onMain { player.currentMediaItem?.mediaMetadata?.title.toString() })
                onMain { player.removeMediaItem(1) }
                awaitMain("remove current occurrence") { receiver.ids == listOf(original[2], original[1]) && receiver.index == 1 && receiver.position == 0L }
                assertEquals("Second", onMain { player.currentMediaItem?.mediaMetadata?.title.toString() })
                onMain { player.repeatMode = Player.REPEAT_MODE_OFF; receiver.finished = true; receiver.playing = false }
                awaitMain("receiver queue ended") { player.playbackState == Player.STATE_ENDED }
                onMain { player.play() }
                awaitMain("restart ended receiver queue") { receiver.playing && !receiver.finished && player.playbackState == Player.STATE_READY }
                assertEquals(3, renders)
                assertEquals(1, receiver.loads)
                onMain { player.clearMediaItems() }
                awaitMain("clear cached queue") { receiver.ids.isEmpty() && !receiver.playing }
                assertEquals(0, server.stats.activeGrants)
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun staleOwnedStatusCannotRestoreRemovedEntriesOrOldControls() = runBlocking {
        fixture { server, file ->
            val receiver = FakeQueueReceiver()
            val entered = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems(listOf(item("first"), item("second"), item("third"))); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY }
                onMain { receiver.statusAction = { entered.complete(Unit); gate.await() } }
                entered.await()
                onMain {
                    player.removeMediaItem(0)
                    player.seekTo(1, 3_500)
                    player.repeatMode = Player.REPEAT_MODE_ALL
                    player.pause()
                }
                gate.complete(Unit)
                awaitMain { receiver.ids.size == 2 && receiver.index == 1 && receiver.position == 3_500L && !receiver.playing }
                onMain { receiver.statusAction = null }
                awaitMain { player.currentMediaItemIndex == 1 && player.currentPosition == 3_500L && player.repeatMode == Player.REPEAT_MODE_ALL }
                assertNull(onMain { player.playerError })
                assertFalse(onMain { player.playWhenReady })
                assertEquals(listOf("second", "third"), onMain { (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId } })
                assertEquals(1, receiver.loads)
            } finally { gate.complete(Unit); player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun ownedQueueLimitsAndPreparationFailureReleaseEveryGrant() = runBlocking {
        fixture { server, file ->
            val receiver = FakeQueueReceiver()
            var renders = 0
            var oversized = true
            val player = onMain { NetworkQueuePlayer(receiver, {
                renders++
                if (!oversized && it.mediaId == "bad") throw NetworkOutputException("Test source unavailable.")
                shared(server, file, if (oversized) 257L * 1024 * 1024 else file.length())
            }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems((0..100).map { item("track-$it") }); player.prepare(); player.play() }
                awaitMain { player.playerError?.message?.contains("100 tracks") == true }
                assertEquals(0, renders)
                onMain { player.setMediaItems(listOf(item("first"), item("second"))) }
                awaitMain { player.playerError?.message?.contains("512 MB") == true && server.stats.activeGrants == 0 }
                assertEquals(0, receiver.loads)
                onMain { oversized = false; player.setMediaItems(listOf(item("first"), item("bad"))) }
                awaitMain { player.playerError?.message == "Test source unavailable." && server.stats.activeGrants == 0 }
                assertEquals(0, receiver.loads)
                onMain { player.setMediaItems(listOf(item("recovered"))); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY && receiver.playing && server.stats.activeGrants == 0 }
                assertEquals(1, receiver.loads)
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun removingAndMovingDuringRemoteReorderKeepsTheIntendedTrack() = runBlocking {
        fixture { server, file ->
            val receiver = FakeQueueReceiver()
            val entered = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems(listOf(item("first"), item("second"), item("third"))) }
                awaitMain { player.playbackState == Player.STATE_READY }
                val expected = receiver.ids[1]
                onMain {
                    receiver.reorderAction = { entered.complete(Unit); gate.await() }
                    player.removeMediaItem(0)
                }
                entered.await()
                onMain { player.moveMediaItem(0, 1); receiver.reorderAction = null }
                gate.complete(Unit)
                awaitMain { receiver.ids[receiver.index] == expected && receiver.index == 1 }
                awaitMain { player.currentMediaItemIndex == 1 && player.currentMediaItem?.mediaId == "second" }
                assertEquals(1, receiver.loads)
            } finally { gate.complete(Unit); player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun canceledWholeQueuePreparationNeverCommitsAndReleasesPartialFiles() = runBlocking {
        fixture { server, file ->
            val receiver = FakeQueueReceiver()
            val entered = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val player = onMain { NetworkQueuePlayer(receiver, { track ->
                val prepared = shared(server, file)
                if (track.mediaId == "late") withContext(NonCancellable) { entered.complete(Unit); gate.await() }
                prepared
            }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems(listOf(item("old"), item("late"))); player.play() }
                entered.await()
                assertEquals(2, server.stats.activeGrants)
                onMain { player.setMediaItems(listOf(item("new"))) }
                gate.complete(Unit)
                awaitMain { player.playbackState == Player.STATE_READY && receiver.loads == 1 && server.stats.activeGrants == 0 }
                assertEquals(listOf("new"), receiver.loadedTitles)
            } finally { gate.complete(Unit); player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun thePhoneIsKeptAwakeWhileTheReceiverNeedsItAndNoLonger() = runBlocking {
        fixture { server, file ->
            val receiver = FakeReceiver()
            val awake = mutableListOf<Boolean>()
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }, keepAwake = { awake += it }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems(listOf(item("first"), item("second"))); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY && receiver.playing }
                assertEquals(listOf(true), onMain { awake.toList() })
                onMain { player.pause() }
                awaitMain("let go after a pause") { awake == listOf(true, false) }
                onMain { player.play(); receiver.finished = true }
                awaitMain("second song") { receiver.loaded.size == 2 && player.playbackState == Player.STATE_READY }
                assertEquals("held from one song to the next", listOf(true, false, true), onMain { awake.toList() })
                onMain { receiver.finished = true }
                awaitMain("let go at the end") { player.playbackState == Player.STATE_ENDED && !awake.last() }
                onMain { player.play() }
                awaitMain("held again") { receiver.loaded.size == 3 && player.playbackState == Player.STATE_READY && awake.last() }
                onMain { receiver.statusAction = { throw NetworkOutputException("Test receiver gone.") } }
                awaitMain("let go after a failure") { player.playerError != null && !awake.last() }
            } finally { player.shutdown(); onMain { player.release() } }
            assertFalse(awake.last())
        }
        onMain { NetworkAwake(InstrumentationRegistry.getInstrumentation().targetContext).let { awake -> repeat(2) { awake(true); awake(true); awake(false); awake(false) } } }
    }

    @Test fun aMissedAnswerOrARefusedCommandDoesNotEndTheSession() = runBlocking {
        fixture { server, file ->
            val receiver = FakeReceiver()
            val errors = mutableListOf<String?>()
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, error -> errors += error } }
            try {
                onMain { player.setMediaItem(item("first")); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY && receiver.playing }
                var misses = 2
                onMain { receiver.position = 7_000; receiver.statusAction = { if (misses-- > 0) throw IOException("Test timeout.") } }
                awaitMain("asked again") { player.near(7_000) }
                assertNull(onMain { player.playerError })
                onMain { receiver.commandAction = { throw IOException("Test refusal.") }; player.seekTo(9_000) }
                awaitMain("the refusal is told") { errors.last() == "Test refusal." }
                awaitMain("and the real position comes back") { player.near(7_000) }
                assertNull(onMain { player.playerError })
                assertTrue(onMain { player.playWhenReady } && receiver.playing)
                onMain { receiver.commandAction = null; player.seekTo(8_000) }
                awaitMain("forgotten once a command works") { receiver.position == 8_000L && errors.last() == null }
                onMain { receiver.commandAction = { receiver.commandAction = null; throw IOException("Test refusal.") }; player.pause() }
                awaitMain("a pause refused while the speaker starts is asked again") { !receiver.playing }
                assertFalse(onMain { player.playWhenReady })
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun aSongThatCannotBeSentOrPlayedIsSkipped() = runBlocking {
        fixture { server, file ->
            val receiver = FakeReceiver()
            val skipped = mutableListOf<String>()
            val player = onMain { NetworkQueuePlayer(receiver, { track ->
                if (track.mediaId.startsWith("broken")) throw UnplayableSongException("Test format.")
                shared(server, file)
            }, skipped = { skipped += it.mediaId }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems(listOf("broken-1", "second", "broken-2", "refused", "last").map { item(it) }); player.play() }
                awaitMain("first song that works") { receiver.loaded == listOf("second") && receiver.playing }
                assertEquals(listOf("broken-1"), onMain { skipped.toList() })
                onMain { receiver.finished = true }
                awaitMain("the next one that works") { receiver.loaded == listOf("second", "refused") && player.playbackState == Player.STATE_READY }
                onMain { receiver.failed = true }
                awaitMain("after the receiver gave up on one") { receiver.loaded.last() == "last" && player.playbackState == Player.STATE_READY }
                assertEquals(listOf("broken-1", "broken-2", "refused"), onMain { skipped.toList() })
                assertNull(onMain { player.playerError })
                onMain { player.setMediaItem(item("broken-3")) }
                awaitMain("nothing left to play") { player.playerError?.message == "Test format." }
            } finally { player.shutdown(); onMain { player.release() } }
            assertEquals(0, server.stats.activeGrants)
        }
    }

    @Test fun theNextSongIsMadeReadyWhileThisOnePlays() = runBlocking {
        fixture { server, file ->
            val receiver = FakeReceiver()
            val rendered = mutableListOf<String>()
            val player = onMain { NetworkQueuePlayer(receiver, { rendered += it.mediaId; shared(server, file) }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems(listOf(item("first"), item("second"), item("third"))); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY && receiver.playing }
                delay(1_600)
                assertEquals("not for a song that may only be skipped through", listOf("first"), onMain { rendered.toList() })
                onMain { receiver.position = 6_000 }
                awaitMain("next song") { rendered == listOf("first", "second") && server.stats.activeGrants == 2 }
                onMain { player.moveMediaItem(2, 1) }
                awaitMain("another one took its place") { rendered == listOf("first", "second", "third") && server.stats.activeGrants == 2 }
                onMain { receiver.finished = true }
                awaitMain { receiver.loaded == listOf("first", "third") && player.playbackState == Player.STATE_READY }
                assertEquals(3, onMain { rendered.size })
                assertEquals(1, server.stats.activeGrants)
            } finally { player.shutdown(); onMain { player.release() } }
            assertEquals(0, server.stats.activeGrants)
        }
    }

    @Test fun aSongThatEndsMovesOnByItselfAndATapDoesNot() = runBlocking {
        fixture { server, file ->
            val receiver = FakeReceiver()
            val reasons = mutableListOf<Int>()
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems(listOf(item("first"), item("second"), item("third"))); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY && receiver.playing }
                onMain {
                    player.addListener(object : Player.Listener {
                        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { reasons += reason }
                    })
                    receiver.position = 19_600
                }
                awaitMain("past the end between two answers") { player.currentPosition > 20_000 }
                onMain { receiver.position = 18_000 }
                awaitMain("an answer that lags behind") { player.near(18_000) }
                assertEquals("it doesn't start again", emptyList<Int>(), onMain { reasons.toList() })
                onMain { receiver.finished = true }
                awaitMain { receiver.loaded.size == 2 && player.playbackState == Player.STATE_READY }
                assertEquals(listOf(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO), onMain { reasons.toList() })
                onMain { player.seekToNextMediaItem() }
                awaitMain { receiver.loaded.size == 3 && player.playbackState == Player.STATE_READY }
                assertEquals(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, onMain { reasons.last() })
                onMain { player.repeatMode = Player.REPEAT_MODE_ONE; receiver.position = 12_000 }
                awaitMain { player.near(12_000) }
                onMain { receiver.finished = true }
                awaitMain { receiver.loaded == listOf("first", "second", "third", "third") && player.playbackState == Player.STATE_READY }
                assertEquals(listOf(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                    Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT), onMain { reasons.toList() })
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun aReceiverStoppedOverThereIsPausedHereAndPlaysOnWhereItWas() = runBlocking {
        fixture { server, file ->
            val receiver = FakeReceiver()
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems(listOf(item("first"), item("second"))); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY && receiver.playing }
                onMain { receiver.position = 7_000 }
                awaitMain { player.near(7_000) }
                onMain { receiver.stopped = true }
                awaitMain("paused here too") { !player.playWhenReady }
                assertEquals(0, onMain { player.currentMediaItemIndex })
                onMain { player.play() }
                awaitMain("sent again") { receiver.loaded == listOf("first", "first") && receiver.playing }
                assertEquals(7_000L, receiver.position)
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun removingThePlayingSongStartsTheNextOneAtItsBeginningEvenWhenStopIsRefused() = runBlocking {
        fixture { server, file ->
            val receiver = FakeReceiver().apply { stopAction = { throw IOException("Test stop refused.") } }
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems(listOf(item("first"), item("second")), 0, 6_000); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY && receiver.position == 6_000L }
                onMain { player.removeMediaItem(0) }
                awaitMain { receiver.loaded == listOf("first", "second") && player.playbackState == Player.STATE_READY }
                assertEquals(0L, receiver.position)
                assertTrue(receiver.playing)
            } finally { receiver.stopAction = null; player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun aQueueLongerThanAReceiverTakesIsCutAroundTheSongThatPlays() = runBlocking {
        fixture { server, file ->
            val receiver = FakeReceiver()
            val notices = mutableListOf<Int>()
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }, notice = { notices += it }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems((0 until 10_050).map { item("$it") }, 10_020, 0); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY && receiver.loaded == listOf("10020") }
                onMain {
                    assertEquals(10_000, player.mediaItemCount)
                    assertEquals("10049", player.getMediaItemAt(9_999).mediaId)
                    assertEquals(listOf(R.string.network_queue_long), notices)
                    player.addMediaItem(item("one more"))
                }
                delay(500)
                assertEquals(10_000, onMain { player.mediaItemCount })
                assertEquals(2, onMain { notices.size })
                assertTrue(receiver.playing)
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun songsAddedToAReceiversOwnQueueAreSentAloneWhileItPlays() = runBlocking {
        fixture { server, file ->
            val receiver = FakeQueueReceiver()
            val rendered = mutableListOf<String>()
            val player = onMain { NetworkQueuePlayer(receiver, { rendered += it.mediaId; shared(server, file) }) { _, _, _ -> } }
            fun titles() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
            try {
                onMain { player.setMediaItems(listOf(item("first"), item("second"))); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY && receiver.playing }
                val sent = receiver.ids
                onMain { player.addMediaItems(1, listOf(item("next"), item("after"))) }
                awaitMain("sorted in") { receiver.ids.size == 4 }
                assertEquals(listOf("first", "second", "next", "after"), onMain { rendered.toList() })
                assertEquals(listOf("first", "next", "after", "second"), onMain { titles() })
                assertEquals(sent, listOf(receiver.ids.first(), receiver.ids.last()))
                assertEquals(1, receiver.loads)
                assertEquals("the music never stopped", 0, receiver.pauses)
                assertEquals(0, server.stats.activeGrants)
                onMain { player.addMediaItem(item("tapped")); player.seekTo(4, 0) }
                awaitMain("plays as soon as it is there") {
                    receiver.ids.size == 5 && receiver.index == 4 && receiver.playing && player.playbackState == Player.STATE_READY
                }
                assertEquals("tapped", onMain { player.currentMediaItem?.mediaId })
                assertEquals(1, receiver.loads)
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun aRequestThatGotLostIsMadeAgainButNotForAnotherQueue() = runBlocking {
        fixture { server, file ->
            var lost = true
            val receiver = FakeQueueReceiver().apply { loadAction = { if (lost) { lost = false; throw IOException("Test loss.") } } }
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems(listOf(item("first"), item("second"))); player.play() }
                awaitMain("sent again") { player.playbackState == Player.STATE_READY && receiver.playing }
                assertNull(onMain { player.playerError })
                onMain { receiver.reorderAction = { receiver.reorderAction = null; throw IOException("Test loss.") }; player.moveMediaItem(1, 0) }
                awaitMain("lost on the way") { receiver.reorderAction == null }
                onMain { player.setMediaItems(listOf(item("new"), item("other"))) }
                awaitMain("the new queue plays") {
                    receiver.loadedTitles == listOf("new", "other") && receiver.playing && player.playbackState == Player.STATE_READY
                }
                assertEquals(0, receiver.index)
                assertEquals(0, server.stats.activeGrants)
                onMain {
                    receiver.loadAction = { throw RendererException("renderer_unreachable", "Out of reach.") }
                    player.setMediaItems(listOf(item("last")))
                }
                awaitMain("said why it gave up") { player.playerError?.message == "Out of reach." }
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun anOlderReceiverGetsTheAddedSongsWhenTheyAreUp() = runBlocking {
        fixture { server, file ->
            val receiver = FakeQueueReceiver().apply { appendable = false }
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems(listOf(item("first"))); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY && receiver.playing }
                onMain { player.addMediaItem(item("added")) }
                delay(1_600)
                assertEquals(1, receiver.loads)
                assertEquals(0, receiver.pauses)
                assertEquals(2, onMain { player.mediaItemCount })
                onMain { receiver.finished = true }
                awaitMain("the longer queue") { receiver.loads == 2 && receiver.playing && player.playbackState == Player.STATE_READY }
                assertEquals(2, receiver.ids.size)
                assertEquals(1, receiver.index)
                assertEquals("added", onMain { player.currentMediaItem?.mediaId })
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun moreSongsThanAReceiverKeepsLeaveItsQueueAlone() = runBlocking {
        fixture { server, file ->
            val receiver = FakeQueueReceiver()
            val notices = mutableListOf<Int>()
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }, notice = { notices += it }) { _, _, _ -> } }
            try {
                onMain { player.setMediaItems((1..99).map { item("song-$it") }); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY && receiver.playing }
                onMain { player.addMediaItems(listOf(item("one"), item("two"))) }
                delay(600)
                assertEquals(99, onMain { player.mediaItemCount })
                assertEquals(listOf(R.string.network_queue_full), onMain { notices.toList() })
                onMain { player.setMediaItems((0..100).map { item("other-$it") }) }
                delay(600)
                assertEquals("song-1", onMain { player.getMediaItemAt(0).mediaId })
                assertFalse(onMain { player.queueRejected })
                onMain { player.addMediaItem(item("last")) }
                awaitMain("the last one that fits") { receiver.ids.size == 100 }
                assertNull(onMain { player.playerError })
                assertEquals(1, receiver.loads)
                assertEquals(0, receiver.pauses)
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    private fun ofList(songs: IntRange) = songs.map { song -> item("s$song").withExtras { putString(PlaybackService.QUEUE_TOKEN, "list") } }
    private val isOfList = { item: MediaItem -> item.queueToken() == "list" }
    private fun Player.ids() = List(mediaItemCount) { getMediaItemAt(it).mediaId }

    @Test fun shuffleOnAReceiverMixesTheWholeListWhileItLoadsAndGoesBackToItsOrder() = runBlocking {
        fixture { server, file ->
            val player = onMain { NetworkQueuePlayer(FakeReceiver(), { shared(server, file) }) { _, _, _ -> } }
            try {
                onMain {
                    player.setMediaItems(ofList(0..119), 60, 0)
                    player.shuffle(1, null)
                    assertEquals(0, player.currentMediaItemIndex)
                    assertEquals("s60", player.currentMediaItem?.mediaId)
                    assertTrue("the songs before it are mixed in too", player.ids().drop(1).take(60).count { it.drop(1).toInt() < 60 } in 1..59)
                    player.addMediaItem(1, item("next"))
                    player.fill(ofList(120..239), before = false, isOfList)
                    player.fill(ofList(240..299), before = false, isOfList)
                    player.addMediaItem(item("pick"))
                    assertEquals(listOf("s60", "next"), player.ids().take(2))
                    assertTrue("what came later is mixed in", player.ids().drop(2).take(100).count { it.drop(1).toInt() >= 120 } > 25)
                    assertEquals(List(300) { "s$it" }, player.shuffleRestoreIds)
                    player.shuffle(0, null, drop = listOf("pick"))
                    assertEquals(List(61) { "s$it" } + "next" + List(239) { "s${61 + it}" }, player.ids())
                    assertEquals(60, player.currentMediaItemIndex)
                    assertFalse(player.shuffleModeEnabled)
                }
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun aListThatStartsShuffledOnAReceiverKnowsItsOrderBeforeAllOfItIsThere() = runBlocking {
        fixture { server, file ->
            val player = onMain { NetworkQueuePlayer(FakeReceiver(), { shared(server, file) }) { _, _, _ -> } }
            try {
                onMain {
                    val mixed = ofList(0..299).shuffled()
                    player.setMediaItems(mixed.take(120))
                    player.adoptShuffle(List(300) { "s$it" })
                    mixed.drop(120).chunked(120).forEach { player.addToList(it, before = false, isOfList) }
                    assertEquals(mixed.map { it.mediaId }, player.ids())
                    player.shuffle(-1, null)
                    assertEquals(List(300) { "s$it" }, player.ids())
                    assertEquals(mixed.first().mediaId, player.currentMediaItem?.mediaId)
                }
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    @Test fun aReceiverWithItsOwnQueueFollowsAShuffleThatIsStillLoading() = runBlocking {
        fixture { server, file ->
            val receiver = FakeQueueReceiver()
            val player = onMain { NetworkQueuePlayer(receiver, { shared(server, file) }) { _, _, _ -> } }
            fun entries() = List(player.mediaItemCount) { player.currentTimeline.getWindow(it, Timeline.Window()).uid }
            try {
                onMain { player.setMediaItems(ofList(0..9), 4, 0); player.play() }
                awaitMain { player.playbackState == Player.STATE_READY }
                onMain { player.shuffle(1, null); player.fill(ofList(10..19), before = false, isOfList) }
                awaitMain("the songs that came later") { receiver.ids.size == 20 && receiver.ids == entries() }
                assertEquals("s4", onMain { player.currentMediaItem?.mediaId })
                onMain { player.shuffle(0, null) }
                assertEquals(List(20) { "s$it" }, onMain { player.ids() })
                awaitMain("the list in order over there") { receiver.ids == entries() && receiver.index == 4 }
                assertEquals("nothing was sent twice", 1, receiver.loads)
            } finally { player.shutdown(); onMain { player.release() } }
        }
    }

    private class FakeQueueReceiver : NetworkReceiver {
        override val name = "Queue receiver"
        override val kind = "Aurora"
        override val host = "127.0.0.1"
        override val ownsQueue = true
        var ids = emptyList<String>()
        var index = 0
        var position = 0L
        var playing = false
        var repeatMode = Player.REPEAT_MODE_OFF
        var finished = false
        var loads = 0
        var loadedTitles = emptyList<String>()
        var loadAction: (suspend () -> Unit)? = null
        var statusAction: (suspend () -> Unit)? = null
        var reorderAction: (suspend () -> Unit)? = null
        var appendable = true
        var pauses = 0
        val captured = mutableListOf<ByteArray>()
        private val stock = mutableSetOf<String>()
        private suspend fun download(entry: ReceiverQueueItem) {
            captured += withContext(Dispatchers.IO) {
                val connection = URL(entry.media.url).openConnection() as HttpURLConnection
                connection.connectTimeout = 2_000; connection.readTimeout = 2_000
                try { connection.inputStream.use { it.readBytes() } } finally { connection.disconnect() }
            }
        }
        override suspend fun load(item: MediaItem, media: NetworkMedia, positionMs: Long) = error("Expected whole queue")
        override suspend fun loadQueue(items: List<ReceiverQueueItem>, index: Int, positionMs: Long, repeatMode: Int) {
            loadAction?.invoke()
            for (entry in items) download(entry)
            stock.clear()
            ids = items.map { it.uid }
            loadedTitles = items.map { it.item.mediaMetadata.title.toString() }
            this.index = index; position = positionMs; this.repeatMode = repeatMode
            playing = false; finished = false; loads++
        }
        override suspend fun canAppend() = appendable
        override suspend fun append(item: ReceiverQueueItem) { check(appendable); download(item); stock += item.uid }
        override suspend fun playing(value: Boolean) { if (playing && !value) pauses++; playing = value }
        override suspend fun seek(positionMs: Long) { position = positionMs; finished = false }
        override suspend fun seekTo(positionMs: Long, index: Int?) {
            if (index != null) { check(index in ids.indices); this.index = index }
            seek(positionMs)
        }
        override suspend fun reorder(ids: List<String>) {
            check(ids.distinct().size == ids.size && ids.all { it in this.ids || it in stock })
            stock.removeAll(ids.toSet())
            val current = this.ids.getOrNull(index)
            this.ids = ids
            index = ids.indexOf(current).takeIf { it >= 0 } ?: index.coerceAtMost((ids.size - 1).coerceAtLeast(0))
            if (current !in ids) position = 0
            if (ids.isEmpty()) { playing = false; finished = false }
            reorderAction?.invoke()
        }
        override suspend fun repeat(mode: Int) { repeatMode = mode }
        override suspend fun volume(value: Float) = Unit
        override suspend fun status(): NetworkReceiverState {
            val state = NetworkReceiverState(playing, position, 20_000, finished, .27f, playing,
                queueIds = ids.toList(), queueIndex = index, repeatMode = repeatMode)
            statusAction?.invoke()
            return state
        }
        override suspend fun stop() { playing = false }
    }

    private class FakeReceiver : NetworkReceiver {
        override val name = "Test receiver"
        override val kind = "Test"
        override val host = "127.0.0.1"
        var volumeSupported = true
        override val supportsVolume: Boolean get() = volumeSupported
        var steps = 100
        override val volumeSteps: Int get() = steps
        var playing = false
        var position = 0L
        var finished = false
        var failed = false
        var stopped = false
        var buffering = false
        var closed = false
        var level = .27f
        var loadAction: (suspend () -> Unit)? = null
        var statusAction: (suspend () -> Unit)? = null
        var commandAction: (suspend () -> Unit)? = null
        var stopAction: (suspend () -> Unit)? = null
        val loaded = mutableListOf<String>()
        val captured = mutableListOf<ByteArray>()
        val volumeWrites = mutableListOf<Float>()
        val seeks = mutableListOf<Long>()
        val events = mutableListOf<String>()
        override suspend fun load(item: MediaItem, media: NetworkMedia, positionMs: Long) {
            val bytes = withContext(Dispatchers.IO) {
                val connection = URL(media.url).openConnection() as HttpURLConnection
                connection.connectTimeout = 2_000; connection.readTimeout = 2_000
                try {
                    assertEquals(media.mimeType, connection.contentType)
                    connection.inputStream.use { it.readBytes() }
                } finally { connection.disconnect() }
            }
            loadAction?.invoke()
            captured.add(bytes); loaded.add(item.mediaId); events.add("load")
            position = positionMs; finished = false; failed = false; stopped = false
        }
        override suspend fun playing(value: Boolean) { commandAction?.invoke(); playing = value; events.add(if (value) "play" else "pause") }
        override suspend fun seek(positionMs: Long) { commandAction?.invoke(); position = positionMs; seeks.add(positionMs) }
        override suspend fun volume(value: Float) { check(volumeSupported); level = value; volumeWrites.add(value) }
        override suspend fun status(): NetworkReceiverState {
            val snapshot = NetworkReceiverState(playing && !buffering, position, 20_000, finished,
                level.takeIf { volumeSupported }, playing, buffering, failed = failed, stopped = stopped)
            statusAction?.invoke()
            return snapshot
        }
        override suspend fun stop() { stopAction?.invoke(); playing = false; events.add("stop") }
        override fun close() { closed = true }
    }

    private fun item(id: String, title: String = id) = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build()).build()

    private fun shared(server: ScopedMediaServer, file: File, sizeBytes: Long = file.length()): NetworkMedia {
        val grant = server.grant(file, "audio/wav")
        return NetworkMedia(grant.url("127.0.0.1", server.port), "audio/wav", 20_000, "Test processing", sizeBytes) { server.revoke(grant.token) }
    }

    private suspend fun fixture(block: suspend (ScopedMediaServer, File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "network-player-${UUID.randomUUID()}.wav")
        file.writeBytes(ByteArray(8_192) { (it % 251).toByte() })
        try { ScopedMediaServer().use { server -> server.start(InetAddress.getByName("127.0.0.1")); block(server, file) } }
        finally { file.delete() }
    }

    // the position runs on between two answers while it plays
    private fun Player.near(positionMs: Long) = currentPosition in positionMs..positionMs + 1_500

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main.immediate) { block() }
    private suspend fun awaitMain(stage: String = "condition", condition: () -> Boolean) {
        try { withTimeout(6_000) { while (!onMain(condition)) delay(25) } }
        catch (error: TimeoutCancellationException) { throw AssertionError("Timed out: $stage", error) }
    }
}
