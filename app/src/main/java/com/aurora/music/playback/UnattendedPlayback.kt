package com.aurora.music.playback

import android.os.SystemClock
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import com.aurora.music.data.AppContainer
import com.aurora.music.data.Autoplay
import com.aurora.music.data.AutoplayTries
import com.aurora.music.data.QueueSaver
import com.aurora.music.data.SavedQueue
import com.aurora.music.data.SavedTrack
import com.aurora.music.data.holds
import com.aurora.music.data.playable
import com.aurora.music.data.playingQueue
import com.aurora.music.data.toSavedTrack
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What autoplay goes on with after [seeds]. A private session keeps history and likes out of it. */
internal suspend fun AppContainer.autoplayPicks(
    seeds: List<Song>, queue: List<Song>, limit: Int = Autoplay.BATCH, transitionsFrom: List<Song> = emptyList(),
    skip: Set<String> = emptySet(), likedIds: Set<String> = emptySet(),
    libraryFallback: suspend (List<Song>, (Song) -> Boolean) -> List<Song> = { _, _ -> emptyList() },
    libraryOnly: Boolean = false,
): List<Song> {
    val useHistory = !settingsStore.privateSession.first()
    val useInsights = useHistory && settingsStore.insightsPrefs.first().enabled
    return Autoplay.next(
        seeds, queue, limit = limit,
        radio = { if (libraryOnly) emptyList() else repository.radio(it.id) },
        fallback = { seed -> if (libraryOnly) emptyList() else withContext(Dispatchers.IO) { sonicEngine.buildRadio(seed).drop(1) } },
        hides = { song -> song.id in skip || repository.isHidden(song) },
        history = if (useHistory) playHistory.history.value else emptyList(),
        likedIds = if (useHistory) likedIds else emptySet(),
        localSkips = if (useInsights) listeningDetails.recentLocalSkips() else emptyList(),
        sonic = { id -> sonicStore.get(id) },
        transitionsFrom = transitionsFrom,
        libraryFallback = libraryFallback,
    )
}

/** Goes on with a song that came after the last one had ended. A speaker also has to be started again, this device plays on unless it was paused. */
internal fun goOnFromEnd(player: Player, index: Int) {
    player.seekTo(index, 0)
    if (player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) player.play()
}

/**
 * Looks after music that plays while the app was never opened, in the car, from the widget or a headset: saves the queue and
 * its place, and lets autoplay go on. While the player's view model is alive it does both itself.
 */
internal class UnattendedPlayback(private val container: AppContainer, private val scope: CoroutineScope) {
    private val saver = QueueSaver(container.queueStore)
    private var player: Player? = null
    private var tracks: List<SavedTrack>? = null
    // where the player's first song is in tracks
    private var offset = 0
    private var picks: Set<String> = emptySet()
    // what the saved queue knows beyond its songs, as long as one of the songs it was delivered with is still queued
    private var marks: SavedQueue? = null
    private var token: String? = null
    private var autoplay = false
    private var topUpJob: Job? = null
    private val tries = AutoplayTries()

    private val listener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) tracks = null
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) update()
        }
    }

    init {
        scope.launch { container.settingsStore.playbackPrefs.collect { autoplay = it.autoplayRadio } }
    }

    fun observe(active: Player) {
        if (active === player) return
        player?.removeListener(listener)
        player = active
        tracks = null
        active.addListener(listener)
    }

    /** Called on every change and each second while something plays. */
    fun update() {
        val p = player ?: return
        if (!onDuty()) {
            topUpJob?.cancel()
            tries.reset()
            tracks = null
            marks = null
            token = null
            return
        }
        if (p.mediaItemCount == 0 || p.currentMediaItem.isBorrowed()) return
        val songs = save(p, p.playWhenReady && p.playbackState != Player.STATE_IDLE && p.playbackState != Player.STATE_ENDED) ?: return
        if (p.playWhenReady && p.currentMediaItemIndex == p.mediaItemCount - 1) goOn(p, songs)
    }

    fun close() {
        val p = player ?: return
        if (onDuty() && p.mediaItemCount > 0 && !p.currentMediaItem.isBorrowed()) save(p, playing = false)
        p.removeListener(listener)
        player = null
        container.queueStore.requestFlush()
    }

    // a mix has a store of its own, and another device looks after what it plays
    private fun onDuty() = container.queuedSong == null && container.sessionReady.value == true &&
        container.networkOutput.session.value == null && container.mixController.activeProject == null

    private fun save(p: Player, playing: Boolean): List<SavedTrack>? {
        val account = container.currentAccountKey()
        if (account.isBlank()) return null
        val songs = tracks ?: read(p, container.queueStore.get(account))
        saver.save(account, playingQueue(songs, offset + p.currentMediaItemIndex, p.currentPosition, p.savedRepeat, p.shuffleModeEnabled,
            container.playbackShuffleOrder?.invoke(), picks, marks?.smartShuffle == true, marks?.smartPicks.orEmpty().toSet(), marks?.origin), playing)
        return songs
    }

    private fun read(p: Player, saved: SavedQueue?): List<SavedTrack> {
        val items = List(p.mediaItemCount, p::getMediaItemAt)
        val tokens = items.mapNotNullTo(HashSet()) { it.queueToken() }
        if (token !in tokens) {
            token = tokens.firstOrNull()
            marks = saved.takeIf { token != null }
        }
        picks = marks?.autoplay.orEmpty().toSet() + items.filter { it.isAutoplayPick() }.map { it.mediaId }
        val known = saved?.playable.orEmpty()
        val first = items[0].mediaMetadata.extras?.getInt(DELIVERY_INDEX, -1) ?: -1
        // the app was closed before its whole queue had reached the player
        val whole = known.takeIf { it.holds(items.map { item -> item.mediaId }, first) }
        offset = if (whole != null) first else 0
        val byId = if (whole != null) emptyMap() else known.associateBy { it.id }
        // the saved copy has details an item doesn't carry, but not the newest place in a book
        return (whole ?: items.map { item -> byId[item.mediaId]?.takeIf { it.spokenPart == null } ?: songOf(item).toSavedTrack() }).also { tracks = it }
    }

    // the last song plays: what the app hadn't delivered yet comes next, then more like what has been playing, as in the app
    private fun goOn(p: Player, songs: List<SavedTrack>) {
        val count = p.mediaItemCount
        val rest = songs.drop(offset + count)
        if (rest.isNotEmpty()) { p.addMediaItems(rest.map { songMediaItem(it.toSong(), container.repository) }); return }
        if (!autoplay || p.repeatMode != Player.REPEAT_MODE_OFF || p.isCurrentMediaItemLive || container.aiDjMode.state.value.active) return
        val last = p.getMediaItemAt(count - 1).mediaId
        val key = "$last#$count"
        val atEnd = p.playbackState == Player.STATE_ENDED
        if (!tries.due(key, atEnd, SystemClock.elapsedRealtime()) || topUpJob?.isActive == true) return
        val queue = songs.map { it.toSong() }
        if (!Autoplay.follows(queue.last())) return
        tries.begin(key, atEnd)
        val smart = marks?.smartPicks.orEmpty().toSet()
        val seeds = Autoplay.seeds(queue, generatedIds = picks + smart).ifEmpty { return }
        topUpJob = scope.launch {
            val more = container.autoplayPicks(seeds, queue, skip = smart, libraryFallback = container.repository::autoplayAlternatives)
            // the app was opened meanwhile, or these were picked for a queue that is gone
            val now = player?.takeIf { onDuty() } ?: return@launch
            if (more.isEmpty() || now.mediaItemCount != count || now.getMediaItemAt(count - 1).mediaId != last)
                return@launch tries.foundNothing(SystemClock.elapsedRealtime())
            val ended = now.playbackState == Player.STATE_ENDED
            now.addMediaItems(more.map { songMediaItem(it, container.repository).asAutoplayPick() })
            if (ended && !container.sleepAtEndOfTrack.compareAndSet(expect = true, update = false)) goOnFromEnd(now, count)
        }
    }
}
