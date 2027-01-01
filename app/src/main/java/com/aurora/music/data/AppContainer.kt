package com.aurora.music.data

import com.aurora.music.data.remote.AudiobookshelfMediaAccess
import com.aurora.music.data.remote.AuroraHttp
import com.aurora.music.data.remote.MetaBrainzAuth
import com.aurora.music.data.remote.RatingLookup
import com.aurora.music.ui.rating.signInPage
import kotlinx.coroutines.runBlocking
import com.aurora.music.localization.mixName
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.collectLatest

import android.content.Context
import android.app.job.JobInfo
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.aurora.music.data.container.BackendFactory
import com.aurora.music.data.container.SessionCoordinator
import com.aurora.music.data.settings.skipsDevice
import com.aurora.music.data.remote.appClientInfo
import com.aurora.music.data.remote.SpotifyClient
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AppContainer(context: Context, private val hasVisibleActivity: () -> Boolean) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _sourceErrors = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 1)
    val sourceErrors = _sourceErrors.asSharedFlow()

    private fun storedSessions(): List<Session> = runBlocking { settingsStore.savedSessions.first() }
    // every cover and every song of a queue asks for the accounts, so they come from memory once they are read
    val serverMedia = com.aurora.music.data.remote.ServerMediaAccess({ savedSessions.value.ifEmpty { settingsStore.savedSessions.first() } }) { com.aurora.music.data.remote.sessionsOf(backend) }

    val http: okhttp3.OkHttpClient by lazy {
        com.aurora.music.data.remote.AuroraHttp.base.newBuilder().addInterceptor(com.aurora.music.data.remote.YouTubeServers())
            .addNetworkInterceptor(AudiobookshelfMediaAccess(::storedSessions)).addNetworkInterceptor(serverMedia).build()
    }

    val settingsStore = SettingsStore(appContext) { _sourceErrors.tryEmit(com.aurora.music.localization.appString(com.aurora.music.R.string.settings_not_saved)) }
    val folderGrants = LibraryFolderGrants(appContext, settingsStore)
    // ui reads only, so a first frame starts from stored values; logic keeps reading settingsStore
    val uiPrefs = settingsStore.uiPrefs.stateIn(scope, SharingStarted.Eagerly, UiPrefs())
    val session = settingsStore.session.stateIn(scope, SharingStarted.Eagerly, null)
    val savedSessions = settingsStore.savedSessions.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val pins = settingsStore.pins.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val gesturePrefs = settingsStore.gesturePrefs.stateIn(scope, SharingStarted.Eagerly, GesturePrefs())
    val simpleMode = settingsStore.simpleMode.stateIn(scope, SharingStarted.Eagerly, false)
    val playbackReportingAllowed = kotlinx.coroutines.flow.combine(settingsStore.playbackPrefs, settingsStore.privateSession) { prefs, private ->
        prefs.scrobble && !private
    }.stateIn(scope, SharingStarted.Eagerly, false)
    private val mirrorSpotify = settingsStore.playbackPrefs.map { it.mirrorSpotify }.stateIn(scope, SharingStarted.Eagerly, false)
    private val youTubeLookup = settingsStore.playbackPrefs.map { it.youTubeLookup }.stateIn(scope, SharingStarted.Eagerly, YouTubeLookupChoice.TONEARM)
    // tonearm looks at the other sources, so it is what this needs
    private val bestStreams = settingsStore.playbackPrefs.map { it.bestStreams && it.youTubeLookup == YouTubeLookupChoice.TONEARM }.stateIn(scope, SharingStarted.Eagerly, false)
    private val preferSoundCloud = settingsStore.playbackPrefs.map { it.preferSoundCloud }.stateIn(scope, SharingStarted.Eagerly, false)
    val playbackReports = PlaybackReportDispatcher(scope, allowed = { playbackReportingAllowed.value }) {
        _sourceErrors.tryEmit(com.aurora.music.localization.appString(com.aurora.music.R.string.playback_history_sync_failed))
    }

    val audioCache = com.aurora.music.data.cache.AudioCache(appContext, settingsStore, offline = { offlineFlag || sessions.serversLeftOut }, signed = serverMedia::signed)
    val appUpdater = com.aurora.music.data.updates.AppUpdater(appContext, http)
    val extensions = com.aurora.music.extensions.ExtensionManager(appContext, settingsStore, scope)
    val listeningLevels = com.aurora.music.data.listening.ListeningLevelStore(
        java.io.File(appContext.noBackupFilesDir, "listening_levels.json"), settingsStore.processingRoutes)
    // edits that were not saved yet, for pages that come back
    val tuningDrafts = com.aurora.music.data.tuning.TuningDrafts()
    val comparisonRuns = com.aurora.music.playback.compare.ComparisonRuns()
    var separatorsDraft: com.aurora.music.data.ArtistSeparators? = null
    val networkOutput = com.aurora.music.playback.network.NetworkOutputManager(appContext)
    val profileImages = ProfileImages(appContext)
    val localProfileAppearance = settingsStore.localProfile.map(profileImages::appearance)
        .flowOn(Dispatchers.IO).stateIn(scope, SharingStarted.Eagerly, ProfileAppearance())
    val playHistory = PlayHistoryStore(appContext.filesDir)
    val listeningDetails by lazy { DetailedListeningStore(appContext) }
    val placesStore by lazy { PlacesStore(appContext) }

    val queueStore = QueueStore(appContext.filesDir)
    val resumePoints = ResumePoints(appContext.filesDir)
    private val unsentPlaces = UnsentPlaces(appContext.filesDir)

    val replayGainStore = ReplayGainStore(appContext.filesDir)
    private val levels = MutableStateFlow(false)
    private val soundcloudPendingLikes = SoundCloudPendingLikes(appContext.filesDir)
    val guestLikes = com.aurora.music.data.GuestLikes(appContext.filesDir)
    private val playlistCovers = PlaylistCovers(appContext.filesDir, ::androidFileUri)

    val localLibrary = LocalLibrary(appContext, gainProvider = { path -> replayGainStore.gainsFor(path) },
        separatorsProvider = { settingsStore.artistSeparators.first() },
        trackCoversProvider = { settingsStore.trackCovers.first() },
        foldersProvider = { settingsStore.localFolders.first() to settingsStore.localExcludedFolders.first() },
        scope = scope, onFilesRead = {
            if (sourceLocalizer.deviceLibrary) sessions.reloadLibrary()
            if (levels.value) replayGainScanner.readTags()
        })
    private val localStore = LocalStore(appContext.filesDir)
    private val localIndexRequested = java.util.concurrent.atomic.AtomicBoolean(false)

    val replayGainScanner: com.aurora.music.playback.loudness.LoudnessScanner = androidLoudnessScanner(appContext, scope, localLibrary, replayGainStore)

    val tagEditor = TagEditor(appContext)

    val backupManager = BackupManager(settingsStore, localStore, playHistory, appContext.filesDir, appContext.cacheDir, listeningLevels, { localLibrary }) {
        listOf(guestLikes, trackChoices, resumePoints, playlistCovers, SavedMixes(java.io.File(appContext.filesDir, "mixes")), ratings.saved)
    }

    val musicBrainz by lazy { com.aurora.music.data.remote.MusicBrainzClient(http) }

    private val acoustIdKey = settingsStore.acoustIdKey.stateIn(scope, SharingStarted.Eagerly, "")
    val acoustId by lazy { com.aurora.music.data.remote.AcoustIdClient(apiKeyProvider = { acoustIdKey.value }, base = http) }

    val autoEq by lazy { AutoEqRepository(http) }
    val autoEqController = AutoEqController(settingsStore, scope)

    private val squigBase = settingsStore.squigBaseUrl.stateIn(scope, SharingStarted.Eagerly, DEFAULT_SQUIG_BASE)
    private val squigTarget = settingsStore.squigTarget.stateIn(scope, SharingStarted.Eagerly, DEFAULT_SQUIG_TARGET)
    val squigEq by lazy {
        SquigEqRepository(
            com.aurora.music.data.remote.SquigClient(http),
            baseProvider = { squigBase.value },
            targetProvider = { squigTarget.value },
        )
    }

    // the streaming quality for the connection in use, in kbps; 0 plays originals
    private val _streamLimit = MutableStateFlow(0)
    val streamLimit: StateFlow<Int> = _streamLimit.asStateFlow()
    private val maxBitrate: Int get() = _streamLimit.value

    @Volatile
    private var downloadBitrate: Int = 0

    @Volatile
    private var preferLocalSources: Boolean = true

    private val sourcePriority = settingsStore.sourcePriority.stateIn(scope, SharingStarted.Eagerly, DEFAULT_SOURCE_PRIORITY)

    private val catalogueMatch = settingsStore.catalogueMatch.stateIn(scope, SharingStarted.Eagerly, CatalogueMatchPrefs())

    private val localMergeSession = Session.local()

    @Volatile
    var backend: MediaBackend? = null
        private set

    // server base url stamped on downloads so they can be scoped per-server
    private fun currentServerId(): String = backend?.session?.server ?: ""

    private val downloadsDir = java.io.File(appContext.filesDir, "downloads")
    val downloadManager: DownloadManager = DownloadManager(
        downloadsDir, ::androidFileUri, appContext::openUri,
        httpProvider = { http },
        streamUrlProvider = { id, bitrate, lossless -> sourceOf(id)?.streamUrl(id, bitrate, lossless) },
        downloadBitrateProvider = { downloadBitrate },
        currentServerIdProvider = { currentServerId() },
        resolveSentinel = { sentinel, refused ->
            refused?.let(youtubeResolver::forget)
            connectionLosses.orThrow { resolveYtSentinel(sentinel) }?.let(youtubeResolver.failover::urls).orEmpty()
        },
        playbackSourceProvider = { song -> sourceOf(song.id)?.playbackSourceIdentity(song) },
        playbackCollectionProvider = { kind, id, name -> repository.playbackCollectionIdentity(kind, id)?.copy(name = name) },
        copyExtension = extensions::copyAudio,
        copyCached = audioCache::copyTo,
        downloadUrlResolverProvider = { backend?.let { source -> { id, bitrate, lossless -> (everySource.outside(id) ?: source).downloadUrl(id, bitrate, lossless) } } },
        automaticDownloadsAllowed = { source -> backend === source && playlistDownloadsAllowed() },
        networkAllowed = { playlistNetworkAllowed },
        formerAccount = { former, current -> formerAccount(savedSessions.value, former, current) },
    )

    private val sourceLocalizer = SourceLocalizer(localMergeSession, downloadManager,
        preferLocal = { preferLocalSources }, priority = { sourcePriority.value },
        isLocalUrl = { it.startsWith("content://") || it.startsWith("file://") }, findLocal = ::findLocalMatch,
        catalogueMatch = { catalogueMatch.value })

    private fun requestLocalIndex() {
        if (!localLibrary.inUse && localIndexRequested.compareAndSet(false, true)) scope.launch { runCatching { localLibrary.ensureLoaded() } }
    }

    private fun findLocalMatch(artist: String, title: String, durationSec: Int): Song? {
        requestLocalIndex()
        return localLibrary.findMatch(artist, title, durationSec)
    }

    // best-source matching needs the on-device index only once a server session will look up local copies
    private suspend fun prefetchLocalIndex() {
        val session = settingsStore.session.first() ?: return
        if (settingsStore.skipsDevice(session)) return
        val order = settingsStore.sourcePriority.first()
        val local = order.indexOf("local")
        val stream = order.indexOf("stream")
        if (session.type != ServerType.LOCAL && local >= 0 && (stream < 0 || local < stream) &&
            settingsStore.preferLocalSources.first()) requestLocalIndex()
    }

    val sonicStore = SonicStore(appContext)
    val mixStore = com.aurora.music.mix.MixStore(appContext)
    val mixController = com.aurora.music.mix.MixController()
    @OptIn(UnstableApi::class)
    val stemSeparator = com.aurora.music.mix.StemSeparator(appContext, { canDownload() }, ::readableAudio)
    val mixAnalyzer = com.aurora.music.mix.MixAnalyzer(appContext, ::readableAudio) { account, id, vector ->
        sonicStore.put(id, vector, account)
    }
    private val canStream: () -> Boolean = { !offlineToggle && networkUp && onWifi && !dataSaver }
    private val canDownload: () -> Boolean = { downloadAllowed(offlineToggle, networkUp, onWifi, mobileDataDownloads) }
    val sonicEngine by lazy { SonicEngine(sonicStore, { repository.allLibrarySongs(cap = Int.MAX_VALUE) },
        { settingsStore.session.first()?.accountKey().orEmpty() }, mixAnalyzer,
        libraryKey = { offline.value to libraryReload.value }, canStream = canStream, context = appContext) }

    val aiDjUnsupported: String? by lazy { AiDjDevice.unsupported(appContext) }
    val aiDjModels by lazy { com.aurora.music.ai.DjModelStore(java.io.File(appContext.filesDir, "ai-dj-model"), http) }
    private val aiDjLlm by lazy { com.aurora.music.ai.LocalLlm({ aiDjModels.model() }, AiDjDevice.threads()) }
    val aiDjMemory by lazy { com.aurora.music.ai.DjMemory(java.io.File(appContext.filesDir, "ai-dj-memory.json")) }
    private val aiDjDelegate = lazy {
        // the device check waits for a ready model so it never runs on main at startup
        com.aurora.music.ai.DjEngine(repository, playHistory, aiDjLlm,
            { aiDjModels.state.value == com.aurora.music.ai.DjModelState.Ready && aiDjUnsupported == null }, { sonicStore.snapshot() },
            { seed, count, pool -> if (sonicStore.get(seed.id) != null) sonicEngine.buildRadio(seed, count, pool) else emptyList() }, aiDjMemory)
    }
    val aiDj by aiDjDelegate
    fun downloadAiDjModel() = aiDjModels.download(canDownload)
    suspend fun deleteAiDjModel() = aiDjModels.delete { aiDjLlm.release() }
    val aiDjVoiceModels by lazy { com.aurora.music.ai.DjModelStore(java.io.File(appContext.filesDir, "ai-dj-voice"), http, com.aurora.music.ai.DjModelStore.WHISPER) }
    private val aiDjWhisper by lazy { com.aurora.music.ai.LocalWhisper({ aiDjVoiceModels.model() }, AiDjDevice.threads(), idleMs = 0) }
    // null in the f-droid version, this voice's licence isn't free
    val aiDjSpeakerModels by lazy { if (com.aurora.music.BuildConfig.FDROID) null else com.aurora.music.ai.DjModelStore(java.io.File(appContext.filesDir, "ai-dj-speaker"), http, com.aurora.music.ai.DjModelStore.SPEAKER) }
    private val aiDjSpeaker by lazy { com.aurora.music.ai.DjSpeaker({ aiDjSpeakerModels?.model().takeIf { aiDjUnsupported == null } }, AiDjDevice.threads()) }
    val aiDjVoice by lazy { AiDjSystemVoice(appContext, aiDjSpeaker) { settingsStore.aiDjSpoken.first() } }
    fun downloadAiDjSpeakerModel() { aiDjSpeakerModels?.download(canDownload) }
    suspend fun deleteAiDjSpeakerModel() { aiDjSpeakerModels?.delete { aiDjSpeaker.release() } }
    val aiDjEars by lazy {
        com.aurora.music.ai.WhisperEars(AiDjMicrophone(), aiDjWhisper) { com.aurora.music.localization.AppStrings.context.resources.configuration.locales[0].language }
    }
    val aiDjMode by lazy { com.aurora.music.ai.DjMode(aiDj, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), aiDjVoice, aiDjEars) }
    // set while the playback service runs
    @Volatile var aiDjQueue: com.aurora.music.ai.DjMode.Queue? = null
    // Read on the playback main thread while snapshotting an already shuffled timeline.
    var playbackShuffleOrder: (() -> List<String>?)? = null
    // the song behind a queued id, with what was looked up since. set while the player's view model lives,
    // which then keeps the queue and autoplay itself
    @Volatile var queuedSong: ((String) -> Song?)? = null
    /** The sleep timer waits for the end of the playing song. Whoever stops the music there takes it back, exactly one does. */
    val sleepAtEndOfTrack = kotlinx.coroutines.flow.MutableStateFlow(false)
    fun downloadAiDjVoiceModel() = aiDjVoiceModels.download(canDownload)
    suspend fun deleteAiDjVoiceModel() = aiDjVoiceModels.delete { aiDjWhisper.release() }

    val radioBrowser by lazy { com.aurora.music.data.remote.RadioBrowserClient(http) }
    val podcastClient by lazy { com.aurora.music.data.remote.PodcastClient(http) }

    val artistInfoClient by lazy { com.aurora.music.data.remote.ArtistInfoClient(http) }
    val artistInfoStore = ArtistInfoStore(appContext.filesDir)
    private val geniusClient by lazy { com.aurora.music.data.remote.GeniusClient(http) }
    val genius by lazy { GeniusMeanings(geniusClient, GeniusStore(java.io.File(appContext.cacheDir, GENIUS_CACHE))) }

    // soundcloud previews and drm-only tracks play from a youtube match instead
    suspend fun resolveSoundCloud(item: androidx.media3.common.MediaItem): com.aurora.music.playback.YoutubeResolver.PlaybackStream? =
        if (picked(item)) soundCloudOrMatch(item) else best(item, { soundCloudOrMatch(item) }) {
            runInterruptible(Dispatchers.IO) { youtubeResolver.resolveRecording(playedSong(item)) }?.let { (stream, kbps) ->
                playedKbps(item, kbps)
                com.aurora.music.playback.YoutubeResolver.PlaybackStream(stream.url)
            }
        }

    private suspend fun soundCloudOrMatch(item: androidx.media3.common.MediaItem): com.aurora.music.playback.YoutubeResolver.PlaybackStream? {
        val id = item.localConfiguration?.uri?.lastPathSegment?.takeIf { it.matches(Regex("[0-9]+")) } ?: return null
        soundcloudSource()?.playbackUrl(id)?.let { return com.aurora.music.playback.YoutubeResolver.PlaybackStream(it) }
        val meta = item.mediaMetadata
        val query = java.net.URLEncoder.encode("${meta.title ?: ""} ${meta.artist ?: ""}".trim(), "UTF-8")
        val duration = meta.extras?.getInt("aurora.durationSec") ?: 0
        return youtubeResolver.resolveSentinel(android.net.Uri.parse("aurora-yt://sc$id?q=$query&dur=$duration"))
            ?.let { com.aurora.music.playback.YoutubeResolver.PlaybackStream(it) }
    }

    // for the analysis, which reads without the player and knows no playlists: a stream in pieces is joined into [target] first
    private suspend fun readableAudio(song: Song, target: java.io.File): String? {
        val uri = android.net.Uri.parse(song.streamUrl)
        val url = when (uri.scheme) {
            "aurora-yt" -> resolveYtSentinel(song.streamUrl)
            "aurora-sc" -> resolveSoundCloud(com.aurora.music.playback.songMediaItem(song, repository))?.url
            "aurora-extension" -> extensions.resolve(uri).toString()
            else -> serverMedia.signed(song.streamUrl)
        }
        if (url == null || !HlsAudioDownload.isPlaylist(url)) return url
        val pieces = java.io.File(target.path + ".pieces")
        return try {
            runInterruptible(Dispatchers.IO) { HlsAudioDownload.download(http, url, target, pieces) {} }
            target.path
        } catch (_: Exception) {
            target.delete()
            // being cancelled can look like a lost connection
            currentCoroutineContext().ensureActive()
            null
        } finally { pieces.delete() }
    }

    // full soundcloud copies a matched track can play instead of its youtube video; null without a soundcloud source
    suspend fun soundcloudMatches(query: String): List<Song>? = soundcloudSource()?.fullTracks(query)

    private suspend fun soundcloudSource() = backend as? SoundCloudBackend ?: backends.catalogue(ServerType.SOUNDCLOUD) as? SoundCloudBackend
    private val soundcloudStandIn by lazy {
        SoundCloudStandIn(::soundcloudSource, relaxed = { catalogueMatch.value.relaxed }, preferred = { preferSoundCloud.value && !bestStreams.value })
    }

    suspend fun playOrStandIn(item: androidx.media3.common.MediaItem, youtube: suspend () -> com.aurora.music.playback.YoutubeResolver.PlaybackStream?): com.aurora.music.playback.YoutubeResolver.PlaybackStream? {
        val song = playedSong(item)
        val chosen = TrackChoices.matchKey(item.localConfiguration?.uri?.toString().orEmpty())?.let { trackChoices.matchFor(it) }
        suspend fun own() = soundcloudStandIn.play(song, youtube, chosen?.soundcloudTrack) { com.aurora.music.playback.YoutubeResolver.PlaybackStream(it) }
        // a video whose picture quality was picked is being watched, not only heard
        if (chosen != null || picked(item) || item.localConfiguration?.uri?.getQueryParameter("quality") != null) return own()
        return best(item, ::own)
    }

    private fun playedSong(item: androidx.media3.common.MediaItem): Song = item.mediaMetadata.let { meta ->
        Song(item.mediaId, meta.title?.toString().orEmpty(), meta.artist?.toString().orEmpty(), "", "", meta.extras?.getInt("aurora.durationSec") ?: 0)
    }

    private fun picked(item: androidx.media3.common.MediaItem) = item.mediaMetadata.extras?.getBoolean(com.aurora.music.playback.PreferredPlayback.PINNED) == true

    private val bestCopy by lazy { BestCopy(http, ::soundcloudSource, { bestStreams.value }, { streamLimit.value }) }
    // what a song plays at when that isn't its own stream, which the file itself doesn't always tell
    private val kbpsOfOthers = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private suspend fun best(item: androidx.media3.common.MediaItem, own: suspend () -> com.aurora.music.playback.YoutubeResolver.PlaybackStream?,
        youtube: (suspend () -> com.aurora.music.playback.YoutubeResolver.PlaybackStream?)? = null): com.aurora.music.playback.YoutubeResolver.PlaybackStream? {
        kbpsOfOthers.remove(item.localConfiguration?.uri.toString())
        return bestCopy.play(playedSong(item), own, youtube) { copy ->
            playedKbps(item, copy.kbps)
            com.aurora.music.playback.YoutubeResolver.PlaybackStream(youtubeResolver.failover.offer(copy.urls, copy.renew))
        }
    }

    private fun playedKbps(item: androidx.media3.common.MediaItem, kbps: Int) {
        if (kbpsOfOthers.size >= 256) kbpsOfOthers.clear()
        if (kbps > 0) kbpsOfOthers[item.localConfiguration?.uri.toString()] = kbps
    }

    fun streamBitrateKbps(uri: android.net.Uri): Int? = kbpsOfOthers[uri.toString()] ?: youtubeResolver.streamBitrateKbps(uri)

    fun report(message: String) { _sourceErrors.tryEmit(message) }

    val playlistImporter by lazy { PlaylistImporter(repository, PlaylistLinks(http), backends::catalogue) }

    val soundCloudSyncStatuses get() = soundcloudPendingLikes.syncStatuses
    suspend fun verifySoundCloud(session: Session): Boolean = (backends.build(session) as? SoundCloudBackend)?.verify() == true
    fun soundCloudWaiting(session: Session): Int = soundcloudPendingLikes.waiting(session.userId)

    // adds the songs liked while signed out to the account that took the guest's place
    suspend fun acceptsGuestLikes(session: Session): Boolean = runCatching { backends.build(session)?.acceptsLikes() == true }.getOrDefault(false)

    suspend fun moveGuestLikes(session: Session): Int = backends.build(session)?.let { account ->
        guestLikes.moveTo(account) { old, id -> playlistCovers.moved(old, id, account) }
    } ?: 0
    // follows aurora kept for an account move to it once its service can keep them
    suspend fun keepsFollows(session: Session): Boolean = runCatching { backends.build(session)?.followsOnServer("") == true }.getOrDefault(false)
    suspend fun moveFollows(session: Session, waiting: List<com.aurora.music.data.FollowedArtist>): Int =
        backends.build(session)?.let { target -> com.aurora.music.data.moveFollows(target, waiting) { settingsStore.setArtistFollowed(it, false) } } ?: 0

    // likes the account took but its service hasn't accepted yet
    fun guestLikesHeld(session: Session): Int = if (session.type == com.aurora.music.data.ServerType.SOUNDCLOUD) soundCloudWaiting(session) else 0

    private fun resolveYtSentinel(sentinel: String): String? {
        val uri = runCatching { android.net.Uri.parse(sentinel) }.getOrNull() ?: return null
        return youtubeResolver.resolveSentinel(uri)
    }

    // for decoders that open an address themselves: a server's with its login, or the youtube stream behind a song
    private fun openable(link: String): String? =
        if (com.aurora.music.data.remote.ServerLinks.needsLogin(link)) serverMedia.signed(link) else resolveYtSentinel(link)

    // the downloaded or on-device copy of a song, when it should play instead of the stream
    fun localCopy(song: Song): Song? = sourceLocalizer.localize(song).takeIf { it.streamUrl != song.streamUrl }

    // a song from an older list or a saved queue, playing from its download when that is there now
    fun withDownload(song: Song): Song = sourceLocalizer.withDownload(song, backend, maxBitrate)

    private val backends = BackendFactory(appClientInfo, settingsStore, sourceLocalizer, localLibrary, localStore, localMergeSession,
        soundcloudPendingLikes, guestLikes = guestLikes, http = { http }, maxBitrate = { maxBitrate },
        youtubeMusicLogin = { youtubeMusicCredentials.read(it) }, saveYoutubeMusicLogin = { token, login -> youtubeMusicCredentials.update(token, login) },
        signatureTimestamp = { youtubeResolver::signatureTimestamp },
        spotifyWeb = { cookie -> spotifyWeb.account(cookie) }, spotifyLogin = { spotifyCredentials.read(it) },
        soundcloudLogin = { soundcloudCredentials.read(it) }, saveSoundcloudLogin = { token, login -> soundcloudCredentials.update(token, login) },
        soundcloudBrowser = { soundcloudWriter }, appleMusicLogin = { appleMusicCredentials.read(it) }, reportError = { session, message -> if (sessions.isActive(session)) _sourceErrors.tryEmit(message) },
        mirrorSpotify = { mirrorSpotify.value }, platformBackend = ::platformBackend, youtubeComments = { youtubeResolver::comments })

    private fun platformBackend(session: Session, localize: (Song) -> Song): MediaBackend? = when (session.type) {
        ServerType.SPOTIFY -> SpotifyBackend(
            SpotifyClient(session, { spotifyClientIdValue }) { token, refreshToken -> settingsStore.updateToken(session, token, refreshToken) },
            { maxBitrate }, localize,
        )
        ServerType.EXTENSION -> extensions.backend(session) { song ->
            val enabled = extensions.entries.value.any { it.component == session.userId && it.enabled }
            val downloaded = if (!enabled) downloadManager.getByOriginalId(song.id)
                ?.takeIf { java.io.File(it.audioPath).isFile } else null
            if (downloaded != null) sourceLocalizer.fromDownload(song, downloaded.toSong(downloadManager.fileUri)) else localize(song)
        }
        else -> null
    }

    @Volatile private var spotifyClientIdValue: String = ""
    val spotifyClientId: String get() = spotifyClientIdValue

    val isLocal: Boolean get() = backend?.session?.type == ServerType.LOCAL

    @Volatile private var hapticsEnabled = false
    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= 31) {
            (appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION") appContext.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    }.getOrNull()

    fun haptic() {
        if (!hapticsEnabled) return
        val v = vibrator?.takeIf { it.hasVibrator() } ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            else @Suppress("DEPRECATION") v.vibrate(12)
        }
    }

    private val _spotifyRedirect = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 1)
    val spotifyRedirect = _spotifyRedirect.asSharedFlow()
    fun emitSpotifyRedirect(code: String) { _spotifyRedirect.tryEmit(code) }

    val audioSessionId: Int = runCatching {
        (appContext.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).generateAudioSessionId()
    }.getOrDefault(0)

    val audioEffects = AudioEffectsController(audioSessionId, settingsStore, scope)

    val visualizer = com.aurora.music.playback.VisualizerController(scope)

    val lastfm = LastfmScrobbler(settingsStore, scope, queueFile = java.io.File(appContext.filesDir, "lastfm_scrobbles.json"))

    val listenBrainz = ListenBrainzScrobbler(settingsStore, scope, com.aurora.music.data.remote.ListenBrainzClient(
        http.newBuilder().connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS).readTimeout(30, java.util.concurrent.TimeUnit.SECONDS).build()),
        java.io.File(appContext.filesDir, "listenbrainz_scrobbles.json")) { ratings.listenerSignedIn() }

    val musicBrainzLogin = MetaBrainzAuth(settingsStore, scope, java.io.File(appContext.noBackupFilesDir, "musicbrainz_login"),
        MetaBrainzAuth.APP_LINK, ::signInPage)
    private val ratingMatcher by lazy { RatingMatcher(RatingLookup(AuroraHttp.base)) }
    val ratings by lazy {
        RatingCenter(appContext.filesDir, scope, musicBrainzLogin, settingsStore.listenBrainz,
            { ratingMatcher.find(it) }, ratingMatcher::search, sendStars = settingsStore.musicBrainzSend,
            serverIds = { repository.withServerIds(it) }, serverOf = { everySource.serverOf(it) }, device = localLibrary)
    }
    val musicBrainzConnect = com.aurora.music.ui.rating.MusicBrainzConnect(musicBrainzLogin, scope, settingsStore) { ratings.signedIn() }
    // reads its files before a menu needs them, and sends what still waits
    init { scope.launch(Dispatchers.IO) { ratings } }

    val discord = DiscordRpc(appContext, settingsStore, scope)

    val trackChoices = TrackChoices(appContext.filesDir)
    private val connectionLosses = com.aurora.music.data.remote.LossWatch()
    val youtubeResolver by lazy {
        com.aurora.music.playback.YoutubeResolver(http.newBuilder().apply { interceptors().add(0, connectionLosses) }.build(),
            java.io.File(appContext.cacheDir, "youtube-streams.json"), { youTubeLookup.value }) { trackChoices.matchFor(it)?.youtubeId }
    }
    val youtubeMusicCredentials = WebCredentials.youtubeMusic(appContext)
    val spotifyCredentials = WebCredentials.spotify(appContext)
    val soundcloudCredentials = WebCredentials.soundcloud(appContext)
    val appleMusicCredentials = WebCredentials.appleMusic(appContext)
    val soundcloudWriter by lazy { SoundCloudWebWriter(appContext) }
    val spotifyWeb by lazy { SpotifyWebBridge(appContext) }
    val youTubeDownloader by lazy {
        YouTubeDownloader(appContext, youtubeResolver, { settingsStore.youTubeDownloadPrefs.first() }, http) {
            settingsStore.savedSessions.first().firstOrNull { it.type == ServerType.YOUTUBE_MUSIC && !it.isGuest }?.let { session ->
                runCatching { com.aurora.music.data.remote.YouTubeMusicWebSession.decode(youtubeMusicCredentials.read(session.token)) }.getOrNull()
            }
        }
    }

    private val lrclibEnabled = settingsStore.lrclibEnabled.stateIn(scope, SharingStarted.Eagerly, true)

    val savedLyrics by lazy { com.aurora.music.search.SavedLyrics(java.io.File(appContext.cacheDir, com.aurora.music.search.SAVED_LYRICS)) }
    val librarySearch by lazy { com.aurora.music.search.LibrarySearch(repository, savedLyrics, { geniusClient }, scope, epoch = { accountEpoch.value to libraryReload.value }, maxBitrate = { maxBitrate }) }

    val lyricsRepository by lazy {
        LyricsRepository(backendProvider = { backend }, lrclibEnabledProvider = { lrclibEnabled.value },
            separatorsProvider = { settingsStore.artistSeparators.first() },
            orderProvider = { settingsStore.lyricsSources.first() },
            spotifyAllowed = { type -> settingsStore.mergeFeatures.first().lyricsFor(type) },
            appleAllowed = { type -> settingsStore.mergeFeatures.first().appleLyricsFor(type) },
            onFound = savedLyrics::add,
            http = http.newBuilder().connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS).readTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build())
    }

    @Volatile
    private var offlineToggle: Boolean = false

    private data class Connection(val online: Boolean, val wifi: Boolean)
    private val connection = MutableStateFlow<Connection?>(null)
    internal val networkUp: Boolean get() = connection.value?.online ?: true
    private val onWifi: Boolean get() = connection.value?.wifi ?: true

    // the connection in use when the system found no internet on it, and whether the library's own server answers there
    private val noInternet = MutableStateFlow<Network?>(null)

    @Volatile
    private var serverAtHome: Boolean = false

    @Volatile
    private var streamWifi: Int = 0

    @Volatile
    private var streamCellular: Int = 0

    @Volatile
    private var dataSaver: Boolean = false

    @Volatile
    private var mobileDataDownloads: Boolean = false

    // Wait for both stored preferences and a validated network before starting unattended downloads.
    internal val playlistNetworkAllowed = kotlinx.coroutines.flow.combine(
        settingsStore.offlineMode, settingsStore.mobileDataDownloads, connection,
    ) { offline, mobileData, network -> network?.let { downloadAllowed(offline, it.online, it.wifi, mobileData) } }
        .stateIn(scope, SharingStarted.Eagerly, null)
    private val powerManager = appContext.getSystemService(PowerManager::class.java)

    val vocalAnalysis = VocalAnalysis(appContext, canStream, ::openable)

    val lyricsTranslator = LyricsTranslator(appContext) { canDownload() && !dataSaver }

    // 0 = system default
    val preferredAudioDeviceId = MutableStateFlow(0)

    val signalPath = MutableStateFlow(SignalPath())
    /** Loudness is in [signalPath] while somebody looks at it. */
    val loudnessWatch = com.aurora.music.playback.loudness.LoudnessWatch()
    val streamFormat = MutableStateFlow<StreamFormat?>(null)

    @Volatile
    private var offlineFlag: Boolean = false

    private val sessions: SessionCoordinator = SessionCoordinator(settingsStore, settingsStore, scope, backends::buildActive,
        backend = { backend }, setBackend = { backend = it },
        rememberRestored = { if (runCatching { settingsStore.savedSessions.first().lastOrNull() }.getOrNull() != it) settingsStore.addSavedSession(it) },
        rememberApplied = { settingsStore.addSavedSession(it) }, onAccountChanged = ::onAccountChanged, forgetLibrary = ::forgetAiDjLibrary,
        // single build so read the stored spotify client id instead of racing its collector
        beforeRebuild = { if (it?.type == ServerType.SPOTIFY) spotifyClientIdValue = settingsStore.spotifyClientId.first() },
        offlineMode = settingsStore.offlineMode, connected = { networkUp || serverAtHome })

    val sessionReady: StateFlow<Boolean?> = sessions.sessionReady
    val accountEpoch: StateFlow<Int> = sessions.accountEpoch
    val libraryReload: StateFlow<Int> = sessions.libraryReload
    val onlyDevice: StateFlow<Boolean> = sessions.onlyDevice

    private val mediaStoreChanges = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(
        extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    private val mediaStoreObserver = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { mediaStoreChanges.tryEmit(Unit) }
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private suspend fun followMediaStore() {
        mediaStoreChanges.debounce(MEDIA_STORE_SETTLE_MS).collect {
            if (localLibrary.inUse && sourceLocalizer.deviceLibrary && runCatching { localLibrary.syncWithMediaStore() }.getOrDefault(false)) sessions.reloadLibrary()
        }
    }

    // runs on when the page is closed; the library follows once the media scanner has seen the new tags
    suspend fun savingSong(path: String, write: suspend () -> Boolean): Boolean = saveTags(scope, write) { songsRewritten(listOf(path)) }

    // completes saves the app was closed in; what android wants to be asked for first stays in tagEditor.cutOff
    suspend fun finishTagEdits() {
        val songs = tagEditor.finishLeftovers()
        if (songs.isNotEmpty()) scope.launch { runCatching { songsRewritten(songs.map { it.path }) } }
    }

    private suspend fun songsRewritten(paths: List<String>) {
        localLibrary.index(paths)
        if (localLibrary.inUse && sourceLocalizer.deviceLibrary && localLibrary.syncWithMediaStore()) sessions.reloadLibrary()
    }

    suspend fun rescanLocalLibrary(full: Boolean = false, folder: String? = null, force: Boolean = false): LocalRescanResult? {
        val result = if (force || localLibrary.inUse) try { localLibrary.rescan(full, folder) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { null } else null
        sessions.reloadLibrary()
        return result
    }

    suspend fun addMusicFolder(uri: android.net.Uri) {
        val selected = uri.toString() in settingsStore.localFolders.first()
        folderGrants.addMusic(uri)
        // Re-selecting the same tree can renew a revoked grant without changing the stored selection.
        if (selected) {
            localLibrary.refresh()
            sessions.reloadLibrary()
        }
    }
    private fun accountKey(s: Session?): String = s?.accountKey() ?: ""

    fun currentAccountKey(): String = accountKey(backend?.session)

    private val _offline = MutableStateFlow(false)
    // effective offline manual toggle or no connectivity
    val offline: StateFlow<Boolean> = _offline.asStateFlow()

    private val _noNetwork = MutableStateFlow(false)
    val noNetwork: StateFlow<Boolean> = _noNetwork.asStateFlow()

    private val smartPlaylists = settingsStore.smartPlaylists.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val hiddenSongs: StateFlow<com.aurora.music.data.HiddenSongs> = kotlinx.coroutines.flow.combine(settingsStore.hiddenSongs, settingsStore.blockedArtists, settingsStore.artistSeparators) { songs, artists, separators ->
        com.aurora.music.data.HiddenSongs(songs, artists, separators) }
        .stateIn(scope, SharingStarted.Eagerly, com.aurora.music.data.HiddenSongs.NONE)
    val smartEngine = SmartPlaylistEngine(playHistory, downloadManager)

    private val artworkHttp = http.newBuilder().connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS).build()
    val artworkRepository = com.aurora.music.data.artwork.ArtworkRepository(java.io.File(appContext.cacheDir, "metadata-artwork"),
        appContext::openUri, com.aurora.music.data.artwork.AndroidArtworkImages,
        offline = { offlineToggle || !networkUp }, enabled = { settingsStore.artworkLookupEnabled.first() },
        separators = { settingsStore.artistSeparators.first() },
        client = com.aurora.music.data.artwork.CoverArtClient(artworkHttp), http = artworkHttp, signed = serverMedia::sign)
    val coverThumbnails = com.aurora.music.data.artwork.CoverThumbnails(java.io.File(appContext.cacheDir, "cover-thumbnails"), artworkRepository)
    val animatedCovers = AnimatedCovers(appContext, settingsStore, scope)
    val storage by lazy { StorageInventory(appContext, this, downloadsDir) }

    val repository: MusicRepository = MusicRepository(
        backendProvider = { backend },
        downloadManager = downloadManager,
        offlineProvider = { offlineFlag },
        currentServerIdProvider = { currentServerId() },
        smartPlaylistsProvider = { smartPlaylists.value },
        smartEngine = smartEngine,
        cachedSongsProvider = { audioCache.songs.value },
        coverUrl = com.aurora.music.data.artwork.ArtworkUrls::cover,
        likeSourcesProvider = { likeAccounts.of(backend, settingsStore.savedSessions.first()) },
        trackChoices = trackChoices,
        hiddenSongs = { hiddenSongs.value },
        mixes = { madeForYou.detail(it) },
        ownPlaylists = localStore,
        onPlaylistDeleted = { account, id -> settingsStore.setPlaylistAutoDownload(account, id, false) },
        localPlaybackCopy = ::localCopy,
        unsentPlaces = unsentPlaces,
        serversLeftOut = { sessions.serversLeftOut },
        keptWhole = { audioCache.holds(it) },
        outside = { everySource.outside(it) },
        playlistCovers = playlistCovers,
    )

    // everything explore reads, also what the library leaves out
    private val everySource by lazy { EverySource({ backend }, { savedSessions.value }, { backends.build(localMergeSession) }, ::accountSource) }
    private fun sourceOf(id: String) = everySource.outside(id) ?: backend

    val explore by lazy { com.aurora.music.explore.Explore(repository, everySource, playHistory, java.io.File(appContext.filesDir, "explore.json"), ::detailedSkips) }

    val related by lazy { com.aurora.music.explore.Related(repository, everySource, { explore.state.value }) }

    val dig by lazy {
        com.aurora.music.explore.Dig(repository, everySource, playHistory, java.io.File(appContext.filesDir, "dig.json"),
            AndroidSongEar(appContext, { asked -> !offlineFlag && networkUp && !dataSaver && (asked || onWifi) }, ::readableAudio) { lyricsRepository.lyricsFor(it) },
            com.aurora.music.data.remote.YouTubeMusicIndex(com.aurora.music.data.remote.YouTubeMusicClient(null, http)), { explore.state.value })
    }

    private val scheduledPlaylistJob = java.util.concurrent.atomic.AtomicReference<Job?>(null)
    private fun playlistDownloadsAllowed() = (hasVisibleActivity() || scheduledPlaylistJob.get()?.isActive == true) &&
        playlistNetworkAllowed.value == true && powerManager?.isPowerSaveMode != true

    val playlistAutoDownloads = PlaylistAutoDownloads(scope, settingsStore, repository, { backend },
        ::playlistDownloadsAllowed, appRefreshAllowed = hasVisibleActivity)

    internal suspend fun runPlaylistDownloadJob() {
        if (!sessionReady.filterNotNull().first() || !playlistNetworkAllowed.filterNotNull().first()) return
        if (powerManager?.isPowerSaveMode == true) return
        // Cancellation closes the permit immediately, even if a provider is still returning from I/O.
        val job = currentCoroutineContext().job
        scheduledPlaylistJob.set(job)
        try {
            val tracks = playlistAutoDownloads.refreshNow()
            downloadManager.states.first { states ->
                tracks.none { id -> states[id] is DownloadState.Queued || states[id] is DownloadState.Downloading }
            }
        } finally {
            scheduledPlaylistJob.compareAndSet(job, null)
        }
    }

    val madeForYou by lazy {
        com.aurora.music.foryou.MadeForYou(repository, playHistory, java.io.File(appContext.filesDir, "made-for-you.json"),
            { currentAccountKey() }, settingsStore.uiPrefs.map { com.aurora.music.foryou.mixKinds(it.hiddenHomeSections) },
            settingsStore.mixSnapshots, { id, playlist -> settingsStore.setMixLiked(id, playlist) }, { settingsStore.keepMixLikes(it) },
            { it.mixName() }, { sonicStore.snapshot() }, ::detailedSkips)
    }

    val historyImporter by lazy {
        HistoryImporter(playHistory, repository, { listeningDetails }, { settingsStore.insightsPrefs.first().enabled }, { madeForYou.invalidate(); explore.invalidate(); dig.recheck() })
    }

    /** Copying playlists, likes, history and more to and from another aurora. */
    val deviceCopies by lazy {
        val stores = com.aurora.music.data.copying.CopyStores(localLibrary, localStore, playHistory, { listeningDetails }, guestLikes, trackChoices, settingsStore,
            { settingsStore.insightsPrefs.first().enabled }, covers = playlistCovers, dressed = repository::coverArrived) { ids -> sessions.reloadLibrary(); madeForYou.invalidate(); explore.invalidate(); dig.recheck(); repository.copiedPlaylists.emit(ids) }
        com.aurora.music.data.copying.DeviceCopies({ stores }, java.io.File(appContext.cacheDir, "aurora-copy"), scope, com.aurora.music.playback.network.endpoint.RendererTrustStore(appContext)) { android.os.Build.MODEL }
            .also { copies -> scope.launch { copies.trust.changes.drop(1).collect { networkOutput.reloadPaired() } } }
    }

    /** Recordings of what the app does, and its own log, to look at or hand to somebody who can help. */
    val diagnostics by lazy {
        com.aurora.music.diagnostics.DiagnosticDesk(java.io.File(appContext.noBackupFilesDir, "diagnostics"), appLogOf(appContext), scope, settingsStore) { deviceFacts(appContext) }.also { desk ->
            desk.probes += com.aurora.music.diagnostics.DiagnosticDesk.shared(offline, sourceErrors, downloadManager.states) { signalPath.value }
            desk.probes += com.aurora.music.diagnostics.DiagnosticProbes.changes(com.aurora.music.diagnostics.DiagnosticArea.NETWORK, connection) { "connection: ${network(appContext)}" }
            desk.probes += appProbes()
        }
    }

    /** Files what a diagnostic left behind that Aurora did not survive. */
    fun recoverDiagnostics() { scope.launch(Dispatchers.IO) { diagnostics.recorder.recover() } }

    private suspend fun detailedSkips(since: Long): Map<String, Int> {
        if (!settingsStore.insightsPrefs.first().enabled) return emptyMap()
        return listeningDetails.plays(since, System.currentTimeMillis()).filter { it.ending == com.aurora.music.data.PlayEnding.SKIPPED }
            .groupingBy { com.aurora.music.foryou.mixTrackKey(it.track.artist, it.track.title) }.eachCount()
    }

    // an oauth spotify login gets a new refresh token each time it renews, so a second copy of it would sign the first one out
    private fun accountSource(session: Session) =
        if (session.type == ServerType.SPOTIFY && session.salt != SpotifyWebBackend.WEB_PLAYER) null else backends.build(session)
    private val likeAccounts = LikeAccounts(::accountSource)

    // the system's network thread asks for this too
    @Synchronized
    private fun recomputeOffline() {
        // local-files mode never needs the network so it's never offline
        val local = backend?.session?.type == ServerType.LOCAL
        offlineFlag = !local && (offlineToggle || !networkUp && !serverAtHome)
        _offline.value = offlineFlag
        _noNetwork.value = !networkUp
    }

    private suspend fun onAccountChanged(session: Session?) {
        recomputeOffline()
        playlistAutoDownloads.refresh()
        downloadManager.resumeDownloads()
        sonicEngine.cancel()
        withContext(Dispatchers.IO) { sonicStore.selectAccount(session?.accountKey().orEmpty()) }
        if (session != null) prefetchLocalIndex()
        if (session != null && settingsStore.sonicAutoAnalyze.first()) sonicEngine.scan(automatic = true)
        madeForYou.recheck()
        explore.recheck()
        dig.recheck()
    }

    private fun forgetAiDjLibrary() { if (aiDjDelegate.isInitialized()) aiDj.forgetLibrary(); madeForYou.invalidate(); explore.invalidate(); dig.recheck() }

    private fun recomputeBitrate() {
        _streamLimit.value = if (onWifi) {
            streamWifi
        } else {
            if (dataSaver) (if (streamCellular == 0) DATA_SAVER_KBPS else minOf(streamCellular, DATA_SAVER_KBPS)) else streamCellular
        }
    }

    // the media store knows no replaygain tags, so the files are asked once somebody wants them
    init {
        scope.launch {
            settingsStore.audioPrefs.map { it.replayGain != 0 }.distinctUntilChanged().collectLatest { wanted ->
                levels.value = wanted
                if (wanted) { localLibrary.ready.first { it }; replayGainScanner.readTags() }
            }
        }
    }

    init {
        runCatching {
            appContext.contentResolver.registerContentObserver(
                android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, mediaStoreObserver)
        }
        scope.launch { followMediaStore() }
        // left by the normal version, and no page here could remove them
        if (com.aurora.music.BuildConfig.FDROID) scope.launch(Dispatchers.IO) {
            java.io.File(appContext.filesDir, "ai-dj-speaker").deleteRecursively()
            listOf(appContext.filesDir, appContext.noBackupFilesDir).flatMap { it.listFiles().orEmpty().toList() }
                .filter { it.isDirectory && "mlkit" in it.name && "translate" in it.name }.forEach { it.deleteRecursively() }
        }
        scope.launch {
            kotlinx.coroutines.flow.combine(playlistNetworkAllowed, offline, libraryReload) { allowed, offline, _ -> allowed == true && !offline }
                .collect { if (it) { playlistAutoDownloads.refresh(); downloadManager.resumeDownloads() } }
        }
        scope.launch {
            kotlinx.coroutines.flow.combine(settingsStore.session, settingsStore.autoDownloadPlaylists,
                settingsStore.offlineMode, settingsStore.mobileDataDownloads, onlyDevice) { session, playlists, offline, mobile, onlyDevice ->
                val account = session?.accountKey()
                when {
                    offline || session == null || onlyDevice || playlists.none { it.account == account } -> null
                    mobile -> JobInfo.NETWORK_TYPE_ANY
                    else -> JobInfo.NETWORK_TYPE_UNMETERED
                }
            }.distinctUntilChanged().collect { PlaylistDownloadJob.update(appContext, it) }
        }
        scope.launch {
            unsentPlaces.deliver(kotlinx.coroutines.flow.combine(offline, sessionReady, playbackReportingAllowed) { offline, ready, allowed ->
                !offline && ready == true && allowed }, repository::playbackReportTarget)
        }
        scope.launch { offline.drop(1).collect { madeForYou.recheck() } }
        scope.launch { madeForYou.warm() }
        scope.launch { runCatching { moveStationLikes(localStore, settingsStore, radioBrowser::byUuids) } }
        scope.launch {
            var first = true
            kotlinx.coroutines.flow.combine(settingsStore.artistSeparators, settingsStore.trackCovers, ::Pair).collect {
                if (!first) {
                    sessions.reloadLibrary()
                }
                first = false
            }
        }
        sessions.start()
        scope.launch {
            settingsStore.playbackPrefs.collect {
                streamWifi = it.streamWifi
                streamCellular = it.streamCellular
                downloadBitrate = it.downloadBitrate
                recomputeBitrate()
            }
        }
        scope.launch {
            settingsStore.offlineMode.collect { offlineToggle = it; recomputeOffline() }
        }
        scope.launch {
            kotlinx.coroutines.flow.combine(noInternet, sessionReady, accountEpoch) { network, ready, _ -> network.takeIf { ready == true } }.collectLatest {
                serverAtHome = false
                recomputeOffline()
                if (it == null) return@collectLatest
                // every connection starts without internet until the system has checked it, and a server may still be starting
                for (wait in HOME_CHECKS_MS) {
                    delay(wait)
                    if (!repository.ownServerAnswers()) continue
                    serverAtHome = true
                    recomputeOffline()
                    break
                }
            }
        }
        scope.launch {
            settingsStore.dataSaver.collect { dataSaver = it; recomputeBitrate() }
        }
        scope.launch {
            var first = true
            settingsStore.mobileDataDownloads.collect { on ->
                mobileDataDownloads = on
                // model downloads stopped for want of wi-fi resume once mobile data is allowed
                if (on && !first) listOfNotNull(aiDjModels, aiDjSpeakerModels, aiDjVoiceModels)
                    .filter { it.state.value == com.aurora.music.ai.DjModelState.Failed(com.aurora.music.ai.DjModelStore.FAIL_WIFI) }
                    .forEach { it.download(canDownload) }
                first = false
            }
        }
        scope.launch {
            settingsStore.haptics.collect { hapticsEnabled = it }
        }
        scope.launch {
            settingsStore.preferLocalSources.collect { on ->
                if (on && !preferLocalSources) localIndexRequested.set(false)
                preferLocalSources = on
                if (on) prefetchLocalIndex()
            }
        }
        scope.launch {
            var known: Set<String>? = null
            kotlinx.coroutines.flow.combine(settingsStore.localFolders, settingsStore.localExcludedFolders, ::Pair).collect { (folders, _) ->
                val added = known?.let { folders - it }.orEmpty()
                val first = known == null
                known = folders
                if (first) return@collect
                val diskPaths = added.filter { it.startsWith("/") }
                if (diskPaths.isNotEmpty()) runCatching { localLibrary.index(diskPaths) }
                if (localLibrary.inUse || folders.isNotEmpty()) {
                    runCatching { localLibrary.refresh() }.onSuccess { sessions.reloadLibrary() }
                }
            }
        }
        scope.launch { runCatching { finishTagEdits() } }
        // by itself a waiting rating is tried again only after up to five minutes
        scope.launch { connection.collect { if (it?.online == true) ratings.flush() } }
        scope.launch {
            settingsStore.alarmPrefs.distinctUntilChanged().collect { com.aurora.music.playback.AlarmScheduler.apply(appContext, it) }
        }
        scope.launch {
            var first = true
            settingsStore.spotifyClientId.distinctUntilChanged().collect { id ->
                spotifyClientIdValue = id
                // rebuild an active spotify backend so token refresh uses the up-to-date client id
                if (!first && backend?.session?.type == ServerType.SPOTIFY) sessions.rebuildBackend()
                first = false
            }
        }
        registerConnectivity()
    }

    private fun registerConnectivity() {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        // require VALIDATED so wifi-without-real-internet counts as offline and we serve downloads, unless the own server is on it
        fun hasInternet(caps: NetworkCapabilities?) = caps != null &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        fun publishConnectivity(online: Boolean, wifi: Boolean) {
            connection.value = Connection(online, wifi)
            recomputeOffline()
            recomputeBitrate()
        }
        fun publishCapabilities(network: Network?, caps: NetworkCapabilities?) {
            publishConnectivity(hasInternet(caps),
                caps?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) } ?: true)
            noInternet.value = network.takeIf { caps != null && !hasInternet(caps) && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) }
        }
        runCatching {
            val network = cm.activeNetwork
            publishCapabilities(network, cm.getNetworkCapabilities(network))
        }
        runCatching {
            val switch = com.aurora.music.data.remote.NetworkSwitch(http.connectionPool)
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) { publishConnectivity(false, onWifi); noInternet.value = null }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    // under a vpn the network stays the same and only what carries it changes
                    switch.on(network to listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_CELLULAR,
                        NetworkCapabilities.TRANSPORT_ETHERNET).filter(caps::hasTransport))
                    publishCapabilities(network, caps)
                }
            })
        }
    }

    suspend fun applySession(session: Session) = sessions.applySession(session)

    suspend fun switchSession(session: Session) = applySession(session)

    suspend fun signOut() = sessions.signOut()

    suspend fun forgetSavedSession(session: Session) {
        settingsStore.removeSavedSession(session)
        if (session.type == ServerType.YOUTUBE_MUSIC) youtubeMusicCredentials.remove(session.token)
        if (session.type == ServerType.SOUNDCLOUD) { backends.forgetSoundCloud(session.token); soundcloudCredentials.remove(session.token) }
        if (session.type == ServerType.APPLE_MUSIC && !session.isGuest) appleMusicCredentials.remove(session.token)
        if (session.type == ServerType.SPOTIFY && session.salt == SpotifyWebBackend.WEB_PLAYER) {
            spotifyCredentials.remove(session.token)
            withContext(Dispatchers.Main) {
                spotifyWeb.reset()
                SpotifyWebPlayer.clearCookies()
            }
        }
        if (!session.isGuest) WebLogin.of(session.type)?.let { forgetWebLogin(it) }
        if (backend?.session?.let { accountKey(it) } == accountKey(session)) signOut()
        if (session.type == ServerType.JELLYFIN) scope.launch { com.aurora.music.data.remote.JellyfinClient.signOut(session, appClientInfo) }
    }

    // the app's browser stays signed in by itself. another account of the service still needs what the bot check knows it by
    private suspend fun forgetWebLogin(site: WebLogin) {
        val others = settingsStore.savedSessions.first().any { it.type == site.type && !it.isGuest }
        withContext(Dispatchers.Main) {
            runCatching {
                if (site == WebLogin.SOUNDCLOUD && !others) soundcloudWriter.signOut()
                site.clear(keep = if (others) setOf(WebLogin.BOT_CHECK_COOKIE) else emptySet())
            }.onFailure { com.aurora.music.util.AppLog.w("Accounts", "The web login could not be cleared", it) }
        }
    }

    private companion object {
        val HOME_CHECKS_MS = longArrayOf(2_000, 20_000, 60_000)
        const val DATA_SAVER_KBPS = 96
        const val MEDIA_STORE_SETTLE_MS = 2500L
    }
}

// large one-off downloads stay on wi-fi unless the user allows mobile data
internal fun downloadAllowed(offline: Boolean, networkUp: Boolean, onWifi: Boolean, mobileData: Boolean) =
    !offline && networkUp && (onWifi || mobileData)
