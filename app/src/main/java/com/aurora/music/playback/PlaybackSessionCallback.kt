package com.aurora.music.playback

import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.view.KeyEvent
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.aurora.music.R
import com.aurora.music.data.LongForm
import com.aurora.music.localization.appString
import com.aurora.music.playback.PlaybackService.Companion.CMD_EXIT_MIX
import com.aurora.music.playback.PlaybackService.Companion.CMD_FINISH_SPOKEN
import com.aurora.music.playback.PlaybackService.Companion.CMD_QUEUE_APPEND
import com.aurora.music.playback.PlaybackService.Companion.CMD_REPEAT
import com.aurora.music.playback.PlaybackService.Companion.CMD_SHUFFLE
import com.aurora.music.playback.PlaybackService.Companion.CMD_SKIP_BACK
import com.aurora.music.playback.PlaybackService.Companion.CMD_SKIP_FORWARD
import com.aurora.music.playback.PlaybackService.Companion.CMD_SLEEP_FADE
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Of several things picked to play, the last one counts. An earlier one that took longer to load must not replace it. */
internal class LatestPick {
    var latest = 0
        private set

    fun next(): Int = ++latest

    // a request that fails leaves the queue as it is
    fun checkLatest(pick: Int) = check(pick == latest) { "Something else was picked since" }
}

@UnstableApi
internal class PlaybackSessionCallback(
    private val access: ControllerAccess,
    private val browser: () -> PlaybackLibraryBrowser,
    private val scope: CoroutineScope,
    private val resumeQueue: suspend () -> MediaSession.MediaItemsWithStartPosition,
    private val queueReplaced: (Player) -> Unit,
    private val disconnected: () -> Unit,
    private val command: (MediaSession, SessionCommand, Bundle, Boolean) -> ListenableFuture<SessionResult>,
    /** Ends the wake-up alarm that is on. */
    private val endAlarm: () -> Unit,
    /** Whether headphones or a car connected a moment ago. */
    private val justConnected: () -> Boolean,
) : MediaLibrarySession.Callback {
    private val libraryBrowser get() = browser()
    private var platformQueueShown = true
    private var alarmEndedAt = -TAPS_MS
    private val androidAutoControllers = mutableSetOf<MediaSession.ControllerInfo>()
    private val picks = LatestPick()
    val androidAuto: Boolean get() = androidAutoControllers.isNotEmpty()

    // must keep library commands or android auto browser connection is refused
    private val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
        .add(SessionCommand(CMD_SHUFFLE, Bundle.EMPTY))
        .add(SessionCommand(CMD_REPEAT, Bundle.EMPTY))
        .add(SessionCommand(CMD_SKIP_BACK, Bundle.EMPTY))
        .add(SessionCommand(CMD_SKIP_FORWARD, Bundle.EMPTY))
        .add(SessionCommand(CMD_FINISH_SPOKEN, Bundle.EMPTY))
        .build()
    private val screenCommands = sessionCommands.buildUpon()
        .add(SessionCommand(CMD_SLEEP_FADE, Bundle.EMPTY))
        .add(SessionCommand(CMD_EXIT_MIX, Bundle.EMPTY))
        .add(SessionCommand(CMD_QUEUE_APPEND, Bundle.EMPTY))
        .build()

    // other apps reach the notification's controller too, through the buttons it answers for
    private fun isScreen(session: MediaSession, controller: MediaSession.ControllerInfo) =
        access.own(controller.uid) && !session.isMediaNotificationController(controller)

    private fun platformPlayerCommands(): Player.Commands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
        .apply { if (!platformQueueShown) remove(Player.COMMAND_GET_TIMELINE) }.build()

    // shortcut: every system listener copies each platform queue change (6k items ran bluetooth oom), so big queues are hidden; window them if media3 allows
    fun gatePlatformQueue(session: MediaSession?, count: Int) {
        session ?: return
        val shown = count <= PLATFORM_QUEUE_MAX
        if (shown == platformQueueShown) return
        val notification = session.mediaNotificationControllerInfo ?: return
        platformQueueShown = shown
        session.setAvailableCommands(notification, sessionCommands, platformPlayerCommands())
    }

    fun clearControllers() = androidAutoControllers.clear()

    /** The cover of what plays opens for a car like those of the rows it browsed. */
    fun shareArtwork(item: MediaItem?) {
        val cars = androidAutoControllers.flatMap { access.packages(it.uid) }.distinct()
        if (item != null && cars.isNotEmpty()) scope.launch { libraryBrowser.grantArtwork(cars, listOf(item)) }
    }

    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult {
        if (!access.allows(controller.uid)) {
            com.aurora.music.util.AppLog.d("AuroraPlayback", "${controller.packageName} may not control playback without access to notifications")
            return MediaSession.ConnectionResult.reject()
        }
        if (access.isAndroidAuto(controller.uid)) {
            androidAutoControllers += controller
            shareArtwork(session.player.currentMediaItem)
        }
        val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(if (isScreen(session, controller)) screenCommands else sessionCommands)
        if (session.isMediaNotificationController(controller)) {
            platformQueueShown = session.player.mediaItemCount <= PLATFORM_QUEUE_MAX
            result.setAvailablePlayerCommands(platformPlayerCommands())
        }
        return result.build()
    }

    override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
        androidAutoControllers -= controller
        disconnected()
    }

    // headsets, the media notification and the lock screen; with only the phone's sound ringing there is no song to pause
    override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: Intent): Boolean {
        val key = androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)?.keyCode ?: return false
        val now = SystemClock.elapsedRealtime()
        // somebody half asleep taps twice, which must not start the music
        if (!AlarmState.on.value) return (key == KeyEvent.KEYCODE_HEADSETHOOK || key == KeyEvent.KEYCODE_MEDIA_PLAY) && now - alarmEndedAt < TAPS_MS
        val ends = endsAlarm(key, justConnected()) ?: return false
        if (ends) { endAlarm(); alarmEndedAt = now }
        return true
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> = command(session, customCommand, args, isScreen(session, controller))

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        // the only time a car says how many tabs it has room for
        val room = params?.extras?.getInt(MediaConstants.EXTRAS_KEY_ROOT_CHILDREN_LIMIT, 0) ?: 0
        val limit = if (room <= 0 && access.isAndroidAuto(browser.uid)) CarSections.DEFAULT_TABS else room.coerceAtLeast(0)
        return Futures.immediateFuture(LibraryResult.ofItem(libraryBrowser.root(limit), params))
    }

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = serviceFuture {
        LibraryResult.ofItemList(libraryBrowser.children(parentId, page, pageSize).also { libraryBrowser.grantArtwork(access.packages(browser.uid), it) }, params)
    }

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = serviceFuture {
        val item = libraryBrowser.resolvePlayable(mediaId)
        if (item != null) LibraryResult.ofItem(item.also { libraryBrowser.grantArtwork(access.packages(browser.uid), listOf(it)) }, null)
        else LibraryResult.ofError(androidx.media3.session.SessionError.ERROR_BAD_VALUE)
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<MutableList<MediaItem>> {
        if (mediaItems.all { it.keptFrom(controller) }) return Futures.immediateFuture(mediaItems)
        return serviceFuture {
            mediaItems.map { item ->
                if (item.keptFrom(controller)) item else
                    libraryBrowser.resolvePlayable(item.mediaId)?.takeIf { it.localConfiguration != null }
                        ?: throw NoSuchElementException("No playable item for this media ID")
            }.toMutableList()
        }
    }

    private fun MediaItem.keptFrom(controller: MediaSession.ControllerInfo) =
        ControllerAccess.keepsAddress(controller.uid, Process.myUid(), localConfiguration != null)

    // play with nothing loaded takes no turn of its own, since something picked before may still be loading
    override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val pick = picks.latest
        return serviceFuture { resumeQueue().also { picks.checkLatest(pick) } }
    }

    // a tapped song queues the list it came from, a book goes on where it was left, a voice request queues what it found
    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val pick = picks.next()
        val request = mediaItems.singleOrNull()?.takeIf { !it.keptFrom(controller) }
            ?: return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
        val query = request.requestMetadata.searchQuery
        val voice = query?.let { PlaybackLibraryBrowser.voiceRequest(it, request.requestMetadata.extras) }
        // a failed future keeps the queue, an empty list would wipe it
        if (voice?.kind == MediaSearchRequest.Kind.RESUME) {
            if (mediaSession.player.currentMediaItem == null) return serviceFuture { resumeQueue().also { picks.checkLatest(pick) } }
            mediaSession.player.play()
            return Futures.immediateFailedFuture(UnsupportedOperationException("blank search"))
        }
        return serviceFuture {
            val queue = (if (query == null) libraryBrowser.queue(request.mediaId) else voice?.let { libraryBrowser.searchQueue(it) })
                ?: throw NoSuchElementException("nothing to play for this request")
            picks.checkLatest(pick)
            queueReplaced(mediaSession.player)
            if (startPositionMs == C.TIME_UNSET) queue else MediaSession.MediaItemsWithStartPosition(queue.mediaItems, queue.startIndex, startPositionMs)
        }
    }

    override fun onSearch(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = serviceFuture {
        val items = libraryBrowser.search(query)
        session.notifySearchResultChanged(browser, query, items.size, params)
        LibraryResult.ofVoid()
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = serviceFuture {
        val items = libraryBrowser.searchResult(query, page, pageSize)
        LibraryResult.ofItemList(items.also { libraryBrowser.grantArtwork(access.packages(browser.uid), it) }, params)
    }

    private fun <T> serviceFuture(block: suspend () -> T): ListenableFuture<T> {
        val f = SettableFuture.create<T>()
        scope.launch { runCatching { f.set(block()) }.onFailure { f.setException(it) } }
        return f
    }

    companion object {
        private const val PLATFORM_QUEUE_MAX = 500
        private const val TAPS_MS = 1_000L

        /** The buttons beside play. Podcasts and books [skips] a few seconds where music has shuffle and repeat, as in the player. */
        fun customLayout(active: Player, skips: Boolean, finishes: Boolean): List<CommandButton> = buttons(skips, active.repeatMode, finishes).map {
            when (it) {
                CMD_SKIP_BACK -> button(CommandButton.ICON_SKIP_BACK_10, appString(R.string.skip_back_seconds, LongForm.SKIP_SEC), it)
                CMD_SKIP_FORWARD -> button(CommandButton.ICON_SKIP_FORWARD_10, appString(R.string.skip_forward_seconds, LongForm.SKIP_SEC), it)
                CMD_SHUFFLE -> button(if (active.shuffleModeEnabled) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF,
                    appString(R.string.text_shuffle_5b772b), it)
                CMD_REPEAT -> button(when (active.repeatMode) {
                    Player.REPEAT_MODE_ONE -> CommandButton.ICON_REPEAT_ONE
                    Player.REPEAT_MODE_ALL -> CommandButton.ICON_REPEAT_ALL
                    else -> CommandButton.ICON_REPEAT_OFF
                }, appString(R.string.text_repeat_659eba), it)
                else -> button(CommandButton.ICON_CHECK_CIRCLE_UNFILLED, appString(R.string.spoken_mark_finished), it)
            }
        }

        /** The commands behind [customLayout]. Repeat left on from music would start a chapter over each time it ends, so it can always be turned off. */
        fun buttons(skips: Boolean, repeatMode: Int, finishes: Boolean): List<String> = listOfNotNull(
            if (skips) CMD_SKIP_BACK else CMD_SHUFFLE,
            CMD_SKIP_FORWARD.takeIf { skips },
            CMD_REPEAT.takeIf { !skips || repeatMode != Player.REPEAT_MODE_OFF },
            CMD_FINISH_SPOKEN.takeIf { finishes },
        )

        private fun button(icon: Int, name: String, command: String): CommandButton =
            CommandButton.Builder(icon).setDisplayName(name).setSessionCommand(SessionCommand(command, Bundle.EMPTY)).build()

        /**
         * Null for a key that is none of the alarm's business. A tap on earbuds is play while the player is paused, but
         * headphones and cars also send it by themselves when they connect. That does nothing, as nobody woke up for it.
         */
        fun endsAlarm(keyCode: Int, justConnected: Boolean): Boolean? = when (keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> true
            KeyEvent.KEYCODE_MEDIA_PLAY -> !justConnected
            else -> null
        }

        fun nextRepeatMode(mode: Int): Int = when (mode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }
}
