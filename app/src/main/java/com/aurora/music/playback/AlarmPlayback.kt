package com.aurora.music.playback

import android.app.Service
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.aurora.music.data.AppContainer
import com.aurora.music.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val ALARM_ITEM = "aurora.alarm"

/** Queued by the wake-up alarm, so not the listener's own queue. */
internal fun MediaItem?.isAlarm(): Boolean = this?.mediaMetadata?.extras?.getBoolean(ALARM_ITEM) == true

/**
 * The wake-up alarm's queue. It repeats until it is dismissed, and then the listener's own queue and repeat mode come
 * back: the alarm used to leave repeat all on, so the next song picked started over again and again. When no music
 * plays, the phone's alarm sound does.
 */
@UnstableApi
internal class AlarmPlayback(
    private val service: Service,
    private val scope: CoroutineScope,
    private val container: AppContainer,
    private val live: () -> ExoPlayer,
    private val shuffle: LocalShuffleQueue,
    private val foreground: PlaybackForeground,
    private val item: (Song) -> MediaItem,
    /** Hands playback back to this device; false when something else still holds it. */
    private val takeOver: suspend () -> Boolean,
    private val fadeIn: () -> Unit,
    private val started: () -> Unit,
) {
    private class Before(val items: List<MediaItem>, val index: Int, val positionMs: Long, val repeatMode: Int, val shuffleOrder: List<String>?)

    private val player get() = live()
    private var before: Before? = null
    private var job: Job? = null
    private var sound: MediaPlayer? = null

    val starting: Boolean get() = job?.isActive == true

    fun start() {
        job?.cancel()
        foreground.holdAlarmForeground()
        job = scope.launch {
            // a phone woken by the alarm can fall asleep again before the first song is ready
            val awake = (service.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aurora:alarm").apply { acquire(AWAKE_MS) }
            try { run() } finally { if (awake.isHeld) awake.release() }
        }
    }

    private suspend fun run() {
        withTimeoutOrNull(SESSION_TIMEOUT_MS) { container.sessionReady.first { it != null } }
        val songs = songs()
        val queue = withContext(Dispatchers.Default) { songs.shuffled().map { marked(item(it)) } }
        val music = queue.isNotEmpty() && takeOver()
        if (music) {
            val player = player
            // an alarm still ringing from before holds the listener's queue already
            if (before == null || !player.currentMediaItem.isAlarm()) before = Before(
                List(player.mediaItemCount, player::getMediaItemAt), player.currentMediaItemIndex, player.currentPosition,
                player.repeatMode, shuffle.originalOrder)
            shuffle.originalOrder = null
            player.shuffleModeEnabled = false
            player.setMediaItems(queue, 0, 0L)
            player.repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL
            player.prepare()
            player.volume = 0f
            fadeIn()
            player.play()
            started()
        }
        foreground.postAlarmNotification()
        if (!music || !audible()) ring()
    }

    /** Liked songs, then downloads. Without a network only what is on the phone, as liked lists answer from their cache. */
    private suspend fun songs(): List<Song> {
        val repository = container.repository
        val liked = quietly { withTimeoutOrNull(LIKES_TIMEOUT_MS) { repository.starredSongs() } }.orEmpty()
        val playable = if (container.networkUp && !container.offline.value) liked else liked.filter {
            Uri.parse(it.streamUrl).scheme in PlaybackService.LOCAL_SCHEMES || container.localCopy(it) != null
        }
        return playable.ifEmpty { quietly { repository.downloadedSongs() }.orEmpty() }
    }

    private suspend fun <T> quietly(load: suspend () -> T): T? =
        try { load() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    private fun marked(item: MediaItem): MediaItem {
        val extras = Bundle(item.mediaMetadata.extras ?: Bundle.EMPTY).apply { putBoolean(ALARM_ITEM, true) }
        return item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build()
    }

    /** The music plays on the media volume, which may well be off overnight. */
    private fun volumeUp() = (service.getSystemService(Context.AUDIO_SERVICE) as AudioManager).getStreamVolume(AudioManager.STREAM_MUSIC) > 0

    /** Music plays after all, so the phone's own sound has done its job. */
    fun musicPlays() { if (sound != null && volumeUp()) silence() }

    private suspend fun audible(): Boolean {
        return volumeUp() && withTimeoutOrNull(MUSIC_TIMEOUT_MS) {
            while (player.currentMediaItem.isAlarm() && !player.isPlaying) {
                // paused by the listener is awake enough; with an error it is Aurora that paused
                if (!player.playWhenReady && player.playerError == null) break
                delay(250)
            }
            true
        } == true
    }

    private fun ring() {
        val audio = service.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION) return
        val uri = listOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION)
            .firstNotNullOfOrNull(RingtoneManager::getDefaultUri) ?: return
        silence()
        sound = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                setWakeMode(service, PowerManager.PARTIAL_WAKE_LOCK)
                setDataSource(service, uri)
                isLooping = true
                prepare()
                start()
            }
        }.onFailure { android.util.Log.w("AuroraAlarm", "The alarm sound did not play", it) }.getOrNull()
        job = scope.launch { delay(RING_MS); silence() }
    }

    private fun silence() {
        runCatching { sound?.release() }
        sound = null
    }

    fun dismiss() {
        job?.cancel()
        job = null
        silence()
        // a song picked while the alarm rang is the listener's, and plays on
        if (player.currentMediaItem.isAlarm()) {
            player.pause()
            player.stop()
            val own = before
            before = null
            player.repeatMode = own?.repeatMode ?: androidx.media3.common.Player.REPEAT_MODE_OFF
            if (own == null || own.items.isEmpty()) player.clearMediaItems()
            else player.setMediaItems(own.items, own.index.coerceIn(own.items.indices), own.positionMs)
            own?.shuffleOrder?.let { shuffle.setShuffle(1, it) }
        }
        foreground.cancelAlarmNotification()
        foreground.releaseAlarmForeground()
    }

    /** Called when the queue changed: once the alarm's songs are gone, its repeat mode goes with them. */
    fun queueChanged() {
        val own = before ?: return
        if (player.mediaItemCount == 0 || player.currentMediaItem.isAlarm()) return
        before = null
        job?.cancel()
        job = null
        silence()
        player.repeatMode = own.repeatMode
        foreground.cancelAlarmNotification()
    }

    fun release() {
        job?.cancel()
        silence()
    }

    private companion object {
        const val SESSION_TIMEOUT_MS = 10_000L
        const val LIKES_TIMEOUT_MS = 15_000L
        const val MUSIC_TIMEOUT_MS = 20_000L
        const val AWAKE_MS = 60_000L
        const val RING_MS = 10 * 60_000L
    }
}
