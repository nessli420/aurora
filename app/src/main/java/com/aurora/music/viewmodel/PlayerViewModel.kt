package com.aurora.music.viewmodel

import com.aurora.music.data.PlaybackPrefs
import com.aurora.music.data.SpokenSeek
import com.aurora.music.data.SpokenPlayback
import com.aurora.music.localization.appString
import com.aurora.music.R

import android.app.Application
import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import com.aurora.music.playback.cover
import com.aurora.music.playback.ALARM_ITEM
import com.aurora.music.playback.AlarmState
import com.aurora.music.playback.holdsAlarm
import com.aurora.music.playback.isAlarm
import com.aurora.music.playback.spokenPart
import com.aurora.music.playback.DELIVERY_INDEX
import com.aurora.music.playback.asAutoplayPick
import com.aurora.music.playback.autoplayPicks
import com.aurora.music.playback.goOnFromEnd
import com.aurora.music.playback.isBorrowed
import com.aurora.music.playback.newRestoredToken
import com.aurora.music.playback.queueToken
import com.aurora.music.playback.radioNowPlaying
import com.aurora.music.playback.repeatMode
import com.aurora.music.playback.savedRepeat
import com.aurora.music.playback.songOf
import com.aurora.music.playback.withExtras
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.aurora.music.AuroraApplication
import com.aurora.music.data.Autoplay
import com.aurora.music.data.CommentFeed
import com.aurora.music.data.DroppedSongs
import com.aurora.music.data.SavedQueue
import com.aurora.music.data.caughtUp
import com.aurora.music.data.QueueSaver
import com.aurora.music.data.QueueUndo
import com.aurora.music.data.ReplacedQueue
import com.aurora.music.data.ServerType
import com.aurora.music.data.mayHaveComments
import com.aurora.music.data.isPodcast
import com.aurora.music.ai.isDjSpeech
import com.aurora.music.data.isRadio
import com.aurora.music.data.playingQueue
import com.aurora.music.data.patientPage
import com.aurora.music.data.remainingPages
import com.aurora.music.data.toSavedTrack
import com.aurora.music.model.Song
import com.aurora.music.playback.PlaybackService
import com.aurora.music.playback.MediaSearchRequest
import com.aurora.music.data.PlaybackCollectionIdentity
import com.aurora.music.data.QueueOrigin
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.data.ShuffleTaps
import com.aurora.music.data.shuffledStartingAt
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import com.aurora.music.playback.network.problem
import com.aurora.music.playback.network.queueLimit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.pow
import kotlin.math.roundToInt

enum class RepeatMode { OFF, ALL, ONE }

private val EMPTY_SONG = Song("", appString(R.string.text_nothing_playing_13ae37), "", "", "", 0)

// what the mini player names: a station shows the song it announces, then its artist and the station's name
val PlayerUiState.shown: Song get() = radioNowPlaying?.takeIf { current.isRadio() }?.let { now ->
    current.copy(title = now.title, artist = listOf(now.artist, current.title).filter { it.isNotBlank() }.joinToString(" · "))
} ?: current

data class PlayerUiState(
    val current: Song = EMPTY_SONG,
    // the song a playing station announces in its stream, shown over the station's name
    val radioNowPlaying: com.aurora.music.data.RadioNowPlaying? = null,
    val queue: List<Song> = emptyList(),
    val isPlaying: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val expanded: Boolean = false,
    val speed: Float = 1.0f,
    val pitch: Float = 0.0f,
    val matchPitch: Boolean = true,
    val likedIds: Set<String> = emptySet(),
    val currentIndex: Int = 0,
    val sleepTimerMinutes: Int = 0,
    val sleepEndOfTrack: Boolean = false,
    val bpm: Int = 0,
    val camelot: String = "",
    val keyName: String = "",
    val isMix: Boolean = false,
    val timelineDurationSec: Int = 0,
    val isLive: Boolean = false,
    val hasVideo: Boolean = false,
    val videoLoading: Boolean = false,
    val videoQualityHeight: Int? = null,
    val canSelectVideoQuality: Boolean = false,
    val videoIsCanvas: Boolean = false,
    val supportsCanvas: Boolean = false,
    // the comment services this account can post to and like on, only ever signed in
    val commentPostable: Set<ServerType> = emptySet(),
    val commentLikeable: Set<ServerType> = emptySet(),
    val commentsAvailable: Boolean = false,
    val commentsEnabled: Boolean = true,
    // the timed ones along the waveform
    val comments: List<com.aurora.music.model.TrackComment> = emptyList(),
    val commentSources: List<ServerType> = emptyList(),
    val commentFeeds: Map<ServerType, CommentFeed> = emptyMap(),
    // the comments sheet's last pick, kept while the app runs
    val commentPick: ServerType? = null,
    val supportsMusicVideo: Boolean = true,
    val longFormSkipButtons: Boolean = true,
    // where autoplay's picks start among the songs still to come, or -1
    val autoplayFrom: Int = -1,
    // shuffle's second tap: autoplay picks mixed in among the shuffled songs, marked in the queue
    val smartShuffle: Boolean = false,
    val smartPicks: Set<String> = emptySet(),
    val remote: Boolean = false,
    // the collection page whose play button made the queue, see QueueOrigin
    val origin: String? = null,
) {
    val durationSec: Int get() = if (isLive) 0 else timelineDurationSec.takeIf { it > 0 } ?: current.durationSec
    val skipButtons: Boolean get() = longFormSkipButtons && !isMix && !isLive &&
        com.aurora.music.data.LongForm.skips(current.id, maxOf(current.durationSec, durationSec), current.genre)
    // left on from music it would start a chapter over each time it ends, so its button stays beside the skips until it is off
    val repeatLeftOn: Boolean get() = skipButtons && repeat != RepeatMode.OFF
    fun progressAt(positionSec: Float): Float = if (durationSec == 0) 0f else (positionSec / durationSec).coerceIn(0f, 1f)
    val supportsComments: Boolean get() = mayHaveComments(commentSources, commentFeeds, commentPostable)
    val isCurrentLiked: Boolean get() = likedIds.contains(current.id)
    val hasTrack: Boolean get() = current.id.isNotEmpty()
    // controlling another device keeps the bar, so there is always a way back
    val showsBar: Boolean get() = hasTrack || remote
}

// the volume of another device the music plays on; no steps when it can't be set from here
data class RemoteVolume(val level: Float, val steps: Int)

@OptIn(UnstableApi::class)
class PlayerViewModel(app: Application) : AndroidViewModel(app) {

    private val container = (app as AuroraApplication).container

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    // position ticks live apart from the main state so they don't recompose the whole app shell
    private val _position = MutableStateFlow(0f)
    val position: StateFlow<Float> = _position.asStateFlow()
    // null while the phone itself plays
    private val _remoteVolume = MutableStateFlow<RemoteVolume?>(null)
    val remoteVolume: StateFlow<RemoteVolume?> = _remoteVolume.asStateFlow()
    private val activelyPlaying = MutableStateFlow(false)
    private val restoreRush = MutableStateFlow(false)

    private var controller: MediaController? = null
    private val companionVideo = CompanionVideoController(
        app = app,
        scope = viewModelScope,
        resolver = container.youtubeResolver,
        audioPlayer = { controller },
        currentSong = { _state.value.current },
        canvasFor = { container.repository.canvasUrl(it) },
        signed = container.serverMedia::signed,
        onStateChanged = { video ->
            _state.update { it.copy(
                hasVideo = video.ready,
                videoLoading = video.loading,
                canSelectVideoQuality = video.ready && !video.canvas,
                videoQualityHeight = video.qualityHeight,
                videoIsCanvas = video.canvas,
            ) }
        },
    )
    /** Suggested songs play a stretch here while the queue waits. */
    val previews = com.aurora.music.data.SongPreviews(viewModelScope, com.aurora.music.playback.PreviewPlayer(app, container),
        object : com.aurora.music.data.PreviewedPlayer {
            override val playing = _state.map { it.isPlaying }.distinctUntilChanged()
            override fun hold() { controller?.pause() }
            override fun release(resume: Boolean) { if (resume) controller?.play() }
        },
        lyrics = { container.lyricsRepository.lyricsFor(it) },
        onFailed = { android.widget.Toast.makeText(getApplication(), appString(R.string.suggest_failed, it.title), android.widget.Toast.LENGTH_SHORT).show() },
    )
    val videoPlayer: Player? get() = companionVideo.player ?: controller
    private var ticker: Job? = null
    private var sleepJob: Job? = null
    private var queueFillJob: Job? = null
    private var restoreFill: Job? = null
    private var mediaSearchJob: Job? = null
    private var playbackRequestGeneration = 0L
    // what the listener starts, not the next song or autoplay
    val starts = Starts()
    private val initialQueueReady = CompletableDeferred<Unit>()
    private var queueToken: String? = null
    private val undo = QueueUndo()
    val queueUndo = undo.token
    private var deliveredSongs: List<Song> = emptyList()
    // how many of those hiding a song took out again
    private var hiddenFromList = 0
    private var pendingShuffle: Pair<String, List<String>?>? = null
    // held while the queue still carries the token it was delivered with, so a queue set elsewhere drops it
    private var origin: String? = null
    private var originToken: String? = null
    private var originTimeline: androidx.media3.common.Timeline? = null
    private var originLive = false
    private var alarmTimeline: androidx.media3.common.Timeline? = null
    private var alarmQueue = false
    private var songById: Map<String, Song> = emptyMap()
    private val remoteSession get() = container.networkOutput.session.value

    @Volatile private var autoplayEnabled = true
    private var playbackPrefs = PlaybackPrefs()
    // songs autoplay queued: they sit after the user's own, and turning autoplay off takes them back out
    private var autoplayIds: Set<String> = emptySet()
    private var autoplayJob: Job? = null
    private val autoplayTries = com.aurora.music.data.AutoplayTries()
    private var autoplayFor = ""
    // the last song of the queue that next was pressed on, until something follows it
    private val nextFrom = MutableStateFlow<String?>(null)
    // the sleep timer ended the music with the last song, where nothing may start it again
    private var asleep = false
    // shuffle's second tap: autoplay picks mixed in among your shuffled songs; the next tap takes them back out
    private var smartShuffle = false
    private var smartIds: Set<String> = emptySet()
    private var smartJob: Job? = null
    // a new queue under shuffle with autoplay still wants its picks
    private var smartPending = false
    private var smartCheckedFor: String? = null
    // bumped with every new queue, so picks fetched for an old one are dropped
    private var smartContext = 0L
    private var syncedShuffle = false
    private val shuffleTaps = ShuffleTaps()

    private val likes = com.aurora.music.data.Likes(viewModelScope, container.repository, container.madeForYou::toggleLike, container.settingsStore, container.settingsStore::setPlaylistLiked)
    val follows = com.aurora.music.data.Follows(viewModelScope, container.repository, container.settingsStore.followedArtists) { a, on -> container.settingsStore.setArtistFollowed(a, on) }
    @Volatile private var mergeFeatures = com.aurora.music.data.MergeFeatures()
    // account the live queue belongs to so it persists/restores under the right key
    @Volatile private var playingAccountKey: String = ""
    private var openRestoreAttempted = false
    private val queueSaver = QueueSaver(container.queueStore)
    private var savedTracks: List<com.aurora.music.data.SavedTrack> = emptyList()
    private var savedTracksFor: Map<String, Song>? = null
    private var savedTracksCount = -1
    private var savedTracksDirty = true
    private var queueSongs: List<Song> = emptyList()
    private var queueSongsTimeline: androidx.media3.common.Timeline? = null
    private var queueSongsFor: Map<String, Song>? = null
    // clearing for account switch must not overwrite the saved queue
    @Volatile private var suppressPersist = false
    private var lastKeyInfoId: String? = null
    private var lastKeyInfo: com.aurora.music.data.SonicEngine.TrackKey? = null
    // a radio that still looks for its songs, unless something else was started meanwhile
    private var radioStart: Long? = null
    private val loadingRadio get() = radioStart?.let(starts::isLast) == true

    val aiDj get() = container.aiDjMode

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_TIMELINE_CHANGED)) savedTracksDirty = true
            // locally new ids only arrive with a timeline change
            if (events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                (events.contains(Player.EVENT_MEDIA_METADATA_CHANGED) && remoteSession != null)) fillFromController()
            // the service stops the music between two songs, but not after the last one of a speaker or a mix
            if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED && remoteSession == null &&
                container.sleepAtEndOfTrack.compareAndSet(expect = true, update = false)) {
                asleep = true
                autoplayJob?.cancel()
                nextFrom.value = null
                controller?.pause()
            }
            syncFromController()
            _remoteVolume.value = remoteVolume(player)
            if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) companionVideo.sync(forceSeek = true)
            // the next page of the list came in after its last song had ended
            if (events.contains(Player.EVENT_TIMELINE_CHANGED) && player.playbackState == Player.STATE_ENDED && remoteSession == null && !asleep &&
                queueFillJob?.isActive == true && player.hasNextMediaItem()) goOnFromEnd(player, player.nextMediaItemIndex)
        }

        // whoever seeks or plays something else, also from the notification or a headset, no longer waits for the next song
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_REMOVE) nextFrom.value = null
        }

        override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
            // reset position so the bar doesn't show the previous track during the gap usb sink lags across a skip
            _position.value = 0f
        }
    }

    private fun remoteVolume(player: Player): RemoteVolume? {
        if (player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE) return null
        val steps = if (player.isCommandAvailable(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS)) player.deviceInfo.maxVolume else 0
        return RemoteVolume(if (steps > 0) (player.deviceVolume.toFloat() / steps).coerceIn(0f, 1f) else 0f, steps)
    }

    fun setRemoteVolume(level: Float) {
        val steps = _remoteVolume.value?.steps?.takeIf { it > 0 } ?: return
        controller?.setDeviceVolume((level * steps).roundToInt(), 0)
    }

    // where the songs autoplay queued start in what's still to come, or -1
    private fun autoplayFrom(c: Player): Int {
        if (autoplayIds.isEmpty()) return -1
        return (c.currentMediaItemIndex + 1 until c.mediaItemCount).firstOrNull { c.getMediaItemAt(it).mediaId in autoplayIds } ?: -1
    }

    // an aurora receiver refuses the picks altogether when one of them is too many
    private fun queueRoom(count: Int): Int =
        if (container.networkOutput.state.value.receiverKind == "Aurora") queueLimit(ownsQueue = true) - count else Int.MAX_VALUE

    // A removed Smart Shuffle pick stays out of later fills of this queue.
    private suspend fun autoplayPicks(
        seeds: List<Song>, queue: List<Song>, limit: Int = Autoplay.BATCH, transitionsFrom: List<Song> = emptyList(),
        libraryFallback: suspend (List<Song>, (Song) -> Boolean) -> List<Song> = { _, _ -> emptyList() },
        libraryOnly: Boolean = false,
    ): List<Song> = container.autoplayPicks(seeds, queue, limit, transitionsFrom, skip = smartIds, likedIds = likes.likedIds.value,
        libraryFallback = libraryFallback, libraryOnly = libraryOnly)

    // the song that next was pressed on has one after it by now, unless the listener chose otherwise
    private fun finishNext(c: Player) {
        val from = nextFrom.value ?: return
        val stays = c.currentMediaItem?.mediaId != from || c.repeatMode != Player.REPEAT_MODE_OFF
        if (!stays && !c.hasNextMediaItem()) return
        nextFrom.value = null
        if (stays) return
        // by its place, as the service only allows a next once it has told about the new songs
        val index = c.nextMediaItemIndex
        if (c.playbackState == Player.STATE_ENDED) goOnFromEnd(c, index) else c.seekTo(index, 0)
    }

    // nothing is on its way any more that next could go on to
    private fun forgetNext() {
        if (autoplayJob?.isActive != true && queueFillJob?.isActive != true && restoreFill?.isActive != true) nextFrom.value = null
    }

    // once the last song in the queue starts, more like what has been playing follows it, so the music never stops;
    // shuffle reorders the queue itself, so the last item is the last to play
    private fun maybeAutoplay() {
        val c = controller ?: return
        val atEnd = c.playbackState == Player.STATE_ENDED
        if (!atEnd) asleep = false
        val index = c.currentMediaItemIndex
        val count = c.mediaItemCount
        if (!autoplayEnabled || asleep || c.repeatMode != Player.REPEAT_MODE_OFF || index < 0 || index != count - 1 || c.isCurrentMediaItemLive || isAlarms(c)) return
        val last = c.getMediaItemAt(index).mediaId
        val tried = "$last#$count"
        if (!autoplayTries.due(tried, atEnd, android.os.SystemClock.elapsedRealtime()) ||
            autoplayJob?.isActive == true && autoplayFor == tried || queueFillJob?.isActive == true || restoreFill?.isActive == true) return
        if (loadingRadio || remoteSession != null || aiDj.state.value.active || _state.value.isMix) return
        val songs = (0 until count).mapNotNull { songById[c.getMediaItemAt(it).mediaId] }
        if (songs.lastOrNull()?.let(Autoplay::follows) != true) return
        autoplayTries.begin(tried, atEnd)
        val seeds = Autoplay.seeds(songs, generatedIds = autoplayIds + smartIds).ifEmpty { return }
        autoplayJob?.cancel()
        autoplayFor = tried
        autoplayJob = viewModelScope.launch {
            val limit = minOf(Autoplay.BATCH, queueRoom(count))
            val more = Autoplay.followers(nextFrom.map { it == last },
                similar = { autoplayPicks(seeds, songs, limit, libraryFallback = container.repository::autoplayAlternatives) },
                others = { autoplayPicks(seeds, songs, limit, libraryFallback = container.repository::autoplayAlternatives, libraryOnly = true) })
            // a new queue or an edit meanwhile means these were picked for a queue that is gone
            val now = controller ?: return@launch
            if (more.isEmpty() || now.mediaItemCount != count || now.getMediaItemAt(count - 1).mediaId != last) {
                autoplayTries.foundNothing(android.os.SystemClock.elapsedRealtime())
                autoplayJob = null
                // the song may have ended in the meantime
                maybeAutoplay()
                return@launch forgetNext()
            }
            val ended = now.playbackState == Player.STATE_ENDED
            songById = songById + more.associateBy { it.id }
            autoplayIds = autoplayIds + more.map { it.id }
            now.addMediaItems(more.map { toMediaItem(it).asAutoplayPick() })
            // the last song finished before the picks arrived, so carry on into them
            if (ended) goOnFromEnd(now, count)
            syncFromController()
        }
    }

    // a player at its end has to be moved on. a speaker also needs starting again, this device plays on unless somebody paused it, such as the sleep timer
    private fun goOnFromEnd(player: Player, index: Int) {
        player.seekTo(index, 0)
        if (player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) player.play()
    }

    // shuffle with autoplay: picks like the queue's songs go in after every few of yours, ahead of time
    private fun maybeSmart() {
        val c = controller ?: return
        if (!smartShuffle || !c.shuffleModeEnabled || smartJob?.isActive == true || isAlarms(c)) return
        // a queue still paging in gets its picks once it's whole, so they spread over all of it
        if (queueFillJob?.isActive == true || restoreFill?.isActive == true) return
        if (remoteSession != null || aiDj.state.value.active || _state.value.isMix) return
        val index = c.currentMediaItemIndex
        val count = c.mediaItemCount
        val currentId = c.currentMediaItem?.mediaId ?: return
        if (index !in 0 until count || currentId in autoplayIds) return
        val playhead = "$currentId#$index#$count"
        if (!smartPending && smartCheckedFor == playhead) return
        smartPending = false
        smartCheckedFor = playhead
        // Wait for the previous batch to play through. End-of-queue Autoplay owns its own suffix.
        val start = index + 1
        var end = start
        while (end < count) {
            val id = c.getMediaItemAt(end).mediaId
            if (id in autoplayIds) break
            if (id in smartIds) return
            end++
        }
        val limit = minOf(Autoplay.smartCount(end - start), queueRoom(count)).takeIf { it > 0 } ?: return
        val context = smartContext
        val songs = (0 until count).map { position ->
            val item = c.getMediaItemAt(position)
            songById[item.mediaId] ?: songOf(item)
        }
        val upcoming = songs.subList(start, end)
        val originals = if (currentId in smartIds) upcoming else songs.subList(index, end)
        val seeds = Autoplay.seeds(originals.asReversed(), Autoplay.SMART_SEEDS)
            .ifEmpty { return }
        smartJob = viewModelScope.launch {
            val picks = autoplayPicks(seeds, songs, limit, transitionsFrom = Autoplay.smartPredecessors(upcoming))
            val now = controller ?: return@launch
            if (context != smartContext || !smartShuffle || !now.shuffleModeEnabled) return@launch
            if (now.currentMediaItemIndex != index || now.mediaItemCount != count ||
                songs.indices.any { now.getMediaItemAt(it).mediaId != songs[it].id }) {
                smartPending = true
                smartJob = null
                maybeSmart()
                return@launch
            }
            if (picks.isEmpty()) return@launch
            val ahead = (start until end).map(now::getMediaItemAt)
            val merged = Autoplay.interleave(ahead, picks.map { toMediaItem(it) })
            // the songs before the first pick stay as they are, so the next one keeps its buffer
            val keep = minOf(Autoplay.SMART_STRIDE, ahead.size)
            songById = songById + picks.associateBy { it.id }
            smartIds = smartIds + picks.map { it.id }
            now.replaceMediaItems(start + keep, end, merged.drop(keep))
            syncFromController()
        }
    }

    // puts autoplay's picks back after your own songs once shuffle has mixed them in, in the order they came
    private fun regroupAutoplay(c: Player): Boolean {
        val start = c.currentMediaItemIndex + 1
        if (start <= 0 || start >= c.mediaItemCount) return false
        val ahead = (start until c.mediaItemCount).map(c::getMediaItemAt)
        // autoplay's set keeps the order its picks came in
        val rank = autoplayIds.withIndex().associate { (i, id) -> id to i }
        val (picks, yours) = ahead.partition { it.mediaId in rank }
        val grouped = yours + picks.sortedBy { rank.getValue(it.mediaId) }
        if (grouped.map { it.mediaId } == ahead.map { it.mediaId }) return false
        c.replaceMediaItems(start, c.mediaItemCount, grouped)
        return true
    }

    // takes the picks shuffle mixed in back out of what's still to come; another queue just forgets them
    private fun dropSmart(sameQueue: Boolean) {
        smartJob?.cancel()
        smartPending = false
        val ids = smartIds
        smartIds = emptySet()
        val c = controller ?: return
        if (ids.isEmpty() || !sameQueue) return
        (c.currentMediaItemIndex + 1 until c.mediaItemCount).filter { c.getMediaItemAt(it).mediaId in ids }
            .asReversed().forEach { c.removeMediaItem(it) }
    }

    // a new queue keeps shuffle with autoplay on and gets picks of its own
    private fun newSmartContext() {
        nextFrom.value = null
        shuffleTaps.clear()
        autoplayTries.reset()
        smartJob?.cancel()
        smartContext++
        smartIds = emptySet()
        smartCheckedFor = null
        smartPending = smartShuffle
    }

    // takes autoplay's upcoming songs back out, last first so the indices ahead stay put
    private fun dropAutoplay() {
        autoplayJob?.cancel()
        nextFrom.value = null
        autoplayTries.reset()
        val ids = autoplayIds
        autoplayIds = emptySet()
        val c = controller ?: return
        (c.currentMediaItemIndex + 1 until c.mediaItemCount).filter { c.getMediaItemAt(it).mediaId in ids }
            .asReversed().forEach { c.removeMediaItem(it) }
        syncFromController()
    }

    // a mix that moved on takes over behind the playing song; what the listener queued themself stays in front
    private suspend fun followMix(next: com.aurora.music.foryou.GeneratedMix) {
        initialQueueReady.await()
        restoreFill?.join()
        val fresh = container.repository.collectionTracks(com.aurora.music.foryou.MIX_KIND, next.id)
        val c = controller ?: return
        val index = c.currentMediaItemIndex
        val s = _state.value
        if (index < 0 || s.queue.size != c.mediaItemCount || queueFillJob?.isActive == true || restoreFill?.isActive == true) return
        if (remoteSession != null || aiDj.state.value.active || s.isMix) return
        val tag = com.aurora.music.foryou.mixCollection(next.id)
        val behind = com.aurora.music.foryou.mixFollowUp(s.queue, index, autoplayIds + smartIds,
            (if (c.shuffleModeEnabled) fresh.shuffled() else fresh).map { it.copy(playbackCollection = tag) })
        if (behind.isEmpty()) return
        autoplayJob?.cancel()
        autoplayIds = emptySet()
        newSmartContext()
        songById = songById + behind.associateBy { it.id }
        origin = QueueOrigin.followed(origin, com.aurora.music.foryou.queueMix(s.queue, index).orEmpty(), next.id)
        c.replaceMediaItems(index + 1, c.mediaItemCount, behind.map { toMediaItem(it) })
        syncFromController()
    }

    init {
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        future.addListener({
            // closed again before the service answered
            if (!viewModelScope.isActive) { MediaController.releaseFuture(future); return@addListener }
            val c = future.get().also { it.addListener(listener) }
            controller = c
            // service survived but vm is fresh rebuild the domain queue so the queue ui isn't empty
            if (c.mediaItemCount > 0 && songById.isEmpty()) rehydrateFromController()
            // the playback service leaves the queue and autoplay to this from here on
            container.queuedSong = { songById[it] }
            syncFromController()
            _remoteVolume.value = remoteVolume(c)
            startTicker()
        }, ContextCompat.getMainExecutor(app))

        viewModelScope.launch {
            container.networkOutput.session.collectLatest { session ->
                if (session == null) { syncFromController(); return@collectLatest }
                undo.clear()
                kotlinx.coroutines.flow.combine(session.status, session.error, session.connected) { status, _, _ -> status }.collect { status ->
                    status?.let(::syncRemote)
                    if (status?.current == null) syncFromController()
                }
            }
        }

        // also set by a device that controls this one, and taken back by the service once the song is over
        viewModelScope.launch {
            combine(container.sleepAtEndOfTrack, container.networkOutput.session) { on, session -> on.takeIf { session == null } }
                .collect { on -> if (on != null) _state.update { it.copy(sleepEndOfTrack = on) } }
        }

        // restore a saved queue only if the service came up empty otherwise keep its queue
        viewModelScope.launch {
            container.sessionReady.collect { ready ->
                if (ready != true || openRestoreAttempted) return@collect
                openRestoreAttempted = true
                while (controller == null) delay(50)
                val c = controller ?: return@collect
                val key = container.currentAccountKey()
                playingAccountKey = key
                val saved = kotlinx.coroutines.withContext(Dispatchers.IO) { savedQueue(key, container.settingsStore.playbackPrefs.first()) }
                // an account switch during the read must not leave this queue under the new key
                if (playingAccountKey == key && c.mediaItemCount == 0 && saved != null && remoteSession == null) restoreQueue(saved)
                initialQueueReady.complete(Unit)
            }
        }

        viewModelScope.launch {
            container.sessionReady.collect { ready -> if (ready == true) refreshLikes() }
        }
        viewModelScope.launch { likes.likedIds.collect { ids -> _state.update { it.copy(likedIds = ids) } } }
        viewModelScope.launch { likes.failures.collect { android.widget.Toast.makeText(getApplication(), appString(R.string.like_failed), android.widget.Toast.LENGTH_SHORT).show() } }
        viewModelScope.launch { follows.failures.collect { android.widget.Toast.makeText(getApplication(), appString(R.string.follow_failed), android.widget.Toast.LENGTH_SHORT).show() } }
        // the playing song's heart counts likes on every account, found by recording
        viewModelScope.launch {
            _state.map { it.current }.distinctUntilChanged { a, b -> a.id == b.id && a.title == b.title && a.artist == b.artist }
                .collect {
                    // the queue of a device controlled from here may come from sources this one doesn't have
                    val queue = if (remoteSession == null) _state.value.queue else emptyList()
                    if (it.id.isNotEmpty()) likes.checkPlaying(it, queue, _state.value.currentIndex)
                }
        }
        // merge options apply to the song on screen right away
        viewModelScope.launch {
            container.settingsStore.mergeFeatures.collect {
                mergeFeatures = it
                commentsFor = null
                syncFromController()
            }
        }
        // a song downloaded after likes were loaded still belongs in the offline liked songs
        viewModelScope.launch {
            container.downloadManager.downloads.collect { downloads ->
                val liked = likes.likedIds.value
                container.repository.markDownloadsLiked(downloads.values.filter { it.liked != true && it.id in liked }.map { it.id }, true)
            }
        }
        // subsonic can't star playlists so locally-liked ones merge into the same set
        viewModelScope.launch { container.settingsStore.likedPlaylists.collect(likes::setLikedPlaylists) }
        // a sleep timer from the evening would stop the wake-up alarm
        viewModelScope.launch {
            AlarmState.on.collect { on ->
                if (!on) return@collect
                sleepJob?.cancel()
                _state.update { it.copy(sleepTimerMinutes = 0, sleepEndOfTrack = false) }
            }
        }
        viewModelScope.launch {
            container.settingsStore.playbackPrefs.collect { p ->
                playbackPrefs = p
                if (autoplayEnabled && !p.autoplayRadio) dropAutoplay()
                autoplayEnabled = p.autoplayRadio
                _state.update { it.copy(longFormSkipButtons = p.longFormSkipButtons) }
                if (_state.value.speed == 1.0f && p.defaultSpeed != 1.0f && _state.value.current.id.isEmpty()) {
                    _state.update { it.copy(speed = p.defaultSpeed) }
                }
            }
        }
        viewModelScope.launch {
            container.madeForYou.following(_state.map { com.aurora.music.foryou.queueMix(it.queue, it.currentIndex) }).collectLatest { followMix(it) }
        }
        // on account change save outgoing queue first stop then restore incoming epoch only bumps on real transitions
        viewModelScope.launch {
            container.accountEpoch.drop(1).collect {
                // likes belong to the account and session readiness doesn't change on a switch, so reload them here
                likes.reset()
                follows.reset()
                persistQueue(force = true)
                container.queueStore.requestFlush()
                suppressPersist = true         // clearing below must not wipe what we just saved
                stopPlayback()
                suppressPersist = false
                val key = container.currentAccountKey()
                playingAccountKey = key
                val saved = savedQueue(key, playbackPrefs)
                if (saved != null) restoreQueue(saved)
            }
        }
    }

    private fun savedQueue(key: String, prefs: PlaybackPrefs): SavedQueue? =
        container.queueStore.run { get(key)?.caughtUp(savedAtMs(key), container.resumePoints, prefs) }

    fun stopPlayback() {
        com.aurora.music.diagnostics.Diagnostics.action { "stop" }
        undo.clear()
        deliveredSongs = emptyList()
        if (remoteSession != null) { container.networkOutput.control(null); return }
        companionVideo.clear()
        cancelMediaSearch()
        cancelQueueFill()
        container.mixController.commands.tryEmit(com.aurora.music.mix.MixCommand.Stop)
        controller?.let { c ->
            runCatching { c.pause(); c.stop(); c.clearMediaItems() }
        }
        songById = emptyMap()
        origin = null
        autoplayJob?.cancel()
        autoplayIds = emptySet()
        newSmartContext()
        smartPending = false
        showNothing()
    }

    private fun showNothing() {
        _state.update {
            it.copy(current = EMPTY_SONG, queue = emptyList(), isPlaying = false, currentIndex = 0, expanded = false, origin = null)
        }
        _position.value = 0f
    }

    private fun persistQueue(force: Boolean = false) {
        // The editable mix is persisted by MixStore; do not restore it as an ordinary queue.
        if (container.mixController.activeProject != null) return
        // a restore still filling in holds only a window of the queue the store already has
        if (suppressPersist || remoteSession != null || restoreFill?.isActive == true) return
        val c = controller ?: return
        val key = playingAccountKey.ifBlank { container.currentAccountKey() }
        if (key.isBlank()) return
        // don't clear on an empty controller it fires at startup before restore and wipes what we're about to restore
        if (c.mediaItemCount == 0 || c.currentMediaItem.isBorrowed() || isAlarms(c)) return
        // the track list only gets rebuilt when the timeline or the song map changed
        val tracks = savedTracks.takeIf { !savedTracksDirty && savedTracksFor === songById && savedTracksCount == c.mediaItemCount }
            ?: (0 until c.mediaItemCount).mapNotNull { songById[c.getMediaItemAt(it).mediaId] }
                .filterNot { it.id.startsWith("aurora-mix:") }.map { it.toSavedTrack() }
                .also { savedTracks = it; savedTracksFor = songById; savedTracksCount = c.mediaItemCount; savedTracksDirty = false }
        if (tracks.isEmpty()) return
        val (shuffled, originalOrder) = shuffleNow(c)
        queueSaver.save(key, playingQueue(tracks, c.currentMediaItemIndex, c.currentPosition, c.savedRepeat, shuffled, originalOrder,
            autoplayIds, smartShuffle, smartIds, liveOrigin(c)), playing = c.effectivelyPlaying, force = force)
    }

    // whether the queue is shuffled, and the order it had before. Two play taps can reach the controller before
    // the service has applied the first shuffle command.
    private fun shuffleNow(c: MediaController): Pair<Boolean, List<String>?> {
        val pending = pendingShuffle?.takeIf { it.first == c.currentMediaItem?.queueToken() }
            ?: return c.shuffleModeEnabled to container.playbackShuffleOrder?.invoke()
        return (pending.second != null) to pending.second
    }

    private fun restoreQueue(sq: SavedQueue,
        songs: List<Song> = sq.tracks.orEmpty().map { container.withDownload(it.toSong()) }.filter { it.id.isNotEmpty() && it.streamUrl.isNotEmpty() },
        positionMs: Long = sq.positionSec * 1000L, play: Boolean = false, fromUndo: Boolean = false) {
        val c = controller ?: return
        if (songs.isEmpty()) return
        songById = songs.associateBy { it.id }
        val idx = sq.currentIndex.coerceIn(0, songs.lastIndex)
        val delivery = deliverQueue(songs, idx, positionMs, restoring = true, origin = sq.origin,
            token = if (fromUndo) newQueueToken() else newRestoredToken(), ordered = !sq.shuffle)
        autoplayIds = sq.autoplay.orEmpty().toSet()
        smartShuffle = sq.shuffle && sq.smartShuffle == true
        smartIds = sq.smartPicks.orEmpty().toSet()
        smartPending = false
        c.playbackParameters = currentParams()
        c.repeatMode = sq.repeatMode
        if (fromUndo) {
            restoreRush.value = true
            c.playWhenReady = play
            c.prepare()
        } else viewModelScope.launch {
            // Defer startup buffering unless a play tap prepares it sooner.
            delay(RESTORE_DEFER_MS)
            if (controller === c && c.mediaItemCount > 0 && c.playbackState == Player.STATE_IDLE && c.playerError == null) c.prepare()
        }
        _state.update {
            it.copy(queue = delivery.songs, current = songs[idx], isPlaying = play, currentIndex = delivery.currentIndex, shuffle = sq.shuffle, origin = sq.origin,
                repeat = when (sq.repeat) { 1 -> RepeatMode.ALL; 2 -> RepeatMode.ONE; else -> RepeatMode.OFF })
        }
        _position.value = positionMs / 1000f
        if (sq.shuffle || fromUndo) setDeliveredShuffle(c, if (sq.shuffle) sq.shuffleOrder ?: songs.map { it.id } else null)
    }

    // the alarm's until its last song is gone, whatever was added to it; asked on every sync, and a queue can be long
    private fun isAlarms(c: Player): Boolean {
        val timeline = c.currentTimeline
        if (timeline !== alarmTimeline) { alarmTimeline = timeline; alarmQueue = c.holdsAlarm() }
        return alarmQueue
    }

    // what was playing before the alarm is still the saved queue
    private fun rememberQueueBeforeAlarm() {
        val saved = playingAccountKey.takeIf { it == container.currentAccountKey() }?.let(container.queueStore::get)
        val songs = saved?.tracks.orEmpty().map { it.toSong() }.filter { it.id.isNotEmpty() && it.streamUrl.isNotEmpty() }
        if (saved == null || songs.isEmpty()) undo.clear()
        else undo.offer(ReplacedQueue(songs, saved, saved.positionSec * 1000L, playWhenReady = false), container.accountEpoch.value)
    }

    private fun rememberReplacedQueue(c: MediaController) {
        if (isAlarms(c)) return rememberQueueBeforeAlarm()
        val count = c.mediaItemCount
        if (count == 0 || playingAccountKey != container.currentAccountKey() || remoteSession != null ||
            aiDj.state.value.active || container.mixController.activeProject != null ||
            c.currentMediaItem.isBorrowed()) {
            undo.clear()
            return
        }
        // Media3 may still have only a contiguous window of a large queue. Each delivery index
        // identifies the occurrence even when a track appears several times before the playhead.
        var first = -1
        var contiguous = queueFillJob?.isActive == true && count < deliveredSongs.size
        val songs = List(count) { index ->
            val item = c.getMediaItemAt(index)
            val extras = item.mediaMetadata.extras
            val original = if (extras != null && queueToken != null && item.queueToken() == queueToken) extras.getInt(DELIVERY_INDEX, -1) else -1
            if (index == 0) first = original
            contiguous = contiguous && original >= 0 && original == first + index
            deliveredSongs.getOrNull(original)?.takeIf { it.id == item.mediaId } ?: songById[item.mediaId] ?: songOf(item)
        }
        val (shuffled, originalOrder) = shuffleNow(c)
        val settings = SavedQueue(
            currentIndex = c.currentMediaItemIndex.coerceIn(songs.indices) + if (contiguous) first else 0,
            shuffle = shuffled, shuffleOrder = originalOrder.takeIf { shuffled }, repeat = c.savedRepeat,
            origin = liveOrigin(c), autoplay = autoplayIds.toList(), smartShuffle = smartShuffle, smartPicks = smartIds.toList(),
        )
        undo.offer(ReplacedQueue(if (contiguous) deliveredSongs else songs, settings, c.currentPosition.coerceAtLeast(0),
            c.playWhenReady), container.accountEpoch.value)
    }

    fun undoQueueReplacement(token: Long) {
        val queue = undo.take(token, container.accountEpoch.value) ?: return
        val c = controller ?: return
        if (remoteSession != null || container.mixController.activeProject != null || aiDj.state.value.active ||
            playingAccountKey != container.currentAccountKey()) return
        // Android Auto or another controller may have replaced the timeline since the offer.
        val expected = queueToken ?: return
        if ((0 until c.mediaItemCount).none { c.getMediaItemAt(it).queueToken() == expected }) return
        cancelMediaSearch()
        restoreQueue(queue.settings, queue.songs, queue.positionMs, queue.playWhenReady, fromUndo = true)
    }

    private fun rehydrateFromController() {
        val c = controller ?: return
        // the saved copy keeps the format details a media item drops
        val savedQueue = container.queueStore.get(playingAccountKey.ifBlank { container.currentAccountKey() })
        val saved = savedQueue?.tracks?.associateBy { it.id }
        // a recreated screen still knows which of the playing queue's songs autoplay added
        if (autoplayIds.isEmpty()) autoplayIds = savedQueue?.autoplay.orEmpty().toSet()
        if (origin == null) {
            origin = savedQueue?.origin
            originToken = c.currentMediaItem?.queueToken()
        }
        // the saved queue comes back after the alarm's songs, with its shuffle
        val own = savedQueue?.tracks.orEmpty().takeIf { isAlarms(c) }
        if (smartIds.isEmpty() && savedQueue?.smartShuffle == true && (c.shuffleModeEnabled || own != null)) {
            smartShuffle = true
            smartIds = savedQueue.smartPicks.orEmpty().toSet()
        }
        songById = own.orEmpty().map { it.toSong() }.associateBy { it.id } + (0 until c.mediaItemCount).map { i ->
            val item = c.getMediaItemAt(i)
            aiDj.known(item.mediaId) ?: saved?.get(item.mediaId)?.toSong() ?: songOf(item)
        }.associateBy { it.id }
    }

    // another device's queue arrives as bare media items, so build songs from them
    private fun fillFromController() {
        val c = controller ?: return
        val replace = remoteSession != null
        val missing = (0 until c.mediaItemCount).map(c::getMediaItemAt).filter { replace || it.mediaId !in songById }
        if (missing.isNotEmpty()) songById = songById + missing.associate { it.mediaId to (aiDj.known(it.mediaId) ?: songOf(it)) }
    }

    private fun remoteIdle(session: com.aurora.music.playback.network.endpoint.ConnectSession) = EMPTY_SONG.copy(title = session.name,
        artist = session.problem()
            ?: appString(if (session.connected.value) R.string.connect_idle_empty else R.string.connect_idle_connecting))

    private fun syncRemote(remote: com.aurora.music.playback.network.endpoint.ConnectStatus) {
        val id = remote.current?.id ?: return
        _state.update { it.copy(speed = remote.speed, sleepTimerMinutes = remote.sleepMinutes, sleepEndOfTrack = remote.sleepEndOfTrack) }
        likes.remote(id, remote.liked)
    }

    fun setSleepTimer(minutes: Int) {
        com.aurora.music.diagnostics.Diagnostics.action { "sleep timer $minutes minutes" }
        if (remoteSession != null) { container.networkOutput.command(com.aurora.music.playback.network.endpoint.ConnectCommand.Sleep(minutes, false)); return }
        sleepJob?.cancel()
        sendSleepFade(start = false)
        container.sleepAtEndOfTrack.value = false
        _state.update { it.copy(sleepTimerMinutes = minutes) }
        if (minutes <= 0) return
        sleepJob = viewModelScope.launch {
            val total = minutes * 60_000L
            delay((total - SLEEP_FADE_MS).coerceAtLeast(0L))
            sendSleepFade(start = true)
            _state.update { it.copy(sleepTimerMinutes = 0) }
        }
    }

    fun setSleepEndOfTrack() {
        com.aurora.music.diagnostics.Diagnostics.action { "sleep at the end of the song" }
        if (remoteSession != null) { container.networkOutput.command(com.aurora.music.playback.network.endpoint.ConnectCommand.Sleep(0, true)); return }
        sleepJob?.cancel()
        sendSleepFade(start = false)
        container.sleepAtEndOfTrack.value = true
        _state.update { it.copy(sleepTimerMinutes = 0) }
    }

    private fun sendSleepFade(start: Boolean) {
        controller?.sendCustomCommand(
            SessionCommand(PlaybackService.CMD_SLEEP_FADE, android.os.Bundle().apply {
                putInt("fadeMs", if (start) SLEEP_FADE_MS.toInt() else 0)
            }),
            android.os.Bundle.EMPTY,
        )
    }

    fun setPreferredDevice(deviceId: Int) {
        com.aurora.music.diagnostics.Diagnostics.action { if (deviceId == 0) "let the system choose the output" else "choose another output" }
        container.preferredAudioDeviceId.value = deviceId
    }

    fun preferredDeviceId(): Int = container.preferredAudioDeviceId.value

    // sleeps while paused and slows to 1 s when no screen is showing the position
    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            activelyPlaying.collectLatest { playing ->
                companionVideo.sync()
                if (!playing) return@collectLatest
                while (true) {
                    delay(if (_position.subscriptionCount.value > 0) 200 else 1000)
                    val c = controller ?: continue
                    companionVideo.sync()
                    if (!c.effectivelyPlaying) continue
                    _position.value = (c.currentPosition / 1000f).coerceAtLeast(0f)
                    persistQueue()
                    maybeAutoplay()
                }
            }
        }
    }

    private fun liveOrigin(c: MediaController): String? {
        val token = originToken ?: return null
        val timeline = c.currentTimeline
        if (timeline !== originTimeline) {
            originTimeline = timeline
            originLive = (0 until c.mediaItemCount).any { c.getMediaItemAt(it).queueToken() == token }
        }
        return origin.takeIf { originLive }
    }

    private fun syncFromController() {
        val c = controller ?: return
        container.mixController.activeProject?.clips?.let { clips ->
            undo.clear()
            songById = songById + clips.associate { it.song.id to it.song }
        }
        // the alarm's last song must not stay on the screen when there was no queue before it
        if (alarmQueue && c.mediaItemCount == 0) showNothing()
        val mediaId = c.currentMediaItem?.mediaId
        val queued = if (mediaId.orEmpty().startsWith("aurora-mix:")) {
            val metadata = c.currentMediaItem!!.mediaMetadata
            Song(mediaId!!, metadata.title?.toString().orEmpty(), metadata.artist?.toString().orEmpty(), "",
                metadata.cover(), (c.duration.coerceAtLeast(0) / 1000).toInt())
        } else mediaId?.let { songById[it] } ?: remoteSession?.let(::remoteIdle) ?: _state.value.current
        val cur = com.aurora.music.playback.PreferredPlayback.applyTo(queued, c.currentMediaItem)
        companionVideo.clearIfSongChanged(cur.id)
        val sourceType = container.repository.sourceType(cur)
        loadComments(cur)
        val videoUri = c.currentMediaItem?.localConfiguration?.uri
        // the queue only gets rebuilt when the timeline or the song map changed
        val timeline = c.currentTimeline
        val before = queueSongs
        val q = queueSongs.takeIf { timeline === queueSongsTimeline && songById === queueSongsFor }
            ?: (0 until c.mediaItemCount).mapNotNull { i -> songById[c.getMediaItemAt(i).mediaId] }
                .also { queueSongs = it; queueSongsTimeline = timeline; queueSongsFor = songById }
        if (cur.id != lastKeyInfoId) {
            val id = cur.id
            lastKeyInfoId = id
            lastKeyInfo = null
            // the sonic store can block on its first parse
            viewModelScope.launch {
                val info = withContext(Dispatchers.IO) { runCatching { container.sonicEngine.keyInfo(cur) }.getOrNull() } ?: return@launch
                if (lastKeyInfoId != id) return@launch
                lastKeyInfo = info
                _state.update { it.copy(bpm = info.bpm, camelot = info.camelot, keyName = info.name) }
            }
        }
        val ki = lastKeyInfo
        val playingOrigin = liveOrigin(c)?.takeIf { c.playbackState != Player.STATE_ENDED }
        if (_state.value.origin != playingOrigin) shuffleTaps.clear()
        _state.update {
            it.copy(
                current = cur,
                radioNowPlaying = if (cur.isRadio()) c.currentMediaItem?.mediaMetadata?.extras.radioNowPlaying() else null,
                timelineDurationSec = (c.duration.coerceAtLeast(0) / 1000).toInt(),
                isLive = c.isCurrentMediaItemLive || (cur.isRadio() && !cur.isDjSpeech()),
                hasVideo = (c.currentTracks.isTypeSupported(C.TRACK_TYPE_VIDEO) &&
                    c.isCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)) || companionVideo.isReady,
                canSelectVideoQuality = if (companionVideo.isReady) !companionVideo.isCanvas
                    else videoUri?.scheme == "aurora-yt" && videoUri.host == "video",
                videoQualityHeight = if (companionVideo.isReady) companionVideo.qualityHeight.takeIf { !companionVideo.isCanvas }
                    else videoUri?.getQueryParameter("quality")?.toIntOrNull(),
                videoIsCanvas = companionVideo.isCanvas,
                supportsCanvas = container.repository.supportsCanvas(cur) && mergeFeatures.canvasFor(sourceType),
                supportsMusicVideo = mergeFeatures.videosFor(sourceType),
                isMix = container.mixController.activeProject != null,
                isPlaying = c.effectivelyPlaying,
                shuffle = c.shuffleModeEnabled,
                repeat = when (c.repeatMode) {
                    Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                    Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                    else -> RepeatMode.OFF
                },
                queue = if (q.isNotEmpty() || remoteSession != null) q else it.queue,
                remote = remoteSession != null,
                // a finished queue starts over from its page instead of resuming at the end
                origin = playingOrigin,
                currentIndex = c.currentMediaItemIndex.coerceAtLeast(0),
                autoplayFrom = autoplayFrom(c),
                smartShuffle = smartShuffle && c.shuffleModeEnabled,
                smartPicks = smartIds,
                bpm = ki?.bpm ?: 0,
                camelot = ki?.camelot ?: "",
                keyName = ki?.name ?: "",
            )
        }
        _position.value = (c.currentPosition / 1000f).coerceAtLeast(0f)
        activelyPlaying.value = c.effectivelyPlaying
        maybeEnrichLocal(_state.value.current)
        maybeFillAlbum(_state.value.current)
        persistQueue()
        // the listener's queue is back after the alarm, with its shuffle and the picks in it
        if (isAlarms(c)) return drainShuffleTaps(c)
        // shuffle went off some other way (a new queue in order, the notification), so its picks go too
        // (only on the change itself: a restored queue is briefly in order until the service shuffles it again)
        val shuffled = c.shuffleModeEnabled
        if (smartShuffle && syncedShuffle && !shuffled && remoteSession == null) { smartShuffle = false; dropSmart(Autoplay.reordered(before, q)) }
        val shuffledNow = shuffled && !syncedShuffle
        syncedShuffle = shuffled
        drainShuffleTaps(c)
        // shuffle mixes only your songs; autoplay's picks stay after them
        // regrouping syncs again with the new order, which is the one to fill
        if (shuffledNow && remoteSession == null && autoplayIds.isNotEmpty() && regroupAutoplay(c)) return
        finishNext(c)
        maybeSmart()
        maybeAutoplay()
    }

    private val albumLookups = java.util.Collections.synchronizedSet(HashSet<String>())
    private fun maybeFillAlbum(song: Song) {
        if (song.id.isEmpty() || song.album.isNotBlank() || song.streamUrl.isBlank() || song.isRadio() || song.isPodcast()) return
        if (song.id.startsWith("aurora-mix:") || !albumLookups.add(song.id)) return
        viewModelScope.launch(Dispatchers.IO) {
            val found = runCatching { container.repository.songFor(song.id) }.getOrNull()
                ?.takeIf { it.album.isNotBlank() } ?: return@launch
            fun fill(s: Song) = s.copy(album = found.album, albumId = s.albumId.ifBlank { found.albumId })
            withContext(Dispatchers.Main.immediate) {
                songById = songById.mapValues { (id, s) -> if (id == song.id) fill(s) else s }
                _state.update { st -> st.copy(current = if (st.current.id == song.id) fill(st.current) else st.current,
                    queue = st.queue.map { if (it.id == song.id) fill(it) else it }) }
            }
        }
    }

    fun requestMusicVideo(canvas: Boolean, onResult: (String) -> Unit) {
        companionVideo.request(_state.value.current, canvas) {
            onResult(appString(if (canvas) R.string.canvas_not_found else R.string.video_match_not_found))
        }
    }

    fun setMusicVideoVisible(visible: Boolean) {
        companionVideo.setVisible(visible)
    }

    // mediastore lacks sample-rate/bit-depth pull them for the playing track via retriever once each
    private val enrichedLocal = java.util.Collections.synchronizedSet(HashSet<String>())
    private fun maybeEnrichLocal(song: Song) {
        if (song.id.isEmpty() || !song.streamUrl.startsWith("content://")) return
        if (song.sampleRateHz > 0) return
        if (!enrichedLocal.add(song.id)) return
        viewModelScope.launch(Dispatchers.IO) {
            val mmr = android.media.MediaMetadataRetriever()
            val result = runCatching {
                mmr.setDataSource(getApplication(), Uri.parse(song.streamUrl))
                fun key(k: Int) = mmr.extractMetadata(k)?.toIntOrNull() ?: 0
                val sr = if (android.os.Build.VERSION.SDK_INT >= 31) key(android.media.MediaMetadataRetriever.METADATA_KEY_SAMPLERATE) else 0
                val bd = if (android.os.Build.VERSION.SDK_INT >= 31) key(android.media.MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE) else 0
                val br = key(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE) / 1000
                Triple(sr, bd, br)
            }.getOrNull()
            runCatching { mmr.release() }
            val (sr, bd, br) = result ?: return@launch
            if (sr <= 0 && bd <= 0 && br <= 0) return@launch
            fun enrich(s: Song) = s.copy(
                sampleRateHz = if (sr > 0) sr else s.sampleRateHz,
                bitDepth = if (bd > 0) bd else s.bitDepth,
                bitrateKbps = if (s.bitrateKbps > 0) s.bitrateKbps else br,
            )
            withContext(Dispatchers.Main.immediate) {
                songById = songById.mapValues { (id, s) -> if (id == song.id) enrich(s) else s }
                _state.update { st -> if (st.current.id == song.id) st.copy(current = enrich(st.current)) else st }
            }
        }
    }

    private fun toMediaItem(song: Song): MediaItem = com.aurora.music.playback.songMediaItem(song, container.repository)

    // an edit while a restored queue fills in waits for it, the saved queue stays untouched until then
    private fun afterRestoreFill(action: (shift: Int) -> Unit): Boolean {
        val fill = restoreFill?.takeIf { it.isActive } ?: return false
        val c = controller ?: return false
        val before = c.currentMediaItemIndex
        restoreRush.value = true
        viewModelScope.launch { fill.join(); if (controller === c) action(c.currentMediaItemIndex - before) }
        return true
    }

    private fun leaveMixThen(action: () -> Unit): Boolean {
        val c = controller ?: return false
        if (container.mixController.state.value.projectId.isBlank() && !c.currentMediaItem?.mediaId.orEmpty().startsWith("aurora-mix:")) return false
        val generation = playbackRequestGeneration
        val account = container.currentAccountKey()
        val epoch = container.accountEpoch.value
        val future = c.sendCustomCommand(SessionCommand(PlaybackService.CMD_EXIT_MIX, android.os.Bundle.EMPTY), android.os.Bundle.EMPTY)
        future.addListener({
            viewModelScope.launch {
                repeat(100) {
                    if (generation != playbackRequestGeneration || epoch != container.accountEpoch.value ||
                        account != container.currentAccountKey() || container.sessionReady.value != true) return@launch
                    if (c.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) { action(); return@launch }
                    delay(20)
                }
            }
        }, ContextCompat.getMainExecutor(getApplication()))
        return true
    }

    // [later] only follows on another device, a queue here is filled up by whoever starts it
    fun playAll(songs: List<Song>, startIndex: Int = 0, collection: PlaybackCollectionIdentity? = null, origin: String? = null,
        resumeWholeItem: Boolean = false, later: Flow<List<Song>>? = null) {
        val picked = songs.getOrNull(startIndex)
        // a lone song is an explicit pick and plays even when hidden
        val kept = if (songs.size > 1) container.repository.visible(songs) else songs
        if (kept.size != songs.size) return playAll(kept, kept.indexOfFirst { it === picked }.coerceAtLeast(0), collection, origin, resumeWholeItem, later)
        com.aurora.music.diagnostics.Diagnostics.action { "play ${songs.size} songs from number ${startIndex + 1}" }
        cancelMediaSearch()
        starts.next()
        if (leaveMixThen { playAll(songs, startIndex, collection, origin, resumeWholeItem, later) }) return
        val c = controller ?: return
        if (songs.isEmpty()) return
        aiDj.replacedBy(songs)
        container.haptic()
        remoteSession?.let { remote ->
            val start = SpokenPlayback.queueStart(songs, startIndex.coerceIn(0, songs.lastIndex), resumeWholeItem, container.resumePoints, playbackPrefs)
            return remote.playCollection(songs, start.index, shuffle = false, positionMs = start.positionMs, rest = later)
        }
        rememberReplacedQueue(c)
        smartShuffle = false
        playingAccountKey = container.currentAccountKey()
        val contextual = songs.map { container.withDownload(it).copy(playbackCollection = collection) }
        songById = contextual.associateBy { it.id }
        val start = SpokenPlayback.queueStart(contextual, startIndex.coerceIn(0, songs.lastIndex), resumeWholeItem, container.resumePoints, playbackPrefs)
        val idx = start.index
        val delivery = deliverQueue(contextual, idx, start.positionMs, origin = origin)
        c.playbackParameters = currentParams()
        c.prepare()
        c.play()
        // fresh context plays in order make sure shuffle is off
        setDeliveredShuffle(c, null)
        _state.update { it.copy(queue = delivery.songs, currentIndex = delivery.currentIndex, current = contextual[idx], isPlaying = true, shuffle = false, smartShuffle = false, smartPicks = emptySet(), origin = origin) }
        _position.value = start.positionMs / 1000f
    }

    fun play(song: Song) = playAll(listOf(song), 0)

    // a song must not be read while its file is rewritten; a stopped player keeps its queue and position
    suspend fun <T> releasingFile(url: String, block: suspend () -> T): T {
        val c = controller
        val next = c?.nextMediaItemIndex?.takeIf { it != C.INDEX_UNSET }?.let { songById[c.getMediaItemAt(it).mediaId] }
        val reading = c != null && (c.playbackState == Player.STATE_READY || c.playbackState == Player.STATE_BUFFERING) &&
            (url == _state.value.current.streamUrl || url == next?.streamUrl)
        if (c == null || !reading || remoteSession != null || _state.value.isMix ||
            c.deviceInfo.playbackType != androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_LOCAL) return block()
        c.stop()
        try {
            return block()
        } finally {
            if (controller === c && c.mediaItemCount > 0 && c.playbackState == Player.STATE_IDLE) c.prepare()
        }
    }

    fun playFromSearch(request: MediaSearchRequest) {
        cancelMediaSearch()
        val mine = starts.next()
        mediaSearchJob = viewModelScope.launch {
            try {
                withTimeout(15_000) {
                    container.sessionReady.first { it == true }
                    initialQueueReady.await()
                    val epoch = container.accountEpoch.value
                    val account = container.currentAccountKey()
                    if (request.kind == MediaSearchRequest.Kind.RESUME) {
                        controller?.takeIf { it.mediaItemCount > 0 }?.let {
                            if (it.playbackState == Player.STATE_ENDED) it.seekToDefaultPosition()
                            if (it.playbackState == Player.STATE_IDLE) it.prepare()
                            it.play()
                        }
                    } else {
                        val songs = request.resolve(container.repository::search, container.repository::collectionTracks,
                            container.repository::allPlaylists)
                        ensureActive()
                        if (starts.isLast(mine) && container.accountEpoch.value == epoch && container.currentAccountKey() == account && container.sessionReady.value == true) {
                            if (songs.isEmpty()) throw java.util.NoSuchElementException(request.query)
                            mediaSearchJob = null
                            playAll(songs)
                        }
                    }
                }
            } catch (failed: Exception) {
                // taking too long is a failure like any other, a newer request ends this one in silence
                if (failed is CancellationException && failed !is TimeoutCancellationException) throw failed
                android.widget.Toast.makeText(getApplication(), appString(R.string.text_couldn_t_play_this_search_a68a3a), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun cancelMediaSearch() {
        playbackRequestGeneration++
        mediaSearchJob?.cancel()
        mediaSearchJob = null
    }

    fun playCollection(kind: String, id: String, loaded: List<Song>, startIndex: Int?, total: Int) =
        playCollection(kind, id, loaded, startIndex, total, CollectionShuffle.OFF)

    fun playCollection(kind: String, id: String, loaded: List<Song>, startIndex: Int?, total: Int, mode: CollectionShuffle) {
        com.aurora.music.diagnostics.Diagnostics.action { "play a $kind of $total songs${startIndex?.let { ", number ${it + 1}" }.orEmpty()}, shuffle ${mode.name.lowercase()}" }
        cancelMediaSearch()
        starts.next()
        if (leaveMixThen { playCollection(kind, id, loaded, startIndex, total, mode) }) return
        val collection = container.repository.playbackCollectionIdentity(kind, id)
        val origin = QueueOrigin.of(kind, id)
        val picked = startIndex?.let(loaded::getOrNull)
        val songs = container.repository.playable(kind, id, loaded, picked)
        if (songs.isEmpty()) return
        val pickedIndex = picked?.let { track -> songs.indexOfFirst { it === track }.takeIf { it >= 0 } }
        remoteSession?.let { remote ->
            return remote.playCollection(songs, pickedIndex, shuffle = mode != CollectionShuffle.OFF,
                rest = container.repository.remainingPages(kind, id, loaded, total))
        }
        if (mode == CollectionShuffle.OFF) playAll(songs, pickedIndex ?: 0, collection, origin, resumeWholeItem = startIndex == null)
        else shufflePlay(songs, collection, origin, picked, mode == CollectionShuffle.SMART)
        fillQueue(kind, id, loaded, total, collection)
    }

    fun shuffleCollection(kind: String, id: String, loaded: List<Song>, total: Int) =
        playCollection(kind, id, loaded, null, total, CollectionShuffle.from(true, smartShuffle))

    private data class QueueDelivery(val songs: List<Song>, val currentIndex: Int)

    private fun cancelQueueFill() {
        queueFillJob?.cancel()
        queueFillJob = null
    }

    private fun newQueueToken(): String = java.util.UUID.randomUUID().toString()

    private fun queueItem(song: Song, token: String, index: Int = -1): MediaItem = toMediaItem(song).withExtras {
        putString(PlaybackService.QUEUE_TOKEN, token)
        if (index >= 0) putInt(DELIVERY_INDEX, index)
    }

    // mixing songs into a shuffled queue rebuilds all that is still to come, so it gets fewer and larger helpings as it grows
    private fun waitsForMore(c: MediaController, held: Int): Boolean = c.shuffleModeEnabled && held * 2 < c.mediaItemCount - c.currentMediaItemIndex

    // [ordered] songs come as they are in the list, a shuffled queue mixes them in once no [more] follow at once
    private suspend fun appendQueue(c: MediaController, token: String, expectedCount: Int,
        songs: List<Song>, prepend: Boolean = false, waitForInitialQueue: Boolean = false, startIndex: Int = -1,
        ordered: Boolean = false, more: Boolean = false): Boolean {
        if (controller !== c) return false
        val args = Bundle().apply {
            putString("token", token)
            putInt("count", (expectedCount - hiddenFromList).coerceAtLeast(1))
            putBoolean("prepend", prepend)
            putBoolean("ordered", ordered)
            putBoolean("more", more)
            putParcelableArrayList("items", ArrayList(songs.mapIndexed { i, song ->
                queueItem(song, token, if (startIndex >= 0) startIndex + i else -1).toBundleIncludeLocalConfiguration()
            }))
        }
        val deadline = android.os.SystemClock.elapsedRealtime() + if (waitForInitialQueue) 2_000 else 0
        while (true) {
            val future = c.sendCustomCommand(SessionCommand(PlaybackService.CMD_QUEUE_APPEND, Bundle.EMPTY), args)
            val result = suspendCancellableCoroutine<androidx.media3.session.SessionResult?> { continuation ->
                future.addListener({
                    if (continuation.isActive) continuation.resume(runCatching { future.get() }.getOrNull())
                }, ContextCompat.getMainExecutor(getApplication()))
                continuation.invokeOnCancellation { future.cancel(false) }
            }
            if (result?.resultCode == androidx.media3.session.SessionResult.RESULT_SUCCESS) return true
            val reason = result?.extras?.getString("reason") ?: "session unavailable"
            if (reason != "queue changed" || android.os.SystemClock.elapsedRealtime() >= deadline) {
                com.aurora.music.util.AppLog.w("AuroraQueue", "Backfill stopped: $reason; expected=$expectedCount; actual=${result?.extras?.getInt("count", -1)}")
                return false
            }
            delay(25)
        }
    }

    // sets a safe initial window (containing startIndex) then backfills the rest of a large in-memory
    // list in chunks, forward first then the songs before startIndex prepended so skip-back still works.
    // returns whatever was actually included in the synchronous setMediaItems call, and where the
    // "current" song landed within it — the controller resets to a local index for the windowed case.
    private fun deliverQueue(songs: List<Song>, startIndex: Int, startPositionMs: Long, restoring: Boolean = false, origin: String? = null,
        token: String = newQueueToken(), ordered: Boolean = true): QueueDelivery {
        autoplayJob?.cancel()
        autoplayIds = emptySet()
        newSmartContext()
        cancelQueueFill()
        val c = controller ?: return QueueDelivery(emptyList(), 0)
        queueToken = token
        deliveredSongs = songs
        hiddenFromList = 0
        this.origin = origin
        originToken = token
        originTimeline = null
        if (songs.size <= QUEUE_BATCH) {
            c.setMediaItems(songs.mapIndexed { i, song -> queueItem(song, token, i) }, startIndex, startPositionMs)
            return QueueDelivery(songs, startIndex)
        }
        val windowEnd = (startIndex + QUEUE_BATCH).coerceAtMost(songs.size)
        val initial = songs.subList(startIndex, windowEnd)
        c.setMediaItems(initial.mapIndexed { i, song -> queueItem(song, token, startIndex + i) }, 0, startPositionMs)
        // each appended chunk's timeline event already syncs the state
        if (restoring) restoreRush.value = false
        // starts once the player has been told whether this queue is a shuffled one
        queueFillJob = viewModelScope.launch(Dispatchers.Main) {
            // a restored queue nobody plays or edits yet fills in after launch rather than during it
            if (restoring) withTimeoutOrNull(RESTORE_DEFER_MS) { combine(activelyPlaying, restoreRush) { p, r -> p || r }.first { it } }
            var delivered = initial.size
            var held = 0
            fun more(chunk: Int, last: Boolean): Boolean {
                held += chunk
                return (!last && waitsForMore(c, held)).also { if (!it) held = 0 }
            }
            var tail = windowEnd
            while (tail < songs.size) {
                val chunk = songs.subList(tail, (tail + QUEUE_BATCH).coerceAtMost(songs.size))
                if (!appendQueue(c, token, delivered, chunk, waitForInitialQueue = delivered == initial.size, startIndex = tail, ordered = ordered,
                        more = more(chunk.size, last = tail + chunk.size == songs.size))) return@launch
                delivered += chunk.size
                tail += chunk.size
                delay(40)
            }
            var head = startIndex
            while (head > 0) {
                val chunkStart = (head - QUEUE_BATCH).coerceAtLeast(0)
                val chunk = songs.subList(chunkStart, head)
                if (!appendQueue(c, token, delivered, chunk, prepend = true, waitForInitialQueue = delivered == initial.size, startIndex = chunkStart, ordered = ordered,
                        more = more(chunk.size, last = chunkStart == 0))) return@launch
                delivered += chunk.size
                head = chunkStart
                delay(40)
            }
        }
        if (restoring) restoreFill = queueFillJob
        checkSmartAfterQueueFill()
        return QueueDelivery(initial, 0)
    }

    // the in-memory backfill deliverQueue just started must finish first, or everything past the first batch is lost
    private fun fillQueue(kind: String, id: String, loaded: List<Song>, total: Int, collection: PlaybackCollectionIdentity?) {
        if (loaded.size >= total || total <= 0 || container.repository.isOffline) return
        val backfill = queueFillJob
        queueFillJob = viewModelScope.launch {
            try {
                backfill?.join()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                backfill?.cancel()
                throw cancelled
            }
            val c = controller ?: return@launch
            val token = queueToken ?: return@launch
            val initialCount = deliveredSongs.size
            var delivered = initialCount
            val have = loaded.mapTo(HashSet()) { it.id }
            val pending = ArrayList<Song>()
            suspend fun deliver(): Boolean {
                val chunks = pending.chunked(QUEUE_BATCH)
                songById = songById + pending.associateBy { it.id }
                pending.clear()
                // the queue shows none of them before the last ones are there
                for ((i, chunk) in chunks.withIndex()) {
                    if (!appendQueue(c, token, delivered, chunk, waitForInitialQueue = delivered == initialCount,
                            ordered = true, more = i < chunks.lastIndex)) return false
                }
                delivered += chunks.sumOf { it.size }
                syncFromController()
                return true
            }
            var offset = loaded.size
            while (offset < total) {
                val page = patientPage { container.repository.detailPage(kind, id, offset) }
                ensureActive()
                if (page.isEmpty()) break
                pending += container.repository.playable(kind, id, page.filter { it.id.isNotEmpty() && have.add(it.id) })
                    .map { it.copy(playbackCollection = collection) }
                offset += page.size
                if (pending.isNotEmpty() && !waitsForMore(c, pending.size) && !deliver()) return@launch
                delay(180) // stay clear of spotify rate limit
            }
            if (pending.isNotEmpty()) deliver()
        }
        checkSmartAfterQueueFill()
    }

    // the songs that are in play at once; the others follow when the library has been read
    fun playSongs(library: SongQueue, picked: Song? = null, shuffle: Boolean = false) {
        com.aurora.music.diagnostics.Diagnostics.action { "play the library${if (shuffle) " shuffled" else ""}" }
        cancelMediaSearch()
        starts.next()
        if (leaveMixThen { playSongs(library, picked, shuffle) }) return
        // another device gets them from [others], and mixes them itself
        val rest = library.rest?.takeIf { remoteSession == null }
        val later = if (rest == null) library.others(container.repository) else null
        // only a few up front, so the shuffle still mixes the whole library
        val first = if (shuffle && rest != null) container.repository.visible(library.songs).shuffled().take(SHUFFLE_START) else library.songs
        val index = picked?.let { song -> first.indexOfFirst { it.id == song.id } } ?: 0
        if (picked != null && index < 0) return play(picked)
        val replaced = queueToken
        if (shuffle) shufflePlay(first, null, null, null, smartShuffle, later) else playAll(first, index, later = later)
        if (rest != null && queueToken != replaced) appendLater(first, shuffle) { rest().ifEmpty { library.songs } }
    }

    // any other queue or an edit of this one ends it, like the backfill of a long playlist
    private fun appendLater(queued: List<Song>, shuffle: Boolean, load: suspend () -> List<Song>) {
        val token = queueToken ?: return
        val delivered = deliveredSongs.size
        val backfill = queueFillJob
        queueFillJob = viewModelScope.launch {
            try { backfill?.join() } catch (cancelled: CancellationException) { backfill?.cancel(); throw cancelled }
            val following = container.repository.following(queued, load())
            val c = controller ?: return@launch
            // the new queue's own shuffle can still be on its way to the player
            val mixed = shuffle && (pendingShuffle?.takeIf { it.first == token }?.let { it.second != null } ?: c.shuffleModeEnabled)
            val more = container.repository.visible(following.more).let { if (mixed) it.shuffled() else it }
            songById = songById + more.associateBy { it.id }
            var count = delivered
            var held = 0
            val chunks = more.chunked(QUEUE_BATCH)
            for ((i, chunk) in chunks.withIndex()) {
                held += chunk.size
                // when it was shuffled since it started, they go between the ones still to come
                val wait = !shuffle && i < chunks.lastIndex && waitsForMore(c, held)
                if (!appendQueue(c, token, count, chunk, waitForInitialQueue = count == delivered, ordered = !shuffle, more = wait)) return@launch
                if (!wait) held = 0
                count += chunk.size
                delay(40)
            }
            // turning shuffle off puts the whole library in order, not just the first few
            if (shuffle) { if (c.shuffleModeEnabled) setDeliveredShuffle(c, following.order) else sendShuffle(0, order = following.order) }
        }
        checkSmartAfterQueueFill()
    }

    // The last timeline update arrives while the backfill job is still active.
    private fun checkSmartAfterQueueFill() {
        queueFillJob?.invokeOnCompletion { error ->
            // and the last song may have ended meanwhile
            viewModelScope.launch { if (error == null) { maybeSmart(); maybeAutoplay() }; forgetNext() }
        }
    }

    fun startSonicRadio(seed: Song = _state.value.current, onResult: (String) -> Unit = {}) {
        com.aurora.music.diagnostics.Diagnostics.action { "start a radio" }
        cancelMediaSearch()
        if (seed.id.isEmpty() || loadingRadio) return
        val mine = starts.next()
        radioStart = mine
        viewModelScope.launch {
            suspend fun serverRadio(): List<Song> = try {
                container.repository.radio(seed.id).filter { it.id != seed.id }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { emptyList() }
            // looking for songs takes a while, and what was started meanwhile stays
            fun begin(songs: List<Song>, message: String) {
                if (!starts.isLast(mine)) return
                playAll(songs, 0)
                onResult(message)
            }
            try {
                val preferServer = container.repository.prefersServerRadio(seed.id)
                if (preferServer) {
                    val more = serverRadio()
                    if (more.isNotEmpty()) return@launch begin(listOf(seed) + more, appString(R.string.text_radio_started_31fe2c))
                }
                val sonic = try { container.sonicEngine.buildRadio(seed) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { emptyList() }
                if (sonic.size >= 2) begin(sonic, appString(R.string.text_sonic_radio_similar_tracks_653156, (sonic.size - 1)))
                else {
                    val more = if (preferServer) emptyList() else serverRadio()
                    if (more.isNotEmpty()) begin(listOf(seed) + more, appString(R.string.text_radio_started_31fe2c))
                    else onResult(appString(R.string.text_not_enough_analyzed_tracks_run_sonic_analysis_in_settings_007d98))
                }
            } finally {
                if (radioStart == mine) radioStart = null
            }
        }
    }

    fun startAutoDj(seed: Song = _state.value.current, onResult: (String) -> Unit = {}) {
        com.aurora.music.diagnostics.Diagnostics.action { "start the auto dj" }
        cancelMediaSearch()
        if (seed.id.isEmpty() || loadingRadio) return
        val mine = starts.next()
        radioStart = mine
        viewModelScope.launch {
            val set = runCatching { container.sonicEngine.buildAutoDj(seed) }.getOrDefault(emptyList())
            if (!starts.isLast(mine)) return@launch
            radioStart = null
            if (set.size >= 2) {
                playAll(set, 0)
                onResult(appString(R.string.text_auto_dj_tracks_key_tempo_matched_83c6cc, (set.size)))
            } else startSonicRadio(seed, onResult)
        }
    }

    fun startAiDj(onResult: (String) -> Unit = {}) {
        com.aurora.music.diagnostics.Diagnostics.action { "start the ai dj" }
        val queue = container.aiDjQueue ?: return onResult(appString(R.string.ai_dj_nothing))
        val mine = starts.next()
        aiDj.start(queue, { if (starts.isLast(mine)) playAll(it, 0) else aiDj.stop() }) { ok ->
            if (!ok || aiDj.state.value.active) onResult(appString(if (ok) R.string.ai_dj_started else R.string.ai_dj_nothing))
        }
    }

    fun switchAiDj() { container.aiDjQueue?.let(aiDj::switchUp) }

    fun steerAiDj(text: String) { container.aiDjQueue?.let { aiDj.steer(text, it) } }

    fun stopAiDj() = aiDj.stop()

    fun listenAiDj(): Boolean = container.aiDjQueue?.let(aiDj::startListening) == true

    fun hearAiDj() { container.aiDjQueue?.let(aiDj::stopListening) }

    fun shufflePlay(songs: List<Song>, collection: PlaybackCollectionIdentity? = null, origin: String? = null) =
        shufflePlay(songs, collection, origin, null, smartShuffle)

    private fun shufflePlay(songs: List<Song>, collection: PlaybackCollectionIdentity?, origin: String?, picked: Song?, smart: Boolean,
        later: Flow<List<Song>>? = null) {
        val kept = container.repository.visible(songs)
        if (kept.size != songs.size) return shufflePlay(kept, collection, origin, picked, smart, later)
        cancelMediaSearch()
        starts.next()
        if (leaveMixThen { shufflePlay(songs, collection, origin, picked, smart, later) }) return
        val c = controller ?: return
        if (songs.isEmpty()) return
        aiDj.replacedBy(songs)
        remoteSession?.let { return it.playCollection(songs, null, shuffle = true, rest = later) }
        rememberReplacedQueue(c)
        playingAccountKey = container.currentAccountKey()
        val contextual = songs.map { container.withDownload(it).copy(playbackCollection = collection) }
        songById = contextual.associateBy { it.id }
        val shuffled = contextual.shuffledStartingAt(picked?.let { track -> songs.indexOfFirst { it === track } })
        val delivery = deliverQueue(shuffled, 0, 0L, origin = origin, ordered = false)
        smartShuffle = smart
        smartPending = smart
        c.playbackParameters = currentParams()
        c.prepare()
        c.play()
        _state.update { it.copy(queue = delivery.songs, currentIndex = delivery.currentIndex, current = shuffled[0], isPlaying = true, shuffle = true, smartShuffle = smart, smartPicks = emptySet(), origin = origin) }
        _position.value = 0f
        setDeliveredShuffle(c, songs.map { it.id })
    }

    // A replacement already has its final physical order. The previous queue's unshuffle
    // order may include the very same track IDs and must never rearrange this one.
    private fun setDeliveredShuffle(c: MediaController, originalOrder: List<String>?) {
        val command = shuffleTaps.awaitMode(originalOrder != null)
        val request = queueToken?.let { it to originalOrder }
        pendingShuffle = request
        val result = c.sendCustomCommand(SessionCommand(PlaybackService.CMD_SHUFFLE, Bundle().apply {
            putInt("target", if (originalOrder == null) 0 else 1)
            putBoolean("delivered", true)
            originalOrder?.let { putStringArrayList("order", ArrayList(it)) }
        }), Bundle.EMPTY)
        observeShuffleResult(result, command) { if (pendingShuffle === request) pendingShuffle = null }
    }

    fun addToQueue(song: Song): Unit = addToQueue(listOf(song))

    fun addToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        com.aurora.music.diagnostics.Diagnostics.action { "add ${songs.size} songs to the queue" }
        if (leaveMixThen { addToQueue(songs) }) return
        if (afterRestoreFill { addToQueue(songs) }) return
        val c = controller ?: run { playAll(songs); return }
        if (c.mediaItemCount == 0) { playAll(songs); return }
        val added = songs.map(container::withDownload)
        songById = songById + added.associateBy { it.id }
        val items = added.map { toMediaItem(it) }
        // what you add yourself plays before autoplay's picks
        val autoplay = autoplayFrom(c)
        if (autoplay >= 0) c.addMediaItems(autoplay, items) else c.addMediaItems(items)
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        syncFromController()
    }

    fun playNext(song: Song): Unit = playNext(listOf(song))

    fun playNext(songs: List<Song>) {
        if (songs.isEmpty()) return
        com.aurora.music.diagnostics.Diagnostics.action { "play ${songs.size} songs next" }
        if (leaveMixThen { playNext(songs) }) return
        if (afterRestoreFill { playNext(songs) }) return
        val c = controller ?: run { playAll(songs); return }
        if (c.mediaItemCount == 0) { playAll(songs); return }
        val added = songs.map(container::withDownload)
        songById = songById + added.associateBy { it.id }
        val idx = (c.currentMediaItemIndex + 1).coerceIn(0, c.mediaItemCount)
        c.addMediaItems(idx, added.map { toMediaItem(it) })
        syncFromController()
    }

    fun seekChapter(target: SpokenSeek) {
        val c = controller ?: return
        val itemId = _state.value.current.spokenPart?.itemId ?: return
        if (songById[target.songId]?.spokenPart?.itemId != itemId) return
        val index = (0 until c.mediaItemCount).firstOrNull { c.getMediaItemAt(it).mediaId == target.songId } ?: return
        c.seekTo(index, target.positionMs)
    }

    fun jumpTo(index: Int) {
        com.aurora.music.diagnostics.Diagnostics.action { "jump to number ${index + 1} of the queue" }
        cancelMediaSearch()
        starts.next()
        val c = controller ?: return
        container.haptic()
        if (index in 0 until c.mediaItemCount) {
            c.seekTo(index, 0)
            c.play()
            syncFromController()
        }
    }

    fun removeFromQueue(index: Int) {
        com.aurora.music.diagnostics.Diagnostics.action { "remove number ${index + 1} from the queue" }
        if (afterRestoreFill { removeFromQueue(index + it) }) return
        val c = controller ?: return
        if (index in 0 until c.mediaItemCount) {
            c.removeMediaItem(index)
            syncFromController()
        }
    }

    // hiding a song takes every queued copy of it out, the playing one included; the result puts them back
    fun dropFromQueue(hides: (Song) -> Boolean): () -> Unit {
        var restore = {}
        fun drop() {
            val c = controller ?: return
            val dropped = DroppedSongs(_state.value.queue, hides)
            if (dropped.indices.isEmpty() || c.mediaItemCount == 0) return
            val before = SavedQueue(
                currentIndex = c.currentMediaItemIndex, shuffle = c.shuffleModeEnabled, shuffleOrder = container.playbackShuffleOrder?.invoke(),
                repeat = when (c.repeatMode) { Player.REPEAT_MODE_ALL -> 1; Player.REPEAT_MODE_ONE -> 2; else -> 0 }, origin = liveOrigin(c),
                autoplay = autoplayIds.toList(), smartShuffle = smartShuffle, smartPicks = smartIds.toList(),
            )
            val position = c.currentPosition.coerceAtLeast(0)
            val play = c.playWhenReady
            val account = playingAccountKey
            val token = queueToken
            val listed = dropped.indices.filter { token != null && it < c.mediaItemCount && c.getMediaItemAt(it).queueToken() == token }
            dropped.indices.asReversed().forEach(::removeFromQueue)
            hiddenFromList += listed.size
            restore = { if (account == playingAccountKey && token == queueToken) putBack(dropped, listed, before, position, play) }
        }
        if (!afterRestoreFill { drop() }) drop()
        return { restore().also { restore = {} } }
    }

    private fun putBack(dropped: DroppedSongs, listed: List<Int>, before: SavedQueue, positionMs: Long, play: Boolean) {
        val c = controller ?: return
        val missing = dropped.missingFrom(List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId }).ifEmpty { return }
        if (c.mediaItemCount == 0) {
            // with nothing left playing, the queue goes on from where it was
            if (remoteSession == null) restoreQueue(before, dropped.queue, positionMs, play, fromUndo = true)
            return
        }
        songById = songById + missing.flatMap { it.second }.associateBy { it.id }
        // those of the list are that again, the others were picked by hand
        val token = queueToken.orEmpty()
        val ofList = listed.mapTo(HashSet()) { dropped.queue[it].id }
        hiddenFromList -= listed.size
        missing.forEach { (index, songs) ->
            songs.chunked(QUEUE_BATCH).forEachIndexed { batch, part ->
                c.addMediaItems(index + batch * QUEUE_BATCH, part.map { if (it.id in ofList) queueItem(it, token) else toMediaItem(it) })
            }
        }
        syncFromController()
    }

    fun clearQueue() {
        com.aurora.music.diagnostics.Diagnostics.action { "clear the queue" }
        if (afterRestoreFill { clearQueue() }) return
        cancelQueueFill()
        val c = controller ?: return
        origin = null
        // the player may have taken in songs this controller does not know of yet
        c.removeMediaItems(c.currentMediaItemIndex + 1, Int.MAX_VALUE)
        syncFromController()
    }

    fun moveQueueItem(from: Int, to: Int) {
        com.aurora.music.diagnostics.Diagnostics.action { "move number ${from + 1} of the queue to ${to + 1}" }
        val c = controller ?: return
        val count = c.mediaItemCount
        if (from in 0 until count && to in 0 until count && from != to) {
            c.moveMediaItem(from, to)
            syncFromController()
        }
    }

    // radio/podcasts dropped since the backend can't resolve their ids
    fun saveQueueAsPlaylist(name: String, onResult: (String) -> Unit = {}) {
        val title = name.trim()
        if (title.isEmpty()) return
        val songs = _state.value.queue.filterNot { it.isRadio() || it.isPodcast() || it.id.isEmpty() }
        if (songs.isEmpty()) { onResult(appString(R.string.text_nothing_to_save_a5dbc6)); return }
        viewModelScope.launch {
            val ok = try { container.repository.createPlaylistFromSongs(title, songs) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { false }
            onResult(if (ok) appString(R.string.text_saved_bac2cc, (title)) else appString(R.string.text_couldn_t_save_playlist_d7a0f6))
        }
    }

    fun togglePlay() {
        cancelMediaSearch()
        val c = controller
        com.aurora.music.diagnostics.Diagnostics.action { if (c == null) "play or pause, but the player is not connected" else if (c.effectivelyPlaying) "pause" else "play" }
        if (c == null) return
        container.haptic()
        if (c.effectivelyPlaying) c.pause() else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
        }
    }

    fun seekTo(fraction: Float) {
        com.aurora.music.diagnostics.Diagnostics.action { "seek to ${(fraction * 100).toInt()}%" }
        cancelMediaSearch()
        val c = controller ?: return
        val dur = _state.value.durationSec
        if (dur > 0) c.seekTo((fraction.coerceIn(0f, 1f) * dur * 1000).toLong())
    }

    fun setVideoQuality(height: Int?) {
        com.aurora.music.diagnostics.Diagnostics.action { "video quality ${height ?: "automatic"}" }
        if (companionVideo.setQuality(height)) return
        val c = controller ?: return
        val index = c.currentMediaItemIndex.takeIf { it in 0 until c.mediaItemCount } ?: return
        val item = c.getMediaItemAt(index)
        val uri = item.localConfiguration?.uri ?: return
        if (uri.scheme != "aurora-yt" || uri.host != "video") return
        val quality = height?.coerceAtLeast(144)
        val currentQuality = uri.getQueryParameter("quality")?.toIntOrNull()
        if (currentQuality == quality && (quality != null || uri.getQueryParameter("quality") in setOf(null, "auto"))) return
        val position = c.currentPosition
        val playWhenReady = c.playWhenReady
        val updatedUri = uri.buildUpon().clearQuery().apply {
            quality?.let { appendQueryParameter("quality", it.toString()) }
        }.build()
        val updated = item.buildUpon().setUri(updatedUri).build()
        c.replaceMediaItem(index, updated)
        c.seekTo(index, position)
        c.playWhenReady = playWhenReady
    }

    // the song as it was queued, before a better copy took over its stream
    fun queued(song: Song): Song = songById[song.id] ?: song

    // the song a swapped-in copy stands for, so its sources are found from the original's tags
    private var anchors: Map<String, Song> = emptyMap()
    fun anchor(song: Song): Song = anchors[song.id] ?: queued(song)

    // the playing song from another source, or itself after its match changed, carrying on where it was;
    // with [replacing], only while the song with that id is still the playing one
    fun swapCurrent(song: Song, replacing: String? = null) {
        val c = controller ?: return
        if (remoteSession != null) return
        val index = c.currentMediaItemIndex.takeIf { it in 0 until c.mediaItemCount } ?: return
        val old = c.getMediaItemAt(index)
        if (replacing != null && old.mediaId != replacing) return
        val target = if (song.id == old.mediaId) queued(song) else song
        val fresh = toMediaItem(target)
        val extras = Bundle(fresh.mediaMetadata.extras ?: Bundle.EMPTY).apply {
            old.mediaMetadata.extras?.getString(PlaybackService.QUEUE_TOKEN)?.let { putString(PlaybackService.QUEUE_TOKEN, it) }
            if (old.isAlarm()) putBoolean(ALARM_ITEM, true)
            putBoolean(com.aurora.music.playback.PreferredPlayback.PINNED, true)
        }
        // a late-resolved link gets a new uri, so the stream resolved for the old pick isn't reused
        val uri = Uri.parse(target.streamUrl).let {
            if (it.scheme == "aurora-yt" || it.scheme == "aurora-sc") it.buildUpon().appendQueryParameter("swap", System.nanoTime().toString()).build() else it
        }
        val item = fresh.buildUpon().setUri(uri).setMediaMetadata(fresh.mediaMetadata.buildUpon().setExtras(extras).build()).build()
        val position = c.currentPosition
        val playWhenReady = c.playWhenReady
        if (target.id != old.mediaId) anchors = anchors + (target.id to (anchors[old.mediaId] ?: songById[old.mediaId] ?: songOf(old)))
        songById = songById + (target.id to target)
        c.replaceMediaItem(index, item)
        c.seekTo(index, position)
        c.playWhenReady = playWhenReady
    }

    fun next() {
        com.aurora.music.diagnostics.Diagnostics.action { "next" }
        cancelMediaSearch()
        val c = controller ?: return
        container.haptic()
        if (!c.hasNextMediaItem() && remoteSession == null) {
            // whoever presses this is awake
            asleep = false
            nextFrom.value = c.currentMediaItem?.mediaId
            if (autoplayJob?.isActive != true) autoplayTries.reset()
            maybeAutoplay()
            forgetNext()
        }
        c.seekToNextMediaItem()
    }

    fun previous() {
        com.aurora.music.diagnostics.Diagnostics.action { "previous" }
        cancelMediaSearch()
        nextFrom.value = null
        val c = controller ?: return
        container.haptic()
        if (c.currentPosition > 4000) c.seekTo(0) else c.seekToPreviousMediaItem()
    }

    // off, then shuffle, then shuffle with autoplay picks mixed in, then off again
    fun toggleShuffle() {
        com.aurora.music.diagnostics.Diagnostics.action { "change shuffle" }
        val context = smartContext
        if (afterRestoreFill { if (context == smartContext) toggleShuffle() }) return
        val c = controller ?: return
        if (remoteSession != null) return sendShuffle(-1)
        shuffleTaps.enqueue()
        drainShuffleTaps(c)
    }

    private fun drainShuffleTaps(c: MediaController) {
        if (remoteSession != null || aiDj.state.value.active) {
            shuffleTaps.clear()
            return
        }
        while (true) when (shuffleTaps.next(c.shuffleModeEnabled, smartShuffle, !_state.value.isMix) ?: return) {
            CollectionShuffle.SHUFFLE -> return sendShuffle(1)
            CollectionShuffle.SMART -> {
                smartShuffle = true
                smartPending = true
                _state.update { it.copy(smartShuffle = true) }
                maybeSmart()
            }
            CollectionShuffle.OFF -> {
                smartShuffle = false
                smartJob?.cancel()
                smartPending = false
                val picks = smartIds
                smartIds = emptySet()
                _state.update { it.copy(smartShuffle = false, smartPicks = emptySet()) }
                // the service takes the picks out by id along with shuffle, so the reorder can't shift them
                return sendShuffle(0, picks)
            }
        }
    }

    // target 1 on 0 off -1 toggle service physically reorders and restores original order on disable;
    // drop = songs to take out of what's still to come first, order = what turning it off goes back to
    private fun sendShuffle(target: Int, drop: Collection<String> = emptyList(), order: List<String>? = null) {
        val c = controller ?: return
        val command = shuffleTaps.commandId
        val result = c.sendCustomCommand(
            SessionCommand(PlaybackService.CMD_SHUFFLE, android.os.Bundle().apply {
                putInt("target", target)
                if (drop.isNotEmpty()) putStringArrayList("drop", ArrayList(drop))
                order?.let { putStringArrayList("order", ArrayList(it)) }
            }),
            android.os.Bundle.EMPTY,
        )
        if (target >= 0) observeShuffleResult(result, command)
    }

    private fun observeShuffleResult(result: ListenableFuture<SessionResult>, command: Long, onFinished: () -> Unit = {}) {
        result.addListener({
            if (runCatching { result.get().resultCode }.getOrNull() != SessionResult.RESULT_SUCCESS) shuffleTaps.commandFailed(command)
            onFinished()
        }, ContextCompat.getMainExecutor(getApplication()))
    }

    fun cycleRepeat() {
        com.aurora.music.diagnostics.Diagnostics.action { "change repeat" }
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun toggleLikeCurrent() {
        val remote = remoteSession?.status?.value
        if (remote != null) container.networkOutput.command(com.aurora.music.playback.network.endpoint.ConnectCommand.Like(!remote.liked))
        else likes.toggle(_state.value.current)
    }

    private var commentsFor: String? = null
    private var commentsJob: Job? = null

    // timed comments load with the track for the waveform; the others wait for the comments sheet
    private fun loadComments(song: Song) {
        if (song.id == commentsFor) return
        commentsFor = song.id
        commentsJob?.cancel()
        val type = container.repository.sourceType(song)
        val all = container.repository.commentSources(song)
        val sources = all.filter { mergeFeatures.commentsFrom(it, type) }
        _state.update { it.copy(comments = emptyList(), commentSources = sources, commentFeeds = emptyMap(),
            commentPostable = sources.filter { container.repository.canPostComments(song, it) }.toSet(),
            commentLikeable = sources.filter { container.repository.canLikeComments(song, it) }.toSet(),
            commentsAvailable = all.any { s -> s.timedComments } && type?.name !in mergeFeatures.commentsOff, commentsEnabled = mergeFeatures.comments) }
        sources.filter { it.timedComments }.forEach { loadCommentPage(song, it) }
    }

    fun loadMoreComments(source: ServerType) = loadCommentPage(_state.value.current, source)

    // the state can still hold the previous track while a new one's comments start
    private fun loadCommentPage(song: Song, source: ServerType) {
        val s = _state.value
        val feed = s.commentFeeds[source] ?: CommentFeed()
        if (song.id != commentsFor || source !in s.commentSources || feed.loading || !feed.hasMore) return
        setCommentFeed(song, source, feed.copy(loading = true))
        val job = viewModelScope.launch {
            val page = runCatching { container.repository.comments(song, source, feed.next) }.getOrNull()
            // with a comment posted or liked meanwhile
            setCommentFeed(song, source, (_state.value.commentFeeds[source] ?: feed).plus(page))
        }
        if (source.timedComments) commentsJob = job
    }

    fun pickCommentSource(source: ServerType) = _state.update { it.copy(commentPick = source) }

    private fun setCommentFeed(song: Song, source: ServerType, feed: CommentFeed) = _state.update { s ->
        if (song.id != commentsFor || source !in s.commentSources) s
        else s.copy(commentFeeds = s.commentFeeds + (source to feed), comments = if (source.timedComments) feed.comments else s.comments)
    }

    fun setCommentsEnabled(on: Boolean) {
        viewModelScope.launch { container.settingsStore.setMergeFeatures(mergeFeatures.copy(comments = on)) }
    }

    val commentWriter = com.aurora.music.ui.playing.CommentWriter(viewModelScope)

    // a timed comment is pinned to the moment it was started at; an untimed one goes on top
    fun postComment() = commentWriter.post { (song, source, at), body ->
        val result = runCatching { container.repository.postComment(song, source, body, at) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        val posted = result.getOrNull()
        if (posted == null) {
            val needsVerify = result.exceptionOrNull() is com.aurora.music.data.remote.SoundCloudCheckException
            android.widget.Toast.makeText(getApplication(), appString(if (needsVerify) R.string.comment_needs_verify else R.string.comment_failed),
                if (needsVerify) android.widget.Toast.LENGTH_LONG else android.widget.Toast.LENGTH_SHORT).show()
            return@post false
        }
        val feed = _state.value.commentFeeds[source] ?: CommentFeed(loaded = true)
        val comments = if (source.timedComments) (feed.comments + posted).sortedBy { c -> c.timestampMs } else listOf(posted) + feed.comments
        setCommentFeed(song, source, feed.copy(comments = comments, missing = false))
        true
    }

    // shows at once and goes back if the service refuses it
    fun likeComment(source: ServerType, commentId: String, liked: Boolean) {
        val song = _state.value.current
        fun mark(on: Boolean) = _state.value.commentFeeds[source]?.let { feed ->
            setCommentFeed(song, source, feed.copy(comments = feed.comments.map {
                if (it.id != commentId || it.liked == on) it else it.copy(liked = on, likes = (it.likes + if (on) 1 else -1).coerceAtLeast(0))
            }))
        }
        mark(liked)
        viewModelScope.launch {
            if (runCatching { container.repository.likeComment(song, source, commentId, liked) }.getOrDefault(false)) return@launch
            mark(!liked)
            android.widget.Toast.makeText(getApplication(), appString(R.string.comment_like_failed), android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private var launchLikes: Job? = null

    // the launch resume and session refreshes fold into one that waits past the first home frames
    fun refreshLikes(restart: Boolean = false) {
        if (launchLikes == null) launchLikes = viewModelScope.launch { delay(LAUNCH_LIKES_DELAY_MS); likes.refresh(); follows.refresh() }
        else if (launchLikes?.isActive != true) { likes.refresh(restart); follows.refresh(restart) }
    }

    fun checkLiked(songs: List<Song>) = likes.check(songs)
    fun checkVisibleLiked(songs: List<Song>) = likes.checkVisible(songs)
    fun checkLikedList(songs: List<Song>) = likes.checkList(songs)

    // songs toggle on the source they play from; the heart's menu reaches the other accounts
    fun toggleLike(id: String, kind: String = "song") = likes.toggle(id, kind)

    // a connected device keeps its own likes, so its songs get no per-account menu
    suspend fun likeOptions(song: Song): List<com.aurora.music.data.LikeOption> = if (remoteSession != null) emptyList() else likes.options(song)
    suspend fun setLikedOn(song: Song, option: com.aurora.music.data.LikeOption, liked: Boolean) = likes.set(song, option, liked)
    fun likedSources(): List<com.aurora.music.data.LikedSource> = if (remoteSession != null) emptyList() else likes.likedSources()

    fun setExpanded(value: Boolean) = _state.also { com.aurora.music.diagnostics.Diagnostics.action { if (value) "open the player" else "close the player" } }.update { it.copy(expanded = value) }

    fun setSpeed(value: Float) {
        val snapped = (Math.round(value / 0.05f) * 0.05f).coerceIn(0.5f, 2.0f)
        changeSpeedPitch { it.copy(speed = snapped) }
    }

    fun setPitch(value: Float) = changeSpeedPitch { it.copy(pitch = value.coerceIn(-6f, 6f)) }

    fun setMatchPitch(match: Boolean) = changeSpeedPitch { it.copy(matchPitch = match) }

    fun resetSpeedPitch() = changeSpeedPitch { it.copy(speed = 1.0f, pitch = 0.0f) }

    private fun changeSpeedPitch(change: (PlayerUiState) -> PlayerUiState) {
        com.aurora.music.diagnostics.Diagnostics.action { "change speed or pitch" }
        val c = controller
        // speakers in the network play at their own speed
        if (c?.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH) == false) return
        _state.update(change)
        c?.playbackParameters = currentParams()
    }

    private fun currentParams(): PlaybackParameters {
        val s = _state.value
        // match pitch to speed = no time-stretch else preserve/shift pitch
        val pitchRatio = if (s.matchPitch) s.speed else 2f.pow(s.pitch / 12f)
        return PlaybackParameters(s.speed, pitchRatio)
    }

    override fun onCleared() {
        companionVideo.clear()
        persistQueue(force = true)
        container.queueStore.requestFlush()
        container.queuedSong = null
        ticker?.cancel()
        queueFillJob?.cancel()
        controller?.removeListener(listener)
        controller?.release()
        controller = null
        super.onCleared()
    }

    private companion object {
        const val SLEEP_FADE_MS = 6_000L
        const val RESTORE_DEFER_MS = 5_000L
        const val LAUNCH_LIKES_DELAY_MS = 3_000L
        // each MediaItem's parcelled metadata (artwork uri, title/artist/album, extras) is a few KB;
        // a binder transaction caps near 1mb, so a few hundred full items can silently get truncated
        // by the session. deliverQueue keeps the initial setMediaItems call well under that.
        const val QUEUE_BATCH = 120
        const val SHUFFLE_START = 10
    }
}
