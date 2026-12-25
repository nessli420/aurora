package com.aurora.music.playback

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import com.aurora.music.data.AppContainer
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val ALARM_ITEM = "aurora.alarm"

/** Queued by the wake-up alarm, so not the listener's own queue. */
internal fun MediaItem?.isAlarm(): Boolean = this?.mediaMetadata?.extras?.getBoolean(ALARM_ITEM) == true

/** The queue is the alarm's until its last song is gone, whatever was added to it. */
internal fun Player.holdsAlarm(): Boolean = (0 until mediaItemCount).any { getMediaItemAt(it).isAlarm() }

/** The alarm in the playback service, for the screens, which run in the same process. */
internal object AlarmState {
    /** From the alarm's time until it is ended. */
    val on = MutableStateFlow(false)
    /** The phone's own sound rings, which pausing a song can't stop. */
    val rings = MutableStateFlow(false)
}

/**
 * Finds the presses of play and pause among a player's changes. Media3 also reports a pause again when only its reason
 * is new, as when the alarm takes the sound from a song that stopped because the headphones were pulled out.
 */
internal class PlayPausePresses {
    private var plays = false

    /** [failed] is a DAC that let the player down and paused it. */
    fun pressed(plays: Boolean, reason: Int, failed: Boolean): Boolean {
        val changed = plays != this.plays
        this.plays = plays
        return changed && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST && (plays || !failed)
    }
}

/**
 * The wake-up alarm. Its music plays as an alarm: at the alarm volume and on the phone's speaker, whatever headphones
 * are connected. It repeats until somebody ends it, with Dismiss as well as with pause or a song of their own, and then
 * the listener's queue, place, repeat mode, shuffle and volume are back. When the music can't be heard, the phone's
 * alarm sound rings instead, see [AlarmWatch].
 */
@UnstableApi
internal class AlarmPlayback(
    private val service: Service,
    private val scope: CoroutineScope,
    private val container: AppContainer,
    private val live: () -> ExoPlayer,
    private val fades: PlaybackFades,
    private val shuffle: LocalShuffleQueue,
    private val foreground: PlaybackForeground,
    private val item: (Song) -> MediaItem,
    /** Whether this device's output can play an alarm at all. */
    private val playable: () -> Boolean,
    /** Hands playback back to this device; false when something else still holds it. */
    private val takeOver: suspend () -> Boolean,
    /** The queue the app would come back with. */
    private val savedQueue: suspend () -> MediaSession.MediaItemsWithStartPosition,
    /** Lets the player sound as an alarm, or as music again. */
    private val asAlarm: (Boolean) -> Unit,
    /** Whether other apps are to pause for Aurora. */
    private val interrupts: () -> Boolean,
    private val changed: () -> Unit,
) {
    private class Before(val items: List<MediaItem>, val index: Int, val positionMs: Long, val repeatMode: Int, val shuffleOrder: List<String>?)

    private val audio = service.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sound = AlarmSound(service)
    private val player get() = live()
    // the listener's own queue while the alarm's songs are in the player
    private var before: Before? = null
    private var job: Job? = null
    private var focus: AudioFocusRequest? = null
    private var raised: Pair<Int, Int>? = null
    private var ownPause = false

    var active = false
        private set

    @SuppressLint("WakelockTimeout")
    fun start() {
        // the phone woke up for a moment only, and a player that stopped lets it fall asleep again
        val awake = (service.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aurora:alarm")
        awake.acquire()
        job?.cancel()
        silence()
        active = true
        AlarmState.on.value = true
        foreground.holdAlarmForeground()
        foreground.postAlarmNotification()
        // the evening's sleep timer may still be fading out
        fades.stopFades()
        raiseVolume()
        job = scope.launch {
            val music = launch { quietly { playMusic() } }
            watch(music)
        }.apply { invokeOnCompletion { awake.release() } }
    }

    private suspend fun playMusic() {
        if (!playable()) return
        container.sessionReady.first { it != null }
        val songs = songs()
        val queue = withContext(Dispatchers.Default) { songs.shuffled().take(MAX_SONGS).map { marked(item(it)) } }
        if (queue.isEmpty() || !unasked { takeOver() }) return
        // an alarm that woke Aurora up finds an empty player, though the widget still shows the last song
        val saved = if (before == null && player.mediaItemCount == 0) saved() else null
        currentCoroutineContext().ensureActive()
        val player = player
        // an alarm still playing from the day before holds the listener's queue already
        if (before == null) before = saved?.takeIf { player.mediaItemCount == 0 } ?: Before(List(player.mediaItemCount, player::getMediaItemAt),
            player.currentMediaItemIndex, player.currentPosition, player.repeatMode, shuffle.originalOrder)
        player.volume = 0f
        asAlarm(true)
        takeFocus()
        shuffle.originalOrder = null
        player.shuffleModeEnabled = false
        player.setMediaItems(queue, 0, 0L)
        player.repeatMode = Player.REPEAT_MODE_ALL
        player.prepare()
        if (sound.on) fades.applyIdleGain() else fades.startWakeFade(FADE_MS)
        player.play()
        changed()
    }

    private suspend fun saved(): Before? = quietly {
        val queue = savedQueue()
        val state = container.queueStore.get(container.currentAccountKey())
        Before(queue.mediaItems, queue.startIndex, queue.startPositionMs,
            when (state?.repeat) { 1 -> Player.REPEAT_MODE_ALL; 2 -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF },
            if (state?.shuffle == true) state.shuffleOrder ?: queue.mediaItems.map { it.mediaId } else null)
    }

    /** Liked songs, then downloads. Without a network only what is on the phone, as liked lists answer from their cache. */
    private suspend fun songs(): List<Song> {
        val repository = container.repository
        // beside this job, which would have to wait for a request that can't be cancelled
        val asked = scope.async { quietly { repository.starredSongs(LIKES_LIMIT_MS) }.orEmpty() }
        suspend fun pick(liked: List<Song>, downloads: suspend () -> List<Song>) = withContext(Dispatchers.Default) {
            val streams = container.networkUp && !container.offline.value
            AlarmWatch.songs(liked, downloads, { streams || onPhone(it) }, repository::visible)
        }
        try {
            val inTime = withTimeoutOrNull(LIKES_TIMEOUT_MS) { asked.await() }.orEmpty()
            return pick(inTime) { quietly { repository.downloadedSongs() }.orEmpty() }.ifEmpty { pick(asked.await()) { emptyList() } }
        } finally { asked.cancel() }
    }

    private fun onPhone(song: Song) = Uri.parse(song.streamUrl).scheme in PlaybackService.LOCAL_SCHEMES || container.localCopy(song) != null

    private suspend fun <T> quietly(load: suspend () -> T): T? =
        try { load() } catch (e: Exception) {
            // a request that ran out of time looks cancelled as well
            currentCoroutineContext().ensureActive()
            com.aurora.music.util.AppLog.w("AuroraAlarm", "The alarm goes on without something it wanted to load", e)
            null
        }

    private fun marked(item: MediaItem): MediaItem {
        val extras = Bundle(item.mediaMetadata.extras ?: Bundle.EMPTY).apply { putBoolean(ALARM_ITEM, true) }
        return item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build()
    }

    private suspend fun watch(music: Job) {
        val watch = AlarmWatch(SystemClock.elapsedRealtime())
        while (true) {
            // stopped rather than paused: music that failed would have left an error
            if (before != null && player.playbackState == Player.STATE_IDLE && player.playerError == null) return dismiss()
            val now = SystemClock.elapsedRealtime()
            val mode = audio.mode
            if (watch.tookCall(onThePhone = mode == AudioManager.MODE_IN_CALL)) return dismiss()
            val gain = watch.gain(now, inCall = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION)
            sound.gain = gain
            fades.alarmGain = gain
            when (watch.check(now, heard(searching = music.isActive))) {
                AlarmWatch.Step.RING -> ring()
                AlarmWatch.Step.QUIET -> silence()
                AlarmWatch.Step.END -> return dismiss()
                AlarmWatch.Step.KEEP -> if (AlarmState.rings.value) sound.start()
            }
            delay(CHECK_MS)
        }
    }

    private fun heard(searching: Boolean): AlarmWatch.Music = when {
        before == null -> if (searching) AlarmWatch.Music.WAITING else AlarmWatch.Music.NONE
        // Do Not Disturb can silence alarms as well
        player.isPlaying -> if (audio.getStreamVolume(AudioManager.STREAM_ALARM) > 0) AlarmWatch.Music.PLAYING else AlarmWatch.Music.WAITING
        player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_READY -> AlarmWatch.Music.WAITING
        else -> AlarmWatch.Music.NONE
    }

    private fun ring() {
        takeFocus()
        // music that comes back now takes over from a loud sound
        fades.stopWakeFade()
        sound.start()
        AlarmState.rings.value = true
    }

    private fun silence() {
        sound.stop()
        AlarmState.rings.value = false
    }

    // other apps go on by themselves after the alarm
    private fun takeFocus() {
        if (focus != null || !interrupts()) return
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(AlarmSound.ATTRIBUTES).build()
            .also { runCatching { audio.requestAudioFocus(it) } }
    }

    private fun raiseVolume() {
        val step = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val louder = AlarmWatch.audibleStep(step, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)) ?: return
        runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, louder, 0) }
        if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == louder) raised = step to louder
    }

    /** Play or pause, wherever it was pressed. Whoever pauses is awake, and so is whoever starts music of their own. */
    fun playPause(plays: Boolean) {
        if (!active || ownPause) return
        // a crossfade starts its second player by itself, for somebody who fell asleep with music on
        if (!plays || before == null && !fades.xfadeActive) dismiss()
    }

    /** Around a pause that is Aurora's own, as nobody woke up for it. */
    private inline fun <T> unasked(block: () -> T): T {
        ownPause = true
        try { return block() } finally { ownPause = false }
    }

    /** For the keys that pause whatever plays: music of the listener's own would go on without the alarm. */
    fun pause() {
        dismiss()
        player.pause()
    }

    /** Called when the queue changed: once the alarm's songs are gone, so is the alarm. */
    fun queueChanged() {
        if (before == null || player.holdsAlarm()) return
        if (player.mediaItemCount == 0) dismiss() else handOver()
    }

    /** Leaves the player to a queue that takes the place of the alarm's. */
    fun handOver() {
        val own = before ?: return
        end()
        player.repeatMode = own.repeatMode
        changed()
    }

    fun dismiss() {
        // its notification can be left from a process that is gone
        if (!active) return foreground.cancelAlarmNotification()
        // another queue has just taken its place
        if (before != null && player.mediaItemCount > 0 && !player.holdsAlarm()) return handOver()
        active = false
        val player = player
        val own = before
        // a song added to the alarm's queue is the listener's, and plays on
        val playsOn = player.currentMediaItem.let { it != null && !it.isAlarm() }
        if (own != null && !playsOn) { player.pause(); player.stop() }
        end()
        if (own != null) giveBack(own, playsOn)
        changed()
    }

    private fun giveBack(own: Before, playsOn: Boolean) {
        val player = player
        shuffle.originalOrder = null
        player.shuffleModeEnabled = false
        player.repeatMode = own.repeatMode
        val here = player.currentMediaItemIndex
        val (earlier, later) = List(player.mediaItemCount) { it to player.getMediaItemAt(it) }.filterNot { (_, item) -> item.isAlarm() }.partition { it.first < here }
        // what was added follows the song the alarm interrupted
        val upTo = own.items.take(own.index + 1) + earlier.map { it.second }
        val rest = own.items.drop(own.index + 1)
        val queue = upTo + later.map { it.second } + rest
        if (playsOn) shuffle.arrange(player, upTo, later.drop(1).map { it.second } + rest)
        else if (queue.isEmpty()) player.clearMediaItems()
        else player.setMediaItems(queue, own.index.coerceIn(queue.indices), own.positionMs)
        own.shuffleOrder?.let { shuffle.setShuffle(1, it) }
    }

    private fun end() {
        active = false
        before = null
        job?.cancel()
        job = null
        silence()
        fades.alarmGain = 1f
        fades.stopFades()
        fades.cancel()
        fades.applyIdleGain()
        asAlarm(false)
        focus?.let(audio::abandonAudioFocusRequest)
        focus = null
        raised?.let { (own, louder) ->
            // unless it was changed since
            if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == louder) runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, own, 0) }
        }
        raised = null
        foreground.releaseAlarmForeground()
        foreground.cancelAlarmNotification()
        AlarmState.on.value = false
    }

    fun release() { if (active) end() }

    private companion object {
        /** When a merged library's slower accounts are no longer waited for. */
        const val LIKES_LIMIT_MS = 12_000L
        /** When downloads take the place of liked songs that still haven't come. */
        const val LIKES_TIMEOUT_MS = 15_000L
        const val MAX_SONGS = 500
        const val FADE_MS = 30_000
        const val CHECK_MS = 250L
    }
}
