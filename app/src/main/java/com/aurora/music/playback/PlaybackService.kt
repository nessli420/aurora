package com.aurora.music.playback

import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.aurora.music.AuroraApplication
import com.aurora.music.data.DspMode
import com.aurora.music.data.LongForm
import com.aurora.music.data.caughtUp
import com.aurora.music.model.Song
import com.aurora.music.data.UsbFallbackPolicy
import com.aurora.music.playback.dsd.DsdExtractorsFactory
import com.aurora.music.playback.lossless.LosslessExtractorsFactory
import com.aurora.music.data.SignalPath
import com.aurora.music.data.SignalPathFacts
import com.aurora.music.data.PlaybackPathKind
import com.aurora.music.data.buildSignalPath
import com.aurora.music.data.isRadioList
import com.aurora.music.data.radioStream
import com.aurora.music.playback.network.endpoint.ConnectSongs
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import com.aurora.music.playback.network.*
import com.aurora.music.playback.network.endpoint.ConnectCommand
import com.aurora.music.playback.network.endpoint.ConnectSwitch
import com.aurora.music.playback.network.endpoint.ConnectTrack
import com.aurora.music.playback.network.endpoint.PairedRenderer
import com.aurora.music.playback.network.endpoint.resolveConnectTracks

@UnstableApi
class PlaybackService : MediaLibraryService() {

    private var mediaSession: MediaLibrarySession? = null
    private val container by lazy { (application as AuroraApplication).container }
    private val libraryBrowser by lazy { PlaybackLibraryBrowser(this, container, scope) }
    private lateinit var player: ExoPlayer
    private val shuffleQueue = LocalShuffleQueue { player }
    private val chromecast = ChromecastOutput(this)
    private var networkPlayer: NetworkQueuePlayer? = null
    private var networkBridge: NetworkPlaybackBridge? = null
    private var remotePlayer: com.aurora.music.playback.network.RemoteSessionPlayer? = null
    private var connectHost: com.aurora.music.playback.network.AndroidConnectHost? = null
    private lateinit var networkMedia: NetworkMediaPreparer
    private var networkSwitchJob: kotlinx.coroutines.Job? = null
    private var networkSleepJob: kotlinx.coroutines.Job? = null
    private var networkOriginalStream = false
    private var handoffPlayWhenReady: Boolean? = null
    @Volatile private var networkDisposed = false
    private var mixPlayer: com.aurora.music.mix.MixPlayer? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    // periodic work only runs while something is audible or fading
    private val engaged = MutableStateFlow(false)
    private val musicHaptics by lazy { MusicHaptics(this) }
    private var lastNowPlaying: NowPlaying? = null
    private val wakeModes = java.util.IdentityHashMap<ExoPlayer, Int>()
    private val processing = PlaybackProcessing(scope, pushMix = { mixPlayer?.applyAudioConfig(mixAudioConfig()) }, refresh = ::updateSignalPath)
    private val fades = PlaybackFades(scope, live = { player }, setLive = { player = it },
        attach = { scrobbles.observe(it, songStarts = true); attach(it) },
        isLocal = { mediaSession?.player === player }, bitPerfect = { output.bitPerfect }, usbSink = { output.usbSink },
        independentOutput = { !takesFocus() }, newDeck = ::buildFadeDeck,
        onNewDeck = { applyPreferredDevice(container.preferredAudioDeviceId.value) },
        resumes = { resumeTracker.resumes(it) }, stopsAtEnd = { container.sleepAtEndOfTrack.value }, oneDeck = { output.wantsExact })
    private val sessionCallback = PlaybackSessionCallback(ControllerAccess(this), { libraryBrowser }, scope, ::resumeQueue,
        { p -> if (p === player) { shuffleQueue.originalOrder = null; player.shuffleModeEnabled = false } }, ::updateSignalPath, ::customCommand,
        endAlarm = { alarm.pause() }, justConnected = { output.justConnected() })
    private val foreground = PlaybackForeground(this, { mediaSession }, { player }, ::mediaNotification)
    private lateinit var output: PlaybackAudioOutput

    private val listeningHistory by lazy { PlaybackListeningHistory(container.playHistory, container.discord) }
    private val listeningDetails by lazy {
        PlaybackListeningDetails({ play -> container.listeningDetails.save(play) }, { container.settingsStore.processingRoutes.current.route },
            { container.signalPath.value }, { processing.lastAudioPrefs }, { processing.lastRack }, { zone, point -> container.placesStore.sample(zone, point) }, { fades.crossfadeMs.toLong() })
    }
    private val resumeTracker: ResumeTracker by lazy { ResumeTracker(container.resumePoints, scope, container.settingsStore.playbackPrefs,
        serverPlace = container.repository::spokenPlace, goingOn = { playbackReporting.abandon() }) }
    private val playbackReporting by lazy { PlaybackReportingController(container.repository, container.playbackReports,
        allowed = { container.playbackReportingAllowed.value && container.sessionReady.value == true },
        offline = { container.offline.value }, held = { resumeTracker.asking }, nativePlaying = ::nativeUsbPlaying) }
    private val scrobbles by lazy { PlaybackScrobbles(
        nowPlaying = { heard(it).let { song -> container.lastfm.nowPlaying(song); container.listenBrainz.nowPlaying(song) } },
        scrobble = { it, startedAt -> heard(it).let { song -> container.lastfm.scrobble(song, startedAt); container.listenBrainz.scrobble(song, startedAt) } },
        allowed = { listeningHistory.allowed }, nativePlaying = ::nativeUsbPlaying) }
    private val unattended by lazy { UnattendedPlayback(container, scope) }
    @Volatile private var independentOutput: Boolean = false
    private val nowPlaying by lazy { NowPlayingStore(this) }

    // Car controllers can request Play before the phone activity has ever connected.
    private suspend fun resumeQueue(): MediaSession.MediaItemsWithStartPosition {
        check(container.sessionReady.first { it != null } == true) { "No active library" }
        val account = container.currentAccountKey()
        val prefs = container.settingsStore.playbackPrefs.first()
        val saved = withContext(Dispatchers.IO) { container.queueStore.run { get(account)?.caughtUp(savedAtMs(account), container.resumePoints, prefs) } }
            ?: throw NoSuchElementException("No saved queue")
        val queue = withContext(Dispatchers.IO) {
            val tracks = saved.tracks.orEmpty()
            val available = tracks.indices.filter { !tracks[it].id.isNullOrEmpty() && !tracks[it].streamUrl.isNullOrEmpty() }
            if (available.isEmpty()) throw NoSuchElementException("No saved songs")
            val index = available.indexOfFirst { it >= saved.currentIndex }.takeIf { it >= 0 } ?: available.lastIndex
            val position = if (available[index] == saved.currentIndex) saved.positionSec.coerceAtLeast(0) * 1000L else 0L
            MediaSession.MediaItemsWithStartPosition(
                available.map { songMediaItem(container.withDownload(tracks[it].toSong()), container.repository) }, index, position)
        }
        val token = newRestoredToken()
        val items = withContext(Dispatchers.Default) { queue.mediaItems.map { item -> item.withExtras { putString(QUEUE_TOKEN, token) } } }
        check(container.currentAccountKey() == account) { "The active library changed" }
        // the app may have brought a queue meanwhile
        if (mediaSession?.player === player && player.mediaItemCount == 0) {
            player.repeatMode = saved.repeatMode
            shuffleQueue.setShuffle(if (saved.shuffle) 1 else 0, if (saved.shuffle) saved.shuffleOrder ?: items.map { it.mediaId } else null)
        }
        return MediaSession.MediaItemsWithStartPosition(items, queue.startIndex, queue.startPositionMs)
    }

    private val recovery = PlaybackRecovery()
    private val offlineHold = OfflineHold()
    private lateinit var musicSourceFactory: YoutubeMediaSourceFactory
    private val endStall = EndOfTrackStall()
    private val stallHandler = android.os.Handler(android.os.Looper.getMainLooper())
    // seen on device: a song sat "playing" at its end when the next YouTube item never loaded, and a manual next
    // played on; this does that next, so a next item that does fail is current and reaches onPlayerError's skip
    private val stallCheck = object : Runnable {
        override fun run() {
            val p = player
            if (!p.isPlaying) { endStall.reset(); return }
            recovery.heard(EndOfTrackStall.CHECK_INTERVAL_MS)
            offlineHold.heard()
            if (!fades.xfadeActive && p.repeatMode != Player.REPEAT_MODE_ONE && endStall.check(android.os.SystemClock.elapsedRealtime(), true, p.hasNextMediaItem(), p.currentPosition, p.duration)) {
                com.aurora.music.util.AppLog.w("AuroraPlayback", "Stuck at the end of the track, moving to the next one")
                if (container.sleepAtEndOfTrack.compareAndSet(expect = true, update = false)) p.pause()
                p.seekToNextMediaItem()
            }
            stallHandler.postDelayed(this, EndOfTrackStall.CHECK_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(foreground.notifications())
        val networkFiles = Regex("[0-9a-f-]{36}\\.(source|partial|wav|mp3|flac|ogg|webm|m4a|aac)")
        java.io.File(cacheDir, "network-audio").listFiles()?.filter { it.isFile && networkFiles.matches(it.name) }
            ?.forEach { it.delete() }

        val initialPrefs = runBlocking { container.settingsStore.playbackPrefs.first() }
        processing.outputRatePolicy = initialPrefs.outputRatePolicy
        output = PlaybackAudioOutput(this, initialPrefs, scope, processing, fades, { player }, musicHaptics, container.visualizer,
            container.settingsStore.processingRoutes, container.signalPath, container.streamFormat, container.preferredAudioDeviceId,
            { container.streamBitrateKbps(it) },
            stopsAfterSong = { container.sleepAtEndOfTrack.compareAndSet(expect = true, update = false) }, ::updateSignalPath)

        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        val renderersFactory = output.renderersFactory()

        // resolve aurora-yt sentinel uris to a real youtube stream just-in-time on the loader thread
        val resolver = container.youtubeResolver
        val ytResolver = androidx.media3.datasource.ResolvingDataSource.Resolver { dataSpec ->
            val uri = dataSpec.uri
            if (uri.scheme == "aurora-yt") {
                val real = resolver.resolveSentinel(uri)
                    ?: throw YoutubeStreamException("This YouTube stream is unavailable. Please try again.")
                dataSpec.withUri(android.net.Uri.parse(real))
            } else if (uri.scheme == "aurora-extension") dataSpec.withUri(container.extensions.resolve(uri))
            else if (isRadioList(uri.toString())) dataSpec.withUri(android.net.Uri.parse(container.http.radioStream(uri.toString())))
            else cueSource(uri).let { if (it == uri) dataSpec else dataSpec.withUri(it) }
        }
        // stations and episodes often still have an http:// address that only leads on to https://
        val direct = androidx.media3.datasource.DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
        val resolvedDataSourceFactory = androidx.media3.datasource.ResolvingDataSource.Factory(
            resolver.failover.factory(androidx.media3.datasource.DefaultDataSource.Factory(this, direct), StreamFailover.youtube(container.http),
                androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(container.http)), ytResolver,
        )
        val dataSourceFactory = com.aurora.music.playback.sacd.SacdDataSource.Factory(this, container.audioCache.factory(resolvedDataSourceFactory, resolver.failover))
        networkMedia = NetworkMediaPreparer(this, dataSourceFactory, { musicSourceFactory.located(it) }, container.http,
            container.settingsStore.processingSettings, container.settingsStore.reverbPrefs,
            { processing.currentImpulse }, { processing.rackImpulses },
            { receiver ->
                val route = com.aurora.music.data.routes.ProcessingRoute(correctionKey = com.aurora.music.data.routes.RouteIdentity.receiver(receiver.kind, receiver.name))
                container.settingsStore.headphoneCorrections.first().on(route).playing
            },
            { container.networkUp }, { networkDisposed })
        val mediaSourceFactory = YoutubeMediaSourceFactory(
            KnownLengthSources(dataSourceFactory, DsdExtractorsFactory(LosslessExtractorsFactory(LocalMp3ExtractorsFactory()), rawOutput = output::rawDsd))
                .setLoadErrorHandlingPolicy(PatientLoadErrors { container.networkUp }), resolver,
            preferred = { PreferredPlayback.resolve(this, container.repository, it, container::localCopy, container.serverMedia::signed) }, prepare = { container.audioCache.prepare(cueClipped(it)) },
            soundcloud = container::resolveSoundCloud, standIn = container::playOrStandIn, online = { container.networkUp }, choices = container.trackChoices)

        musicSourceFactory = mediaSourceFactory
        val playerBuilder = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            // hold cpu and wifi so a backgrounded device does not sleep through the next youtube resolve
            .setWakeMode(C.WAKE_MODE_NETWORK)
        // start after half a second of audio (streams arrive at twice real time or faster), resume after 2 s
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(50_000, 50_000, 500, 2_000).build()
        playerBuilder.setLoadControl(if (output.bitPerfect) {
            // stop exoplayer reading the file while the native flac engine handles decode + usb
            com.decent.usbaudio.media3.UsbAudioSink.wrapLoadControl(loadControl) { output.usbSink?.isNativeEngineActive == true }
        } else loadControl)
        player = playerBuilder.build().also { it.trackSelectionParameters = it.trackSelectionParameters.withVideoShown(0, 0) }
        output.attachMainDeck(player)
        player.addAnalyticsListener(PlaybackDiagnostics("player"))

        // share session id so the system dsp effects created on it apply to playback
        if (container.audioSessionId != 0) {
            runCatching { player.setAudioSessionId(container.audioSessionId) }
        }

        player.addListener(serviceListener(player))
        player.addListener(RadioTitles(player))

        // media3 1.5.1 has no default, so without this the notification and lock screen player had no tap target
        val openPlayer = android.app.PendingIntent.getActivity(this, 0, com.aurora.music.AuroraActivity.openPlayer(this),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        mediaSession = MediaLibrarySession.Builder(this, player, sessionCallback)
            .setCustomLayout(buildCustomLayout().also { customLayout = it })
            .setSessionActivity(openPlayer)
            .build()

        djQueue.follow(player)
        container.aiDjQueue = djQueue
        container.playbackShuffleOrder = { shuffleQueue.originalOrder }
        djQueue.watch(scope, ::updateCustomLayout)

        playbackReporting.observe(player)
        resumeTracker.observe(player)
        scrobbles.observe(player)
        unattended.observe(player)

        setupCast()
        connectHost = com.aurora.music.playback.network.AndroidConnectHost(this, { player }, output::rendererRoute,
            { player.shuffleModeEnabled }, { on -> shuffleQueue.setShuffle(if (on) 1 else 0, null) }, shuffleQueue::replace)
        networkBridge = NetworkPlaybackBridge(this, { player }, container.networkOutput,
            ::selectNetworkOutput, output::rendererRoute, foreground::setReceiverForeground, connectHost, ::selectRemote, { alarm.handOver() }, { container.deviceCopies.desk })

        startAudioObservers()
        output.listen()
    }

    private fun serviceListener(owner: ExoPlayer) = object : Player.Listener {
            private val presses = PlayPausePresses()
            override fun onSurfaceSizeChanged(width: Int, height: Int) {
                owner.trackSelectionParameters = owner.trackSelectionParameters.withVideoShown(width, height)
            }
            // added before the session's listener, so this runs before media3 republishes the queue
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (owner === mediaSession?.player) sessionCallback.gatePlatformQueue(mediaSession, timeline.windowCount)
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // idle also covers a restored queue the view model hasn't prepared yet
                if (owner === player && playWhenReady && player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0 &&
                    (player.playerError == null || output.bitPerfect)) player.prepare()
                if (presses.pressed(playWhenReady, reason, output.failed(owner)) && owner === player) alarm.playPause(playWhenReady)
                if (owner === player && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) container.sleepAtEndOfTrack.value = false
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                if (owner === player && error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    player.seekToDefaultPosition()
                    player.prepare()
                    return
                }
                if (owner !== player) return
                if (!output.bitPerfect || error.errorCode in SONG_ERRORS) { recover(error); return }
                val resume = player.playWhenReady
                if (output.processedUsbSink?.useAndroidAfterFailure() == true || output.convertDsd()) {
                    val position = player.currentPosition
                    player.seekTo(position)
                    player.prepare()
                    player.playWhenReady = resume
                } else if (output.usbFallback == UsbFallbackPolicy.PAUSE) player.pause()
            }
            override fun onEvents(p: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                    events.contains(Player.EVENT_REPEAT_MODE_CHANGED) || events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)
                ) applyWakeMode(owner)
                if (p !== player) { refreshEngaged(); return }
                if (fades.xfadeActive && (events.contains(Player.EVENT_IS_PLAYING_CHANGED) || events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED))) {
                    fades.followLive(p.isPlaying)
                }
                // a stopped player lets go of its file, so the deck that waits with the next song must too
                if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && p.playbackState == Player.STATE_IDLE && p.playerError == null) fades.cancel()
                refreshEngaged()
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || events.contains(Player.EVENT_MEDIA_METADATA_CHANGED) ||
                    events.contains(Player.EVENT_TIMELINE_CHANGED)
                ) fades.applyIdleGain()
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) { fades.onTimelineChanged(); alarm.queueChanged(); networkBridge?.queueReplaced() }
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                    recovery.songChanged()
                    offlineHold.songChanged()
                    // next after a song that failed: a stopped player only moves its title
                    if (p.playerError != null && p.playWhenReady && p.playbackState == Player.STATE_IDLE) p.prepare()
                }
                if (events.changesButtons()) updateCustomLayout()
                // only once the current song plays, so the next one's resolve doesn't compete with a tap's start
                if (p.playWhenReady && p.playbackState == Player.STATE_READY && (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                        events.contains(Player.EVENT_TIMELINE_CHANGED) || events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                        events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED))) {
                    val next = p.nextMediaItemIndex
                    if (next != C.INDEX_UNSET) musicSourceFactory.prefetch(p.getMediaItemAt(next))
                }
                if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
                    stallHandler.removeCallbacks(stallCheck)
                    endStall.reset()
                    if (p.isPlaying) stallHandler.postDelayed(stallCheck, EndOfTrackStall.CHECK_INTERVAL_MS)
                }
                if (events.contains(Player.EVENT_TRACKS_CHANGED) ||
                    events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                    events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
                    events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)
                ) updateSignalPath()
                // bit-perfect bypasses exoplayer's processors, so drive the native usb varispeed, 1.0x reverts to bit-perfect
                if (events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED) ||
                    events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)
                ) output.usbSink?.setTimeStretch(p.playbackParameters.speed)
                // re-arm the bit-perfect crossfade on a transition or any timeline change so the latch cannot stick
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                    events.contains(Player.EVENT_TIMELINE_CHANGED)
                ) fades.rearmNative()
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                    events.contains(Player.EVENT_MEDIA_METADATA_CHANGED) ||
                    events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                    events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)
                ) publishNowPlaying()
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (owner === player && fades.xfadeActive && reason == Player.DISCONTINUITY_REASON_SEEK && newPosition.mediaItemIndex == player.currentMediaItemIndex) fades.endXfade()
            }
        }

    private fun isYoutubeStreamFailure(error: androidx.media3.common.PlaybackException): Boolean =
        generateSequence<Throwable>(error) { it.cause }.take(8).any { cause ->
            cause is YoutubeStreamException ||
                (cause as? androidx.media3.datasource.HttpDataSource.HttpDataSourceException)
                    ?.dataSpec?.uri?.host?.endsWith(".googlevideo.com") == true
        }

    // the error left the player stopped: opens the song again, moves on or stays stopped, see PlaybackRecovery
    private fun recover(error: androidx.media3.common.PlaybackException) {
        val youtube = isYoutubeStreamFailure(error)
        // without a working audio output the next song would fare no better
        val next = if (youtube || error.errorCode in SONG_ERRORS) songAfter(lost = connectionLost(error)) else null
        val step = recovery.failed(otherSongNext = next != null)
        com.aurora.music.util.AppLog.w("AuroraPlayback", "Playback failed (${error.errorCodeName}): $step")
        when (step) {
            PlaybackRecovery.Step.REOPEN -> player.prepare()
            PlaybackRecovery.Step.SKIP -> {
                reportSong(if (youtube) com.aurora.music.R.string.stand_in_skipped else com.aurora.music.R.string.playback_song_skipped)
                player.seekToDefaultPosition(checkNotNull(next))
                player.prepare()
            }
            PlaybackRecovery.Step.STOP -> reportSong(com.aurora.music.R.string.playback_song_failed)
        }
    }

    private fun reportSong(message: Int) =
        container.report(com.aurora.music.localization.appString(message, player.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty()))

    // whether the song failed because its server or the network is away, and not because of the song
    private fun connectionLost(error: androidx.media3.common.PlaybackException): Boolean {
        if (player.currentMediaItem?.let(::isLocalItem) != false) return false
        val status = generateSequence<Throwable>(error) { it.cause }.take(8)
            .firstNotNullOfOrNull { (it as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode }
        // the player wraps what the load ran into, and a song cut short on the server is only told by the bare error
        return if (status != null) LostConnection.isTemporary(status) else !container.networkUp || LostConnection.isConnectionLoss(error.cause ?: error)
    }

    /** The song that may play instead of the current one. While the connection is [lost], one that comes without it. */
    private fun songAfter(lost: Boolean): Int? {
        val current = player.currentMediaItem ?: return null
        val following = player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET && it != player.currentMediaItemIndex } ?: return null
        val offline = lost && !container.networkUp
        val onDevice = if (offline) nextOnDevice(following) else null
        val next = onDevice ?: following
        fun MediaItem.server() = localConfiguration?.uri?.takeIf { it.scheme == "http" || it.scheme == "https" }?.authority
        fun MediaItem.book() = mediaMetadata.extras.spokenPart()?.itemId
        return next.takeIf {
            PlaybackRecovery.mayMoveOn(playing = player.playWhenReady, repeatOne = player.repeatMode == Player.REPEAT_MODE_ONE,
                sameBook = current.book() != null && current.book() == player.getMediaItemAt(following).book(), connectionLost = lost,
                nextNeedsIt = if (offline) onDevice == null else current.server() != null && current.server() == player.getMediaItemAt(next).server())
        }
    }

    private fun nextOnDevice(from: Int): Int? {
        val timeline = player.currentTimeline
        val repeat = if (player.repeatMode == Player.REPEAT_MODE_ALL) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
        return generateSequence(from) { index ->
            timeline.getNextWindowIndex(index, repeat, player.shuffleModeEnabled).takeIf { it != C.INDEX_UNSET && it != player.currentMediaItemIndex }
        }.take(timeline.windowCount).firstOrNull { playsOffline(player.getMediaItemAt(it)) }
    }

    // a file, a stream the cache holds all of, or a match with a copy on the phone
    private fun playsOffline(item: MediaItem): Boolean = isLocalItem(container.audioCache.prepare(item)) ||
        item.localConfiguration?.uri?.scheme in YoutubeMediaSourceFactory.SCHEMES && container.localCopy(songOf(item)) != null

    // songs on the phone don't wait behind one that never started for want of a network
    private fun passOfflineSong() {
        val waiting = mediaSession?.player === player && player.playWhenReady && player.playbackState == Player.STATE_BUFFERING
        if (!offlineHold.check(android.os.SystemClock.elapsedRealtime(), waiting, container.networkUp)) return
        if (player.currentMediaItem?.let(::isLocalItem) != false) return
        val next = songAfter(lost = true) ?: return
        reportSong(com.aurora.music.R.string.playback_song_skipped)
        player.seekToDefaultPosition(next)
    }

    private fun startAudioObservers() {
        val store = container.settingsStore
        processing.audioEffects = container.audioEffects
        scope.launch {
            store.outputRatePolicy.collect { policy ->
                processing.outputRatePolicy = policy
                output.applyDither(policy)
                mixPlayer?.applyAudioConfig(mixAudioConfig())
            }
        }
        scope.launch {
            store.engineImpulseAssets.collectLatest { entries ->
                processing.loadRackImpulses(entries)
                mixPlayer?.applyAudioConfig(mixAudioConfig())
            }
        }

        scope.launch {
            container.mixController.commands.collect { command ->
                val mix = mixPlayer ?: return@collect
                when (command) {
                    com.aurora.music.mix.MixCommand.Toggle -> if (mix.playWhenReady) mix.pause() else mix.play()
                    com.aurora.music.mix.MixCommand.Stop -> stopMix()
                    is com.aurora.music.mix.MixCommand.Seek -> mix.seekTimeline(command.seconds)
                    is com.aurora.music.mix.MixCommand.Update -> mix.updateProject(command.project)
                }
            }
        }

        scope.launch {
            store.pinnedCorrection.collect {
                processing.correction = it
                listeningDetails.corrected = it.playing != null
                processing.apply()
            }
        }
        scope.launch {
            // one snapshot per preset so new channel settings never pair with the old eq
            store.processingSettings.collect { snapshot ->
                val prefs = snapshot.playback
                processing.lastAudioPrefs = snapshot.audio
                processing.lastRack = snapshot.rack
                output.gainPolicy = com.aurora.music.playback.loudness.GainPolicy.of(snapshot.audio, prefs)
                player.skipSilenceEnabled = prefs.skipSilence
                processing.monoAudioPref = prefs.monoAudio
                fades.crossfadeMs = prefs.crossfadeSec * 1000
                fades.crossfadeCurve = prefs.crossfadeCurve
                fades.crossfadeHeadroom = prefs.crossfadeHeadroom
                if (skipButtons != prefs.longFormSkipButtons) { skipButtons = prefs.longFormSkipButtons; updateCustomLayout() }
                fades.gapless = prefs.gapless
                output.gapless = prefs.gapless
                output.preferHighResPref = prefs.preferHighRes
                if (prefs.androidBitPerfect && !output.androidBitPerfectPref) fades.cancel()
                output.androidBitPerfectPref = prefs.androidBitPerfect
                output.crossfadePref = prefs.crossfadeSec > 0
                output.exclusiveUsbPref = prefs.bitPerfectUsb
                output.usbModePref = prefs.usbOutputMode
                output.usbFallbackPref = prefs.usbFallbackPolicy
                output.hardwareVolume?.enabled = prefs.usbHardwareVolume != false
                // independent output drops audio focus so other apps keep the speaker, switchable at runtime
                if (prefs.independentOutput != independentOutput) {
                    independentOutput = prefs.independentOutput
                    runCatching { player.setAudioAttributes(player.audioAttributes, takesFocus()) }
                }
                processing.apply()
                fades.applyIdleGain()
                if (fades.crossfadeMs <= 0 && !fades.xfadeActive) fades.clearPrepared()
            }
        }
        scope.launch {
            container.preferredAudioDeviceId.collect { id -> applyPreferredDevice(id) }
        }
        scope.launch {
            // wi-fi and mobile data can take turns for a moment
            container.streamLimit.drop(1).collectLatest { delay(2_000); refreshQueue(container.repository) { player } }
        }
        scope.launch {
            // no fade swaps the player meanwhile
            container.sleepAtEndOfTrack.collect { player.pauseAtEndOfMediaItems = it }
        }
        scope.launch {
            container.settingsStore.musicHapticsPrefs.collect { musicHaptics.setPrefs(it) }
        }
        scope.launch {
            container.settingsStore.reverbPrefs.collect { prefs ->
                processing.setReverb(prefs)
                updateSignalPath()
            }
        }
        scope.launch {
            container.settingsStore.privateSession.collect { privateSession ->
                listeningHistory.allowed = !privateSession
                listeningDetails.privateSession = privateSession
                listeningDetails.update()
            }
        }
        scope.launch {
            container.settingsStore.insightsPrefs.collect { prefs ->
                listeningDetails.prefs = prefs
                listeningDetails.update()
            }
        }
        scope.launch {
            container.settingsStore.activeEqProfile.collect { listeningDetails.autoEqProfile = it }
        }
        scope.launch {
            container.playbackReportingAllowed.collect { playbackReporting.sample() }
        }

        scope.launch {
            while (isActive) {
                engaged.first { it }
                while (refreshEngaged()) {
                    fades.tick()
                    // ramp finely while a fade is in flight idle replaygain tracking needs only a coarse tick
                    delay(if (mediaSession?.player !== player) 1000L else if (fades.xfadeActive || fades.sleepFadeActive || fades.wakeFadeActive) 25L else 100L)
                }
                fades.tick()
            }
        }
        // usb engine and volume or fade changes need snapshots even without a media3 track event
        scope.launch {
            while (isActive) {
                engaged.first { it }
                do {
                    if (container.signalPath.subscriptionCount.value == 0) updateSignalPath()
                    output.hardwareVolume?.poll()
                    delay(1000)
                    trackPlayback()
                    passOfflineSong()
                } while (refreshEngaged())
                updateSignalPath()
            }
        }
        scope.launch {
            container.signalPath.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { watched ->
                output.spectrumTaps(watched)
                if (watched) while (true) { updateSignalPath(); delay(500) }
            }
        }
        scope.launch { container.loudnessWatch.watched.collect(output::watchLoudness) }
        scope.launch { container.loudnessWatch.startsOver.collect { output.startLoudnessOver(); updateSignalPath() } }
    }

    private val stuckPlayback = com.aurora.music.diagnostics.StuckPlayback()

    private fun trackPlayback() {
        val active = mediaSession?.player
        // a player that still loads says so itself
        if (active === player) stuckPlayback.sample(player.isPlaying, player.currentPosition, android.os.SystemClock.elapsedRealtime())
        playbackReporting.observe(active)
        resumeTracker.observe(active)
        scrobbles.sample()
        unattended.update()
        val nativeUsb = active != null && nativeUsbPlaying(active)
        listeningHistory.track(active, nativeUsb)
        listeningDetails.track(active, nativeUsb)
    }

    private fun nativeUsbPlaying(active: Player): Boolean =
        active === player && output.usbSink?.isNativeEngineActive == true && player.playWhenReady

    // the app may have found the album of a song that was queued without one
    private fun heard(song: Song): Song = container.queuedSong?.invoke(song.id) ?: song

    private fun refreshEngaged(): Boolean = playbackEngaged().also {
        engaged.value = it
        musicHaptics.setEngaged(it && ::player.isInitialized && mediaSession?.player === player && player.playWhenReady)
    }

    private fun playbackEngaged(): Boolean {
        if (!::player.isInitialized) return false
        val local = mediaSession?.player === player
        if (local && (fades.sleepFadeActive || fades.wakeFadeActive)) return true
        if (fades.xfadeActive && (player.playWhenReady || fades.fadePlayer?.playWhenReady == true)) return true
        if (local && player.playWhenReady && output.usbSink?.isNativeEngineActive == true) return true
        val active = mediaSession?.player ?: return false
        return active.playWhenReady && active.playbackState != Player.STATE_IDLE && active.playbackState != Player.STATE_ENDED
    }

    // local-only stretches drop the wifi lock a network neighbour keeps it for the resolve gap
    private fun applyWakeMode(target: ExoPlayer) {
        val current = target.currentMediaItem ?: return
        val next = target.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { target.getMediaItemAt(it) }
        val mode = if (isLocalItem(current) && (next == null || isLocalItem(next))) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK
        if (wakeModes.put(target, mode) != mode) target.setWakeMode(mode)
    }

    private fun isLocalItem(item: MediaItem) = item.localConfiguration?.uri?.scheme?.lowercase().orEmpty() in LOCAL_SCHEMES

    private val soundsAsAlarm get() = ::player.isInitialized && player.audioAttributes.usage == C.USAGE_ALARM

    // media3 takes the focus for media only, so the alarm asks for its own
    private fun takesFocus() = !independentOutput && !soundsAsAlarm

    /** As an alarm the music has the alarm's volume and comes from the phone's speaker too, whatever is connected. */
    private fun soundAsAlarm(on: Boolean) {
        val attributes = AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).setUsage(if (on) C.USAGE_ALARM else C.USAGE_MEDIA).build()
        for (deck in listOfNotNull(player, fades.fadePlayer)) {
            deck.setAudioAttributes(attributes, !on && !independentOutput && deck === player)
            deck.setHandleAudioBecomingNoisy(!on)
        }
        applyPreferredDevice(container.preferredAudioDeviceId.value)
    }

    private fun applyPreferredDevice(id: Int) {
        mixPlayer?.refreshOutputDevice()
        runCatching {
            if (id == 0 || soundsAsAlarm) {
                player.setPreferredAudioDevice(null)
                fades.fadePlayer?.setPreferredAudioDevice(null)
            } else {
                val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
                val device = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == id }
                player.setPreferredAudioDevice(device)
                fades.fadePlayer?.setPreferredAudioDevice(device)
            }
        }
        updateSignalPath()
    }

    private fun publishPresetRuleContext(active: Player) {
        val item = active.currentMediaItem
        val context = PresetContextPublisher.build(item,
            active = item != null && active.playbackState != Player.STATE_IDLE && active.playbackState != Player.STATE_ENDED,
            observedSourceFormat = if (active === player) output.observedSource(item?.mediaId) else null,
            androidAuto = sessionCallback.androidAuto,
            cast = active === networkPlayer || chromecast.player != null && active === chromecast.player)
        container.settingsStore.presetRuleContext.publish(context)
    }

    private val streamVolume by lazy { StreamVolume(getSystemService(AUDIO_SERVICE) as android.media.AudioManager) }
    private var volumeGain = 1.0
    private var volumeFraction = 1.0
    private val calibratedDb: Double get() = if (soundsAsAlarm) Double.NaN else container.listeningLevels.fullScaleDb() ?: Double.NaN

    private fun updateSignalPath() {
        refreshEngaged()
        val audio = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        val stream = if (soundsAsAlarm) android.media.AudioManager.STREAM_ALARM else android.media.AudioManager.STREAM_MUSIC
        val volumeStep = runCatching { audio.getStreamVolume(stream) }
        val maximum = runCatching { audio.getStreamMaxVolume(stream) }
        try { updateSignalPathSnapshot(volumeStep, maximum) }
        finally { updateListeningLevels(audio, volumeStep.getOrNull(), maximum.getOrNull()) }
    }

    private fun updateListeningLevels(audio: android.media.AudioManager, volumeStep: Int?, maximum: Int?) {
        val active = if (::player.isInitialized) mediaSession?.player ?: player else null
        val normal = ::player.isInitialized && active === player
        val path = container.signalPath.value
        val measurements = path.measurements
        val muted = runCatching { audio.isStreamMute(android.media.AudioManager.STREAM_MUSIC) }.getOrDefault(true)
        val prefs = processing.lastAudioPrefs
        val supported = normal && !soundsAsAlarm && path.active && measurements?.afterAvailable == true &&
            !measurements.overlappingPlayers && prefs != null && prefs.dspMode != DspMode.SYSTEM &&
            processing.audioEffects?.activeEffectNames().orEmpty().isEmpty() &&
            player.playbackParameters.speed == 1f && player.playbackParameters.pitch == 1f
        container.listeningLevels.observe(com.aurora.music.data.listening.ListeningObservation(
            route = container.settingsStore.processingRoutes.current, playing = active?.isPlaying == true,
            postDsp = measurements?.after, downstreamGain = if (normal) output.downstreamGain() else null,
            volumeIndex = volumeStep, volumeMuted = muted, pathSupported = supported,
            allowHistory = listeningHistory.allowed, volumeMaximum = maximum))
        processing.setFullScaleDb(if (normal) calibratedDb else Double.NaN)
        // after the calibration was asked about the volume of now
        mixPlayer?.applyAudioConfig(mixAudioConfig())
    }

    private fun updateSignalPathSnapshot(volumeStep: Result<Int>, maximum: Result<Int>) {
        if (!::player.isInitialized) return
        val active = mediaSession?.player ?: player
        publishPresetRuleContext(active)
        volumeGain = streamVolume.gain(if (soundsAsAlarm) android.media.AudioManager.STREAM_ALARM else android.media.AudioManager.STREAM_MUSIC,
            volumeStep.getOrThrow(), maximum.getOrThrow(), container.settingsStore.processingRoutes.current.route.androidDeviceId)
        volumeFraction = volumeStep.getOrThrow().toDouble() / maximum.getOrThrow().coerceAtLeast(1)
        // the processed usb output turns the samples down itself, a mix never plays there
        val usb = output.usbVolume()
        processing.setRelativeVolume(usb ?: volumeGain, usb ?: volumeFraction)
        if (mixPlayer != null && active === mixPlayer) {
            val route = mixPlayer!!.confirmedOutput
            container.settingsStore.processingRoutes.publish(route)
            output.yieldMixer()
            val path = buildSignalPath(SignalPathFacts(kind = if (active.playbackState == Player.STATE_IDLE ||
                active.playbackState == Player.STATE_ENDED) PlaybackPathKind.IDLE else PlaybackPathKind.MIX,
                confirmedDevice = route.category))
            container.signalPath.value = if (path.active) path.copy(processing = com.aurora.music.data.SignalStage("Processing",
                mixPlayer!!.processingDescription, "Active deck processing state; summed output and downstream hardware are not measured"),
                correction = mixPlayer!!.correctionDescription,
                nodeMeters = mixPlayer!!.rackMeters()) else path
            return
        }
        remotePlayer?.takeIf { active === it }?.let { remote ->
            output.yieldMixer()
            container.signalPath.value = SignalPath(active = false, output = "Aurora · ${remote.name}",
                note = "Playing on ${remote.name}; that device owns its audio path.")
            return
        }
        if (networkPlayer != null && active === networkPlayer) {
            output.yieldMixer()
            val remote = networkPlayer!!
            val sending = remote.receiver.kind != "Aurora"
            // a very long song goes out as it is, whatever was chosen
            val original = networkOriginalStream || remote.processingDescription == com.aurora.music.playback.network.audio.DirectNetworkPreparer.SUMMARY
            // parts of an album file and types that receivers do not know leave as wav all the same
            val asFile = original && "WAV" !in remote.processingDescription
            container.settingsStore.processingRoutes.publish(com.aurora.music.data.routes.ProcessingRoute(
                com.aurora.music.data.routes.ProcessingRouteKind.CAST, label = remote.receiver.name,
                detail = "Network output uses a processing snapshot per track.", bypassesProcessing = original || !sending,
                correctionKey = com.aurora.music.data.routes.RouteIdentity.receiver(remote.receiver.kind, remote.receiver.name)))
            container.signalPath.value = SignalPath(active = active.currentMediaItem != null, correction = processing.correction.correction?.title,
                output = "${remote.receiver.kind} · ${remote.receiver.name}", preservation = if (original) com.aurora.music.data.Preservation.UNKNOWN else com.aurora.music.data.Preservation.MODIFIED,
                note = container.networkOutput.state.value.error ?: if (!sending) "Receiver owns DSP and audio output." else if (original) "Direct Cast; Aurora DSP is bypassed." else "Processed audio; receiver output is unmeasured.",
                reasons = listOf(if (asFile) "The original audio file is shared without sample processing." else "Network audio is converted to 48 kHz stereo PCM16.", "Receiver decoding, volume and hardware output are not measured by the sender."),
                source = com.aurora.music.data.SignalStage("Source", if (asFile) "Private copy of the original audio file" else "Private source decoded on this device"),
                decoder = com.aurora.music.data.SignalStage("Decoder", if (asFile) "${remote.receiver.kind} receiver; decoder is remote" else "Local PCM reader or FFmpeg decoder"),
                processing = com.aurora.music.data.SignalStage("Processing", remote.processingDescription,
                    "Track preparation snapshot; later edits apply to the next prepared track"),
                resampling = com.aurora.music.data.SignalStage("Resampling", if (asFile) "Bypassed on sender" else "Bandlimited conversion to 48000 Hz when required"),
                outputStage = com.aurora.music.data.SignalStage("Output", if (asFile) "Original container; receiver format unmeasured" else "WAV · 48000 Hz · 16-bit · stereo", "Scoped HTTP media stream",
                    if (asFile) null else com.aurora.music.data.SignalFormat(48000, 16, 2, "PCM")),
                device = com.aurora.music.data.SignalStage("Device", remote.receiver.name, "Remote transport status"),
                latency = com.aurora.music.data.SignalStage("Latency", "Full-track preparation plus receiver buffering; gapless playback is not guaranteed"))
            return
        }
        if (chromecast.player != null && active === chromecast.player) {
            container.settingsStore.processingRoutes.publish(com.aurora.music.data.routes.ProcessingRoute(
                com.aurora.music.data.routes.ProcessingRouteKind.CAST, label = "Cast receiver",
                detail = "Direct Cast bypasses local processing. Output rules are paused."))
            output.yieldMixer()
            container.signalPath.value = buildSignalPath(SignalPathFacts(kind = if (active.currentMediaItem == null ||
                active.playbackState == Player.STATE_IDLE || active.playbackState == Player.STATE_ENDED) PlaybackPathKind.IDLE else PlaybackPathKind.CAST))
            return
        }
        output.reportLocal()
    }

    private fun buildFadeDeck(): ExoPlayer = output.newFadeDeck { factory ->
        ExoPlayer.Builder(this, factory)
            .setMediaSourceFactory(musicSourceFactory)
            .setAudioAttributes(player.audioAttributes, false)
            .setHandleAudioBecomingNoisy(!soundsAsAlarm)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build().also { it.trackSelectionParameters = it.trackSelectionParameters.withVideoShown(0, 0) }
    }.also {
        it.volume = 0f
        if (container.audioSessionId != 0) it.setAudioSessionId(container.audioSessionId)
        it.addListener(serviceListener(it))
        it.addAnalyticsListener(PlaybackDiagnostics("second player"))
        it.addListener(RadioTitles(it))
    }

    private fun attach(next: Player, count: Int = next.mediaItemCount) {
        sessionCallback.gatePlatformQueue(mediaSession, count)
        mediaSession?.player = next
        com.aurora.music.diagnostics.Diagnostics.note(com.aurora.music.diagnostics.DiagnosticArea.PLAYBACK) { "plays through ${next.javaClass.simpleName}" }
        djQueue.follow(next)
        // a device controlled from here scrobbles what it plays itself
        scrobbles.observe(next.takeIf { it !== remotePlayer })
        unattended.observe(next)
    }

    // a bundle can hold anything, so all of it is read before any of it counts
    private class QueueBatch(args: Bundle) {
        val token: String? = args.getString("token")
        val count = args.getInt("count", -1)
        val prepend = args.getBoolean("prepend")
        // still in the list's order, not mixed yet by who sends them
        val ordered = args.getBoolean("ordered")
        val more = args.getBoolean("more")
        val items: List<MediaItem> = args.getParcelableArrayList<Bundle>("items").orEmpty().map(MediaItem::fromBundle)
        val whole = items.all { it.mediaMetadata.extras?.getString(QUEUE_TOKEN) == token }
    }

    /** [screen] says whether the command comes from Aurora's own screens. Others only press buttons, what they send along is not read. */
    private fun customCommand(session: MediaSession, customCommand: SessionCommand, args: Bundle, screen: Boolean): ListenableFuture<SessionResult> {
        val extras = if (screen) customCommand.customExtras else Bundle.EMPTY
        when (customCommand.customAction) {
            CMD_QUEUE_APPEND -> {
                val active = session.player
                fun refuse(reason: String) = Futures.immediateFuture(SessionResult(androidx.media3.session.SessionError.ERROR_BAD_VALUE,
                    Bundle().apply { putString("reason", reason); putInt("count", active.mediaItemCount) }))
                val batch = (if (screen) runCatching { QueueBatch(args) }.getOrNull() else null) ?: return refuse("unreadable request")
                val token = batch.token.orEmpty()
                val listed = { item: MediaItem -> item.queueToken() == token }
                val reason = when {
                    mixPlayer != null -> "mix is active"
                    remotePlayer != null -> "controlling another device"
                    token.isBlank() || batch.count <= 0 -> "invalid queue identity"
                    batch.items.isEmpty() || batch.items.size > 120 -> "invalid batch size"
                    batch.items.any { it.localConfiguration == null } -> "missing playback URI"
                    !batch.whole -> "invalid batch identity"
                    // edits are fine, but once most of its songs are gone the list was cleared or replaced from elsewhere
                    (0 until active.mediaItemCount).count { listed(active.getMediaItemAt(it)) } * 2 < batch.count -> "queue changed"
                    else -> null
                }
                if (reason != null) return refuse(reason)
                val speaker = networkPlayer
                if (!batch.ordered) active.addToList(batch.items, batch.prepend, listed)
                else if (speaker != null) speaker.fill(batch.items, batch.prepend, listed)
                else shuffleQueue.fill(batch.items, token, batch.prepend, batch.more)
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            CMD_EXIT_MIX -> stopMix()
            // target 1=on 0=off -1=toggle order = pre-shuffle order when caller already shuffled
            CMD_SHUFFLE -> if (container.aiDjMode.state.value.active && extras.getInt("target", -1) != 0) Unit
            else if (remotePlayer != null) remotePlayer!!.setShuffle(extras.getInt("target", -1))
            else if (networkPlayer != null) {
                if (extras.getBoolean("delivered")) networkPlayer!!.adoptShuffle(extras.getStringArrayList("order"))
                else networkPlayer!!.shuffle(extras.getInt("target", -1), extras.getStringArrayList("order"), extras.getStringArrayList("drop").orEmpty())
            } else if (mixPlayer != null) {
                return Futures.immediateFuture(SessionResult(androidx.media3.session.SessionError.ERROR_NOT_SUPPORTED))
            } else {
                // shuffle with autoplay's picks leave with it, before the queue goes back in order
                if (extras.getBoolean("delivered")) shuffleQueue.originalOrder = null
                extras.getStringArrayList("drop")?.let(shuffleQueue::dropAhead)
                shuffleQueue.setShuffle(extras.getInt("target", -1), extras.getStringArrayList("order"))
            }
            CMD_REPEAT -> if (container.aiDjMode.state.value.active) Unit else remotePlayer?.cycleRepeat() ?: networkPlayer?.let { remote ->
                remote.repeatMode = PlaybackSessionCallback.nextRepeatMode(remote.repeatMode)
            } ?: mixPlayer?.let { mix ->
                mix.repeatMode = PlaybackSessionCallback.nextRepeatMode(mix.repeatMode)
            } ?: cycleRepeat()
            CMD_SKIP_BACK -> skipBy(session.player, -LongForm.SKIP_SEC)
            CMD_SKIP_FORWARD -> skipBy(session.player, LongForm.SKIP_SEC)
            CMD_FINISH_SPOKEN -> finishSpoken(session)
            CMD_SLEEP_FADE -> {
                if (remotePlayer != null) return Futures.immediateFuture(SessionResult(androidx.media3.session.SessionError.ERROR_NOT_SUPPORTED))
                val ms = extras.getInt("fadeMs", 0)
                networkSleepJob?.cancel()
                if (networkPlayer != null) {
                    // a speaker's volume is its own, so it plays on as it is and stops when the fade would be over
                    if (ms > 0) networkSleepJob = scope.launch { delay(ms.toLong()); networkPlayer?.pause() }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                mixPlayer?.let { it.sleepFade(ms); return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS)) }
                fades.sleepFade(ms)
                refreshEngaged()
            }
        }
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    private var skipButtons = true
    private var customLayout: List<CommandButton> = emptyList()

    private fun buildCustomLayout(): List<CommandButton> {
        if (mixPlayer != null || container.aiDjMode.state.value.active) return emptyList()
        val active = mediaSession?.player ?: player
        val item = active.currentMediaItem
        val extras = item?.mediaMetadata?.extras
        val seconds = maxOf(extras?.getInt("aurora.durationSec") ?: 0, (active.duration.coerceAtLeast(0) / 1000).toInt())
        val genre = extras?.getStringArrayList("aurora.rules.genres")?.firstOrNull().orEmpty()
        return PlaybackSessionCallback.customLayout(active,
            skips = skipButtons && item != null && !active.isCurrentMediaItemLive && LongForm.skips(item.mediaId, seconds, genre),
            finishes = extras.isSpoken())
    }

    private fun updateCustomLayout() {
        val buttons = buildCustomLayout()
        if (buttons == customLayout) return
        customLayout = buttons
        runCatching { mediaSession?.setCustomLayout(buttons) }
    }

    private fun Player.Events.changesButtons() = containsAny(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
        Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED)

    private fun skipBy(active: Player, seconds: Int) {
        val end = active.duration.takeIf { it > 0 } ?: return
        active.seekTo((active.currentPosition + seconds * 1000L).coerceIn(0, end))
    }

    /** Marks the book or episode as finished and leaves it, since going on with it would count as listening again. */
    private fun finishSpoken(session: MediaSession) {
        val active = session.player
        val item = active.currentMediaItem ?: return
        val part = item.mediaMetadata.extras.spokenPart() ?: return
        fun isPart(index: Int) = active.getMediaItemAt(index).mediaMetadata.extras.spokenPart()?.itemId == part.itemId
        val here = active.currentMediaItemIndex
        val ahead = (here + 1 until active.mediaItemCount) + if (active.repeatMode == Player.REPEAT_MODE_ALL) (0 until here) else IntRange.EMPTY
        val next = ahead.firstOrNull { !isPart(it) }
        // the place it was left at is saved on the way out, for when the server can't be reached
        if (next != null) active.seekToDefaultPosition(next) else active.pause()
        scope.launch {
            val song = Song(item.mediaId, item.mediaMetadata.queuedTitle(), item.mediaMetadata.queuedArtist(), "", "", 0,
                albumId = item.mediaMetadata.extras?.getString("aurora.albumId").orEmpty(), spokenPart = part)
            val done = try { container.repository.setSpokenFinished(song, true) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
            if (!done) {
                val message = com.aurora.music.localization.appString(com.aurora.music.R.string.spoken_mark_failed)
                container.report(message)
                session.sendError(SessionError(SessionError.ERROR_IO, message))
                return@launch
            }
            // with nothing to move on to it waits at its start, and playing it again is a new listen
            if (next == null && session.player === active && active.currentMediaItem?.mediaId == item.mediaId && !active.playWhenReady) {
                (0 until active.mediaItemCount).firstOrNull(::isPart)?.let { active.seekTo(it, 0) }
                playbackReporting.abandon()
            }
            container.resumePoints.markSpokenFinished(part.itemId, true)
        }
    }

    private val djQueue by lazy { AiDjPlaybackQueue({ mediaSession?.player ?: player }, container.aiDjMode, container.repository) }

    private fun cycleRepeat() {
        player.repeatMode = PlaybackSessionCallback.nextRepeatMode(player.repeatMode)
    }

    private fun setupCast() = chromecast.start(
        disposed = { networkDisposed },
        available = {
            if (container.networkOutput.state.value.receiverEnabled) container.networkOutput.update { it.copy(error = "Turn off receiver mode before casting.") }
            else selectNetworkOutput(NetworkTarget.Cast)
        },
        unavailable = {
            if (networkPlayer?.receiver?.kind == "Cast") {
                selectNetworkOutput(null)
                container.networkOutput.update { it.copy(error = "Cast disconnected. Playback is paused.") }
            }
        },
        changed = { cast -> if (mediaSession?.player === cast) { updateSignalPath(); publishNowPlaying() } },
    )

    private fun selectRemote(peer: PairedRenderer?) {
        val old = remotePlayer
        val behaviour = kotlinx.coroutines.runBlocking { container.settingsStore.connectSwitch.first() }
        if (peer == null) {
            if (old != null) leaveRemote(old, behaviour == ConnectSwitch.MOVE)
            return
        }
        if (networkPlayer != null) {
            container.networkOutput.update { it.copy(error = "Disconnect network output before controlling another device.") }
            return
        }
        alarm.dismiss()
        if (mixPlayer != null) stopMix()
        old?.release()
        // the session to the device before stays open until its queue has moved on
        container.networkOutput.release(old?.session)
        val session = container.networkOutput.openSession(peer)
        val remote = com.aurora.music.playback.network.RemoteSessionPlayer(this, session)
        val play = if (player.mediaItemCount == 0) null else {
            val tracks = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }.map { item ->
                ConnectTrack(item.mediaId, item.mediaMetadata.title?.toString().orEmpty().take(512),
                    item.mediaMetadata.artist?.toString().orEmpty().take(512), item.mediaMetadata.albumTitle?.toString().orEmpty().take(512),
                    item.mediaMetadata.extras?.getInt("aurora.durationSec") ?: 0)
            }
            val index = player.currentMediaItemIndex.coerceIn(0, tracks.lastIndex)
            val from = (index - 100).coerceIn(0, (tracks.size - 500).coerceAtLeast(0))
            ConnectCommand.Play(tracks.subList(from, minOf(tracks.size, from + 500)),
                index - from, player.currentPosition.coerceAtLeast(0), player.playWhenReady)
        }
        val resume = player.playWhenReady
        if (behaviour != ConnectSwitch.KEEP) player.pause()
        remotePlayer = remote
        attach(remote)
        remote.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (remotePlayer !== remote) return
                if (events.changesButtons()) updateCustomLayout()
                updateSignalPath(); publishNowPlaying()
            }
        })
        // a queue the other device can't play comes straight back here instead of leaving both silent;
        // undispatched, so the session to the device before is closed even when the service ends right now
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            if (session.handOff(behaviour, play, old?.session) || remotePlayer !== remote) return@launch
            val message = session.problem() ?: com.aurora.music.localization.appString(com.aurora.music.R.string.connect_error_lost, session.name)
            leaveRemote(remote, moveBack = false)
            if (resume) player.play()
            container.networkOutput.update { it.copy(error = message) }
            android.widget.Toast.makeText(this@PlaybackService, message, android.widget.Toast.LENGTH_LONG).show()
        }
        updateCustomLayout(); updateSignalPath(); publishNowPlaying()
    }

    private fun leaveRemote(old: com.aurora.music.playback.network.RemoteSessionPlayer, moveBack: Boolean) {
        remotePlayer = null
        attach(player)
        container.networkOutput.release(old.session)
        val remote = old.session.status.value
        val position = old.session.positionMs()
        scope.launch {
            if (moveBack && remote != null && remote.queue.isNotEmpty()) {
                // only the songs around the playing one are reported, but the queue they were taken from is still loaded
                val here = remote.indexIn((0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId })
                val found = if (here == null) container.repository.resolveConnectTracks(remote.queue, remote.index - remote.offset) else ConnectSongs()
                val songs = found.songs
                if ((here != null || songs.isNotEmpty()) && remotePlayer == null) {
                    if (here != null) player.seekTo(here, position)
                    else shuffleQueue.replace(songs.map { songMediaItem(it, container.repository) }, found.start ?: 0, if (found.start != null) position else 0)
                    player.prepare()
                    player.playWhenReady = old.session.resumesHere
                    if (!old.session.lost.value) old.session.send(ConnectCommand.Playing(false))
                }
            }
            old.release()
            old.session.close()
        }
        updateCustomLayout(); updateSignalPath(); publishNowPlaying()
    }

    private fun selectNetworkOutput(target: NetworkTarget?) {
        // a cast session can come back by itself, which must not silence the alarm; the others are picked by somebody
        if (target == NetworkTarget.Cast && alarm.active) return
        if (target != null) alarm.dismiss()
        // before anything stops: the music goes on where it is
        val songs = (if (mixPlayer != null) player else mediaSession?.player ?: player).mediaItemCount
        if (target is NetworkTarget.Aurora && remotePlayer == null && songs > queueLimit(ownsQueue = true)) {
            container.networkOutput.update { it.copy(error = com.aurora.music.localization.appString(com.aurora.music.R.string.network_queue_full)) }
            return
        }
        networkSwitchJob?.cancel()
        val remote = networkPlayer
        if (remote == null) { completeNetworkOutputSwitch(target); return }
        val resume = handoffPlayWhenReady ?: remote.playWhenReady
        handoffPlayWhenReady = resume
        networkSwitchJob = scope.launch {
            remote.shutdown()
            if (isActive) {
                completeNetworkOutputSwitch(target, resume && remote.stopConfirmed)
                handoffPlayWhenReady = null
                if (!remote.stopConfirmed) container.networkOutput.update { it.copy(error = "The previous receiver did not confirm stop. Playback is paused.") }
            }
        }
    }

    private fun completeNetworkOutputSwitch(target: NetworkTarget?, requestedPlay: Boolean? = null) {
        remotePlayer?.takeIf { target != null }?.let { remote ->
            container.networkOutput.update { it.copy(error = "Stop controlling ${remote.name} first.") }
            return
        }
        if (target != null && container.networkOutput.state.value.receiverEnabled) {
            container.networkOutput.update { it.copy(error = "Turn off receiver mode before sending audio.") }
            return
        }
        if (mixPlayer != null) stopMix()
        fades.cancel()
        val from = mediaSession?.player ?: return
        val items = (0 until from.mediaItemCount).map { from.getMediaItemAt(it) }
        val index = from.currentMediaItemIndex.coerceAtLeast(0)
        val position = from.currentPosition.coerceAtLeast(0)
        val wanted = requestedPlay ?: from.playWhenReady
        val old = networkPlayer
        val repeat = from.repeatMode
        val shuffleOrder = if (old != null) old.shuffleRestoreIds else shuffleQueue.originalOrder
        from.pause()
        if (target == null) {
            networkPlayer = null
            // a queue the receiver refused never left this device
            val kept = items.isEmpty() && old?.queueRejected == true
            attach(player, if (kept) player.mediaItemCount else items.size)
            player.repeatMode = repeat
            if (!kept) {
                if (items.isNotEmpty()) player.setMediaItems(items.map { it.refreshed(container.repository) }, index.coerceAtMost(items.lastIndex), position)
                else player.clearMediaItems()
                // the songs are in the receiver's order already, only the switch has to follow
                shuffleQueue.originalOrder = shuffleOrder
                shuffleQueue.setShuffle(if (shuffleOrder != null) 1 else 0, shuffleOrder)
            }
            if (player.mediaItemCount > 0) player.prepare()
            player.playWhenReady = false
            container.networkOutput.update { it.copy(receiverName = null, receiverKind = null, preparing = false, detail = "", error = null) }
            old?.release()
            updateSignalPath(); publishNowPlaying()
            return
        }
        val receiver = when (target) {
            is NetworkTarget.Dlna -> DlnaNetworkReceiver(target.renderer)
            is NetworkTarget.Aurora -> AuroraNetworkReceiver(target.renderer)
            NetworkTarget.Cast -> {
                if (chromecast.player == null) return
                chromecast.receiver() ?: run {
                    container.networkOutput.update { it.copy(error = "The Cast receiver address is unavailable.") }; return
                }
            }
        }
        player.stop()
        val processed = target != NetworkTarget.Cast || container.networkOutput.state.value.processedCast
        networkOriginalStream = !processed || receiver.kind == "Aurora"
        val remote = NetworkQueuePlayer(receiver, render = { item -> networkMedia.prepare(item, receiver, processed) },
            keepAwake = com.aurora.music.playback.network.NetworkAwake(this),
            skipped = { item -> container.report(com.aurora.music.localization.appString(com.aurora.music.R.string.playback_song_skipped,
                item.mediaMetadata.title?.toString().orEmpty())) },
            notice = { container.report(com.aurora.music.localization.appString(it)) }) { preparing, detail, error ->
            if (networkPlayer?.receiver === receiver) container.networkOutput.update {
                it.copy(preparing = preparing, detail = detail, error = error)
            }
        }
        networkPlayer = remote
        attach(remote, items.size)
        container.networkOutput.update { it.copy(receiverName = receiver.name, receiverKind = receiver.kind, error = null) }
        remote.addListener(object : Player.Listener {
            // the next song is already on its way, but doesn't start
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if ((reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) &&
                    container.sleepAtEndOfTrack.compareAndSet(expect = true, update = false)) remote.pause()
            }
            override fun onEvents(player: Player, events: Player.Events) {
                if (networkPlayer === remote) {
                    shuffleQueue.originalOrder = remote.shuffleRestoreIds
                    if (events.changesButtons()) updateCustomLayout()
                    updateSignalPath(); publishNowPlaying()
                }
            }
        })
        old?.release()
        if (items.isNotEmpty()) { remote.setMediaItems(items, index.coerceAtMost(items.lastIndex), position); remote.playWhenReady = wanted; remote.prepare() }
        remote.repeatMode = repeat
        remote.adoptShuffle(shuffleOrder)
        updateCustomLayout()
        updateSignalPath(); publishNowPlaying()
    }

    private fun publishNowPlaying() {
        val active = mediaSession?.player ?: player
        val item = active.currentMediaItem
        val md = item?.mediaMetadata
        val np = NowPlaying(
            title = md?.title?.toString().orEmpty(),
            artist = md?.artist?.toString().orEmpty(),
            artUri = md?.artworkUri?.toString().orEmpty(),
            // play intent, so buffering does not flip the widget icon
            isPlaying = active.playWhenReady && active.playbackState != Player.STATE_IDLE && active.playbackState != Player.STATE_ENDED,
            hasTrack = item != null,
        )
        if (np == lastNowPlaying) return
        if (np.artUri != lastNowPlaying?.artUri) sessionCallback.shareArtwork(item)
        lastNowPlaying = np
        nowPlaying.save(np)
        WidgetBridge.refresh(this)
    }

    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        if (!PlaybackActions.accepts(this, intent)) {
            foreground.answerIgnoredStart()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_RECEIVER_START -> foreground.setReceiverForeground(true)
            ACTION_RECEIVER_STOP -> container.networkOutput.enableReceiver(false)
            ACTION_MIX -> startMix()
            ACTION_PLAY_PAUSE -> if (alarm.active) alarm.pause() else buttons.press(ACTION_PLAY_PAUSE)
            ACTION_NEXT -> buttons.press(ACTION_NEXT)
            ACTION_PREV -> buttons.press(ACTION_PREV)
            ACTION_ALARM -> alarm.start()
            ACTION_ALARM_DISMISS -> alarm.dismiss()
        }
        super.onStartCommand(intent, flags, startId)
        // Restore on a controller's request. An unattended service restart has nothing to play.
        return START_NOT_STICKY
    }

    private fun startMix() {
        val request = container.mixController.pendingProject ?: return
        container.mixController.pendingProject = null
        if (output.bitPerfect || mediaSession?.player === chromecast.player || networkPlayer != null) {
            container.mixController.state.value = com.aurora.music.mix.MixPlaybackState(error =
                "Mixes use this device's audio output. Disconnect Cast or turn off exclusive USB output and restart playback first.")
            return
        }
        alarm.dismiss()
        // the mix plays here, so the controls come back too
        remotePlayer?.let { leaveRemote(it, moveBack = false) }
        stopMix()
        fades.cancel()
        player.pause()
        fades.stopFades()
        val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        val mix = com.aurora.music.mix.MixPlayer(this, request, musicSourceFactory, container.mixController,
            device = { am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == container.preferredAudioDeviceId.value } },
            startSec = container.mixController.pendingPosition, audioConfig = mixAudioConfig(),
            tracklist = container.mixController.pendingTracklist, sleepAtEndOfTrack = container.sleepAtEndOfTrack,
            skipped = { container.report(com.aurora.music.localization.appString(com.aurora.music.R.string.playback_song_skipped, it.title)) })
        mixPlayer = mix
        mix.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { publishNowPlaying(); updateSignalPath() }
        })
        attach(mix)
        updateCustomLayout()
        updateSignalPath()
        mix.play()
    }

    private fun stopMix() {
        val mix = mixPlayer ?: return
        mix.pause()
        attach(player)
        mix.release()
        mixPlayer = null
        updateCustomLayout()
        updateSignalPath()
        publishNowPlaying()
    }

    private fun mixAudioConfig(): com.aurora.music.mix.MixAudioConfig = processing.mixAudioConfig(volumeGain, output.gainPolicy, container.audioSessionId, output.preferHighResPref,
        volumeFraction, calibratedDb)

    private val buttons by lazy { WidgetButtons(scope, foreground::holdForButton, foreground::releaseForButton,
        transport = { mediaSession?.player ?: player }, ownQueue = { remotePlayer == null }, savedQueue = ::resumeQueue, nothingToPlay = foreground::endService) }

    private val alarm: AlarmPlayback by lazy { AlarmPlayback(this, scope, container, { player }, fades, shuffleQueue, foreground, libraryBrowser::songItem,
        playable = { output.playsThroughAndroid() }, takeOver = ::playHereForAlarm, savedQueue = ::resumeQueue, asAlarm = ::soundAsAlarm,
        interrupts = { !independentOutput }, changed = { refreshEngaged(); publishNowPlaying() }) }

    private suspend fun playHereForAlarm(): Boolean {
        // still waiting from last night, it would end the alarm with its first song
        container.sleepAtEndOfTrack.value = false
        networkSwitchJob?.cancel()
        remotePlayer?.let { leaveRemote(it, moveBack = false) }
        networkPlayer?.let { remote ->
            withContext(kotlinx.coroutines.NonCancellable) {
                remote.shutdown()
                if (!networkDisposed && networkPlayer === remote) {
                    completeNetworkOutputSwitch(null)
                    handoffPlayWhenReady = null
                }
            }
            if (networkDisposed || networkPlayer != null) return false
            if (!remote.stopConfirmed) container.networkOutput.update {
                it.copy(error = "The receiver did not confirm stop. The alarm is playing on this device.")
            }
        }
        if (mixPlayer != null) stopMix()
        fades.cancel()
        // the dj keeps repeat off and gives the listener's mode back when it leaves
        if (container.aiDjMode.state.value.active) { container.aiDjMode.stop(); kotlinx.coroutines.yield() }
        return true
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaSession

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        if (foreground.receiverForeground) foreground.setReceiverForeground(true)
        else if (!foreground.keepsAlarm(startInForegroundRequired)) super.onUpdateNotification(session, startInForegroundRequired)
    }

    private fun mediaNotification(session: MediaSession, startInForegroundRequired: Boolean) =
        super.onUpdateNotification(session, startInForegroundRequired)

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        if (foreground.receiverForeground || alarm.active || buttons.busy || playbackEngaged()) return
        // idle like media3: the view model saves the queue and unbinds, so stopSelf can end the service
        (application as AuroraApplication).viewModelStore.clear()
        stopSelf()
    }

    override fun onDestroy() {
        stallHandler.removeCallbacks(stallCheck)
        alarm.release()
        container.aiDjMode.stop()
        container.aiDjQueue = null
        scrobbles.close()
        unattended.close()
        container.playbackShuffleOrder = null
        container.sleepAtEndOfTrack.value = false
        djQueue.close()
        musicHaptics.close()
        playbackReporting.close()
        resumeTracker.close()
        listeningHistory.finish()
        listeningDetails.finish()
        networkDisposed = true
        networkBridge?.close(); networkBridge = null
        connectHost?.close(); connectHost = null
        remotePlayer?.release(); remotePlayer = null
        container.networkOutput.closeSession()
        networkPlayer?.release(); networkPlayer = null
        networkMedia.close()
        scope.cancel()
        output.release()
        mixPlayer?.release()
        mixPlayer = null
        fades.release()
        chromecast.release()
        mediaSession?.release()
        runCatching { player.release() } // sessions player may have been the cast player
        mediaSession = null
        output.clearEvidence()
        container.settingsStore.processingRoutes.publish(com.aurora.music.data.routes.ProcessingRoute())
        container.settingsStore.presetRuleContext.publish(com.aurora.music.data.rules.PresetPlaybackContext())
        sessionCallback.clearControllers()
        container.signalPath.value = SignalPath()
        container.listeningLevels.observe(com.aurora.music.data.listening.ListeningObservation(
            route = container.settingsStore.processingRoutes.current, playing = false, postDsp = null,
            downstreamGain = null, volumeIndex = null, volumeMuted = true, pathSupported = false,
            allowHistory = false))
        super.onDestroy()
    }

    companion object {
        const val ACTION_MIX = "com.aurora.music.action.MIX"
        const val ACTION_RECEIVER_START = "com.aurora.music.action.RECEIVER_START"
        const val ACTION_RECEIVER_STOP = "com.aurora.music.action.RECEIVER_STOP"
        // reading, parsing and decoding, media3's 2xxx to 4xxx, say something about the song; output errors don't
        internal val SONG_ERRORS = 2000..4999
        const val CMD_EXIT_MIX = "com.aurora.music.EXIT_MIX"
        const val CMD_QUEUE_APPEND = "com.aurora.music.QUEUE_APPEND"
        const val QUEUE_TOKEN = "aurora_queue_token"
        const val CMD_SHUFFLE = "com.aurora.music.SHUFFLE"
        const val CMD_REPEAT = "com.aurora.music.REPEAT"
        const val CMD_SKIP_BACK = "com.aurora.music.SKIP_BACK"
        const val CMD_SKIP_FORWARD = "com.aurora.music.SKIP_FORWARD"
        const val CMD_FINISH_SPOKEN = "com.aurora.music.FINISH_SPOKEN"
        const val CMD_SLEEP_FADE = "com.aurora.music.SLEEP_FADE"
        const val ACTION_PLAY_PAUSE = "com.aurora.music.action.PLAY_PAUSE"
        const val ACTION_NEXT = "com.aurora.music.action.NEXT"
        const val ACTION_PREV = "com.aurora.music.action.PREV"
        const val ACTION_ALARM = "com.aurora.music.action.ALARM"
        const val ACTION_ALARM_DISMISS = "com.aurora.music.action.ALARM_DISMISS"
        internal val LOCAL_SCHEMES = setOf("file", "content", "android.resource", "aurora-sacd", "aurora-cache")
    }
}
