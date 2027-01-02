package com.aurora.music.desktop

import com.aurora.music.data.remote.AudiobookshelfMediaAccess
import com.aurora.music.data.remote.ServerMediaAccess
import com.aurora.music.data.remote.sessionsOf
import coil3.ImageLoader
import com.aurora.music.R
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import com.aurora.music.data.ThemeStyle
import com.aurora.music.util.AppLog
import com.aurora.music.data.ArtistInfoStore
import com.aurora.music.data.BackupManager
import com.aurora.music.data.DEFAULT_SOURCE_PRIORITY
import com.aurora.music.data.DEFAULT_SQUIG_BASE
import com.aurora.music.data.DEFAULT_SQUIG_TARGET
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.LastfmScrobbler
import com.aurora.music.data.ListenBrainzScrobbler
import com.aurora.music.data.LocalStore
import com.aurora.music.data.LyricsRepository
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MergedBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlayHistoryStore
import com.aurora.music.data.PlaylistAutoDownloads
import com.aurora.music.data.PlaybackReportDispatcher
import com.aurora.music.data.QueueStore
import com.aurora.music.data.RatingCenter
import com.aurora.music.data.RatingMatcher
import com.aurora.music.data.ResumePoints
import com.aurora.music.data.ReplayGainStore
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SmartPlaylistEngine
import com.aurora.music.data.SourceLocalizer
import com.aurora.music.data.SquigEqRepository
import com.aurora.music.data.accountKey
import com.aurora.music.data.keepingOldValues
import com.aurora.music.data.artwork.ArtworkRepository
import com.aurora.music.data.artwork.ArtworkUrls
import com.aurora.music.data.container.BackendFactory
import com.aurora.music.data.container.SessionCoordinator
import com.aurora.music.data.isRadio
import com.aurora.music.data.radioStream
import com.aurora.music.data.remote.ArtistInfoClient
import com.aurora.music.data.remote.AuroraHttp
import com.aurora.music.data.remote.ClientInfo
import com.aurora.music.data.remote.ListenBrainzClient
import com.aurora.music.data.remote.MetaBrainzAuth
import com.aurora.music.data.remote.MusicBrainzRatings
import com.aurora.music.data.remote.RatingLookup
import com.aurora.music.data.remote.SquigClient
import com.aurora.music.desktop.auth.AccountAuthenticator
import com.aurora.music.desktop.library.FolderLibrary
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.desktop.platform.DesktopSettings
import com.aurora.music.desktop.platform.SkiaArtworkImages
import com.aurora.music.desktop.platform.VolumeKeys
import com.aurora.music.desktop.platform.desktopClientInfo
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.desktop.platform.desktopImageLoader
import com.aurora.music.desktop.platform.openDesktopUri
import com.aurora.music.desktop.platform.preferencesStore
import com.aurora.music.desktop.platform.protectedPreferencesStore
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.localization.mixName
import com.aurora.music.model.Song
import com.aurora.music.playback.VisualizerController
import com.aurora.music.ui.rating.signInPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import com.aurora.music.data.settings.skipsDevice
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.io.InputStream
import java.util.concurrent.TimeUnit

class DesktopContainer(
    val paths: DesktopPaths = DesktopPaths.default(),
    val clientInfo: ClientInfo = desktopClientInfo,
    // what tests put in the place of the internet
    private val web: OkHttpClient? = null,
    private val keyringNotice: com.aurora.music.desktop.platform.KeyringNotice = com.aurora.music.desktop.platform.KeyringNotice(),
) : AutoCloseable {

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val storageScope = CoroutineScope(SupervisorJob(scope.coroutineContext.job) + Dispatchers.IO)
    private val _sourceErrors = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val sourceErrors: SharedFlow<String> = _sourceErrors.asSharedFlow()
    fun report(message: String) { _sourceErrors.tryEmit(message) }

    private fun storedSessions() = runBlocking { settingsStore.savedSessions.first() }
    // every cover asks for the accounts, so they come from memory once they are read
    val serverMedia = ServerMediaAccess({ savedSessions.value.ifEmpty { settingsStore.savedSessions.first() } }) { sessionsOf(backend) }

    val http: OkHttpClient by lazy { (web ?: AuroraHttp.base).newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .addInterceptor(com.aurora.music.data.remote.YouTubeServers())
        .addNetworkInterceptor(AudiobookshelfMediaAccess(::storedSessions)).addNetworkInterceptor(serverMedia)
        .build() }

    init {
        // warms tls off main; must stay below the delegate
        scope.launch(Dispatchers.IO) { http }
        paths.createDirectories()
        paths.moveLegacyQueue()
        com.aurora.music.util.NativeLibraries.loader = com.aurora.music.desktop.natives.NativeLoader::load
    }

    private val storedSettings = protectedPreferencesStore(paths.settingsFile, storageScope)
    val settingsStore = SettingsStore(storedSettings, paths.roaming, paths.staging, ::tellNotSaved)
    private val savedSessions = settingsStore.savedSessions.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val desktopSettings = DesktopSettings(preferencesStore(paths.desktopSettingsFile, storageScope).keepingOldValues(::tellNotSaved))

    // following the playing cover is a look too: without a stored theme it was chosen for aurora classic, so that one stays
    suspend fun keepFollowedLook() {
        if (!desktopSettings.accentFollowsPlaying.first()) return
        val style = intPreferencesKey("ui_theme_style")
        runCatching { storedSettings.edit { if (it[style] == null && it[booleanPreferencesKey("ui_theme_lights")] != true) it[style] = ThemeStyle.AURORA } }
            .onFailure { AppLog.w("DesktopContainer", "The look was not kept", it) }
    }

    private fun tellNotSaved() {
        _sourceErrors.tryEmit(appString(R.string.settings_not_saved))
    }

    val playbackReportingAllowed: StateFlow<Boolean> = combine(settingsStore.playbackPrefs, settingsStore.privateSession) { prefs, private ->
        prefs.scrobble && !private
    }.stateIn(scope, SharingStarted.Eagerly, false)
    val playbackReports = PlaybackReportDispatcher(scope, allowed = { playbackReportingAllowed.value }) {
        _sourceErrors.tryEmit(appString(R.string.playback_history_sync_failed))
    }

    val playHistory = PlayHistoryStore(paths.roaming)
    // machine-local, never in the roaming profile
    val listeningDetails by lazy { com.aurora.music.data.JsonLinesDetailedListeningStore(java.io.File(paths.local, "listening_details.jsonl"), com.aurora.music.desktop.platform.HostPlatform.name.lowercase(java.util.Locale.ROOT)) }
    val queueStore = QueueStore(paths.local)
    val resumePoints = ResumePoints(paths.local)
    private val unsentPlaces = com.aurora.music.data.UnsentPlaces(paths.local)
    val replayGainStore = ReplayGainStore(paths.roaming)
    val artistInfoStore = ArtistInfoStore(paths.roaming)
    val artistInfoClient by lazy { ArtistInfoClient(http) }
    private val geniusClient by lazy { com.aurora.music.data.remote.GeniusClient(http) }
    val genius by lazy { com.aurora.music.data.GeniusMeanings(geniusClient, com.aurora.music.data.GeniusStore(java.io.File(paths.cache, com.aurora.music.data.GENIUS_CACHE))) }
    val radioBrowser by lazy { com.aurora.music.data.remote.RadioBrowserClient(http) }
    val podcastClient by lazy { com.aurora.music.data.remote.PodcastClient(http) }
    val tagEditor = com.aurora.music.desktop.library.TagEditor()
    val musicBrainz by lazy { com.aurora.music.data.remote.MusicBrainzClient(http) }
    private val acoustIdKey = settingsStore.acoustIdKey.stateIn(scope, SharingStarted.Eagerly, "")
    val acoustId by lazy { com.aurora.music.data.remote.AcoustIdClient(apiKeyProvider = { acoustIdKey.value }, base = http) }
    internal val localStore = LocalStore(paths.roaming)
    val listeningLevels = com.aurora.music.data.listening.ListeningLevelStore(java.io.File(paths.local, "listening_levels.json"), settingsStore.processingRoutes)
    // edits that were not saved yet, for pages that come back
    val tuningDrafts = com.aurora.music.data.tuning.TuningDrafts()
    var separatorsDraft: com.aurora.music.data.ArtistSeparators? = null
    val backupManager = BackupManager(settingsStore, localStore, playHistory, paths.roaming, paths.cache, listeningLevels, { folderLibrary }) {
        listOf(guestLikes, trackChoices, resumePoints, playlistCovers, com.aurora.music.data.SavedMixes(java.io.File(paths.local, "mixes")), ratings.saved)
    }

    val folderLibrary = FolderLibrary(paths.library, folders = { desktopSettings.musicFolders.first() }, fileUri = ::desktopFileUri,
        scope = scope, gainProvider = replayGainStore::gainsFor, separatorsProvider = { settingsStore.artistSeparators.first() })

    val loudnessScanner = com.aurora.music.playback.loudness.LoudnessScanner(scope, java.util.concurrent.Executors.newSingleThreadExecutor {
        Thread(it, "aurora-loudness").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }.asCoroutineDispatcher(), replayGainStore, com.aurora.music.desktop.library.LoudnessFiles(folderLibrary))

    val authenticator = AccountAuthenticator(clientInfo)

    // streaming services sign in through the embedded browser; their logins stay encrypted on this pc
    val youtubeMusicCredentials = com.aurora.music.desktop.platform.WebCredentials.youtubeMusic(paths.local)
    val spotifyCredentials = com.aurora.music.desktop.platform.WebCredentials.spotify(paths.local)
    val soundcloudCredentials = com.aurora.music.desktop.platform.WebCredentials.soundcloud(paths.local)
    val appleMusicCredentials = com.aurora.music.desktop.platform.WebCredentials.appleMusic(paths.local)
    val soundcloudWriter = com.aurora.music.desktop.web.SoundCloudWebWriter()
    private val soundcloudPendingLikes = com.aurora.music.data.SoundCloudPendingLikes(paths.local)
    val guestLikes = com.aurora.music.data.GuestLikes(paths.local)
    internal val playlistCovers = com.aurora.music.data.PlaylistCovers(paths.local, ::desktopFileUri)
    val spotifyWeb = com.aurora.music.desktop.web.SpotifyWebBridge(java.io.File(paths.local, "web"))
    val trackChoices = com.aurora.music.data.TrackChoices(paths.local)
    private val youTubeLookup = settingsStore.playbackPrefs.map { it.youTubeLookup }
        .stateIn(scope, SharingStarted.Eagerly, com.aurora.music.data.YouTubeLookupChoice.TONEARM)
    private val connectionLosses = com.aurora.music.data.remote.LossWatch()
    val youtubeResolver by lazy {
        com.aurora.music.desktop.youtube.YoutubeResolver(http.newBuilder().apply { interceptors().add(0, connectionLosses) }.build(), { youTubeLookup.value }) { trackChoices.matchFor(it)?.youtubeId }
    }

    init {
        com.aurora.music.desktop.web.Chromium.configure(java.io.File(paths.local, "chromium"))
    }

    val soundCloudSyncStatuses get() = soundcloudPendingLikes.syncStatuses
    suspend fun verifySoundCloud(session: Session): Boolean = (backends.build(session) as? com.aurora.music.data.SoundCloudBackend)?.verify() == true

    // adds the songs liked while signed out to the account that took the guest's place
    suspend fun acceptsGuestLikes(session: Session): Boolean = runCatching { backends.build(session)?.acceptsLikes() == true }.getOrDefault(false)

    suspend fun moveGuestLikes(session: Session): Int = backends.build(session)?.let { account ->
        guestLikes.moveTo(account) { old, id -> playlistCovers.moved(old, id, account) }
    } ?: 0
    // followed artists, on each service where it can keep them; the local player pulls them with likes
    val follows by lazy {
        com.aurora.music.data.Follows(CoroutineScope(SupervisorJob(scope.coroutineContext.job) + Dispatchers.Main.immediate), repository,
            settingsStore.followedArtists) { a, on -> settingsStore.setArtistFollowed(a, on) }
    }
    // follows aurora kept for an account move to it once its service can keep them
    suspend fun keepsFollows(session: Session): Boolean = runCatching { backends.build(session)?.followsOnServer("") == true }.getOrDefault(false)
    suspend fun moveFollows(session: Session, waiting: List<com.aurora.music.data.FollowedArtist>): Int =
        backends.build(session)?.let { target -> com.aurora.music.data.moveFollows(target, waiting) { settingsStore.setArtistFollowed(it, false) } } ?: 0

    // likes the account took but its service hasn't accepted yet
    fun guestLikesHeld(session: Session): Int = if (session.type == com.aurora.music.data.ServerType.SOUNDCLOUD) soundCloudWaiting(session) else 0
    fun soundCloudWaiting(session: Session): Int = soundcloudPendingLikes.waiting(session.userId)

    val playlistImporter by lazy { com.aurora.music.data.PlaylistImporter(repository, com.aurora.music.data.PlaylistLinks(http), backends::catalogue) }

    // soundcloud previews and drm-only tracks play from a youtube match instead
    private fun soundCloudOrMatch(song: Song): com.aurora.music.desktop.audio.ResolvedStream? {
        val id = song.streamUrl.substringAfterLast('/').substringBefore('?').takeIf { it.matches(Regex("[0-9]+")) } ?: return null
        runCatching { runBlocking { soundcloudSource()?.playbackUrl(id) } }.getOrNull()?.let { return com.aurora.music.desktop.audio.ResolvedStream(it) }
        val query = java.net.URLEncoder.encode("${song.title} ${song.artist}".trim(), "UTF-8")
        return youtubeResolver.resolveSentinel("aurora-yt://sc$id?q=$query&dur=${song.durationSec}")?.let(::fromYouTube)
    }

    private fun fromYouTube(url: String) = com.aurora.music.desktop.audio.ResolvedStream(url, userAgent = com.aurora.music.desktop.youtube.YoutubeResolver.USER_AGENT)

    // tonearm looks at the other sources, so it is what this needs
    private val bestStreams = settingsStore.playbackPrefs.map { it.bestStreams && it.youTubeLookup == com.aurora.music.data.YouTubeLookupChoice.TONEARM }
        .stateIn(scope, SharingStarted.Eagerly, false)
    private val bestCopy by lazy { com.aurora.music.data.BestCopy(http, ::soundcloudSource, { bestStreams.value }, { maxBitrate }) }

    // full soundcloud copies a matched track can play instead of its youtube video; null without a soundcloud source
    suspend fun soundcloudMatches(query: String): List<Song>? = soundcloudSource()?.fullTracks(query)

    private suspend fun soundcloudSource() = backend as? com.aurora.music.data.SoundCloudBackend
        ?: backends.catalogue(ServerType.SOUNDCLOUD) as? com.aurora.music.data.SoundCloudBackend
    private val preferSoundCloud = settingsStore.playbackPrefs.map { it.preferSoundCloud }.stateIn(scope, SharingStarted.Eagerly, false)
    private val soundcloudStandIn by lazy {
        com.aurora.music.data.SoundCloudStandIn(::soundcloudSource, relaxed = { catalogueMatch.value.relaxed }, preferred = { preferSoundCloud.value && !bestStreams.value })
    }

    private val audioCacheDelegate = lazy { com.aurora.music.desktop.audio.AudioCache(java.io.File(paths.cache, "audio-streams"), http, settingsStore, offline = { offlineFlag || sessions.serversLeftOut }, best = { bestStreams.value }) }
    val audioCache by audioCacheDelegate

    val pinnedPlayback: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    val streamResolver = com.aurora.music.desktop.audio.StreamResolver { queued ->
        // a queue from another day still has the quality chosen then
        val song = repository.refreshed(queued)
        (if (song.id in pinnedPlayback) null else localCopy(song))?.let { com.aurora.music.desktop.audio.StreamResolver.Default.resolve(it) }
            ?: (ownCopy(song) ?: available(song)).let { audioCache.resolve(it) { resolveUpstream(it) } }
    }

    // a song that can't play from its own source takes the one on another of your servers before a match on youtube
    private fun ownCopy(song: Song): Song? {
        if (!com.aurora.music.data.StandIn.isOne(song) || song.id in pinnedPlayback) return null
        if (com.aurora.music.data.TrackChoices.matchKey(song.streamUrl)?.let(trackChoices::matchFor) != null) return null
        return runCatching { runBlocking { repository.playbackCandidates(song) } }.getOrNull()?.firstOrNull()
    }

    // a download deleted while its song was queued streams again
    private fun available(song: Song): Song = if (song.streamUrl.startsWith("file:")) sourceLocalizer.withDownload(song, backend, maxBitrate) else song

    // a song's audio for offline work like analysis or comparison: the cached file when there is one, never filling the cache
    fun sourceFor(song: Song): com.aurora.music.desktop.audio.ResolvedStream = audioCache.local(song) ?: audioCache.checked(song, resolveUpstream(song))

    private fun resolveUpstream(song: Song): com.aurora.music.desktop.audio.ResolvedStream {
        val url = song.streamUrl.trim()
        return when {
            AudiobookshelfMediaAccess.marked(url) -> audioCache.authenticatedStream(url)
            song.isRadio() -> com.aurora.music.desktop.audio.StreamResolver.Default.resolve(song.copy(streamUrl = http.radioStream(url)))
            url.startsWith("aurora-yt:") -> runBlocking {
                val chosen = com.aurora.music.data.TrackChoices.matchKey(url)?.let(trackChoices::matchFor)
                suspend fun own() = soundcloudStandIn.play(song, { youtubeResolver.resolveSentinel(url)?.let(::fromYouTube) }, chosen?.soundcloudTrack) {
                    com.aurora.music.desktop.audio.ResolvedStream(it)
                }
                if (chosen != null || song.id in pinnedPlayback) own()
                else bestCopy.play(song, ::own) { com.aurora.music.desktop.audio.ResolvedStream(it.urls.first()) }
            } ?: throw unplayable("www.youtube.com", appString(R.string.stand_in_skipped, song.title))
            url.startsWith("aurora-sc:") -> runBlocking {
                if (song.id in pinnedPlayback) soundCloudOrMatch(song)
                else bestCopy.play(song, { soundCloudOrMatch(song) }, { youtubeResolver.resolveRecording(song)?.let(::fromYouTube) }) {
                    com.aurora.music.desktop.audio.ResolvedStream(it.urls.first())
                }
            }
                ?: throw unplayable("api-v2.soundcloud.com", "SoundCloud could not play ${song.title}")
            // ffmpeg opens it itself
            else -> com.aurora.music.desktop.audio.StreamResolver.Default.resolve(song.copy(streamUrl = serverMedia.signed(url)))
        }
    }

    // the lookups find nothing without a network either; with the lost connection as the cause the player waits for the song
    private fun unplayable(host: String, message: String) =
        java.io.IOException(message, runCatching { java.net.InetAddress.getByName(host) }.exceptionOrNull())

    private val squigBase = settingsStore.squigBaseUrl.stateIn(scope, SharingStarted.Eagerly, DEFAULT_SQUIG_BASE)
    private val squigTarget = settingsStore.squigTarget.stateIn(scope, SharingStarted.Eagerly, DEFAULT_SQUIG_TARGET)
    val squigEq by lazy { SquigEqRepository(SquigClient(http), baseProvider = { squigBase.value }, targetProvider = { squigTarget.value }) }

    @Volatile private var maxBitrate: Int = 0
    @Volatile private var downloadBitrate: Int = 0
    @Volatile private var preferLocalSources: Boolean = true
    private val sourcePriority = settingsStore.sourcePriority.stateIn(scope, SharingStarted.Eagerly, DEFAULT_SOURCE_PRIORITY)
    @Volatile private var offlineToggle: Boolean? = null
    @Volatile private var offlineFlag: Boolean = false
    private val lrclibEnabled = settingsStore.lrclibEnabled.stateIn(scope, SharingStarted.Eagerly, true)
    private val smartPlaylists = settingsStore.smartPlaylists.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val hiddenSongs: StateFlow<com.aurora.music.data.HiddenSongs> = kotlinx.coroutines.flow.combine(settingsStore.hiddenSongs, settingsStore.blockedArtists, settingsStore.artistSeparators) { songs, artists, separators ->
        com.aurora.music.data.HiddenSongs(songs, artists, separators) }
        .stateIn(scope, SharingStarted.Eagerly, com.aurora.music.data.HiddenSongs.NONE)
    private val localMergeSession = AccountAuthenticator.LOCAL_SESSION

    @Volatile
    var backend: MediaBackend? = null
        private set

    private fun currentServerId(): String = backend?.session?.server ?: ""

    private fun openDownloadSource(uri: String): InputStream? = ArtworkUrls.decode(uri)?.let { request ->
        runCatching { runBlocking { artworkRepository.open(request) { it.readBytes() } } }.getOrNull()?.inputStream()
    } ?: openDesktopUri(uri)

    private val downloadsAllowed = settingsStore.offlineMode.map<Boolean, Boolean?> { !it }.stateIn(scope, SharingStarted.Eagerly, null)

    val downloadManager: DownloadManager = DownloadManager(
        paths.downloads, ::desktopFileUri, ::openDownloadSource,
        httpProvider = { http },
        streamUrlProvider = { id, bitrate, lossless -> sourceOf(id)?.streamUrl(id, bitrate, lossless) },
        downloadBitrateProvider = { downloadBitrate },
        currentServerIdProvider = { currentServerId() },
        resolveSentinel = { sentinel, refused ->
            refused?.let(youtubeResolver::forget)
            listOfNotNull(connectionLosses.orThrow { youtubeResolver.resolveSentinel(sentinel) })
        },
        playbackSourceProvider = { song -> sourceOf(song.id)?.playbackSourceIdentity(song) },
        playbackCollectionProvider = { kind, id, name -> repository.playbackCollectionIdentity(kind, id)?.copy(name = name) },
        downloadUrlResolverProvider = { backend?.let { source -> { id, bitrate, lossless -> (everySource.outside(id) ?: source).downloadUrl(id, bitrate, lossless) } } },
        automaticDownloadsAllowed = { source -> backend === source && playlistDownloadsAllowed() },
        copyCached = { uri, file, progress -> audioCache.copyTo(uri, file, progress) },
        networkAllowed = { downloadsAllowed },
        formerAccount = { former, current -> com.aurora.music.data.formerAccount(savedSessions.value, former, current) },
    )

    private val catalogueMatch = settingsStore.catalogueMatch.stateIn(scope, SharingStarted.Eagerly, com.aurora.music.data.CatalogueMatchPrefs())

    private val sourceLocalizer = SourceLocalizer(localMergeSession, downloadManager,
        preferLocal = { preferLocalSources }, priority = { sourcePriority.value },
        isLocalUrl = { it.startsWith("file:") }, findLocal = folderLibrary::findMatch,
        catalogueMatch = { catalogueMatch.value })

    private val backends = BackendFactory(clientInfo, settingsStore, sourceLocalizer, folderLibrary, localStore, localMergeSession,
        soundcloudPendingLikes, guestLikes = guestLikes, http = { http }, maxBitrate = { maxBitrate },
        youtubeMusicLogin = { youtubeMusicCredentials.read(it) }, saveYoutubeMusicLogin = { token, login -> youtubeMusicCredentials.update(token, login) },
        signatureTimestamp = { youtubeResolver::signatureTimestamp },
        spotifyWeb = { cookie -> spotifyWeb.account(cookie) }, spotifyLogin = { spotifyCredentials.read(it) },
        soundcloudLogin = { soundcloudCredentials.read(it) }, appleMusicLogin = { appleMusicCredentials.read(it) }, saveSoundcloudLogin = { token, login -> soundcloudCredentials.update(token, login) },
        soundcloudBrowser = { soundcloudWriter }, reportError = { session, message -> if (sessions.isActive(session)) _sourceErrors.tryEmit(message) },
        eligible = AccountAuthenticator::supports, youtubeComments = { youtubeResolver::comments })

    val smartEngine = SmartPlaylistEngine(playHistory, downloadManager)

    val lastfm = LastfmScrobbler(settingsStore, scope, queueFile = java.io.File(paths.local, "lastfm_scrobbles.json"))
    val listenBrainz = ListenBrainzScrobbler(settingsStore, scope, ListenBrainzClient(web), java.io.File(paths.local, "listenbrainz_scrobbles.json")) { ratings.listenerSignedIn() }

    val musicBrainzLogin = MetaBrainzAuth(settingsStore, scope, mark = null, page = ::signInPage, client = web)
    private val ratingMatcher by lazy { RatingMatcher(RatingLookup(web ?: AuroraHttp.base)) }
    val ratings by lazy {
        RatingCenter(paths.local, scope, musicBrainzLogin, settingsStore.listenBrainz,
            { ratingMatcher.find(it) }, ratingMatcher::search,
            { if (web == null) MusicBrainzRatings(login = it) else MusicBrainzRatings(web, it) }, ListenBrainzClient(web), settingsStore.musicBrainzSend,
            serverIds = { repository.withServerIds(it) }, serverOf = { everySource.serverOf(it) }, device = folderLibrary)
    }
    val musicBrainzConnect = com.aurora.music.ui.rating.MusicBrainzConnect(musicBrainzLogin, scope, settingsStore) { ratings.signedIn() }
    // reads its files before a menu needs them, and sends what still waits
    init { scope.launch(Dispatchers.IO) { ratings } }
    init { scope.launch { if (keyringNotice.isDueAfter(settingsStore.musicBrainz)) report(appString(R.string.keyring_missing)) } }

    val visualizer = VisualizerController(scope)
    val volumeKeys = VolumeKeys()
    val placesStore = com.aurora.music.desktop.platform.PlacesStore(paths.local)
    val sonicStore = com.aurora.music.data.SonicStore(paths.local)
    val autoEqController = com.aurora.music.data.AutoEqController(settingsStore, scope)
    val mixAnalyzer by lazy {
        com.aurora.music.mix.MixAnalyzer(paths.local, ::sourceFor) { account, id, vector -> sonicStore.put(id, vector, account) }
    }
    val mixController = com.aurora.music.mix.MixController()
    val mixControls = com.aurora.music.desktop.player.MixControls(mixController, scope)
    val animatedCovers = com.aurora.music.data.AnimatedCovers(settingsStore, scope)
    val youTubeDownloader by lazy {
        com.aurora.music.desktop.youtube.YouTubeDownloader(youtubeResolver, { settingsStore.youTubeDownloadPrefs.first() }, http,
            java.io.File(paths.cache, "youtube-downloads"), { youTubeDownloadFolder }, onSaved = { saved ->
            val folder = saved.parentFile.canonicalFile
            val folders = desktopSettings.musicFolders.first().map { java.io.File(it).canonicalFile }
            if (folders.none { folder.startsWith(it) }) desktopSettings.addMusicFolder(folder.path) else folderLibrary.refresh()
        })
    }
    val storage by lazy { com.aurora.music.data.StorageInventory(this) }
    val youTubeDownloadFolder: java.io.File get() = java.io.File(System.getProperty("user.home"), "Music${java.io.File.separator}Aurora")
    val appUpdater by lazy { com.aurora.music.desktop.updates.DesktopUpdater(http, java.io.File(paths.cache, "updates"),
        com.aurora.music.desktop.platform.BuildInfo.VERSION_NAME, com.aurora.music.desktop.platform.HostPlatform.isWindows) }
    val companionVideo by lazy { com.aurora.music.desktop.video.CompanionVideo({ youtubeResolver }, { repository.canvasUrl(it) }, ::sourceFor,
        { http }, java.io.File(paths.cache, "canvas")) }
    val mixStore = com.aurora.music.mix.MixStore(paths.local)
    val stemSeparator by lazy { com.aurora.music.mix.StemSeparator(paths.local, paths.cache, ::sourceFor) }
    val mixService by lazy { com.aurora.music.desktop.audio.mix.MixService(mixController, settingsStore, { song -> if (song.streamUrl.startsWith("file:")) com.aurora.music.desktop.audio.ResolvedStream(song.streamUrl) else streamResolver.resolve(song) }, scope, { _sourceErrors.tryEmit(it) }) }
    val sonicEngine by lazy {
        com.aurora.music.data.SonicEngine(sonicStore, { repository.allLibrarySongs(cap = Int.MAX_VALUE) },
            { settingsStore.session.first()?.accountKey().orEmpty() }, mixAnalyzer, libraryKey = { offline.value to libraryReload.value })
    }
    val aiDjModels by lazy { com.aurora.music.ai.DjModelStore(java.io.File(paths.local, "ai-dj-model"), http) }
    private val aiDjLlm by lazy { com.aurora.music.ai.LocalLlm({ aiDjModels.model() }, (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 8)) }
    val aiDjMemory by lazy { com.aurora.music.ai.DjMemory(java.io.File(paths.local, "ai-dj-memory.json")) }
    private val aiDjDelegate = lazy {
        com.aurora.music.ai.DjEngine(repository, playHistory, aiDjLlm, { aiDjModels.state.value == com.aurora.music.ai.DjModelState.Ready },
            { sonicStore.snapshot() }, { seed, count, pool -> if (sonicStore.get(seed.id) != null) sonicEngine.buildRadio(seed, count, pool) else emptyList() }, aiDjMemory)
    }
    val aiDj by aiDjDelegate
    fun downloadAiDjModel() = aiDjModels.download()
    suspend fun deleteAiDjModel() = aiDjModels.delete { aiDjLlm.release() }
    val aiDjVoiceModels by lazy { com.aurora.music.ai.DjModelStore(java.io.File(paths.local, "ai-dj-voice"), http, com.aurora.music.ai.DjModelStore.WHISPER) }
    private val aiDjWhisper by lazy { com.aurora.music.ai.LocalWhisper({ aiDjVoiceModels.model() }, (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 8)) }
    val aiDjSpeakerModels by lazy { com.aurora.music.ai.DjModelStore(java.io.File(paths.local, "ai-dj-speaker"), http, com.aurora.music.ai.DjModelStore.SPEAKER) }
    private val aiDjSpeaker by lazy { com.aurora.music.ai.DjSpeaker({ aiDjSpeakerModels.model() }, (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 8)) }
    val aiDjVoice by lazy { com.aurora.music.desktop.platform.DesktopDjVoice(paths.cache, aiDjSpeaker) { settingsStore.aiDjSpoken.first() } }
    fun downloadAiDjSpeakerModel() = aiDjSpeakerModels.download()
    suspend fun deleteAiDjSpeakerModel() = aiDjSpeakerModels.delete { aiDjSpeaker.release() }
    val aiDjEars by lazy {
        com.aurora.music.ai.WhisperEars(com.aurora.music.desktop.platform.DesktopDjMic(), aiDjWhisper) { com.aurora.music.localization.AppStrings.locale.language }
    }
    fun downloadAiDjVoiceModel() = aiDjVoiceModels.download()
    suspend fun deleteAiDjVoiceModel() = aiDjVoiceModels.delete { aiDjWhisper.release() }
    val mapTiles by lazy { com.aurora.music.ui.components.MapTiles(java.io.File(paths.cache, "map-tiles"), http) }
    // the local discord account, null while the discord app isn't running
    val discordUser = MutableStateFlow<String?>(null)
    private val discordDelegate = lazy { com.aurora.music.data.DiscordRpc(settingsStore, scope, discordUser) { url -> com.aurora.music.desktop.player.artworkBytes(url, http, artworkRepository) } }
    val discord by discordDelegate

    val lyricsFonts = com.aurora.music.data.LyricsFonts(java.io.File(paths.local, com.aurora.music.data.LyricsFonts.FOLDER))
    val savedLyrics by lazy { com.aurora.music.search.SavedLyrics(java.io.File(paths.cache, com.aurora.music.search.SAVED_LYRICS)) }
    val librarySearch by lazy { com.aurora.music.search.LibrarySearch(repository, savedLyrics, { geniusClient }, scope, epoch = { accountEpoch.value to libraryReload.value }, maxBitrate = { maxBitrate }) }

    val lyricsRepository by lazy {
        LyricsRepository(backendProvider = { backend }, lrclibEnabledProvider = { lrclibEnabled.value },
            separatorsProvider = { settingsStore.artistSeparators.first() },
            orderProvider = { settingsStore.lyricsSources.first() },
            spotifyAllowed = { type -> settingsStore.mergeFeatures.first().lyricsFor(type) },
            appleAllowed = { type -> settingsStore.mergeFeatures.first().appleLyricsFor(type) },
            onFound = savedLyrics::add,
            http = http.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build())
    }

    val artworkRepository by lazy {
        val artworkHttp = http.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
        ArtworkRepository(paths.artwork, ::openDesktopUri, SkiaArtworkImages,
            offline = { offlineToggle == true }, enabled = { settingsStore.artworkLookupEnabled.first() },
            separators = { settingsStore.artistSeparators.first() },
            client = com.aurora.music.data.artwork.CoverArtClient(artworkHttp), http = artworkHttp, signed = serverMedia::sign)
    }
    // keeps the startup trim, the storage page reads its total once
    init { scope.launch(Dispatchers.IO) { artworkRepository } }

    val coverThumbnails by lazy { com.aurora.music.data.artwork.CoverThumbnails(paths.thumbnails, artworkRepository) }
    private val imageLoaderDelegate = lazy { desktopImageLoader(paths.images, http, artworkRepository, coverThumbnails) }
    val imageLoader: ImageLoader by imageLoaderDelegate

    val repository: MusicRepository = MusicRepository(
        backendProvider = { backend },
        downloadManager = downloadManager,
        offlineProvider = { offlineFlag },
        currentServerIdProvider = { currentServerId() },
        smartPlaylistsProvider = { smartPlaylists.value },
        smartEngine = smartEngine,
        coverUrl = ArtworkUrls::cover,
        cachedSongsProvider = { audioCache.songs.value },
        likeSourcesProvider = { likeAccounts.of(backend, settingsStore.savedSessions.first()) },
        trackChoices = trackChoices,
        hiddenSongs = { hiddenSongs.value },
        mixes = { madeForYou.detail(it) },
        ownPlaylists = localStore,
        onPlaylistDeleted = { account, id -> settingsStore.setPlaylistAutoDownload(account, id, false) },
        localPlaybackCopy = ::localCopy,
        unsentPlaces = unsentPlaces,
        serversLeftOut = { sessions.serversLeftOut },
        outside = { everySource.outside(it) },
        playlistCovers = playlistCovers,
    )

    // everything explore reads, also what the library leaves out
    private val everySource by lazy {
        com.aurora.music.data.EverySource({ backend }, { savedSessions.value }, { backends.build(localMergeSession) }, ::accountSource)
    }
    private fun sourceOf(id: String) = everySource.outside(id) ?: backend

    val explore by lazy {
        com.aurora.music.explore.Explore(repository, everySource, playHistory, java.io.File(paths.local, "explore.json"), ::detailedSkips)
    }

    val related by lazy { com.aurora.music.explore.Related(repository, everySource, { explore.state.value }) }

    val dig by lazy {
        com.aurora.music.explore.Dig(repository, everySource, playHistory, java.io.File(paths.local, "dig.json"), DesktopSongEar(::sourceFor) { lyricsRepository.lyricsFor(it) },
            com.aurora.music.data.remote.YouTubeMusicIndex(com.aurora.music.data.remote.YouTubeMusicClient(null, http)), { explore.state.value })
    }

    val madeForYou by lazy {
        com.aurora.music.foryou.MadeForYou(repository, playHistory, java.io.File(paths.local, "made-for-you.json"),
            { currentAccountKey() }, settingsStore.uiPrefs.map { com.aurora.music.foryou.mixKinds(it.hiddenHomeSections) },
            settingsStore.mixSnapshots, { id, playlist -> settingsStore.setMixLiked(id, playlist) }, { settingsStore.keepMixLikes(it) },
            { it.mixName() }, { sonicStore.snapshot() }, ::detailedSkips)
    }

    val historyImporter by lazy {
        com.aurora.music.data.HistoryImporter(playHistory, repository, { listeningDetails }, { settingsStore.insightsPrefs.first().enabled }, { madeForYou.invalidate(); explore.invalidate(); dig.recheck() })
    }

    internal val connectTrust by lazy {
        com.aurora.music.desktop.connect.ConnectTrustStore(com.aurora.music.desktop.platform.WebCredentials(paths.local, "aurora-connect"))
    }

    /** Copying playlists, likes, history and more to and from another aurora. */
    val deviceCopies by lazy {
        val stores = com.aurora.music.data.copying.CopyStores(folderLibrary, localStore, playHistory, { listeningDetails }, guestLikes, trackChoices, settingsStore,
            { settingsStore.insightsPrefs.first().enabled }, covers = playlistCovers, dressed = repository::coverArrived) { ids -> sessions.reloadLibrary(); madeForYou.invalidate(); explore.invalidate(); dig.recheck(); repository.copiedPlaylists.emit(ids) }
        com.aurora.music.data.copying.DeviceCopies({ stores }, java.io.File(paths.cache, "aurora-copy"), scope, connectTrust) { com.aurora.music.desktop.connect.deviceName() }
    }

    /** Recordings of what the app does, and its own log, to look at or hand to somebody who can help. */
    val diagnostics by lazy {
        com.aurora.music.diagnostics.DiagnosticDesk(java.io.File(paths.logs, "diagnostics"), com.aurora.music.util.FileLog(paths.logs), scope, settingsStore) {
            com.aurora.music.desktop.platform.deviceFacts(paths)
        }.also { desk ->
            desk.probes += com.aurora.music.diagnostics.DiagnosticDesk.shared(offline, sourceErrors, downloadManager.states)
            desk.probes += com.aurora.music.desktop.platform.appProbes()
        }
    }

    private suspend fun detailedSkips(since: Long): Map<String, Int> {
        if (!settingsStore.insightsPrefs.first().enabled) return emptyMap()
        return listeningDetails.plays(since, System.currentTimeMillis()).filter { it.ending == com.aurora.music.data.PlayEnding.SKIPPED }
            .groupingBy { com.aurora.music.foryou.mixTrackKey(it.track.artist, it.track.title) }.eachCount()
    }

    private fun accountSource(session: Session) = if (AccountAuthenticator.supports(session)) backends.build(session) else null
    private val likeAccounts = com.aurora.music.data.LikeAccounts(::accountSource)

    // wait for the saved offline preference before starting downloads on launch
    private fun playlistDownloadsAllowed() = offlineToggle == false && !sessions.onlyDevice.value

    private val playlistAutoDownloads = PlaylistAutoDownloads(scope, settingsStore, repository, { backend }, ::playlistDownloadsAllowed)

    private val sessions: SessionCoordinator = SessionCoordinator(settingsStore, settingsStore, scope, backends::buildActive,
        backend = { backend }, setBackend = {
            backend = it
            playlistAutoDownloads.refresh()
        },
        rememberRestored = ::rememberSession, rememberApplied = ::rememberSession,
        onAccountChanged = ::onAccountChanged, forgetLibrary = ::forgetAiDjLibrary, supports = AccountAuthenticator::supports,
        offlineMode = settingsStore.offlineMode)

    val sessionReady: StateFlow<Boolean?> = sessions.sessionReady
    val unsupportedAccount: StateFlow<Session?> = sessions.unsupportedAccount
    val accountEpoch: StateFlow<Int> = sessions.accountEpoch
    val libraryReload: StateFlow<Int> = sessions.libraryReload
    val onlyDevice: StateFlow<Boolean> = sessions.onlyDevice

    private val _offline = MutableStateFlow(false)
    val offline: StateFlow<Boolean> = _offline.asStateFlow()

    val noNetwork: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()

    val isLocal: Boolean get() = backend?.session?.type == ServerType.LOCAL

    fun currentAccountKey(): String = backend?.session?.accountKey().orEmpty()

    // the downloaded or on-device copy of a song, when it should play instead of the stream
    fun localCopy(song: Song): Song? = sourceLocalizer.localize(song).takeIf { it.streamUrl != song.streamUrl }

    private fun forgetAiDjLibrary() { if (aiDjDelegate.isInitialized()) aiDj.forgetLibrary(); madeForYou.invalidate(); explore.invalidate(); dig.recheck() }

    private fun recomputeOffline() {
        // local-files mode never needs the network so it's never offline
        offlineFlag = !isLocal && offlineToggle == true
        _offline.value = offlineFlag
    }

    private suspend fun onAccountChanged(session: Session?) {
        recomputeOffline()
        downloadManager.resumeDownloads()
        sonicEngine.cancel()
        withContext(Dispatchers.IO) { sonicStore.selectAccount(session?.accountKey().orEmpty()) }
        if (session != null && settingsStore.sonicAutoAnalyze.first()) sonicEngine.scan(automatic = true)
        madeForYou.recheck()
        explore.recheck()
        dig.recheck()
    }

    init {
        scope.launch {
            unsentPlaces.deliver(combine(offline, sessionReady, playbackReportingAllowed) { offline, ready, allowed ->
                !offline && ready == true && allowed }, repository::playbackReportTarget)
        }
        scope.launch { offline.drop(1).collect { madeForYou.recheck() } }
        scope.launch { madeForYou.warm() }
        scope.launch { runCatching { com.aurora.music.data.moveStationLikes(localStore, settingsStore, radioBrowser::byUuids) } }
    }

    init {
        scope.launch {
            settingsStore.artistSeparators.drop(1).collect { sessions.reloadLibrary() }
        }
        sessions.start()
        scope.launch {
            settingsStore.playbackPrefs.collect {
                maxBitrate = it.streamWifi
                downloadBitrate = it.downloadBitrate
            }
        }
        scope.launch {
            settingsStore.offlineMode.collect {
                offlineToggle = it
                recomputeOffline()
                playlistAutoDownloads.refresh()
                if (!it) downloadManager.resumeDownloads()
            }
        }
        scope.launch {
            libraryReload.drop(1).collect { playlistAutoDownloads.refresh(); downloadManager.resumeDownloads() }
        }
        scope.launch {
            settingsStore.preferLocalSources.collect { on ->
                preferLocalSources = on
                // best-source matching needs the folder index so load it once when enabled
                if (on && !settingsStore.skipsDevice(settingsStore.session.first())) runCatching { folderLibrary.ensureLoaded() }
            }
        }
        scope.launch {
            desktopSettings.musicFolders.drop(1).collect { runCatching { folderLibrary.refresh() } }
        }
        scope.launch {
            // songs an earlier version indexed have no peaks yet
            combine(settingsStore.audioPrefs.map { it.replayGain != 0 }.distinctUntilChanged(), folderLibrary.revision, libraryReload) { on, _, _ -> on }.collectLatest { on ->
                if (!on) return@collectLatest
                kotlinx.coroutines.delay(5_000)
                if (folderLibrary.isLoaded) loudnessScanner.readTags()
            }
        }
        scope.launch {
            folderLibrary.revision.drop(1).collect { if (isLocal || backend is MergedBackend) sessions.reloadLibrary() }
        }
        scope.launch {
            desktopSettings.languageTag.collect { if (it != AppStrings.languageTag.value) AppStrings.setLocale(it) }
        }
    }

    suspend fun applySession(session: Session) {
        sessions.applySession(session)
        // the login was just sealed, or not
        if (keyringNotice.isDue(session)) report(appString(R.string.keyring_missing))
    }

    suspend fun switchSession(session: Session) = applySession(session)

    private suspend fun rememberSession(session: Session) {
        val saved = settingsStore.savedSessions.first()
        if (session.type == ServerType.LOCAL) saved
            .filter { it.type == ServerType.LOCAL && it.accountKey() != session.accountKey() }
            .forEach { settingsStore.removeSavedSession(it) }
        // launch skips the write when it is already the newest
        if (saved.lastOrNull() != session) settingsStore.addSavedSession(session)
    }

    suspend fun signOut() = sessions.signOut()

    suspend fun forgetSavedSession(session: Session) {
        settingsStore.removeSavedSession(session)
        when (session.type) {
            ServerType.YOUTUBE_MUSIC -> if (!session.isGuest) { youtubeMusicCredentials.remove(session.token); forgetWebLogin(session.type) }
            ServerType.SOUNDCLOUD -> {
                backends.forgetSoundCloud(session.token)
                if (!session.isGuest) { soundcloudCredentials.remove(session.token); forgetWebLogin(session.type) }
            }
            ServerType.APPLE_MUSIC -> if (!session.isGuest) { appleMusicCredentials.remove(session.token); forgetWebLogin(session.type) }
            ServerType.SPOTIFY -> if (session.salt == com.aurora.music.data.SpotifyWebBackend.WEB_PLAYER) {
                spotifyCredentials.remove(session.token)
                spotifyWeb.reset()
                forgetWebLogin(session.type)
            }
            else -> Unit
        }
        if (backend?.session?.accountKey() == session.accountKey() || sessions.lastSession?.accountKey() == session.accountKey()) signOut()
        if (session.type == ServerType.JELLYFIN) scope.launch { com.aurora.music.data.remote.JellyfinClient.signOut(session, clientInfo) }
    }

    // the embedded browser stays signed in by itself. another account of the service still needs what the bot check knows it by
    private suspend fun forgetWebLogin(type: ServerType) {
        val others = settingsStore.savedSessions.first().any { it.type == type && !it.isGuest }
        com.aurora.music.desktop.web.Chromium.forgetCookies(com.aurora.music.desktop.web.cookieSites(type),
            keep = if (others) setOf(com.aurora.music.desktop.web.BOT_CHECK_COOKIE) else emptySet())
    }

    // up to 5 seconds for a login that is just being renewed, and never a second time
    private val loginSaved by lazy { musicBrainzLogin.close() }

    // when the computer shuts down nobody gets to close this
    fun saveForShutdown() {
        folderLibrary.close()
        loudnessScanner.cancel()
        queueStore.flushNow()
        playHistory.flushNow()
        ratings.flushNow()
        downloadManager.flushNow()
        loginSaved
    }

    override fun close() {
        folderLibrary.close()
        loudnessScanner.cancel()
        downloadManager.flushNow()
        queueStore.flushNow()
        resumePoints.flushNow()
        localStore.flushNow()
        trackChoices.flushNow()
        playHistory.flushNow()
        ratings.flushNow()
        if (imageLoaderDelegate.isInitialized()) imageLoader.shutdown()
        if (audioCacheDelegate.isInitialized()) audioCache.close()
        if (discordDelegate.isInitialized()) discord.close()
        runCatching { mixService.close() }
        loginSaved
        scope.cancel()
    }
}
