package com.aurora.music.desktop.player

import com.aurora.music.desktop.audio.EnginePhase
import com.aurora.music.model.SpokenPart
import com.aurora.music.data.SpokenSeek
import com.aurora.music.data.SpokenPlayback
import com.aurora.music.R
import com.aurora.music.data.Autoplay
import com.aurora.music.data.DroppedSongs
import com.aurora.music.data.LastfmScrobbler
import com.aurora.music.data.ListenBrainzScrobbler
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlayEvent
import com.aurora.music.data.PlayHistoryStore
import com.aurora.music.data.PlaybackCollectionIdentity
import com.aurora.music.data.PlaybackReportDispatcher
import com.aurora.music.data.QueueOrigin
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.data.ShuffleTaps
import com.aurora.music.data.shuffledStartingAt
import com.aurora.music.data.QueueStore
import com.aurora.music.data.SavedQueue
import com.aurora.music.data.caughtUp
import com.aurora.music.data.QueueUndo
import com.aurora.music.data.ReplacedQueue
import com.aurora.music.data.SavedTrack
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SignalPath
import com.aurora.music.data.isPodcast
import com.aurora.music.data.isRadio
import com.aurora.music.data.patientPage
import com.aurora.music.data.toSavedTrack
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.audio.EngineEvent
import com.aurora.music.desktop.audio.EngineState
import com.aurora.music.desktop.audio.MAX_PITCH
import com.aurora.music.desktop.audio.PlaybackEngine
import com.aurora.music.desktop.audio.QueueEntry
import com.aurora.music.desktop.audio.ShuffleTarget
import com.aurora.music.desktop.audio.TransitionReason
import com.aurora.music.desktop.audio.bindSettings
import com.aurora.music.desktop.audio.mixSignalPath
import com.aurora.music.desktop.audio.signalPath
import com.aurora.music.desktop.audio.startLoudnessOver
import com.aurora.music.desktop.audio.takeSpectrum
import com.aurora.music.desktop.audio.watchLoudness
import com.aurora.music.desktop.natives.AudioDevice
import com.aurora.music.desktop.platform.DesktopSettings
import com.aurora.music.diagnostics.Diagnostics
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.playback.VisualizerController
import com.aurora.music.playback.engine.Pace
import com.aurora.music.playback.loudness.LoudnessWatch
import com.aurora.music.playback.proof.ProofPlan
import com.aurora.music.playback.proof.ProofReason
import com.aurora.music.playback.proof.ProofReport
import com.aurora.music.playback.proof.ProofSession
import com.aurora.music.playback.proof.ProofState
import com.aurora.music.viewmodel.SongQueue
import com.aurora.music.viewmodel.Starts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import com.aurora.music.desktop.audio.RepeatMode as EngineRepeat

data class PlayerDependencies(
    val scope: CoroutineScope,
    val repository: MusicRepository,
    val queueStore: QueueStore,
    val settingsStore: SettingsStore,
    val desktopSettings: DesktopSettings,
    val lastfm: LastfmScrobbler,
    val listenBrainz: ListenBrainzScrobbler,
    val playHistory: PlayHistoryStore,
    val playbackReports: PlaybackReportDispatcher,
    val reportingAllowed: () -> Boolean,
    val sessionReady: StateFlow<Boolean?>,
    val accountEpoch: StateFlow<Int>,
    val accountKey: () -> String,
    val offline: () -> Boolean,
    val visualizer: VisualizerController?,
    val artwork: suspend (String) -> ByteArray?,
    val listeningDetails: com.aurora.music.data.DetailedPlaySink = com.aurora.music.data.DetailedPlaySink { },
    val platform: String = "desktop",
    val uptimeMs: () -> Long = { System.nanoTime() / 1_000_000 },
    val nowPlaying: (Song, Boolean, Float, Float) -> Unit = { _, _, _, _ -> },
    val location: (Boolean, Boolean) -> Pair<String?, com.aurora.music.desktop.platform.LocationFix?> = { _, _ -> null to null },
    val sonic: com.aurora.music.data.SonicEngine? = null,
    val listeningLevels: com.aurora.music.data.listening.ListeningLevelStore? = null,
    val companion: com.aurora.music.desktop.video.CompanionVideo? = null,
    val resumePoints: com.aurora.music.data.ResumePoints? = null,
    val aiDj: com.aurora.music.ai.DjEngine? = null,
    val aiDjVoice: com.aurora.music.ai.DjVoice? = null,
    val aiDjEars: com.aurora.music.ai.DjEars? = null,
    // a song the listener moved to a source by hand plays from that source, not a local copy
    val pin: (String) -> Unit = {},
    val toggleMixLike: suspend (String) -> Boolean? = { null },
    val followingMix: (Flow<String?>) -> Flow<com.aurora.music.foryou.GeneratedMix> = { emptyFlow() },
    val follows: com.aurora.music.data.Follows? = null,
    val sonicVector: (String) -> FloatArray? = { null },
    val recentLocalSkips: () -> List<PlayEvent> = { emptyList() },
    // the sleep timer also ends a mix, which has an output of its own
    val mixSleepFade: (Int) -> Unit = {},
    // what is heard goes past this player's engine then
    val mixHeard: () -> Boolean = { false },
)

fun DesktopContainer.playerDependencies(): PlayerDependencies = PlayerDependencies(
    scope = CoroutineScope(SupervisorJob(scope.coroutineContext.job) + Dispatchers.Main.immediate),
    repository = repository,
    queueStore = queueStore,
    settingsStore = settingsStore,
    desktopSettings = desktopSettings,
    lastfm = lastfm,
    listenBrainz = listenBrainz,
    playHistory = playHistory,
    playbackReports = playbackReports,
    reportingAllowed = { playbackReportingAllowed.value },
    sessionReady = sessionReady,
    accountEpoch = accountEpoch,
    accountKey = ::currentAccountKey,
    offline = { offline.value },
    visualizer = visualizer,
    artwork = { url -> artworkBytes(url, http, artworkRepository) },
    listeningDetails = { play -> listeningDetails.save(play) },
    toggleMixLike = { madeForYou.toggleLike(it) },
    followingMix = madeForYou::following,
    follows = follows,
    platform = com.aurora.music.desktop.platform.HostPlatform.name.lowercase(java.util.Locale.ROOT),
    nowPlaying = { song, playing, position, speed -> discord.update(song, playing, position, speed) },
    location = placesStore::sample,
    sonic = sonicEngine,
    sonicVector = { id -> sonicStore.get(id) },
    recentLocalSkips = { listeningDetails.recentLocalSkips() },
    listeningLevels = listeningLevels,
    companion = companionVideo,
    resumePoints = resumePoints,
    aiDj = aiDj,
    aiDjVoice = aiDjVoice,
    aiDjEars = aiDjEars,
    pin = pinnedPlayback::add,
    mixSleepFade = { mixService.sleepFade(it) },
    mixHeard = { mixControls.heard },
)

class DesktopPlayer(private val engine: PlaybackEngine, private val deps: PlayerDependencies) : PlayerController, AutoCloseable {
    private val scope = CoroutineScope(deps.scope.coroutineContext + SupervisorJob(deps.scope.coroutineContext.job))

    private val _state = MutableStateFlow(PlayerUiState())
    override val state: StateFlow<PlayerUiState> = _state.asStateFlow()
    override val outputs: StateFlow<List<AudioDevice>> = engine.outputs
    private val _preferredOutput = MutableStateFlow<String?>(null)
    override val preferredOutput: StateFlow<String?> = _preferredOutput.asStateFlow()
    private val _exclusiveOutput = MutableStateFlow(false)
    override val exclusiveOutput: StateFlow<Boolean> = _exclusiveOutput.asStateFlow()
    // how many others need the device just now: a mix can go on while a preview comes and goes
    private var sharing = 0
    override val exclusiveAvailable: Boolean get() = engine.exclusiveAvailable
    private val _volume = MutableStateFlow(1f)
    override val volume: StateFlow<Float> = _volume.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    override val messages: Flow<String> = _messages.asSharedFlow()
    override val signalPath: StateFlow<SignalPath> = flow {
        while (true) {
            emit(heardPath())
            delay(500)
        }
    }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.WhileSubscribed(1_000), SignalPath())
    override val measuredPath: StateFlow<SignalPath> = flow {
        engine.takeSpectrum(true)
        try {
            while (true) {
                emit(provenPath())
                delay(500)
            }
        } finally {
            engine.takeSpectrum(false)
        }
    }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.WhileSubscribed(1_000), SignalPath())
    private fun heardPath() = if (deps.mixHeard()) mixSignalPath() else engine.signalPath()
    override val loudnessWatch = LoudnessWatch()
    override val proofWatch = LoudnessWatch()
    private val proofSession = ProofSession(proofWatch, engine.proof, ProofPlan.DESKTOP_LIMIT)
    private fun provenPath(): SignalPath {
        val report = proofSession.report.value
        // the engine's own song waits behind a mix
        return heardPath().withProof(if (report != null && deps.mixHeard()) ProofReport(ProofState.UNAVAILABLE, ProofReason.MIX) else report)
    }
    val mediaControls = MediaControls(this, scope, deps.artwork)
    /** For a diagnostic, which watches the player only while it runs. */
    internal val diagnosticProbes = engineProbes(engine)

    private val catchUp = deps.resumePoints?.let { com.aurora.music.data.SpokenCatchUp(scope, it, deps.repository::spokenPlace) }
    private var caughtUpUid = -1L
    // where a queue that was just restored goes on
    private var restoredAtMs: Long? = null
    private val reporting = PlaybackReporting(deps.repository::playbackReportTarget, deps.playbackReports::submit,
        allowed = { deps.reportingAllowed() && deps.sessionReady.value == true }, offline = deps.offline, held = { catchUp?.asking == true })
    private val history = ListeningHistory(deps.playHistory)
    private val rules = RulePublisher(deps.settingsStore)
    private val details = DesktopListeningDetails(deps.listeningDetails, deps.platform, deps.location)

    private var sleepJob: Job? = null
    private var queueFillJob: Job? = null
    // the library as it is without shuffle, once it is in the queue as a whole
    private var libraryOrder: List<String>? = null
    private var volumeSave: Job? = null
    private var unmuteVolume = DesktopSettings.DEFAULT_UNMUTE_VOLUME
    private var queueGeneration = 0
    private val undo = QueueUndo()
    override val queueUndo = undo.token
    private var pendingShuffleOrder: List<String>? = null
    // states still showing the queue that a replace or stop is about to discard
    private var retiredEntries: List<QueueEntry>? = null
    private var origin: String? = null
    private var syncedEntries: List<QueueEntry>? = null
    private var syncedQueue: List<Song> = emptyList()
    private var savedEntries: List<QueueEntry>? = null
    private var savedTracks: List<SavedTrack> = emptyList()
    private var persisted: EngineState? = null
    private var lastPersistMs = 0L

    private var autoplayEnabled: Boolean? = null
    // songs autoplay queued: they sit after the user's own, and turning autoplay off takes them back out
    private var autoplayIds: Set<String> = emptySet()
    private var autoplayJob: Job? = null
    private val autoplayTries = com.aurora.music.data.AutoplayTries()
    private var autoplayFor = -1L
    // the last song of the queue that next was pressed on, until something follows it
    private val nextFrom = MutableStateFlow(-1L)
    // shuffle's second tap: autoplay picks mixed in among your shuffled songs; the next tap takes them back out
    private var smartShuffle = false
    private var smartIds: Set<String> = emptySet()
    private var smartJob: Job? = null
    // Position ticks share the same queue snapshot. Check for another batch only after playback or the queue advances.
    private var smartCheckedEntries: List<QueueEntry>? = null
    private var smartCheckedUid = -1L
    // bumped with every new queue, so picks fetched for an old one are dropped
    private var smartContext = 0L
    private var syncedShuffle = false
    private val shuffleTaps = ShuffleTaps()
    private var playbackPrefs = com.aurora.music.data.PlaybackPrefs()
    private var resumeId = ""
    private var resumePart: SpokenPart? = null
    private var resumeContext = -1L
    private var resumeFinished = false
    private var resumePositionMs = 0L
    private var resumeJumping = false
    private var resumeDurationSec = 0
    private var resumeSavedAt = 0L
    // false until it plays from its own place, and while its server is asked for a newer one
    private var resumeKnown = false
    private var privateSession = false
    private val likes = com.aurora.music.data.Likes(scope, deps.repository, deps.toggleMixLike, deps.settingsStore, deps.settingsStore::setPlaylistLiked)
    private val scrobbles = com.aurora.music.data.ScrobbleTracker(
        nowPlaying = { deps.lastfm.nowPlaying(it); deps.listenBrainz.nowPlaying(it) },
        scrobble = { song, startedAt -> deps.lastfm.scrobble(song, startedAt); deps.listenBrainz.scrobble(song, startedAt) },
    )
    // account the live queue belongs to so it persists/restores under the right key
    private var playingAccountKey = ""
    private var openRestoreAttempted = false
    override val starts = Starts()
    // a radio that still looks for its songs, unless something else was started meanwhile
    private var radioStart: Long? = null
    private val loadingRadio get() = radioStart?.let(starts::isLast) == true

    // sync reads these, and the scope runs it straight away inside init, so they're set up first
    @Volatile private var mergeFeatures = com.aurora.music.data.MergeFeatures()
    private var lastKeyInfoId: String? = null
    private var lastKeyInfo: com.aurora.music.data.SonicEngine.TrackKey? = null

    init {
        engine.visualizer = deps.visualizer
        engine.bindSettings(deps.settingsStore, scope)
        scope.launch {
            combine(engine.outputs, _preferredOutput, _exclusiveOutput) { outputs, chosen, exclusive -> outputs to engine.reportedDevice(chosen, exclusive) }
                .flowOn(Dispatchers.IO).collect { (outputs, deviceId) -> rules.expect(outputs, deviceId) }
        }
        scope.launch { deps.settingsStore.mergeFeatures.collect { mergeFeatures = it } }
        deps.listeningLevels?.let { levels -> scope.launch(Dispatchers.Default) { observeLevels(levels) } }
        scope.launch { engine.events.collect(::onEvent) }
        scope.launch { loudnessWatch.watched.collect(engine::watchLoudness) }
        scope.launch { loudnessWatch.startsOver.collect { engine.startLoudnessOver() } }
        scope.launch { proofSession.run() }
        // the song to fall asleep to is heard to its end
        scope.launch { _state.map { it.sleepEndOfTrack }.distinctUntilChanged().collect(engine::playWhole) }
        scope.launch {
            while (true) {
                delay(1_000)
                val current = engine.state.value
                reporting.sample(current, uptime())
                history.track(current, uptime())
                details.track(current, uptime())
            }
        }
        scope.launch {
            var applied: Pair<String?, Boolean>? = null
            deps.desktopSettings.output.collect { prefs ->
                _preferredOutput.value = prefs.deviceId
                val exclusive = prefs.exclusive && engine.exclusiveAvailable
                _exclusiveOutput.value = exclusive
                val target = prefs.deviceId to exclusive
                if (target != applied) applyOutput()
                applied = target
                if (engine.config.bufferMs != prefs.bufferMs || engine.config.dop != prefs.dop) engine.configure(engine.config.copy(bufferMs = prefs.bufferMs, dop = prefs.dop))
            }
        }
        scope.launch {
            val saved = deps.desktopSettings.volume.first()
            val audible = deps.desktopSettings.unmuteVolume.first()
            if (volumeSave == null) {
                _volume.value = saved
                unmuteVolume = audible
                // a dac that is unmuted by hand goes back to the volume from before the silence
                engine.setVolume(volumeGain(audible))
                engine.setVolume(volumeGain(saved))
            }
        }
        scope.launch {
            deps.sessionReady.collect { ready ->
                if (ready != true) return@collect
                refreshLikes()
                if (openRestoreAttempted) return@collect
                openRestoreAttempted = true
                val key = deps.accountKey()
                playingAccountKey = key
                val saved = kotlinx.coroutines.withContext(Dispatchers.IO) { savedQueue(key, deps.settingsStore.playbackPrefs.first())?.let { it to it.restorableSongs() } }
                // an account switch during the read must not leave this queue under the new key
                if (playingAccountKey == key && queueSize() == 0 && saved != null) restoreQueue(saved.first, saved.second)
            }
        }
        // subsonic can't star playlists so locally-liked ones merge into the same set
        scope.launch { deps.settingsStore.likedPlaylists.collect(likes::setLikedPlaylists) }
        scope.launch { likes.likedIds.collect { ids -> _state.update { it.copy(likedIds = ids) } } }
        scope.launch { likes.failures.collect { _messages.tryEmit(appString(R.string.like_failed)) } }
        deps.follows?.let { f -> scope.launch { f.failures.collect { _messages.tryEmit(appString(R.string.follow_failed)) } } }
        // the playing song's heart counts likes on every account, found by recording
        scope.launch {
            _state.map { it.current }.distinctUntilChanged { a, b -> a.id == b.id && a.title == b.title && a.artist == b.artist }
                .collect { if (it.id.isNotEmpty()) likes.checkPlaying(it, _state.value.queue, _state.value.currentIndex) }
        }
        scope.launch {
            deps.settingsStore.privateSession.collect {
                privateSession = it
                history.allowed = !it
                details.privateSession = it
                details.update()
            }
        }
        scope.launch {
            deps.settingsStore.insightsPrefs.collect {
                details.prefs = it
                details.update()
            }
        }
        scope.launch { deps.settingsStore.activeEqProfile.collect { details.autoEqProfile = it } }
        scope.launch { deps.settingsStore.pinnedCorrection.collect { details.corrected = it.playing != null } }
        scope.launch {
            deps.desktopSettings.keepPitch.collect { keep ->
                _state.update { it.copy(keepPitch = keep) }
                engine.setKeepPitch(keep)
            }
        }
        scope.launch {
            deps.settingsStore.processingSettings.collect {
                details.audio = it.audio
                details.rack = it.rack
            }
        }
        scope.launch {
            deps.settingsStore.playbackPrefs.collect { p ->
                details.crossfadeMs = p.crossfadeSec * 1000L
                playbackPrefs = p
                _state.update { it.copy(longFormSkipButtons = p.longFormSkipButtons) }
                if (autoplayEnabled != p.autoplayRadio) {
                    autoplayEnabled = p.autoplayRadio
                    if (p.autoplayRadio) {
                        autoplayTries.reset()
                        maybeAutoplay(engine.state.value)
                    } else dropAutoplay()
                }
                if (_state.value.speed == 1.0f && p.defaultSpeed != 1.0f && _state.value.current.id.isEmpty()) {
                    _state.update { it.copy(speed = p.defaultSpeed) }
                }
            }
        }
        scope.launch {
            deps.followingMix(_state.map { com.aurora.music.foryou.queueMix(it.queue, it.currentIndex) }).collectLatest { followMix(it) }
        }
        // account change saves the outgoing queue then restores the incoming one
        scope.launch {
            deps.accountEpoch.drop(1).collect {
                likes.reset()
                deps.follows?.reset()
                persistQueue(engine.state.value)
                deps.queueStore.requestFlush()
                stopPlayback()
                val key = deps.accountKey()
                playingAccountKey = key
                val saved = savedQueue(key, playbackPrefs)
                if (saved != null) restoreQueue(saved)
            }
        }
    }

    private fun uptime(): Long = deps.uptimeMs()

    // a saved queue, or a long pause: the book in it may have been heard further on another device
    private fun askServer(s: EngineState) {
        val entry = s.current?.takeIf { s.entries !== retiredEntries } ?: return
        val from = if (entry.uid != caughtUpUid) {
            caughtUpUid = entry.uid
            catchUp?.moved(s.playWhenReady)
            restoredAtMs ?: return
        } else if (catchUp?.goesOn(s.playWhenReady) == true) s.positionMs else return
        restoredAtMs = null
        val part = entry.song.spokenPart ?: return
        catchUp?.ask(entry.song.id, part, from) { place ->
            // a new queue is on its way, and the place isn't meant for that one
            val entries = engine.state.value.entries.takeIf { it !== retiredEntries } ?: return@ask
            val start = SpokenPlayback.fileAt(entries.size, part.itemId, place) { entries[it].song.spokenPart }
            if (start != null && SpokenPlayback.resumeEnabled(part, playbackPrefs)) {
                reporting.abandon()
                // the old place must not be saved once more on the way into another file
                resumePart = entries[start.index].song.spokenPart
                resumePositionMs = start.positionMs
                resumeKnown = true
                engine.seekTo(start.index, start.positionMs)
            }
        }
    }

    private fun sync(s: EngineState) {
        askServer(s)
        reporting.sample(s, uptime())
        // setQueue and setShuffle are separate engine commands. A newly installed queue briefly
        // reports shuffle off while its original order is still being attached.
        if (s.entries === retiredEntries || (pendingShuffleOrder != null && !s.shuffle)) return
        retiredEntries = null
        pendingShuffleOrder = null
        if (s.entries !== syncedEntries) {
            syncedEntries = s.entries
            syncedQueue = s.entries.map { it.song }
        }
        finishNext(s)
        val cur = s.current?.song ?: EMPTY_SONG
        if (s.entries !== djEntries || s.index != djIndex) { djEntries = s.entries; djIndex = s.index; aiDj?.onQueueChanged(djQueue) }
        rules.publish(s)
        deps.companion?.let { video ->
            video.clearIfSongChanged(cur.id)
            video.sync(s.positionMs, s.effectivelyPlaying, s.speed)
        }
        if (cur.id != lastKeyInfoId) {
            val id = cur.id
            lastKeyInfoId = id
            lastKeyInfo = null
            // the sonic store can block on its first parse
            deps.sonic?.let { sonic ->
                scope.launch {
                    val info = withContext(Dispatchers.IO) { runCatching { sonic.keyInfo(cur) }.getOrNull() } ?: return@launch
                    if (lastKeyInfoId != id) return@launch
                    lastKeyInfo = info
                    _state.update { it.copy(bpm = info.bpm, camelot = info.camelot, keyName = info.name) }
                }
            }
        }
        val key = lastKeyInfo
        val video = deps.companion?.state?.value
        val sourceType = runCatching { deps.repository.sourceType(cur) }.getOrNull()
        _state.update {
            it.copy(
                hasVideo = video?.ready == true,
                videoLoading = video?.loading == true,
                videoQualityHeight = video?.qualityHeight?.takeIf { video.ready && !video.canvas },
                videoIsCanvas = video?.canvas == true && video.ready,
                supportsCanvas = deps.companion != null && runCatching { deps.repository.supportsCanvas(cur) }.getOrDefault(false) && mergeFeatures.canvasFor(sourceType),
                supportsMusicVideo = deps.companion != null && mergeFeatures.videosFor(sourceType),
                bpm = key?.bpm ?: 0,
                camelot = key?.camelot ?: "",
                keyName = key?.name ?: "",
                current = cur,
                timelineDurationSec = (s.durationMs.coerceAtLeast(0) / 1000).toInt(),
                isLive = s.live || (cur.isRadio() && !cur.id.startsWith(com.aurora.music.ai.DJ_SPEECH_PREFIX)),
                radioNowPlaying = if (cur.isRadio()) s.streamTitle?.let { com.aurora.music.data.RadioNowPlaying.parse(it, "", cur.title) } else null,
                isPlaying = s.effectivelyPlaying,
                shuffle = s.shuffle,
                repeat = RepeatMode.valueOf(s.repeat.name),
                positionSec = (s.positionMs / 1000f).coerceAtLeast(0f),
                queue = syncedQueue,
                // a finished queue starts over from its page instead of resuming at the end
                origin = origin.takeIf { s.phase != EnginePhase.ENDED },
                currentIndex = s.index.coerceAtLeast(0),
                autoplayFrom = autoplayFrom(s),
                smartShuffle = smartShuffle && s.shuffle,
                smartPicks = smartIds,
            )
        }
        // shuffle went off some other way (a new queue in order, say), so its picks go too
        if (smartShuffle && !s.shuffle) { smartShuffle = false; dropSmart() }
        val shuffledNow = s.shuffle && !syncedShuffle
        syncedShuffle = s.shuffle
        drainShuffleTaps(s)
        // shuffle mixes only your songs; autoplay's picks stay after them
        // regrouping syncs again with the new order, which is the one to fill
        if (!(shuffledNow && autoplayIds.isNotEmpty() && regroupAutoplay(s))) {
            maybeSmart(s)
            maybeAutoplay(s)
        }
        deps.nowPlaying(cur, s.effectivelyPlaying && cur.id.isNotBlank() && !privateSession, _state.value.positionSec, s.speed)
        trackScrobbles(s)
        maybePersist(s)
        trackResume(s)
    }

    // episodes and audiobooks pick up where they were left, whichever way they come back into play
    private fun trackResume(s: EngineState) {
        val points = deps.resumePoints ?: return
        val song = s.current?.song ?: return
        // it may be a new queue that starts with the same episode
        if (song.id == resumeId) resumeContext = smartContext
        if (song.spokenPart != null && s.phase != EnginePhase.READY &&
            s.phase != EnginePhase.ENDED) return
        val duration = maxOf(song.durationSec, (s.durationMs.coerceAtLeast(0) / 1000).toInt())
        if (song.id != resumeId) {
            if (resumeKnown) saveResume(points)
            resumeKnown = false
            val left = resumePart
            // a new queue already starts where it should, this is for moving on in one
            val movedOn = resumeContext == smartContext
            resumeId = song.id
            resumePart = song.spokenPart
            resumeContext = smartContext
            resumeSavedAt = uptime()
            resumeFinished = false
            resumeJumping = false
            resumeDurationSec = duration
            if (s.positionMs <= RESUME_START_MS) {
                // the place is kept from here on, or leaving again before it is reached would save the last item's for this one
                if (resumePart == null) {
                    if (com.aurora.music.data.LongForm.resumes(song.id, duration, playbackPrefs))
                        points.positionSec(song.id)?.let { resumePositionMs = it * 1000L; resumeJumping = true; engine.seekTo(resumePositionMs); return }
                } else if (movedOn) SpokenPlayback.entering(s.entries.size, s.index, left, points, playbackPrefs) { s.entries[it].song.spokenPart }?.let {
                    resumePart = s.entries[it.index].song.spokenPart
                    resumePositionMs = it.positionMs
                    resumeJumping = true
                    engine.seekTo(it.index, it.positionMs)
                    return
                }
            }
        }
        // what is heard before the jump arrives isn't a place to keep
        if (resumeJumping && s.positionMs < resumePositionMs - RESUME_START_MS && uptime() - resumeSavedAt < RESUME_SAVE_MS) return
        resumeJumping = false
        resumePositionMs = s.positionMs
        resumeFinished = s.phase == EnginePhase.ENDED
        resumeDurationSec = duration
        // it may be a place from days ago, which must not pass for the newest one
        resumeKnown = catchUp?.asking != true
        if (resumeKnown && (!s.effectivelyPlaying || uptime() - resumeSavedAt >= RESUME_SAVE_MS)) {
            resumeSavedAt = uptime()
            saveResume(points)
        }
    }

    // played to its end, so the position seen just before that isn't a place to go back to
    private fun heardOut(song: Song) {
        val part = song.spokenPart?.takeIf { it.durationMs > 0 } ?: return
        if (song.id == resumeId) { resumePositionMs = part.durationMs; resumeFinished = true }
        if (SpokenPlayback.resumeEnabled(part, playbackPrefs)) deps.resumePoints?.recordSpoken(part, part.durationMs, finished = true)
    }

    // a new queue can start with the episode that is still loaded, which then goes on at its place like any other
    private fun leaveEpisode() {
        if (resumeKnown) deps.resumePoints?.let(::saveResume)
        resumeKnown = false
        resumeId = ""
        resumePart = null
    }

    private fun saveResume(points: com.aurora.music.data.ResumePoints) {
        resumePart?.let { part ->
            if (SpokenPlayback.resumeEnabled(part, playbackPrefs))
                points.recordSpoken(part, resumePositionMs, finished = resumeFinished)
            return
        }
        if (resumeId.isNotEmpty() && com.aurora.music.data.LongForm.resumes(resumeId, resumeDurationSec, playbackPrefs))
            points.record(resumeId, (resumePositionMs / 1000).toInt(), resumeDurationSec)
    }

    // the meter reads the final output after aurora's own volume, so only an exclusive stream leaves no unmeasured gain
    // before the dac; desktop has one fixed volume step and a hardware volume change re-confirms the route instead
    private suspend fun observeLevels(levels: com.aurora.music.data.listening.ListeningLevelStore) {
        while (true) {
            val state = engine.state.value
            val output = state.output
            // the signal path only measures once a source and an output are open
            val after = if (state.current == null || state.source == null || output == null) null else engine.afterMeter.snapshot()
            levels.observe(com.aurora.music.data.listening.ListeningObservation(
                route = deps.settingsStore.processingRoutes.current, playing = state.isPlaying, postDsp = after, downstreamGain = 1.0,
                volumeIndex = 0, volumeMuted = state.volume <= 0f,
                pathSupported = output?.exclusive == true && after != null && state.pace == Pace.NONE,
                allowHistory = !privateSession, volumeMaximum = 1))
            engine.calibrate(if (output?.exclusive == true) levels.fullScaleDb() else null)
            delay(500)
        }
    }

    override val video: StateFlow<com.aurora.music.desktop.video.VideoPlayer?> =
        (deps.companion?.state ?: kotlinx.coroutines.flow.MutableStateFlow(com.aurora.music.desktop.video.CompanionVideoState()))
            .map { it.player?.takeIf { _ -> it.ready } }.stateIn(scope, SharingStarted.Eagerly, null)

    override fun requestMusicVideo(canvas: Boolean, onResult: (String) -> Unit) {
        if (canvas && !_state.value.supportsCanvas) { onResult(appString(R.string.canvas_not_found)); return }
        deps.companion?.request(_state.value.current, canvas) {
            onResult(appString(if (canvas) R.string.canvas_not_found else R.string.video_match_not_found))
        }
    }

    override fun setVideoVisible(visible: Boolean) { deps.companion?.setVisible(visible) }

    override fun setVideoQuality(height: Int?) { deps.companion?.setQuality(height) }

    override suspend fun <T> releasingFile(path: String, block: suspend () -> T): T {
        val state = engine.state.value
        val current = state.current?.song
        val target = runCatching { java.io.File(path).canonicalFile }.getOrNull()
        val holds = current != null && target != null &&
            com.aurora.music.ui.components.CoverKey.localPath(current).takeIf { it.isNotBlank() }?.let { runCatching { java.io.File(it).canonicalFile }.getOrNull() } == target
        if (!holds) return block()
        val index = state.index
        val position = state.positionMs
        val resume = state.playWhenReady
        engine.stop()
        withTimeoutOrNull(2_000) { engine.state.first { it.phase == EnginePhase.IDLE } }
        try {
            return block()
        } finally {
            engine.seekTo(index, position)
            if (resume) engine.play()
        }
    }

    private fun onEvent(event: EngineEvent) {
        when (event) {
            is EngineEvent.Transition -> {
                reporting.transition(event, engine.state.value, uptime())
                // repeated, or queued twice; another song shows by its id
                if (event.from?.song?.id == event.to?.song?.id) trackScrobbles(engine.state.value, newPlay = true)
                if (event.reason == TransitionReason.AUTO) event.from?.song?.let(::heardOut)
                if (_state.value.sleepEndOfTrack && (event.reason == TransitionReason.AUTO || event.reason == TransitionReason.REPEAT)) sleepNow()
            }
            is EngineEvent.Discontinuity -> {
                val now = engine.state.value
                catchUp?.moved(now.playWhenReady)
                reporting.discontinuity(event, now, uptime())
                deps.companion?.sync(event.toMs, now.effectivelyPlaying, now.speed, forceSeek = true)
            }
            EngineEvent.Ended -> if (_state.value.sleepEndOfTrack) sleepNow() else maybeAutoplay(engine.state.value)
            is EngineEvent.Failed -> _messages.tryEmit(event.failure.message)
            is EngineEvent.ConnectionLost -> event.entry.song.let { song ->
                _messages.tryEmit(appString(R.string.connect_error_lost, song.playbackSource?.providerLabel ?: song.album.ifBlank { song.title }))
            }
            is EngineEvent.OutputFallback -> _messages.tryEmit(event.reason)
            // the volume may have been moved again since then
            is EngineEvent.HardwareVolumeChanged -> showVolume(volumePosition(engine.volume))
        }
    }

    private fun sleepNow() {
        engine.pause()
        _state.update { it.copy(sleepEndOfTrack = false) }
    }

    private fun trackScrobbles(s: EngineState, newPlay: Boolean = false) {
        // a song that ended counts again when it's started over
        val song = s.current?.song.takeIf { s.phase != EnginePhase.ENDED }
        scrobbles.track(song, s.isPlaying, !privateSession, uptime(), System.currentTimeMillis(), newPlay)
    }

    // where the songs autoplay queued start in what's still to come, or -1
    private fun autoplayFrom(s: EngineState): Int {
        if (autoplayIds.isEmpty()) return -1
        return (s.index + 1 until s.entries.size).firstOrNull { s.entries[it].song.id in autoplayIds } ?: -1
    }

    private suspend fun autoplayPicks(
        seeds: List<Song>, queue: List<Song>, limit: Int = Autoplay.BATCH, transitionsFrom: List<Song> = emptyList(),
        libraryFallback: suspend (List<Song>, (Song) -> Boolean) -> List<Song> = { _, _ -> emptyList() },
        libraryOnly: Boolean = false,
    ): List<Song> {
        val useHistory = !deps.settingsStore.privateSession.first()
        val useInsights = useHistory && deps.settingsStore.insightsPrefs.first().enabled
        // A removed Smart Shuffle pick stays out of later fills of this queue.
        val previousPicks = smartIds
        return Autoplay.next(
            seeds, queue, limit = limit,
            radio = { if (libraryOnly) emptyList() else deps.repository.radio(it.id) },
            fallback = { seed -> if (libraryOnly) emptyList() else withContext(Dispatchers.IO) { deps.sonic?.buildRadio(seed).orEmpty().drop(1) } },
            libraryFallback = libraryFallback,
            hides = { song -> song.id in previousPicks || deps.repository.isHidden(song) },
            history = if (useHistory) deps.playHistory.history.value else emptyList(),
            likedIds = if (useHistory) likes.likedIds.value else emptySet(),
            localSkips = if (useInsights) deps.recentLocalSkips() else emptyList(),
            sonic = deps.sonicVector,
            transitionsFrom = transitionsFrom,
        )
    }

    private fun autoplayFollows(s: EngineState): Boolean {
        val current = s.current ?: return false
        return autoplayEnabled == true && s.repeat == EngineRepeat.OFF && s.index == s.entries.lastIndex && !s.live &&
            !loadingRadio && !_state.value.isMix && aiDj?.state?.value?.active != true && Autoplay.follows(current.song)
    }

    // the song that next was pressed on has one after it by now, unless the listener chose otherwise
    private fun finishNext(s: EngineState) {
        val from = nextFrom.value
        if (from < 0) return
        val stays = s.current?.uid != from || s.repeat != EngineRepeat.OFF
        if (!stays && s.index >= s.entries.lastIndex) return
        nextFrom.value = -1
        if (!stays) engine.seekTo(s.index + 1, 0)
    }

    // once the last song in the queue starts, more like what has been playing follows it, so the music never stops
    private fun maybeAutoplay(s: EngineState) {
        if (!autoplayFollows(s)) return
        val current = s.current ?: return
        val atEnd = s.phase == EnginePhase.ENDED
        if (!autoplayTries.due(current.uid, atEnd, uptime()) || autoplayJob?.isActive == true && autoplayFor == current.uid || queueFillJob?.isActive == true) return
        autoplayTries.begin(current.uid, atEnd)
        val generation = queueGeneration
        val played = s.entries.take(s.index + 1).map { it.song }
        val seeds = Autoplay.seeds(played, generatedIds = autoplayIds + smartIds).ifEmpty { return }
        autoplayJob?.cancel()
        autoplayFor = current.uid
        autoplayJob = scope.launch {
            val more = Autoplay.followers(nextFrom.map { it == current.uid },
                similar = { autoplayPicks(seeds, played, libraryFallback = deps.repository::autoplayAlternatives) },
                others = { autoplayPicks(seeds, played, libraryFallback = deps.repository::autoplayAlternatives, libraryOnly = true) })
            val now = engine.state.value
            // a new queue or an edit meanwhile means these were picked for a queue that is gone
            if (more.isEmpty() || generation != queueGeneration || now.entries.lastOrNull()?.uid != current.uid) {
                nextFrom.value = -1
                autoplayTries.foundNothing(uptime())
                autoplayJob = null
                // the song may have ended in the meantime
                return@launch maybeAutoplay(now)
            }
            autoplayIds = autoplayIds + more.map { it.id }
            queueGeneration++
            // The engine also advances an ended queue on append, preserving whether playback was paused.
            engine.append(more)
        }
    }

    // shuffle with autoplay: picks like the queue's songs go in after every few of yours, ahead of time
    private fun maybeSmart(s: EngineState) {
        if (!smartShuffle || !s.shuffle || smartJob?.isActive == true) return
        val current = s.current ?: return
        if (current.uid == smartCheckedUid && s.entries === smartCheckedEntries) return
        // a queue still paging in gets its picks once it's whole, so they spread over all of it
        if (queueFillJob?.isActive == true || _state.value.isMix || aiDj?.state?.value?.active == true) return
        smartCheckedEntries = s.entries
        smartCheckedUid = current.uid
        if (current.song.id in autoplayIds) return
        val start = s.index + 1
        var end = start
        while (end < s.entries.size) {
            val id = s.entries[end].song.id
            if (id in smartIds) return
            if (id in autoplayIds) break
            end++
        }
        val count = Autoplay.smartCount(end - start).takeIf { it > 0 } ?: return
        val upcoming = s.entries.subList(start, end).map { it.song }
        val context = smartContext
        val generation = queueGeneration
        val source = if (current.song.id in smartIds) upcoming else listOf(current.song) + upcoming
        val seeds = Autoplay.seeds(source.asReversed(), Autoplay.SMART_SEEDS).ifEmpty { return }
        smartJob = scope.launch {
            val picks = autoplayPicks(seeds, s.entries.map { it.song }, count, transitionsFrom = Autoplay.smartPredecessors(upcoming))
            val now = engine.state.value
            if (context != smartContext || !smartShuffle || !now.shuffle) return@launch
            if (now.entries !== s.entries || now.current?.uid != current.uid || generation != queueGeneration) {
                smartJob = null
                maybeSmart(now)
                return@launch
            }
            if (picks.isEmpty()) return@launch
            smartIds = smartIds + picks.map { it.id }
            queueGeneration++
            // in order, so each insert lands where the finished queue has it
            picks.forEachIndexed { i, pick -> engine.insert(start + (i + 1) * Autoplay.SMART_STRIDE + i, listOf(pick)) }
        }
    }

    // puts autoplay's picks back after your own songs once shuffle has mixed them in, in the order they came;
    // true when it moved any, so the next sync sees the regrouped queue
    private fun regroupAutoplay(s: EngineState): Boolean {
        val start = s.index + 1
        val ids = s.entries.map { it.song.id }.toMutableList()
        // autoplay's set keeps the order its picks came in
        val rank = autoplayIds.withIndex().associate { (i, id) -> id to i }
        val ahead = ids.subList(start.coerceAtMost(ids.size), ids.size)
        val grouped = ahead.filter { it !in rank } + ahead.filter { it in rank }.sortedBy { rank.getValue(it) }
        if (grouped == ahead) return false
        queueGeneration++
        // each pick goes to the end in turn, in the order it came
        for (id in grouped.filter { it in rank }) {
            val at = (start until ids.size).first { ids[it] == id }
            engine.move(at, ids.lastIndex)
            ids.add(ids.removeAt(at))
        }
        return true
    }

    // takes the picks shuffle mixed in back out of what's still to come
    private fun dropSmart() {
        smartJob?.cancel()
        smartCheckedEntries = null
        val ids = smartIds
        smartIds = emptySet()
        if (ids.isEmpty()) return
        val s = engine.state.value
        val drop = (s.index + 1 until s.entries.size).filter { s.entries[it].song.id in ids }
        if (drop.isEmpty()) return
        queueGeneration++
        drop.asReversed().forEach { engine.remove(it) }
    }

    // takes autoplay's upcoming songs back out, last first so the indices ahead stay put
    private fun dropAutoplay() {
        autoplayJob?.cancel()
        nextFrom.value = -1
        val s = engine.state.value
        val ids = autoplayIds
        autoplayIds = emptySet()
        if (ids.isEmpty()) return
        val drop = (s.index + 1 until s.entries.size).filter { s.entries[it].song.id in ids }
        if (drop.isEmpty()) return
        queueGeneration++
        drop.asReversed().forEach { engine.remove(it) }
    }

    // a mix that moved on takes over behind the playing song; what the listener queued themself stays in front
    private suspend fun followMix(next: com.aurora.music.foryou.GeneratedMix) {
        val fresh = deps.repository.collectionTracks(com.aurora.music.foryou.MIX_KIND, next.id)
        // a queue just handed to the engine is edited once the engine has it
        val s = engine.state.first { it.entries !== retiredEntries }
        if (s.index < 0 || queueFillJob?.isActive == true || _state.value.isMix || aiDj?.state?.value?.active == true) return
        val tag = com.aurora.music.foryou.mixCollection(next.id)
        val behind = com.aurora.music.foryou.mixFollowUp(s.entries.map { it.song }, s.index, autoplayIds + smartIds,
            (if (s.shuffle) fresh.shuffled() else fresh).map { it.copy(playbackCollection = tag) })
        if (behind.isEmpty()) return
        autoplayJob?.cancel()
        autoplayIds = emptySet()
        newSmartContext()
        queueGeneration++
        origin = QueueOrigin.followed(origin, com.aurora.music.foryou.queueMix(s.entries.map { it.song }, s.index).orEmpty(), next.id)
        if (s.index < s.entries.lastIndex) engine.remove(s.index + 1, s.entries.size)
        engine.append(behind)
    }

    private fun maybePersist(s: EngineState) {
        val last = persisted
        val now = uptime()
        val changed = last == null || s.entries !== last.entries || s.index != last.index || s.shuffle != last.shuffle ||
            s.repeat != last.repeat || s.playWhenReady != last.playWhenReady
        // a paused seek gets no later tick to retry it, so only playback is throttled
        if (!changed && (s.positionMs == last?.positionMs || (s.playWhenReady && now - lastPersistMs < 15_000))) return
        persisted = s
        lastPersistMs = now
        persistQueue(s)
    }

    private fun persistQueue(s: EngineState) {
        val key = playingAccountKey.ifBlank { deps.accountKey() }
        // skip saving the empty startup engine so restore is not wiped
        if (key.isBlank() || s.entries.isEmpty()) return
        if (s.entries !== savedEntries) {
            savedEntries = s.entries
            savedTracks = s.entries.map { it.song.toSavedTrack() }
        }
        deps.queueStore.save(key, SavedQueue(
            tracks = savedTracks,
            currentIndex = s.index.coerceAtLeast(0),
            positionSec = (s.positionMs / 1000).toInt().coerceAtLeast(0),
            shuffle = s.shuffle,
            repeat = when (s.repeat) { EngineRepeat.ALL -> 1; EngineRepeat.ONE -> 2; EngineRepeat.OFF -> 0 },
            shuffleOrder = s.shuffleRestoreIds?.takeIf { s.shuffle },
            autoplay = autoplayIds.takeIf { it.isNotEmpty() }?.let { ids -> s.entries.map { it.song.id }.filter(ids::contains) },
            smartShuffle = (smartShuffle && s.shuffle).takeIf { it },
            smartPicks = smartIds.takeIf { it.isNotEmpty() }?.let { ids -> s.entries.map { it.song.id }.filter(ids::contains) },
            origin = origin,
        ))
    }

    private fun savedQueue(key: String, prefs: com.aurora.music.data.PlaybackPrefs): SavedQueue? {
        val saved = savedQueue(key) ?: return null
        return deps.resumePoints?.let { saved.caughtUp(deps.queueStore.savedAtMs(key), it, prefs) } ?: saved
    }

    // older builds kept the shuffle order in a "<key>#shuffle-order" side entry
    private fun savedQueue(key: String): SavedQueue? {
        if (key.isBlank()) return null
        val store = deps.queueStore
        val legacyKey = "$key#shuffle-order"
        val legacy = store.get(legacyKey) ?: return store.get(key)
        val saved = store.get(key)?.let { sq ->
            if (!sq.shuffle || sq.shuffleOrder != null) sq
            else sq.copy(shuffleOrder = legacy.tracks.orEmpty().mapNotNull { it.id?.ifEmpty { null } }).also { store.save(key, it) }
        }
        store.clear(legacyKey)
        return saved
    }

    private fun SavedQueue.restorableSongs(): List<Song> =
        tracks.orEmpty().map { it.toSong() }.filter { it.id.isNotEmpty() && it.streamUrl.isNotEmpty() }

    private fun restoreQueue(sq: SavedQueue, songs: List<Song> = sq.restorableSongs(),
        positionMs: Long = sq.positionSec * 1000L, play: Boolean = false, fromUndo: Boolean = false) {
        if (songs.isEmpty()) return
        val idx = sq.currentIndex.coerceIn(0, songs.lastIndex)
        val repeat = when (sq.repeat) { 1 -> RepeatMode.ALL; 2 -> RepeatMode.ONE; else -> RepeatMode.OFF }
        replaceQueue(songs, idx, positionMs, play, origin = sq.origin, restored = !fromUndo)
        autoplayIds = sq.autoplay.orEmpty().toSet()
        smartShuffle = sq.shuffle && sq.smartShuffle == true
        smartIds = sq.smartPicks.orEmpty().toSet()
        engine.setRepeat(EngineRepeat.valueOf(repeat.name))
        setDeliveredShuffle(if (sq.shuffle) sq.shuffleOrder ?: songs.map { it.id } else null)
        _state.update {
            it.copy(queue = songs, current = songs[idx], positionSec = positionMs / 1000f, isPlaying = play,
                currentIndex = idx, shuffle = sq.shuffle, repeat = repeat, origin = sq.origin)
        }
    }

    private fun rememberReplacedQueue() {
        val engineState = engine.state.value
        val pending = engineState.entries === retiredEntries
        val ui = _state.value
        val songs = when {
            pending -> ui.queue
            engineState.entries === syncedEntries -> syncedQueue
            else -> engineState.entries.map { it.song }
        }
        if (songs.isEmpty() || djActive || playingAccountKey != deps.accountKey()) {
            undo.clear()
            return
        }
        val repeat = if (pending) ui.repeat else RepeatMode.valueOf(engineState.repeat.name)
        val settings = SavedQueue(
            currentIndex = if (pending) ui.currentIndex else engineState.index,
            shuffle = if (pending) ui.shuffle else engineState.shuffle,
            shuffleOrder = if (pending) pendingShuffleOrder else engineState.shuffleRestoreIds,
            repeat = when (repeat) { RepeatMode.ALL -> 1; RepeatMode.ONE -> 2; RepeatMode.OFF -> 0 },
            origin = origin, autoplay = autoplayIds.toList(), smartShuffle = smartShuffle, smartPicks = smartIds.toList(),
        )
        undo.offer(ReplacedQueue(songs, settings, if (pending) (ui.positionSec * 1000).toLong() else engineState.positionMs,
            if (pending) ui.isPlaying else engineState.playWhenReady), deps.accountEpoch.value)
    }

    override fun undoQueueReplacement(token: Long) {
        val queue = undo.take(token, deps.accountEpoch.value) ?: return
        if (playingAccountKey != deps.accountKey() || djActive) return
        restoreQueue(queue.settings, queue.songs, queue.positionMs, queue.playWhenReady, fromUndo = true)
    }

    private fun replaceQueue(songs: List<Song>, index: Int, positionMs: Long = 0, play: Boolean = true, origin: String? = null, restored: Boolean = false) {
        cancelQueueFill()
        leaveEpisode()
        restoredAtMs = positionMs.takeIf { restored }
        this.origin = origin
        autoplayJob?.cancel()
        autoplayIds = emptySet()
        newSmartContext()
        queueGeneration++
        retiredEntries = engine.state.value.entries
        engine.setQueue(songs, index, positionMs, play)
        _state.value.let { engine.setSpeed(it.speed, it.pitch) }
    }

    // a new queue keeps shuffle with autoplay on and gets picks of its own
    private fun newSmartContext() {
        shuffleTaps.clear()
        smartJob?.cancel()
        smartContext++
        smartIds = emptySet()
        smartCheckedEntries = null
    }

    private fun queueSize(): Int = if (retiredEntries != null) _state.value.queue.size else engine.state.value.entries.size

    private fun currentIndex(): Int = if (retiredEntries != null) _state.value.currentIndex else engine.state.value.index

    override fun stopPlayback() {
        Diagnostics.action { "stop" }
        undo.clear()
        pendingShuffleOrder = null
        cancelQueueFill()
        autoplayJob?.cancel()
        autoplayIds = emptySet()
        newSmartContext()
        queueGeneration++
        retiredEntries = engine.state.value.entries
        engine.stop()
        engine.clear()
        origin = null
        _state.update {
            it.copy(current = EMPTY_SONG, queue = emptyList(), isPlaying = false, positionSec = 0f, currentIndex = 0, expanded = false, origin = null)
        }
    }

    override fun setSleepTimer(minutes: Int) {
        Diagnostics.action { "sleep timer $minutes minutes" }
        sleepJob?.cancel()
        sleepFade(0)
        _state.update { it.copy(sleepTimerMinutes = minutes, sleepEndOfTrack = false) }
        if (minutes <= 0) return
        sleepJob = scope.launch {
            delay((minutes * 60_000L - SLEEP_FADE_MS).coerceAtLeast(0L))
            sleepFade(SLEEP_FADE_MS)
            _state.update { it.copy(sleepTimerMinutes = 0) }
        }
    }

    override fun setSleepEndOfTrack() {
        Diagnostics.action { "sleep at the end of the song" }
        sleepJob?.cancel()
        sleepFade(0)
        _state.update { it.copy(sleepTimerMinutes = 0, sleepEndOfTrack = true) }
    }

    private fun sleepFade(ms: Int) {
        engine.sleepFade(ms)
        deps.mixSleepFade(ms)
    }

    override fun setPreferredDevice(deviceId: String?) {
        Diagnostics.action { if (deviceId == null) "let the system choose the output" else "choose another output" }
        _preferredOutput.value = deviceId
        scope.launch { deps.desktopSettings.setOutputDevice(deviceId) }
    }

    @Synchronized
    override fun shareOutput(share: Boolean) {
        val before = sharing
        sharing = (if (share) before + 1 else before - 1).coerceAtLeast(0)
        if (_exclusiveOutput.value && (before == 0) != (sharing == 0)) applyOutput()
    }

    @Synchronized
    private fun applyOutput() {
        val exclusive = _exclusiveOutput.value
        engine.setOutput(_preferredOutput.value, exclusive && sharing == 0, briefly = exclusive && sharing > 0)
    }

    override fun setExclusiveOutput(enabled: Boolean) {
        if (enabled && !engine.exclusiveAvailable) return
        Diagnostics.action { "exclusive output ${if (enabled) "on" else "off"}" }
        _exclusiveOutput.value = enabled
        scope.launch { deps.desktopSettings.setExclusiveMode(enabled) }
    }

    override fun setVolume(value: Float) = setVolume(value, unmute = false)

    private fun setVolume(value: Float, unmute: Boolean) {
        val level = value.coerceIn(0f, 1f)
        showVolume(level)
        engine.setVolume(volumeGain(level), unmute)
    }

    // the dac's own knob already moved the sound, so this only follows it
    private fun showVolume(level: Float) {
        if (level > DesktopSettings.MIN_AUDIBLE_VOLUME) unmuteVolume = level
        val unmute = unmuteVolume
        _volume.value = level
        volumeSave?.cancel()
        volumeSave = scope.launch {
            delay(300)
            deps.desktopSettings.setVolume(level, unmute)
        }
    }

    override fun toggleMute() = if (_volume.value > 0f) setVolume(0f) else setVolume(unmuteVolume, unmute = true)

    override fun playAll(songs: List<Song>, startIndex: Int, collection: PlaybackCollectionIdentity?) {
        Diagnostics.action { "play ${songs.size} songs from number ${startIndex + 1}" }
        playAll(songs, startIndex, collection, null)
    }

    internal fun playFromConnect(songs: List<Song>, startIndex: Int, positionMs: Long = 0, play: Boolean = true) =
        playAll(songs, startIndex, null, null, offerUndo = false, positionMs = positionMs, play = play)

    internal fun goOnAt(index: Int, positionMs: Long, play: Boolean) {
        engine.seekTo(index, positionMs)
        if (play) engine.play()
    }

    private fun playAll(songs: List<Song>, startIndex: Int, collection: PlaybackCollectionIdentity?, origin: String?, offerUndo: Boolean = true,
        resumeWholeItem: Boolean = false, positionMs: Long = 0, play: Boolean = true) {
        val picked = songs.getOrNull(startIndex)
        // a lone song is an explicit pick and plays even when hidden
        val kept = if (songs.size > 1) deps.repository.visible(songs) else songs
        if (kept.size != songs.size) {
            val at = kept.indexOfFirst { it === picked }
            return playAll(kept, at.coerceAtLeast(0), collection, origin, offerUndo, resumeWholeItem, if (at < 0) 0 else positionMs, play)
        }
        if (songs.isEmpty()) return
        starts.next()
        aiDj?.replacedBy(songs)
        if (offerUndo) rememberReplacedQueue() else undo.clear()
        smartShuffle = false
        pendingShuffleOrder = null
        playingAccountKey = deps.accountKey()
        val contextual = songs.map { it.copy(playbackCollection = collection) }
        val first = startIndex.coerceIn(0, songs.lastIndex)
        leaveEpisode()
        val start = if (positionMs > 0 && !contextual[first].isRadio()) SpokenPlayback.QueueStart(first, positionMs)
            else SpokenPlayback.queueStart(contextual, first, resumeWholeItem, deps.resumePoints, playbackPrefs)
        val idx = start.index
        replaceQueue(contextual, idx, start.positionMs, play, origin)
        // fresh context plays in order make sure shuffle is off
        setDeliveredShuffle(null)
        _state.update { it.copy(queue = contextual, currentIndex = idx, current = contextual[idx], positionSec = start.positionMs / 1000f, timelineDurationSec = 0, isLive = false,
            isPlaying = play, shuffle = false, smartShuffle = false, smartPicks = emptySet(), origin = origin) }
    }

    override fun play(song: Song) = playAll(listOf(song), 0)

    override val aiDj = deps.aiDj?.let { com.aurora.music.ai.DjMode(it, scope, deps.aiDjVoice, deps.aiDjEars) }
    private var djEntries: Any? = null
    private var djIndex = -1
    internal val djQueue: com.aurora.music.ai.DjMode.Queue = object : com.aurora.music.ai.DjMode.Queue {
        override val current: Song? get() = engine.state.value.current?.song
        override val upcoming: List<Song> get() = engine.state.value.let { s -> s.entries.drop(s.index + 1).map { it.song } }
        override val playing: Boolean get() = engine.state.value.playWhenReady
        override fun pause() = engine.pause()
        override fun play() = engine.play()
        // when the last set ran out before this one was ready, the engine goes on with it by itself
        override fun append(songs: List<Song>) {
            queueGeneration++
            engine.append(songs)
        }
        override fun playInstead(songs: List<Song>) {
            val count = queueSize()
            val current = currentIndex()
            val ended = engine.state.value.phase == EnginePhase.ENDED
            queueGeneration++
            if (count - 1 > current) engine.remove(current + 1, count)
            engine.append(songs)
            if (!ended) engine.seekTo(current + 1, 0)
        }
        override fun dropLines() {
            val s = engine.state.value
            for (i in s.entries.lastIndex downTo s.index + 1) if (s.entries[i].song.id.startsWith(com.aurora.music.ai.DJ_SPEECH_PREFIX)) engine.remove(i, i + 1)
        }
    }

    // the dj's queue only moves forward, looping it would replay its lines
    private val djActive get() = aiDj?.state?.value?.active == true

    init {
        aiDj?.let { dj ->
            scope.launch {
                var repeatBefore: RepeatMode? = null
                dj.state.map { it.active }.distinctUntilChanged().collect { active ->
                    if (active) {
                        repeatBefore = _state.value.repeat
                        setRepeat(RepeatMode.OFF)
                    } else {
                        repeatBefore?.let(::setRepeat)
                        repeatBefore = null
                    }
                }
            }
        }
    }

    override fun startAiDj(onResult: (String) -> Unit) {
        Diagnostics.action { "start the ai dj" }
        val dj = aiDj ?: return
        val mine = starts.next()
        dj.start(djQueue, { if (starts.isLast(mine)) playAll(it, 0, null) else dj.stop() }) { ok ->
            if (!ok || dj.state.value.active) onResult(appString(if (ok) R.string.ai_dj_started else R.string.ai_dj_nothing))
        }
    }

    override fun switchAiDj() { aiDj?.switchUp(djQueue) }

    override fun steerAiDj(text: String) { aiDj?.steer(text, djQueue) }

    override fun stopAiDj() { aiDj?.stop() }

    override fun aiDjListen(): Boolean = aiDj?.startListening(djQueue) == true

    override fun aiDjHear() { aiDj?.stopListening(djQueue) }

    override fun playCollection(kind: String, id: String, loaded: List<Song>, startIndex: Int?, total: Int, mode: CollectionShuffle) {
        Diagnostics.action { "play a $kind of $total songs${startIndex?.let { ", number ${it + 1}" }.orEmpty()}, shuffle ${mode.name.lowercase()}" }
        val collection = deps.repository.playbackCollectionIdentity(kind, id)
        val origin = QueueOrigin.of(kind, id)
        val picked = startIndex?.let(loaded::getOrNull)
        val songs = deps.repository.playable(kind, id, loaded, picked)
        if (songs.isEmpty()) return
        if (mode == CollectionShuffle.OFF) playAll(songs, songs.indexOfFirst { it === picked }.coerceAtLeast(0), collection, origin, resumeWholeItem = startIndex == null)
        else shufflePlay(songs, collection, origin, picked, mode == CollectionShuffle.SMART)
        fillQueue(kind, id, loaded, total, collection)
    }

    override fun shuffleCollection(kind: String, id: String, loaded: List<Song>, total: Int) =
        playCollection(kind, id, loaded, null, total, CollectionShuffle.from(true, smartShuffle))

    private fun cancelQueueFill() {
        queueFillJob?.cancel()
        queueFillJob = null
        libraryOrder = null
    }

    // goes on through edits and shuffling, the engine knows where the songs belong
    private fun fillQueue(kind: String, id: String, loaded: List<Song>, total: Int, collection: PlaybackCollectionIdentity?) {
        cancelQueueFill()
        if (loaded.isEmpty() || loaded.size >= total || total <= 0 || deps.repository.isOffline) return
        queueFillJob = scope.launch {
            val have = loaded.mapTo(HashSet()) { it.id }
            val pending = ArrayList<Song>()
            fun flush() {
                if (pending.isEmpty()) return
                engine.fill(pending.map { it.copy(playbackCollection = collection) })
                pending.clear()
            }
            var offset = loaded.size
            while (offset < total) {
                val page = patientPage { deps.repository.detailPage(kind, id, offset) }
                ensureActive()
                if (page.isEmpty()) break
                pending += deps.repository.playable(kind, id, page.filter { it.id.isNotEmpty() && have.add(it.id) })
                offset += page.size
                // each fill re-maps the whole queue, so batch unless it is about to run out
                val s = engine.state.value
                if (pending.size >= FILL_BATCH || s.entries.size - s.index <= FILL_AHEAD) flush()
                delay(180)
            }
            flush()
        }
        // the last song may have ended while a page was still being asked for
        queueFillJob?.invokeOnCompletion { error -> if (error == null) scope.launch { maybeAutoplay(engine.state.value) } }
    }

    // the server's radio when it knows the song better, otherwise tracks that sound alike from sonic analysis
    override fun startSonicRadio(seed: Song, onResult: (String) -> Unit) {
        Diagnostics.action { "start a radio" }
        if (seed.id.isEmpty() || loadingRadio) return
        val mine = starts.next()
        radioStart = mine
        scope.launch {
            suspend fun serverRadio(): List<Song> = try { deps.repository.radio(seed.id).filter { it.id != seed.id } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { emptyList() }
            // looking for songs takes a while, and what was started meanwhile stays
            fun begin(songs: List<Song>, message: String) {
                if (!starts.isLast(mine)) return
                playAll(songs, 0)
                onResult(message)
            }
            try {
                val preferServer = deps.repository.prefersServerRadio(seed.id)
                if (preferServer) {
                    val more = serverRadio()
                    if (more.isNotEmpty()) return@launch begin(listOf(seed) + more, appString(R.string.text_radio_started_31fe2c))
                }
                val sonic = try { deps.sonic?.buildRadio(seed).orEmpty() }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { emptyList() }
                if (sonic.size >= 2) begin(sonic, appString(R.string.text_sonic_radio_similar_tracks_653156, sonic.size - 1))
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

    override fun startAutoDj(seed: Song, onResult: (String) -> Unit) {
        Diagnostics.action { "start the auto dj" }
        if (seed.id.isEmpty() || loadingRadio) return
        val mine = starts.next()
        radioStart = mine
        scope.launch {
            val set = runCatching { deps.sonic?.buildAutoDj(seed).orEmpty() }.getOrDefault(emptyList())
            if (!starts.isLast(mine)) return@launch
            radioStart = null
            if (set.size >= 2) {
                playAll(set, 0)
                onResult(appString(R.string.text_auto_dj_tracks_key_tempo_matched_83c6cc, set.size))
            } else startSonicRadio(seed, onResult)
        }
    }

    override fun shufflePlay(songs: List<Song>, collection: PlaybackCollectionIdentity?) = shufflePlay(songs, collection, null)

    private fun shufflePlay(songs: List<Song>, collection: PlaybackCollectionIdentity?, origin: String?, picked: Song? = null, smart: Boolean = smartShuffle) {
        val kept = deps.repository.visible(songs)
        if (kept.size != songs.size) return shufflePlay(kept, collection, origin, picked, smart)
        if (songs.isEmpty()) return
        starts.next()
        aiDj?.replacedBy(songs)
        rememberReplacedQueue()
        smartShuffle = smart
        playingAccountKey = deps.accountKey()
        val contextual = songs.map { it.copy(playbackCollection = collection) }
        val shuffled = contextual.shuffledStartingAt(picked?.let { track -> songs.indexOfFirst { it === track } })
        replaceQueue(shuffled, 0, origin = origin)
        // pass the original order so disabling shuffle restores it
        setDeliveredShuffle(songs.map { it.id })
        _state.update { it.copy(queue = shuffled, currentIndex = 0, current = shuffled[0], positionSec = 0f, timelineDurationSec = 0, isLive = false,
            isPlaying = true, shuffle = true, smartShuffle = smart, smartPicks = emptySet(), origin = origin) }
    }

    override fun playSongs(library: SongQueue, picked: Song?, shuffle: Boolean) {
        Diagnostics.action { "play the library${if (shuffle) " shuffled" else ""}" }
        val rest = library.rest
        // only a few up front, so the shuffle still mixes the whole library
        val first = if (shuffle && rest != null) deps.repository.visible(library.songs).shuffled().take(SHUFFLE_START) else library.songs
        val before = queueGeneration
        super.playSongs(SongQueue(first), picked, shuffle)
        // when nothing could start, the queue that goes on playing gets none of the others
        if (rest == null || queueGeneration == before || picked != null && first.none { it.id == picked.id }) return
        // any other queue cancels this, an edit of this one doesn't
        queueFillJob = scope.launch {
            val following = deps.repository.following(first, rest().ifEmpty { library.songs })
            ensureActive()
            if (queueSize() == 0) return@launch
            val more = deps.repository.visible(following.more)
            val mixed = _state.value.shuffle
            // in a queue that was shuffled since it started these go between the ones still to come
            if (mixed && shuffle) engine.append(more.shuffled()) else engine.fill(more)
            libraryOrder = following.order
            // turning shuffle off puts the whole library in order, not just the first few
            if (shuffle) { if (mixed) setDeliveredShuffle(following.order) else engine.setShuffle(ShuffleTarget.OFF, following.order) }
        }
    }

    private fun setDeliveredShuffle(order: List<String>?) {
        pendingShuffleOrder = order
        shuffleTaps.awaitMode(order != null)
        engine.setShuffle(if (order == null) ShuffleTarget.OFF else ShuffleTarget.ON, order)
    }

    override fun addToQueue(song: Song): Unit = addToQueue(listOf(song))

    override fun addToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        Diagnostics.action { "add ${songs.size} songs to the queue" }
        if (queueSize() == 0) { playAll(songs, 0); return }
        queueGeneration++
        // what you add yourself plays before autoplay's picks
        val autoplay = if (retiredEntries == null) autoplayFrom(engine.state.value) else -1
        if (autoplay >= 0) engine.insert(autoplay, songs) else engine.append(songs)
    }

    override fun playNext(song: Song): Unit = playNext(listOf(song))

    override fun playNext(songs: List<Song>) {
        if (songs.isEmpty()) return
        Diagnostics.action { "play ${songs.size} songs next" }
        val count = queueSize()
        if (count == 0) { playAll(songs, 0); return }
        queueGeneration++
        engine.insert((currentIndex() + 1).coerceIn(0, count), songs)
    }

    // the song playing now starts over with its stream looked up again, as after its youtube match changed
    override fun reloadIfPlaying(songId: String) {
        val id = com.aurora.music.data.stripMergeNamespace(songId)
        val index = currentIndex()
        val current = engine.state.value.current?.song ?: return
        if (com.aurora.music.data.stripMergeNamespace(current.id) == id && index in 0 until queueSize()) engine.reload(index)
    }

    // the song a swapped-in copy stands for, so its sources are found from the original's tags
    private val anchors = java.util.concurrent.ConcurrentHashMap<String, Song>()
    override fun anchor(song: Song): Song = anchors[song.id] ?: song

    override fun swapCurrent(song: Song, replacing: String?) {
        val index = currentIndex()
        val current = engine.state.value.current?.song?.takeIf { replacing == null || it.id == replacing } ?: return
        if (index !in 0 until queueSize()) return
        val target = if (song.id == current.id) current else song
        if (target.id != current.id) anchors[target.id] = anchors[current.id] ?: current
        deps.pin(target.id)
        engine.swap(index, target, (state.value.positionSec * 1000).toLong())
    }

    override fun jumpTo(index: Int) {
        Diagnostics.action { "jump to number ${index + 1} of the queue" }
        if (index in 0 until queueSize()) {
            starts.next()
            nextFrom.value = -1
            engine.seekTo(index, 0)
            engine.play()
        }
    }

    override fun seekChapter(target: SpokenSeek) {
        val state = engine.state.value
        val item = state.current?.song?.spokenPart?.itemId ?: return
        val index = state.entries.indexOfFirst { it.song.id == target.songId && it.song.spokenPart?.itemId == item }
        if (index >= 0) engine.seekTo(index, target.positionMs)
    }

    override fun removeFromQueue(index: Int) {
        Diagnostics.action { "remove number ${index + 1} from the queue" }
        if (index in 0 until queueSize()) {
            queueGeneration++
            engine.remove(index)
        }
    }

    override fun dropFromQueue(hides: (Song) -> Boolean): () -> Unit {
        val dropped = DroppedSongs(_state.value.queue, hides)
        val before = engine.state.value
        val account = playingAccountKey
        val loading = libraryOrder == null
        dropped.indices.asReversed().forEach(::removeFromQueue)
        var undone = false
        return {
            if (!undone && account == playingAccountKey && retiredEntries == null) {
                undone = true
                putBack(dropped, before, libraryOrder.takeIf { loading } ?: before.shuffleRestoreIds)
            }
        }
    }

    private fun putBack(dropped: DroppedSongs, before: EngineState, order: List<String>?) {
        val state = engine.state.value
        val then = before.entries.mapTo(HashSet()) { it.uid }
        // another queue plays by now, even if it has the same songs
        if (state.entries.isNotEmpty() && state.entries.none { it.uid in then }) return
        val now = state.entries.map { it.song.id }
        val missing = dropped.missingFrom(now).ifEmpty { return }
        // with nothing left playing, the queue goes on from where it was
        if (now.isEmpty()) replaceQueue(dropped.queue, before.index, before.positionMs, before.playWhenReady, origin)
        else {
            queueGeneration++
            missing.forEach { (index, songs) -> engine.insert(index, songs) }
        }
        // they are new to the queue, so it learns again where shuffle has to put them back
        if (before.shuffle) engine.setShuffle(ShuffleTarget.ON, order?.let { dropped.placed(state.shuffleRestoreIds.orEmpty(), it) })
    }

    // drops only what's queued after the current track history stays
    override fun clearQueue() {
        Diagnostics.action { "clear the queue" }
        cancelQueueFill()
        origin = null
        _state.update { it.copy(origin = null) }
        if (queueSize() == 0) return
        queueGeneration++
        // the engine may have taken in songs that its state doesn't show yet
        engine.remove(currentIndex() + 1, Int.MAX_VALUE)
    }

    override fun moveQueueItem(from: Int, to: Int) {
        Diagnostics.action { "move number ${from + 1} of the queue to ${to + 1}" }
        val count = queueSize()
        if (from in 0 until count && to in 0 until count && from != to) {
            queueGeneration++
            engine.move(from, to)
        }
    }

    // radio/podcasts dropped since the backend can't resolve their ids
    override fun saveQueueAsPlaylist(name: String, onResult: (String) -> Unit) {
        val title = name.trim()
        if (title.isEmpty()) return
        val songs = _state.value.queue.filterNot { it.isRadio() || it.isPodcast() || it.id.isEmpty() }
        if (songs.isEmpty()) { onResult(appString(R.string.text_nothing_to_save_a5dbc6)); return }
        scope.launch {
            val ok = try { deps.repository.createPlaylistFromSongs(title, songs) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { false }
            onResult(if (ok) appString(R.string.text_saved_bac2cc, title) else appString(R.string.text_couldn_t_save_playlist_d7a0f6))
        }
    }

    override fun play() {
        Diagnostics.action { "play" }
        engine.play()
    }

    override fun pause() {
        Diagnostics.action { "pause" }
        engine.pause()
    }

    override fun togglePlay() {
        if (_state.value.isPlaying) pause() else play()
    }

    override fun seekTo(fraction: Float) {
        Diagnostics.action { "seek to ${(fraction * 100).toInt()}%" }
        nextFrom.value = -1
        val dur = _state.value.durationSec
        if (dur > 0) engine.seekTo((fraction.coerceIn(0f, 1f) * dur * 1000).toLong())
    }

    override fun next() {
        Diagnostics.action { "next" }
        val s = engine.state.value
        if (autoplayFollows(s) || queueFillJob?.isActive == true && s.repeat == EngineRepeat.OFF && s.index == s.entries.lastIndex) {
            nextFrom.value = s.current?.uid ?: -1
            if (autoplayJob?.isActive != true) autoplayTries.reset()
            maybeAutoplay(s)
        }
        engine.next()
    }

    override fun previous() {
        Diagnostics.action { "previous" }
        nextFrom.value = -1
        if (engine.state.value.positionMs > 4000) engine.seekTo(0) else engine.previousItem()
    }

    // off, then shuffle, then shuffle with autoplay picks mixed in, then off again
    override fun toggleShuffle() {
        Diagnostics.action { "change shuffle" }
        if (djActive) return
        shuffleTaps.enqueue()
        val s = engine.state.value
        if (s.entries !== retiredEntries) drainShuffleTaps(s)
    }

    // on or off, as the system's controls and other devices ask for it, without the step in between
    override fun setShuffle(enabled: Boolean) {
        if (djActive) return
        shuffleTaps.clear()
        // a queue just delivered shuffled may never be seen that way now
        if (!enabled) pendingShuffleOrder = null
        engine.setShuffle(if (enabled) ShuffleTarget.ON else ShuffleTarget.OFF)
    }

    private fun drainShuffleTaps(s: EngineState) {
        while (true) when (shuffleTaps.next(s.shuffle, smartShuffle, !_state.value.isMix) ?: return) {
            CollectionShuffle.SHUFFLE -> return engine.setShuffle(ShuffleTarget.ON)
            CollectionShuffle.SMART -> {
                smartShuffle = true
                smartCheckedEntries = null
                _state.update { it.copy(smartShuffle = true) }
                maybeSmart(s)
            }
            CollectionShuffle.OFF -> {
                smartShuffle = false
                _state.update { it.copy(smartShuffle = false) }
                dropSmart()
                return engine.setShuffle(ShuffleTarget.OFF)
            }
        }
    }

    override fun cycleRepeat() {
        Diagnostics.action { "change repeat" }
        if (!djActive) setRepeat(when (_state.value.repeat) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        })
    }

    override fun setRepeat(mode: RepeatMode) {
        engine.setRepeat(EngineRepeat.valueOf(mode.name))
        _state.update { it.copy(repeat = mode) }
    }

    override fun toggleLikeCurrent() = likes.toggle(_state.value.current)

    override fun refreshLikes(restart: Boolean) {
        likes.refresh(restart)
        deps.follows?.refresh(restart)
    }

    override fun checkLiked(songs: List<Song>) = likes.check(songs)
    override fun checkLikedList(songs: List<Song>) = likes.checkList(songs)
    override fun checkVisibleLiked(songs: List<Song>) = likes.checkVisible(songs)

    // songs toggle on the source they play from; the heart's menu reaches the other accounts
    override fun toggleLike(id: String, kind: String) = likes.toggle(id, kind)

    override suspend fun likeOptions(song: Song) = likes.options(song)

    override suspend fun setLikedOn(song: Song, option: com.aurora.music.data.LikeOption, liked: Boolean) = likes.set(song, option, liked)
    override fun likedSources() = likes.likedSources()

    override fun setExpanded(value: Boolean) {
        Diagnostics.action { if (value) "open the player" else "close the player" }
        _state.update { it.copy(expanded = value) }
    }

    override fun setSpeed(value: Float) {
        Diagnostics.action { "speed $value" }
        val snapped = (Math.round(value / 0.05f) * 0.05f).coerceIn(0.5f, 2.0f)
        _state.update { it.copy(speed = snapped) }
        engine.setSpeed(snapped, _state.value.pitch)
    }

    override fun setPitch(semitones: Int) {
        val pitch = semitones.coerceIn(-MAX_PITCH, MAX_PITCH)
        if (pitch == _state.value.pitch) return
        Diagnostics.action { "pitch $pitch" }
        _state.update { it.copy(pitch = pitch) }
        engine.setSpeed(_state.value.speed, pitch)
    }

    override fun setKeepPitch(keep: Boolean) {
        Diagnostics.action { "keep pitch $keep" }
        scope.launch { deps.desktopSettings.setKeepPitch(keep) }
    }

    override fun resetSpeedPitch() {
        _state.update { it.copy(speed = 1.0f, pitch = 0) }
        engine.setSpeed(1.0f, 0)
    }

    override fun close() {
        val last = engine.state.value
        persistQueue(last)
        deps.queueStore.flushNow()
        deps.resumePoints?.let { if (resumeKnown) saveResume(it); it.flushNow() }
        reporting.close(last, uptime())
        history.finish()
        details.finish()
        mediaControls.close()
        scope.cancel()
        engine.close()
    }

    private companion object {
        const val SLEEP_FADE_MS = 6_000
        const val RESUME_START_MS = 3_000L
        const val RESUME_SAVE_MS = 15_000L
        const val FILL_BATCH = 500
        const val FILL_AHEAD = 50
        const val SHUFFLE_START = 10
    }

    // the state collectors start last: the scope can run them on the ui thread before this constructor finishes,
    // and sync reaches members declared further down, such as the dj queue, which would still be null
    init {
        // one bad update is logged and skipped; letting it escape would end the collector and freeze the player bar
        fun safeSync(state: EngineState) = runCatching { sync(state) }.onFailure { com.aurora.music.util.AppLog.e("DesktopPlayer", "Player state sync failed", it) }
        scope.launch { engine.state.collect { safeSync(it) } }
        deps.companion?.let { video -> scope.launch { video.state.collect { safeSync(engine.state.value) } } }
    }
}
