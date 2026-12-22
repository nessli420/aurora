package com.aurora.music.playback

import android.os.SystemClock
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.AuroraApplication
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.model.Song
import com.aurora.music.viewmodel.PlayerViewModel
import com.aurora.music.viewmodel.SongQueue
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class QueueReplacementDeviceTest {
    private val fixture = PrecisionPlaybackDeviceTest()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AuroraApplication

    @Before fun setup() = fixture.keepTargetForegroundForAudioFocus()
    @After fun cleanup() = fixture.removeFixturesAndFinishActivity()

    @Test fun quickLiveShuffleTapsKeepPlayingAndRestoreThePhysicalQueue() = withQueue(songCount = 6, durationSec = 30) { vm, controller, songs ->
        fixture.main { vm.playCollection("playlist", "live", songs, 3, songs.size) }
        awaitQueue(controller, songs.map { it.id })
        fixture.main { controller.seekTo(4_000) }
        fixture.await("playing the selected song at its seek position", controller) { fixture.main {
            controller.isPlaying && controller.currentMediaItem?.mediaId == songs[3].id && controller.currentPosition >= 4_000
        } }
        val undo = vm.queueUndo.value
        fixture.main { vm.toggleShuffle(); vm.toggleShuffle() }
        fixture.await("both live shuffle taps reach the player", controller) { fixture.main {
            controller.shuffleModeEnabled && vm.state.value.smartShuffle && controller.getMediaItemAt(0).mediaId == songs[3].id
        } }
        fixture.main { vm.toggleShuffle() }
        awaitQueue(controller, songs.map { it.id })
        fixture.await("ordered playback continues at the same song and position", controller) { fixture.main {
            !controller.shuffleModeEnabled && !vm.state.value.smartShuffle && controller.isPlaying &&
                controller.currentMediaItemIndex == 3 && controller.currentPosition >= 4_000
        } }
        assertEquals("playlist:live", vm.state.value.origin)
        assertEquals(undo, vm.queueUndo.value)
    }

    @Test fun selectedCollectionModeStartsTheTappedSongAndOrderedPlayRestoresTrackOrder() = withQueue(songCount = 6) { vm, controller, songs ->
        fixture.main { vm.playCollection("liked", "all", songs, 4, songs.size, CollectionShuffle.SMART) }
        fixture.await("smart shuffle starts on the picked song", controller) { fixture.main {
            controller.shuffleModeEnabled && vm.state.value.smartShuffle && controller.currentMediaItem?.mediaId == songs[4].id
        } }
        fixture.main {
            assertEquals("liked:all", vm.state.value.origin)
            assertEquals(songs[4].id, controller.getMediaItemAt(0).mediaId)
            vm.playCollection("playlist", "other", songs, null, songs.size, CollectionShuffle.SHUFFLE)
        }
        fixture.await("plain shuffle replaces smart shuffle", controller) { fixture.main {
            controller.shuffleModeEnabled && !vm.state.value.smartShuffle && vm.state.value.origin == "playlist:other"
        } }
        fixture.main { vm.playCollection("playlist", "other", songs, null, songs.size, CollectionShuffle.OFF) }
        awaitQueue(controller, songs.map { it.id })
        fixture.await("ordered play starts with shuffle off", controller) { fixture.main {
            !controller.shuffleModeEnabled && !vm.state.value.smartShuffle && controller.currentMediaItem?.mediaId == songs.first().id
        } }
        fixture.main { vm.playCollection("liked", "all", listOf(songs.last()), null, 1, CollectionShuffle.SHUFFLE) }
        fixture.await("single liked song owns the queue", controller) { fixture.main {
            controller.currentMediaItem?.mediaId == songs.last().id && vm.state.value.origin == "liked:all"
        } }
        fixture.await("a one-song playlist still adopts shuffle", controller) { fixture.main { controller.shuffleModeEnabled } }
    }

    @Test fun unchangedLargeQueueStillFillsBeforeAndAfterTheStartItem() = withQueue { vm, controller, songs ->
        val startIndex = 1_290
        fixture.main { vm.playAll(songs, startIndex) }
        fixture.await("start track selected", controller) { fixture.main {
            if (controller.currentMediaItem?.mediaId == songs[startIndex].id) {
                controller.pause()
                true
            } else false
        } }
        awaitQueue(controller, songs.map { it.id })
        fixture.main {
            controller.pause()
            assertEquals(startIndex, controller.currentMediaItemIndex)
            assertEquals(songs[startIndex].id, controller.currentMediaItem?.mediaId)
        }
    }

    @Test fun smallReplacementDoesNotReceivePreviousQueueChunks() = withQueue { vm, controller, songs ->
        val replacement = songs.first().let { it.copy(id = "${it.id}-small-replacement") }
        fixture.main {
            vm.playAll(songs)
            assertTrue(vm.state.value.queue.size < songs.size)
            vm.play(replacement)
        }
        awaitQueue(controller, listOf(replacement.id))
        assertStableQueue(controller, listOf(replacement.id))
        assertEquals(listOf(replacement.id), vm.state.value.queue.map { it.id })
    }

    @Test fun undoRestoresPausedDuplicateAtItsPositionAndOrigin() = withQueue(songCount = 5) { vm, controller, songs ->
        val original = listOf(songs[0], songs[1], songs[0], songs[2])
        val origin = "playlist:device-test"
        fixture.main { vm.playAll(original, startIndex = 2, origin = origin) }
        awaitQueue(controller, original.map { it.id })
        fixture.main {
            controller.pause()
            controller.seekTo(2, 1_350L)
        }
        fixture.await("second occurrence is paused at the saved position", controller) { fixture.main {
            controller.currentMediaItemIndex == 2 && !controller.playWhenReady &&
                controller.currentPosition in 1_300L..1_400L && !vm.state.value.isPlaying
        } }

        fixture.main { vm.playAll(songs.takeLast(2)) }
        awaitQueue(controller, songs.takeLast(2).map { it.id })
        val undo = requireNotNull(vm.queueUndo.value)
        fixture.main { vm.undoQueueReplacement(undo) }
        awaitQueue(controller, original.map { it.id })
        fixture.await("undo returns to the same occurrence, timestamp, and playlist", controller) { fixture.main {
            controller.currentMediaItemIndex == 2 && !controller.playWhenReady &&
                controller.currentPosition in 1_250L..1_450L && vm.state.value.origin == origin
        } }
        assertEquals(null, vm.queueUndo.value)
    }

    @Test fun immediateUndoDuringBackfillRestoresTheWholeQueue() = withQueue(songCount = 520) { vm, controller, songs ->
        fixture.main {
            vm.playAll(songs, 290)
            vm.play(songs.first())
            vm.undoQueueReplacement(requireNotNull(vm.queueUndo.value))
            controller.pause()
        }
        awaitQueue(controller, songs.map { it.id })
        fixture.main {
            assertEquals(290, controller.currentMediaItemIndex)
            assertEquals(songs[290].id, controller.currentMediaItem?.mediaId)
        }
    }

    @Test fun stoppingDuringBackfillKeepsThePlayerEmpty() = withQueue { vm, controller, songs ->
        fixture.main {
            vm.playAll(songs)
            assertTrue(vm.state.value.queue.size < songs.size)
            vm.stopPlayback()
        }
        awaitQueue(controller, emptyList())
        assertStableQueue(controller, emptyList())
        fixture.main { assertFalse(controller.playWhenReady) }
        assertTrue(vm.state.value.queue.isEmpty())
        assertFalse(vm.state.value.hasTrack)
    }

    @Test fun anotherControllerReplacementStopsPreviousBackfill() = withQueue { vm, controller, songs ->
        val replacementId = "${songs.first().id}-external-replacement"
        fixture.main { vm.playAll(songs) }
        fixture.await("large queue reaches the service", controller) {
            fixture.main { controller.mediaItemCount >= 120 }
        }
        fixture.main {
            assertTrue("backfill must still be pending", controller.mediaItemCount < songs.size)
            controller.setMediaItem(MediaItem.Builder().setMediaId(replacementId)
                .setUri(songs.first().streamUrl).build())
            controller.pause()
        }
        awaitQueue(controller, listOf(replacementId))
        assertStableQueue(controller, listOf(replacementId))
    }

    @Test fun replacementRetainingTheSameItemTokenStillStopsPreviousBackfill() = withQueue { vm, controller, songs ->
        fixture.main { vm.playAll(songs) }
        fixture.await("large queue reaches the service", controller) { fixture.main { controller.mediaItemCount >= 120 } }
        val retained = fixture.main {
            assertTrue("backfill must still be pending", controller.mediaItemCount < songs.size)
            controller.getMediaItemAt(0).buildUpon().setUri(songs.first().streamUrl).build().also {
                controller.setMediaItem(it)
                controller.pause()
            }
        }
        awaitQueue(controller, listOf(retained.mediaId))
        assertStableQueue(controller, listOf(retained.mediaId))
    }

    @Test fun editsDuringBackfillKeepTheRestOfTheList() = withQueue { vm, controller, songs ->
        val ids = songs.map { it.id }
        val added = songs.first().copy(id = "${ids.first()}-added")
        val next = songs.first().copy(id = "${ids.first()}-next")
        fixture.main { vm.playAll(songs); controller.pause() }
        fixture.await("large queue reaches the service", controller) { fixture.main { controller.mediaItemCount >= 120 } }
        fixture.main {
            assertTrue("backfill must still be pending", controller.mediaItemCount < songs.size)
            vm.addToQueue(added)
            vm.playNext(next)
            vm.removeFromQueue(51)
        }
        awaitQueue(controller, listOf(ids.first(), next.id) + (ids.drop(1) - ids[50]) + added.id)
    }

    @Test fun shuffleDuringBackfillMixesTheWholeList() = withQueue { vm, controller, songs ->
        val ids = songs.map { it.id }
        fixture.main { vm.playAll(songs, 1_290); controller.pause() }
        fixture.await("large queue reaches the service", controller) { fixture.main { controller.mediaItemCount >= 120 } }
        fixture.main {
            assertTrue("backfill must still be pending", controller.mediaItemCount < songs.size)
            vm.toggleShuffle()
        }
        fixture.await("the whole list is queued", controller) { fixture.main { controller.mediaItemCount == songs.size } }
        val shuffled = queueIds(controller)
        assertEquals(ids[1_290], shuffled.first())
        assertEquals(ids.toSet(), shuffled.toSet())
        val earlier = ids.take(1_290).toSet()
        assertTrue("songs from before the picked one come up early too", shuffled.take(200).count { it in earlier } > 40)
        shuffle(controller, 0)
        awaitQueue(controller, ids)
    }

    @Test fun hidingMostOfTheFirstSongsKeepsTheLibraryComing() = withQueue(songCount = 300) { vm, controller, songs ->
        val ids = songs.map { it.id }
        val library = CompletableDeferred<List<Song>>()
        fixture.main { vm.playSongs(SongQueue(songs.take(10)) { library.await() }, picked = songs[0]); controller.pause() }
        awaitQueue(controller, ids.take(10))
        val hidden = ids.subList(2, 10).toSet()
        val undo = fixture.main { vm.dropFromQueue { it.id in hidden } }
        awaitQueue(controller, ids.take(2))
        library.complete(songs)
        awaitQueue(controller, ids.take(2) + ids.drop(10))
        fixture.main { undo() }
        awaitQueue(controller, ids)
        // they are songs of the list again, not some that were put in
        fixture.main { assertEquals(1, (0 until controller.mediaItemCount).map { controller.getMediaItemAt(it).queueToken() }.distinct().size) }
    }

    @Test fun aSongPickedToPlayNextStaysNextWhenTheLibraryArrivesAfterAShuffle() = withQueue(songCount = 300) { vm, controller, songs ->
        val ids = songs.map { it.id }
        val library = CompletableDeferred<List<Song>>()
        fixture.main { vm.playSongs(SongQueue(songs.take(60)) { library.await() }, shuffle = true); controller.pause() }
        fixture.await("the first songs are shuffled", controller) { fixture.main { controller.shuffleModeEnabled && controller.mediaItemCount in 2..60 } }
        val playing = ids.indexOf(fixture.main { controller.currentMediaItem!!.mediaId })
        shuffle(controller, 0)
        val next = songs[0].copy(id = "${ids[0]}-next")
        fixture.main { vm.playNext(next) }
        library.complete(songs)
        awaitQueue(controller, ids.take(playing + 1) + next.id + ids.drop(playing + 1))
    }

    @Test fun clearingDuringBackfillKeepsOnlyThePlayingSong() = withQueue { vm, controller, songs ->
        fixture.main { vm.playAll(songs); controller.pause() }
        fixture.await("large queue reaches the service", controller) { fixture.main { controller.mediaItemCount >= 120 } }
        fixture.main {
            assertTrue("backfill must still be pending", controller.mediaItemCount < songs.size)
            vm.clearQueue()
        }
        awaitQueue(controller, listOf(songs.first().id))
        assertStableQueue(controller, listOf(songs.first().id))
    }

    @Test fun completedShuffledBackfillRetainsItsOriginalRestoreOrder() = withQueue(songCount = 480) { vm, controller, songs ->
        fixture.main { vm.shufflePlay(songs) }
        fixture.await("shuffled queue completes", controller) { fixture.main { controller.mediaItemCount == songs.size } }
        val current = fixture.main {
            controller.pause()
            assertTrue(controller.shuffleModeEnabled)
            assertEquals(songs.map { it.id }.toSet(), (0 until controller.mediaItemCount).map { controller.getMediaItemAt(it).mediaId }.toSet())
            controller.currentMediaItem?.mediaId
        }
        val command = SessionCommand(PlaybackService.CMD_SHUFFLE, Bundle().apply { putInt("target", 0) })
        val result = fixture.main { controller.sendCustomCommand(command, Bundle.EMPTY) }.get(10, TimeUnit.SECONDS)
        assertEquals(0, result.resultCode)
        awaitQueue(controller, songs.map { it.id })
        fixture.main {
            assertFalse(controller.shuffleModeEnabled)
            assertEquals(current, controller.currentMediaItem?.mediaId)
        }
    }

    @Test fun smallShuffledQueueRestoresItsOriginalOrder() = withQueue(songCount = 3) { vm, controller, songs ->
        fixture.main { vm.shufflePlay(songs) }
        fixture.await("small shuffle reaches the service", controller) {
            fixture.main { controller.mediaItemCount == songs.size && controller.shuffleModeEnabled }
        }
        val current = fixture.main { controller.currentMediaItem?.mediaId }
        val command = SessionCommand(PlaybackService.CMD_SHUFFLE, Bundle().apply { putInt("target", 0) })
        val result = fixture.main { controller.sendCustomCommand(command, Bundle.EMPTY) }.get(10, TimeUnit.SECONDS)
        assertEquals(0, result.resultCode)
        awaitQueue(controller, songs.map { it.id })
        fixture.main {
            assertFalse(controller.shuffleModeEnabled)
            assertEquals(current, controller.currentMediaItem?.mediaId)
        }
    }

    @Test fun hugeQueueStaysResponsiveAndShuffleKeepsWorkingAfterIt() = withQueue(songCount = 5_000) { vm, controller, base ->
        // distinct uris so the reorder replaces media sources instead of updating them in place
        val songs = base.mapIndexed { i, song -> song.copy(streamUrl = "${song.streamUrl}?n=$i") }
        val ids = songs.map { it.id }
        fixture.main { vm.playAll(songs); controller.pause() }
        val stall = worstMainStallMs { fixture.main { controller.mediaItemCount } == songs.size }
        awaitQueue(controller, ids)
        val started = SystemClock.elapsedRealtime()
        shuffle(controller, 1)
        val took = SystemClock.elapsedRealtime() - started
        android.util.Log.i("AuroraQueueTest", "5000 tracks: worst main stall ${stall}ms, shuffle ${took}ms")
        assertTrue("main thread stalled ${stall}ms while the queue loaded", stall < 1_000)
        assertTrue("shuffling 5000 tracks took ${took}ms", took < 3_000)
        val shuffled = queueIds(controller)
        assertEquals(ids.first(), shuffled.first())
        assertEquals(ids.toSet(), shuffled.toSet())
        assertTrue(shuffled != ids)
        shuffle(controller, 0)
        awaitQueue(controller, ids)

        val small = songs.take(4).map { it.copy(id = "small-${it.id}") }
        fixture.main { vm.playAll(small); controller.pause() }
        awaitQueue(controller, small.map { it.id })
        fixture.main { vm.toggleShuffle() }
        fixture.await("small queue shuffles", controller) { fixture.main { controller.shuffleModeEnabled } }
        fixture.main { vm.toggleShuffle() }
        fixture.await("small queue enters smart shuffle", controller) { vm.state.value.smartShuffle }
        fixture.main { vm.toggleShuffle() }
        fixture.await("small queue unshuffles", controller) { fixture.main { !controller.shuffleModeEnabled } }
        awaitQueue(controller, small.map { it.id })
    }

    @Test fun aQueueCommandThatCannotBeReadIsRefused() = withQueue(songCount = 2) { _, controller, _ ->
        // the way it comes from another process, with a class that only exists there
        val parcel = Parcel.obtain()
        val args = try {
            parcel.writeBundle(Bundle().apply { putInt("count", 1); putParcelableArrayList("items", arrayListOf(Unknown())) })
            parcel.setDataPosition(0)
            requireNotNull(parcel.readBundle(null))
        } finally { parcel.recycle() }
        repeat(2) {
            val command = SessionCommand(PlaybackService.CMD_QUEUE_APPEND, Bundle.EMPTY)
            assertEquals(SessionError.ERROR_BAD_VALUE, fixture.main { controller.sendCustomCommand(command, args) }.get(10, TimeUnit.SECONDS).resultCode)
        }
    }

    @android.annotation.SuppressLint("ParcelCreator")
    private class Unknown : Parcelable {
        override fun describeContents() = 0
        override fun writeToParcel(dest: Parcel, flags: Int) = Unit
    }

    private fun shuffle(controller: MediaController, target: Int) {
        val command = SessionCommand(PlaybackService.CMD_SHUFFLE, Bundle().apply { putInt("target", target) })
        assertEquals(0, fixture.main { controller.sendCustomCommand(command, Bundle.EMPTY) }.get(10, TimeUnit.SECONDS).resultCode)
    }

    private fun worstMainStallMs(done: () -> Boolean): Long {
        var worst = 0L
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!done() && SystemClock.elapsedRealtime() < deadline) {
            val posted = SystemClock.elapsedRealtime()
            fixture.main { }
            worst = maxOf(worst, SystemClock.elapsedRealtime() - posted)
            SystemClock.sleep(16)
        }
        return worst
    }

    private fun withQueue(songCount: Int = 2_400, durationSec: Int = 3, block: (PlayerViewModel, MediaController, List<Song>) -> Unit) {
        fixture.withProcessingFixture(0) { controller, _ ->
            val audio = fixture.wav("queue-replacement", 48_000, 48_000 * durationSec) { _, _ -> 0 }
            val uri = audio.toURI().toString()
            val fixtureId = audio.nameWithoutExtension
            val seedId = "$fixtureId-seed"
            // The foreground activity already observes and persists this service's queue.
            val vm = fixture.main { ViewModelProvider(app)[PlayerViewModel::class.java] }
            fixture.main {
                controller.setMediaItem(MediaItem.Builder().setMediaId(seedId).setUri(uri).build())
            }
            try {
                fixture.await("view model controller connects", controller) {
                    vm.state.value.current.id == seedId
                }
                val songs = List(songCount) { index ->
                    Song("$fixtureId-$index", "Queue $index", "", "", "", durationSec, streamUrl = uri)
                }
                block(vm, controller, songs)
            } finally {
                fixture.main { vm.stopPlayback() }
                awaitQueue(controller, emptyList())
            }
        }
    }

    private fun queueIds(controller: MediaController): List<String> = fixture.main {
        (0 until controller.mediaItemCount).map { controller.getMediaItemAt(it).mediaId }
    }

    private fun awaitQueue(controller: MediaController, ids: List<String>) =
        fixture.await("replacement queue reaches the service", controller) { queueIds(controller) == ids }

    private fun assertStableQueue(controller: MediaController, ids: List<String>) {
        val deadline = SystemClock.elapsedRealtime() + 1_200
        while (SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(40)
            assertEquals("cancelled backfill must not append old tracks", ids, queueIds(controller))
        }
    }
}
