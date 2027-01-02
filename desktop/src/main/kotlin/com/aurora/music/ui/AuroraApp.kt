package com.aurora.music.ui

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import kotlin.math.roundToInt
import com.aurora.music.data.softTheme
import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.ui.lights.LocalLightsShown
import com.aurora.music.ui.components.LocalLightsStage
import com.aurora.music.ui.components.LightsStage
import com.aurora.music.ui.components.LightsFade
import com.aurora.music.ui.components.LightsBackground
import com.aurora.music.ui.theme.PartLook
import com.aurora.music.ui.theme.AppPart
import com.aurora.music.ui.components.PagePart
import com.aurora.music.data.SongFocus
import com.aurora.music.ui.playing.LocalFindPlayingSong
import com.aurora.music.ui.playing.rememberFindPlayingSong
import com.aurora.music.ui.playing.showSongIn
import com.aurora.music.ui.playing.songFocus
import com.aurora.music.ui.rating.LiveRatings
import com.aurora.music.ui.rating.RateHost
import com.aurora.music.ui.rating.RatingService

import androidx.compose.animation.AnimatedVisibility
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.fade
import com.aurora.music.ui.theme.glassEdge
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import com.aurora.music.ui.theme.LocalGlass
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import com.aurora.music.desktop.platform.BuildInfo
import com.aurora.music.ui.whatsnew.WhatsNewCatalog
import com.aurora.music.ui.whatsnew.WhatsNewLauncher
import com.aurora.music.ui.whatsnew.WhatsNewReturnPill
import com.aurora.music.ui.whatsnew.WhatsNewTour
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.backhandler.LocalBackGestureDispatcher
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable as navComposable
import androidx.navigation.compose.currentBackStackEntryAsState
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.screenEnter
import com.aurora.music.util.MotionTokens
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.savedstate.read
import com.aurora.music.R
import com.aurora.music.data.BarStyle
import com.aurora.music.data.DownloadState
import com.aurora.music.data.GesturePrefs
import com.aurora.music.data.PlayerStyle
import com.aurora.music.data.RecapPeriod
import com.aurora.music.data.RecapWindow
import com.aurora.music.data.ServerType
import com.aurora.music.data.TabletSetting
import com.aurora.music.data.accountKey
import com.aurora.music.desktop.audio.availableDevice
import com.aurora.music.desktop.player.PlayerController
import com.aurora.music.desktop.player.PlayerUiState
import com.aurora.music.desktop.player.settledState
import com.aurora.music.desktop.player.shown
import com.aurora.music.desktop.player.stepVolume
import com.aurora.music.desktop.ui.FilePickers
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.desktop.ui.LocalPlayer
import com.aurora.music.desktop.ui.BackDispatcher
import com.aurora.music.desktop.ui.Shortcut
import com.aurora.music.localization.AppStrings
import com.aurora.music.ui.collection.CollectionConnection
import com.aurora.music.ui.collection.CollectionMenuHost
import com.aurora.music.ui.collection.CollectionMenus
import com.aurora.music.ui.collection.LocalCollectionMenus
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.ui.playing.LocalQueuePlayback
import com.aurora.music.ui.playing.QueuePlayback
import com.aurora.music.ui.offline.downloadDetail
import com.aurora.music.localization.appString
import com.aurora.music.localization.localizedMediaType
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.navigation.NavLayout
import com.aurora.music.navigation.NavMenu
import com.aurora.music.navigation.NavMenuItem
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.components.AmbientBackground
import com.aurora.music.ui.components.LottieLoader
import com.aurora.music.ui.components.PaneDivider
import com.aurora.music.ui.components.StyledDock
import com.aurora.music.ui.components.TabletNavigationRail
import com.aurora.music.ui.components.TabletSidebar
import com.aurora.music.ui.components.rememberPaneWidth
import com.aurora.music.ui.layout.LocalPageGutter
import com.aurora.music.ui.layout.LocalWindowLayout
import com.aurora.music.ui.layout.PageMetrics
import com.aurora.music.ui.layout.TabletMetrics
import com.aurora.music.ui.layout.shell
import com.aurora.music.ui.screens.auth.SignInScreen
import com.aurora.music.ui.screens.detail.DetailScreen
import com.aurora.music.ui.screens.home.HomeScreen
import com.aurora.music.ui.screens.library.DuplicatesScreen
import com.aurora.music.ui.screens.library.FolderScreen
import com.aurora.music.ui.screens.library.LibraryScreen
import com.aurora.music.ui.screens.library.SmartPlaylistEditScreen
import com.aurora.music.ui.screens.player.LyricsPane
import com.aurora.music.ui.screens.player.NowPlayingSidePanel
import com.aurora.music.ui.screens.player.OutputDeviceSheet
import com.aurora.music.ui.screens.player.PlayerPane
import com.aurora.music.ui.screens.player.PlayerScreen
import com.aurora.music.ui.screens.player.QueueActions
import com.aurora.music.ui.screens.player.QueueContent
import com.aurora.music.ui.screens.player.SleepTimerSheet
import com.aurora.music.ui.screens.player.SpeedPitchSheet
import com.aurora.music.ui.screens.profile.LocalProfileDialog
import com.aurora.music.ui.screens.profile.ProfileScreen
import com.aurora.music.ui.screens.profile.rememberProfileAppearance
import com.aurora.music.ui.screens.search.SearchScreen
import com.aurora.music.ui.screens.settings.AboutSettingsScreen
import com.aurora.music.ui.screens.settings.AccountsScreen
import com.aurora.music.ui.screens.settings.AdvancedAudioSettingsScreen
import com.aurora.music.ui.screens.settings.ConnectSettingsScreen
import com.aurora.music.ui.screens.settings.AppearanceScreen
import com.aurora.music.ui.screens.settings.ArtistInfoIntegrationScreen
import com.aurora.music.ui.screens.settings.AudioOutputSettingsScreen
import com.aurora.music.ui.screens.settings.BackupScreen
import com.aurora.music.ui.screens.settings.ConvolutionLibraryScreen
import com.aurora.music.ui.screens.settings.EqualizerScreen
import com.aurora.music.ui.screens.settings.IntegrationsSettingsScreen
import com.aurora.music.ui.screens.settings.LanguageSettingsScreen
import com.aurora.music.ui.screens.settings.LastfmIntegrationScreen
import com.aurora.music.ui.screens.settings.ListenBrainzIntegrationScreen
import com.aurora.music.ui.screens.settings.LocalSelectedSettingsRoute
import com.aurora.music.ui.screens.settings.LocalSettingsPaneExpand
import com.aurora.music.ui.screens.settings.LocalSettingsPaneRoots
import com.aurora.music.ui.screens.settings.LoudnessSettingsScreen
import com.aurora.music.ui.screens.settings.LyricsIntegrationScreen
import com.aurora.music.ui.screens.settings.NavigationMenuScreen
import com.aurora.music.ui.screens.settings.PlaybackSettingsScreen
import com.aurora.music.ui.screens.settings.ProcessingPresetsScreen
import com.aurora.music.ui.screens.settings.ProcessingRackScreen
import com.aurora.music.ui.screens.settings.SettingsDestinations
import com.aurora.music.ui.screens.settings.SettingsScreen
import com.aurora.music.ui.screens.settings.SignalPathScreen
import com.aurora.music.ui.screens.settings.SourcesSettingsScreen
import com.aurora.music.ui.screens.settings.StorageSettingsScreen
import com.aurora.music.ui.screens.settings.VisualizerSettingsScreen
import com.aurora.music.ui.screens.stats.ListeningHistoryScreen
import com.aurora.music.ui.screens.stats.ListeningStatsScreen
import com.aurora.music.ui.screens.stats.RecapInboxScreen
import com.aurora.music.ui.screens.visualizer.VisualizerScreen
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.auroraPanel
import com.aurora.music.ui.theme.PlayerTheme
import com.aurora.music.viewmodel.AuthViewModel
import com.aurora.music.viewmodel.DetailViewModel
import com.aurora.music.viewmodel.DuplicatesViewModel
import com.aurora.music.viewmodel.FolderViewModel
import com.aurora.music.viewmodel.HomeViewModel
import com.aurora.music.data.current
import com.aurora.music.ui.screens.library.playlistCountLabel
import com.aurora.music.viewmodel.LibraryViewModel
import com.aurora.music.viewmodel.SearchViewModel
import com.aurora.music.viewmodel.SmartPlaylistViewModel
import com.aurora.music.viewmodel.SongTaps
import com.aurora.music.viewmodel.loadErrorText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.math.floor
import com.aurora.music.ui.theme.themedCorner

private val unportedRoutes = emptySet<String>()
private val splitKinds = listOf("album", "artist", "playlist", "liked", "smart")
private val mouseGestures = GesturePrefs(swipeArtwork = false)
private const val LIKES_RESUME_INTERVAL_NS = 5 * 60_000_000_000L

internal fun likesResumeDue(pulledAt: Long?, now: Long, sessionReady: Boolean?, offline: Boolean): Boolean =
    sessionReady == true && !offline && pulledAt?.let { now - it < LIKES_RESUME_INTERVAL_NS } != true

private val LocalShownEntry = androidx.compose.runtime.compositionLocalOf<androidx.compose.runtime.State<String?>?> { null }

// the page beside the settings list. it lives as long as the settings are open, also through a new language
private class SettingsPane : ViewModel() {
    var route by mutableStateOf(Routes.SETTINGS_PLAYBACK)
    var touched by mutableStateOf(false)
}

// the host keeps the page it is leaving for a few frames, so only the current entry draws and the old page never shows through the next
private fun androidx.navigation.NavGraphBuilder.composable(
    route: String,
    arguments: List<androidx.navigation.NamedNavArgument> = emptyList(),
    content: @Composable androidx.compose.animation.AnimatedContentScope.(androidx.navigation.NavBackStackEntry) -> Unit,
) = navComposable(route, arguments) { entry ->
    val shown = LocalShownEntry.current
    Box(Modifier.graphicsLayer { alpha = if (shown == null || shown.value == entry.id) 1f else 0f }, propagateMinConstraints = true) { PagePart(partOf(route)) { content(entry) } }
}

private fun partOf(route: String): AppPart = when {
    route == Routes.HOME || route == Routes.LIBRARY -> AppPart.MAIN
    route == Routes.SEARCH -> AppPart.SEARCH
    route == Routes.DETAIL || route == Routes.PODCAST_DETAIL -> AppPart.DETAIL
    route.startsWith(Routes.SETTINGS) || route == Routes.SIGNAL_PATH -> AppPart.SETTINGS
    else -> AppPart.OTHER
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AuroraApp(
    navController: NavHostController = rememberNavController(),
    shortcuts: Flow<Shortcut> = emptyFlow(),
    fullscreen: Boolean = false,
    onFullscreenChange: (Boolean) -> Unit = {},
    titleBar: @Composable () -> Unit = {},
) {
    val owner = LocalViewModelStoreOwner.current ?: rememberRootOwner()
    val backDispatcher = remember { BackDispatcher() }
    val language by AppStrings.languageTag.collectAsState()
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner, LocalBackGestureDispatcher provides backDispatcher) {
        val stage = remember { LightsStage() }
        val lights = isLightsTheme()
        // the backdrop runs under the title bar so its glow isn't cut off at the top of the page
        CompositionLocalProvider(LocalLightsStage provides stage.takeIf { lights }) { Box(Modifier.fillMaxSize()) {
            if (lights) LightsBackground(stage) else AmbientBackground()
            Column(Modifier.fillMaxSize()) {
                titleBar()
                Box(Modifier.weight(1f).onGloballyPositioned { stage.top = it.positionInRoot().y.roundToInt() }) {
                    key(language) { Shell(navController, owner, backDispatcher::back, shortcuts, fullscreen, onFullscreenChange) }
                }
            }
        } }
    }
}

@Composable
private fun rememberRootOwner(): ViewModelStoreOwner {
    val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    return owner
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Shell(
    navController: NavHostController,
    rootOwner: ViewModelStoreOwner,
    back: () -> Boolean,
    shortcuts: Flow<Shortcut>,
    fullscreen: Boolean,
    onFullscreenChange: (Boolean) -> Unit,
) {
    val container = LocalDesktopContainer.current
    val player = LocalPlayer.current
    val store = container.settingsStore
    val desktopSettings = container.desktopSettings
    val repository = container.repository
    var showImport by remember { mutableStateOf(false) }
    val authVM = viewModel(viewModelStoreOwner = rootOwner) { AuthViewModel(container) }

    val playerState by remember(player) { player.settledState }.collectAsStateWithLifecycle(player.state.value.settled())
    val volume by player.volume.collectAsStateWithLifecycle()
    val authState by authVM.state.collectAsStateWithLifecycle()
    val musicFolders by authVM.musicFolders.collectAsStateWithLifecycle()
    val sessionReady by container.sessionReady.collectAsStateWithLifecycle()
    val session by store.session.collectAsStateWithLifecycle(initialValue = null)
    val savedSessions by store.savedSessions.collectAsStateWithLifecycle(initialValue = emptyList())
    val downloadsMap by container.downloadManager.downloads.collectAsStateWithLifecycle()
    val localMode = session?.type == ServerType.LOCAL
    val onlyDevice by container.onlyDevice.collectAsStateWithLifecycle()
    // equal appearances keep one instance, so the nav graph builder that captures it stays the same
    val profileAppearance = rememberProfileAppearance(session).let { remember(it) { it } }
    val currentServer = session?.server ?: ""
    val serverDisplayName = if (localMode) appString(R.string.text_on_this_device_a7f962) else currentServer
    val allPins by store.pins.collectAsStateWithLifecycle(initialValue = emptyList())
    val pins = remember(allPins, currentServer) { allPins.filter { it.serverId == currentServer } }
    val offlineMode by container.offline.collectAsStateWithLifecycle()
    val accountEpoch by container.accountEpoch.collectAsStateWithLifecycle()
    val serverTagEditing = session?.let { repository.supportsServerTagEdit } ?: false
    var showMix by remember { mutableStateOf(false) }
    var mixQueue by remember { mutableStateOf<List<Song>>(emptyList()) }
    val mixVM = viewModel(viewModelStoreOwner = rootOwner, key = "mix-${session?.server}-${session?.username}") { com.aurora.music.viewmodel.MixViewModel(container) }
    val openMix: () -> Unit = {
        player.setExpanded(false)
        mixQueue = player.state.value.queue.filterNot { it.id.startsWith("aurora-mix:") }
        showMix = true
    }
    // a collection mix is built from the whole tracklist and plays straight away in the studio
    val mixCollection: (String, String, String) -> Unit = { kind, id, name ->
        player.setExpanded(false)
        mixQueue = emptyList()
        showMix = true
        mixVM.mixCollection(kind, id, name) { }
    }
    val editTags: (Song) -> Unit = { song -> navController.navigate(Routes.tagEdit(song.id)) }
    val libraryReload by container.libraryReload.collectAsStateWithLifecycle()
    val downloadedIds by produceState(emptySet<String>(), downloadsMap, session, sessionReady, offlineMode, accountEpoch, libraryReload) {
        value = withContext(Dispatchers.Default) { repository.downloadedIds() }
    }
    // only the count lives here; per-chunk progress recomposes just the banner
    val activeDownloads by remember(container) {
        container.downloadManager.states.map { states ->
            states.values.count { it is DownloadState.Queued || it is DownloadState.Downloading }
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = 0)
    val simpleMode by store.simpleMode.collectAsStateWithLifecycle(initialValue = false)
    val unsupportedAccount by container.unsupportedAccount.collectAsStateWithLifecycle()
    val savedLibraryWidth by desktopSettings.libraryListWidth.collectAsStateWithLifecycle(initialValue = null)
    val savedSettingsWidth by desktopSettings.settingsListWidth.collectAsStateWithLifecycle(initialValue = null)
    val savedPanelWidth by desktopSettings.sidePanelWidth.collectAsStateWithLifecycle(initialValue = null)

    val snackbarHostState = remember { SnackbarHostState() }
    val queueUndo by player.queueUndo.collectAsStateWithLifecycle()
    val connect = com.aurora.music.desktop.connect.LocalConnect.current
    var sourceError by remember { mutableStateOf("") }
    LaunchedEffect(container, player, connect) {
        val mixSaves = container.madeForYou.saved.map { appString(if (it) R.string.foryou_saved else R.string.foryou_removed) }
        merge(container.sourceErrors.onEach { sourceError = it }, player.messages, mixSaves, connect?.messages ?: kotlinx.coroutines.flow.emptyFlow()).collect { message ->
            if (snackbarHostState.currentSnackbarData == null) snackbarHostState.showSnackbar(message,
                duration = if (message == appString(R.string.keyring_missing) || message == appString(R.string.link_not_opened)) androidx.compose.material3.SnackbarDuration.Long else androidx.compose.material3.SnackbarDuration.Short)
        }
    }
    val scope = rememberCoroutineScope()
    // versions in the open what's new tour, the page it's on, and whether "Try it" has the real screen up
    var whatsNew by remember { mutableStateOf<List<String>?>(null) }
    var whatsNewPage by remember { mutableStateOf(0) }
    var whatsNewTrying by remember { mutableStateOf(false) }
    var starPrompt by remember { mutableStateOf(false) }
    LaunchedEffect(container) {
        if (whatsNew != null) return@LaunchedEffect
        val current = BuildInfo.VERSION_NAME
        val lastSeen = store.whatsNewSeen.first()
        val unseen = com.aurora.music.data.WhatsNew.unseen(WhatsNewCatalog.releases, lastSeen, current) { it.version }
        // no record and no accounts yet reads as a new install, which gets no tour
        val fresh = lastSeen == null && store.savedSessions.first().isEmpty()
        when (com.aurora.music.data.WhatsNew.onLaunch(fresh, store.whatsNewEnabled.first(), lastSeen, current, unseen.isNotEmpty())) {
            com.aurora.music.data.WhatsNew.Launch.SHOW -> { whatsNew = unseen.map { it.version }; whatsNewPage = 0 }
            com.aurora.music.data.WhatsNew.Launch.MARK_SEEN -> store.setWhatsNewSeen(current)
            com.aurora.music.data.WhatsNew.Launch.NOTHING -> Unit
        }
    }
    LaunchedEffect(Unit) {
        WhatsNewLauncher.opened.collect { version ->
            whatsNew = listOf(version)
            whatsNewPage = 0
            whatsNewTrying = false
        }
    }
    fun closeWhatsNew() {
        whatsNew = null
        whatsNewTrying = false
        scope.launch { store.setWhatsNewSeen(BuildInfo.VERSION_NAME) }
    }
    fun confirm(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message, duration = SnackbarDuration.Short)
        }
    }
    fun copyText(text: String) {
        runCatching { java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null) }
    }
    var playlistsVersion by remember { mutableStateOf(0) }
    val selection = remember(container, player) {
        com.aurora.music.ui.playlist.SelectionController(com.aurora.music.ui.playlist.SongSelecting(), com.aurora.music.ui.playlist.SelectionActions(
            playNext = { player.playNext(it); confirm(appString(R.string.text_playing_next_b23445)) },
            addToQueue = { player.addToQueue(it); confirm(appString(R.string.text_added_to_queue_88e96c, com.aurora.music.localization.appPlural(R.plurals.track_count, it.size))) },
            editor = repository::playlistEditor,
            message = { confirm(it); playlistsVersion++ },
            offers = com.aurora.music.ui.playlist.selectionOffers(repository, container.downloadManager, scope, ::copyText, ::confirm),
        ))
    }
    val previews = remember(container, player) {
        com.aurora.music.data.SongPreviews(scope,
            com.aurora.music.desktop.player.PreviewEngine(container.desktopSettings::availableDevice, player.volume) {
                com.aurora.music.desktop.audio.DesktopPlaybackEngine(resolver = container.streamResolver)
            },
            com.aurora.music.desktop.player.PausedForPreview(player),
            lyrics = { container.lyricsRepository.lyricsFor(it) },
            onFailed = { confirm(appString(R.string.suggest_failed, it.title)) })
    }
    androidx.compose.runtime.DisposableEffect(previews) { onDispose { previews.stop() } }
    // a newer release on GitHub gets one notice at launch; the same release never comes up again
    LaunchedEffect(container) {
        val updater = container.appUpdater
        updater.checkForUpdate()
        val checked = kotlinx.coroutines.withTimeoutOrNull(60_000) {
            updater.state.first { !it.checking && (it.checked || it.error != null) }
        } ?: return@LaunchedEffect
        val tag = checked.release?.tag
        if (com.aurora.music.data.updates.UpdateNotice.shouldAnnounce(checked.updateAvailable, tag, store.updateAnnounced.first()) && tag != null) {
            store.setUpdateAnnounced(tag)
            snackbarHostState.showSnackbar(appString(R.string.update_available_toast, com.aurora.music.data.WhatsNew.shortVersion(tag)),
                duration = SnackbarDuration.Long)
        }
        // the one-time star ask follows the update notice and this version's tour; sign-in holds it further down
        if (!store.starPromptSeen.first()) {
            store.whatsNewSeen.first { it == BuildInfo.VERSION_NAME }
            starPrompt = true
        }
    }
    var matchSong by remember { mutableStateOf<Song?>(null) }
    val commentWriter = com.aurora.music.ui.screens.player.rememberCommentWriter()
    val hiddenSongs by container.trackChoices.hidden.collectAsStateWithLifecycle()
    LaunchedEffect(unsupportedAccount) {
        unsupportedAccount?.let { confirm("${it.typeLabel.localizedMediaType()}: ${appString(R.string.text_not_supported_on_this_device_a07536)}") }
    }

    val downloadsHeld: () -> String? = { if (offlineMode) appString(R.string.playlist_offline_network) else null }
    val onDownload: (Song) -> Unit = {
        confirm(com.aurora.music.ui.offline.downloadSong(repository, container.downloadManager, it, downloadsHeld))
    }
    val onRemoveDownload: (String) -> Unit = {
        if (repository.removeDownload(it)) confirm(appString(R.string.text_removed_download_8ad8f9))
    }

    // the window resumes on every focus, so stars from elsewhere re-pull at most every 5 min, never offline or before sign-in
    var likesPulledAt by remember { mutableStateOf<Long?>(null) }
    // the player pulls on sign-in itself, so that counts as the latest pull
    LaunchedEffect(sessionReady) {
        if (sessionReady == true && !container.offline.value) likesPulledAt = System.nanoTime()
    }
    // a unified or merge toggle renames every id, so its hearts can't wait for the window
    LaunchedEffect(container, player) {
        container.libraryReload.drop(1).collect {
            likesPulledAt = null
            if (container.sessionReady.value == true && !container.offline.value) { likesPulledAt = System.nanoTime(); player.refreshLikes(restart = true) }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            // the desktop isn't told when a connection is back, so downloads and ratings that lost theirs are tried again here
            if (event == Lifecycle.Event.ON_RESUME) {
                container.downloadManager.resumeDownloads()
                container.scope.launch { container.ratings.flush() }
            }
            val now = System.nanoTime()
            if (event == Lifecycle.Event.ON_RESUME && likesResumeDue(likesPulledAt, now, container.sessionReady.value, container.offline.value)) {
                likesPulledAt = now
                player.refreshLikes()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(container) {
        container.downloadManager.batchEnds.collectLatest { failed ->
            snackbarHostState.showSnackbar(
                if (failed > 0) appString(R.string.text_download_finished_failed_21e6b1, failed) else appString(R.string.text_download_complete_95efb3),
                duration = SnackbarDuration.Short,
            )
        }
    }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var drawerNavigationPending by remember { mutableStateOf(false) }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    LaunchedEffect(currentRoute) {
        // the pattern of the page, which says nothing about what is on it
        currentRoute?.let { com.aurora.music.diagnostics.Diagnostics.action { "page $it" } }
    }
    val showChrome = currentRoute != null && currentRoute != Routes.SIGN_IN
    val windowLayout = LocalWindowLayout.current
    val rail = windowLayout.useNavigationRail && showChrome
    var sidePaneName by rememberSaveable { mutableStateOf<String?>(null) }
    val aiDjActive = player.aiDj?.state?.collectAsStateWithLifecycle()?.value?.active == true
    val sidePane = sidePaneName?.let { runCatching { PlayerPane.valueOf(it) }.getOrNull() }?.takeUnless { aiDjActive && it == PlayerPane.QUEUE }
    val panelPane = rememberPaneWidth(savedPanelWidth)
    val panelWidth = panelPane.resolve(TabletMetrics.SidePanelWidth, TabletMetrics.SidePanelMinWidth, windowLayout.maxSidePanelWidth)
    val uiPrefs = LocalUiPrefs.current
    val bars = uiPrefs.barStyle
    val shell = windowLayout.shell(panelRequested = rail && sidePane != null && playerState.hasTrack, panelWidth = panelWidth)
        .let { if (bars == BarStyle.CONSOLE) it.copy(expandedSidebar = false) else it }
    // spotlight and console run their dock edge to edge
    val lights = isLightsTheme()
    // the northern lights have one ground for the whole window, which the pages fade into
    val lightsFoot = lights && bars == BarStyle.CLASSIC
    val dockGap = if (lightsFoot || bars == BarStyle.COVER || bars == BarStyle.SPOTLIGHT || bars == BarStyle.CONSOLE) 0.dp else 12.dp
    val libraryReloads by container.libraryReload.collectAsStateWithLifecycle()
    val exploreAvailable = remember(sessionReady, accountEpoch, libraryReloads, offlineMode) { container.repository.canExplore }
    val navLayout = remember(uiPrefs.navLayout, simpleMode, exploreAvailable) {
        NavMenu.parse(uiPrefs.navLayout).visible(simpleMode, discovery = exploreAvailable).ported()
    }
    val navGap = if (rail) (TabletMetrics.NavGap + (uiPrefs.tabletNavGap - TabletSetting.NAV_GAP.default).dp).coerceAtLeast(0.dp) else 0.dp
    val gutter = LocalPageGutter.current
    val panelSpacing = uiPrefs.tabletPanelSpacing.dp.coerceAtLeast(4.dp)
    val density = LocalDensity.current
    var dockHeight by remember { mutableStateOf(0.dp) }
    val dockVisible = rail && playerState.showsBar
    val seeThrough = LocalGlass.current
    val pageFade = if (lightsFoot && dockVisible && !seeThrough) LightsFade else 0.dp
    LocalLightsStage.current?.let { stage -> SideEffect { stage.side = if (rail) shell.navWidth else 0.dp; stage.end = if (seeThrough && shell.sidePanel) panelWidth + TabletMetrics.WindowInset + TabletMetrics.DividerWidth else 0.dp; stage.covered = playerState.expanded || currentRoute == Routes.SIGN_IN; stage.night = if (playerState.expanded) uiPrefs.playerStyle == PlayerStyle.COVER else currentRoute == Routes.SIGN_IN } }
    val pagesShown: () -> Boolean = remember(player) { { !playerState.expanded } }
    val detailId = if (currentRoute == Routes.DETAIL) backStackEntry?.arg("id") else null
    val sidebarPlaylists by produceState(emptyList<Playlist>(), sessionReady, session?.server, accountEpoch, libraryReload, offlineMode, playlistsVersion) {
        if (sessionReady == true && session != null) value = runCatching { repository.allPlaylists() }.getOrNull() ?: value
    }

    val sidebarPins = remember(pins, sidebarPlaylists, playlistsVersion) { pins.current(sidebarPlaylists, container.repository::ownCover, ::playlistCountLabel) }

    var showSpeedSheet by rememberSaveable { mutableStateOf(false) }
    var showVisualizer by rememberSaveable { mutableStateOf(false) }
    var showOutput by rememberSaveable { mutableStateOf(false) }
    var showSleep by rememberSaveable { mutableStateOf(false) }
    var playerPaneRequest by remember { mutableStateOf<PlayerPane?>(null) }
    fun showPane(pane: PlayerPane) {
        if (windowLayout.canShowSidePanel) {
            sidePaneName = if (sidePane == pane && shell.sidePanel) null else pane.name
        } else {
            playerPaneRequest = pane
            player.setExpanded(true)
        }
    }

    val glass = LocalGlass.current
    // the opaque player hides the shell once it has slid in, and shows it again before its exit reveals anything; a tween of 0 ms skips its delay
    val shellAlpha by animateFloatAsState(if (playerState.expanded) 0f else 1f,
        if (glass) tween(260) else tween(if (lights) 1 else 0, delayMillis = if (playerState.expanded) MotionTokens.SLOW else 0), label = "shellFade")

    fun navigateTopLevel(route: String) {
        if (navController.currentDestination?.route == route) return
        navController.navigate(route) {
            // the page the app started on can be the sign-in, which is gone by now
            popUpTo(Routes.HOME) { saveState = false }
            launchSingleTop = true
            restoreState = false
        }
    }

    fun openNavItem(item: NavMenuItem) {
        if (item.topLevel) navigateTopLevel(item.route)
        else if (navController.currentDestination?.route != item.route) navController.navigate(item.route) { launchSingleTop = true }
    }

    fun openDrawer() {
        if (rail && shell.expandedSidebar) {
            navController.navigate(Routes.PROFILE) { launchSingleTop = true }
            return
        }
        if (!drawerNavigationPending && !drawerState.isAnimationRunning) scope.launch { drawerState.open() }
    }
    fun closeDrawerThen(action: () -> Unit) {
        if (drawerNavigationPending) return
        drawerNavigationPending = true
        scope.launch {
            try {
                drawerState.close()
                action()
            } finally {
                drawerNavigationPending = false
            }
        }
    }
    fun openDetail(kind: String, id: String) = navController.navigate(Routes.detail(kind, id))
    val exploreHost = remember(container, player, navController) {
        com.aurora.music.ui.explore.ExploreHost(
            previews = previews,
            open = ::openDetail,
            play = { songs, index -> player.playAll(songs, index) },
            playNext = { player.playNext(it); confirm(appString(R.string.text_playing_next_b23445)) },
            addToQueue = { player.addToQueue(it); confirm(appString(R.string.text_added_to_queue_9d7749)) },
            isLiked = { player.state.collectAsStateWithLifecycle().value.likedIds.contains(it.id) },
            toggleLike = { player.toggleLike(it.id) },
            savePlaylist = { name, songs ->
                scope.launch {
                    val saved = runCatching { container.repository.savePlaylistCopy(name, songs) }.getOrNull() != null
                    confirm(appString(if (saved) R.string.foryou_saved else R.string.explore_save_failed))
                }
            },
            openGenre = { navController.navigate(Routes.exploreCategory("", it)) },
            openCategory = { navController.navigate(Routes.exploreCategory(it.params, it.title)) },
            dig = container.dig,
            openDig = { navController.navigate(Routes.DIG) { launchSingleTop = true } },
            hintIndent = { if (com.aurora.music.ui.theme.isPaperTheme()) 20.dp else 14.dp },
            shelf = { section ->
                val margin = LocalPageGutter.current
                Box(Modifier.padding(horizontal = margin)) { com.aurora.music.ui.components.FeedSection(section, margin, ::openDetail) { songs, index -> player.playAll(songs, index) } }
            },
        )
    }
    var relatedSong by remember { mutableStateOf<Song?>(null) }
    var relatedList by remember { mutableStateOf<com.aurora.music.explore.DigList?>(null) }
    fun leavePlayer(open: () -> Unit) { relatedSong = null; relatedList = null; player.setExpanded(false); open() }
    fun hostOver(margin: Dp) = exploreHost.over(::leavePlayer) { section, open ->
        Box(Modifier.padding(horizontal = margin)) { com.aurora.music.ui.components.FeedSection(section, margin, open) { songs, index -> player.playAll(songs, index) } }
    }
    val paneHost = remember(exploreHost) { hostOver(8.dp) }
    val sheetHost = remember(exploreHost) { hostOver(24.dp) }
    val openDigging = remember(navController, player) { { leavePlayer { navController.navigate(Routes.DIG) { launchSingleTop = true } } } }
    val activePlayer by rememberUpdatedState(player)
    // a source that says itself what went wrong knows more, so its message stays
    fun loadFailed(error: Throwable) {
        scope.launch {
            if (snackbarHostState.currentSnackbarData?.visuals?.message != sourceError) confirm(loadErrorText(error, repository.activeSession))
        }
    }
    val taps = remember(container, scope) { SongTaps(scope, { activePlayer.starts }) { loadFailed(it) } }
    fun playCollection(kind: String, id: String, shuffle: Boolean = false) = taps.play({ repository.detail(kind, id) ?: throw java.io.IOException() }) { d ->
        if (d.tracks.isEmpty()) return@play
        if (shuffle) player.shuffleCollection(kind, id, d.tracks, d.info.songCount) else player.playCollection(kind, id, d.tracks, null, d.info.songCount)
    }
    fun playById(id: String) = taps.play({ repository.songFor(id) ?: throw java.io.IOException() }) { player.play(it) }
    fun logout() {
        scope.launch { container.signOut() }
        authVM.reset()
        navController.navigate(Routes.SIGN_IN) { popUpTo(navController.graph.id) { inclusive = true } }
    }

    if (sessionReady == null) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
            LottieLoader(modifier = Modifier.size(90.dp))
        }
        return
    }
    // a new language builds the shell again around the open pages, and another start page would throw them away
    val startDestination = rememberSaveable {
        runCatching { navController.graph.startDestinationRoute }.getOrNull() ?: if (sessionReady == true) Routes.HOME else Routes.SIGN_IN
    }

    LaunchedEffect(sessionReady) {
        if (sessionReady == true && navController.currentDestination?.route == Routes.SIGN_IN) {
            navController.navigate(Routes.HOME) { popUpTo(Routes.SIGN_IN) { inclusive = true } }
        }
    }

    // adding an account while signed in keeps sessionReady true so the account change moves on from sign-in
    LaunchedEffect(accountEpoch) {
        if (accountEpoch > 0 && sessionReady == true && navController.currentDestination?.route == Routes.SIGN_IN) {
            navController.navigate(Routes.HOME) { popUpTo(Routes.SIGN_IN) { inclusive = true } }
        }
    }

    // the epoch moves once the new account's library answers
    LaunchedEffect(sessionReady, session?.imageUrl, accountEpoch) {
        val account = session
        if (sessionReady == true && account != null && account.imageUrl.isBlank()) {
            val url = runCatching { repository.profileImageUrl(account) }.getOrNull()
            if (!url.isNullOrBlank()) store.updateUserImage(account, url)
        }
    }

    var showShortcuts by remember { mutableStateOf(false) }
    // how often the shortcut for search was pressed; an open search page takes the keyboard back with it
    var searchCalls by remember { mutableIntStateOf(0) }
    // a tap jumps, a held key scrubs at a steady rate; repeats arrive faster than the engine reports the new position,
    // so they step on from the last target, and the engine gets at most one seek per interval with the latest target
    val keySeek = remember { object { var target = 0f; var at = 0L; var sentAt = 0L; var song = ""; var pending: kotlinx.coroutines.Job? = null } }
    var pagesOpened by remember { mutableIntStateOf(0) }
    // these lie over the pages, so a page opened by its shortcut would stay out of sight
    fun uncoverPages() {
        pagesOpened++
        showMix = false
        showShortcuts = false
        if (whatsNew != null && !whatsNewTrying) closeWhatsNew()
    }
    // closing the player ends the full screen it asked for, never one from the window's own green button
    var playerFullscreen by remember { mutableStateOf(false) }
    var wasFullscreen by remember { mutableStateOf(false) }
    val onShortcut by rememberUpdatedState<(Shortcut) -> Unit> { shortcut ->
        val hasTrack = playerState.hasTrack
        val seekBy = { direction: Int ->
            val duration = playerState.durationSec
            if (hasTrack && duration > 0) {
                val now = System.currentTimeMillis()
                val gap = now - keySeek.at
                val continuing = keySeek.song == playerState.current.id && gap < KEY_SEEK_WINDOW_MS
                val step = if (continuing && gap < KEY_REPEAT_GAP_MS) SCRUB_SECONDS_PER_SECOND * gap / 1000f else SEEK_STEP_SECONDS.toFloat()
                keySeek.target = ((if (continuing) keySeek.target else player.state.value.positionSec) + direction * step).coerceIn(0f, duration.toFloat())
                keySeek.at = now
                keySeek.song = playerState.current.id
                val send = { keySeek.sentAt = System.currentTimeMillis(); player.seekTo(keySeek.target / duration) }
                val wait = KEY_SEEK_SEND_MS - (now - keySeek.sentAt)
                if (wait <= 0) { keySeek.pending?.cancel(); send() }
                else if (keySeek.pending?.isActive != true) keySeek.pending = scope.launch { kotlinx.coroutines.delay(wait); send() }
            }
        }
        when (shortcut) {
            // among cards the space bar is for the preview, and the player waits
            Shortcut.PLAY_PAUSE -> container.dig.state.value.card?.takeIf { previews.staying }?.let { previews.toggle(it.song) } ?: container.mixControls.togglePlay(player)
            Shortcut.PREVIOUS -> if (hasTrack) player.previous()
            Shortcut.NEXT -> if (hasTrack) player.next()
            Shortcut.SEEK_BACK -> seekBy(-1)
            Shortcut.SEEK_FORWARD -> seekBy(1)
            Shortcut.VOLUME_UP -> player.stepVolume(1)
            Shortcut.VOLUME_DOWN -> player.stepVolume(-1)
            Shortcut.MUTE -> player.toggleMute()
            Shortcut.SHUFFLE -> player.toggleShuffle()
            Shortcut.REPEAT -> player.cycleRepeat()
            Shortcut.SETTINGS -> if (showChrome) {
                uncoverPages()
                player.setExpanded(false)
                showVisualizer = false
                navController.navigate(Routes.SETTINGS) { launchSingleTop = true }
            }
            Shortcut.SHORTCUTS -> showShortcuts = !showShortcuts
            Shortcut.LIKE -> if (hasTrack) player.toggleLikeCurrent()
            Shortcut.SEARCH -> if (showChrome) {
                uncoverPages()
                player.setExpanded(false)
                showVisualizer = false
                searchCalls++
                navigateTopLevel(Routes.SEARCH)
            }
            Shortcut.QUEUE -> if (hasTrack && !aiDjActive) {
                if (playerState.expanded) playerPaneRequest = PlayerPane.QUEUE else showPane(PlayerPane.QUEUE)
            }
            Shortcut.FULLSCREEN -> if (fullscreen) onFullscreenChange(false) else if (hasTrack) {
                playerFullscreen = true
                player.setExpanded(true)
                onFullscreenChange(true)
            }
            Shortcut.SELECT_ALL -> if (showChrome && !playerState.expanded) selection.selecting.selectAll()
            Shortcut.BACK -> if (selection.selecting.active && !playerState.expanded) selection.selecting.clear() else back()
        }
    }
    LaunchedEffect(shortcuts) { shortcuts.collect { onShortcut(it) } }
    if (showShortcuts) com.aurora.music.ui.components.ShortcutsDialog(onDismiss = { showShortcuts = false })
    var lyricsFullscreen by remember { mutableStateOf(false) }
    LaunchedEffect(playerState.expanded, fullscreen) {
        if (fullscreen && playerFullscreen && !player.state.value.expanded) onFullscreenChange(false)
        if (!fullscreen) lyricsFullscreen = false
        // not on the way in, when the window has yet to follow
        if (wasFullscreen && !fullscreen) playerFullscreen = false
        wasFullscreen = fullscreen
    }

    val aiDjState = player.aiDj?.state?.collectAsStateWithLifecycle()?.value
    val openAiDj: () -> Unit = {
        if (aiDjState?.active != true) player.startAiDj { confirm(it) } else player.setExpanded(true)
    }
    var showAiDjSheet by remember { mutableStateOf(false) }
    val aiDjSpoken by store.aiDjSpoken.collectAsStateWithLifecycle(true)
    val holdAiDj: () -> Unit = {
        if (com.aurora.music.data.AiDjDevice.unsupported != null) confirm(appString(R.string.ai_dj_model_unsupported_desktop))
        else if (container.aiDjVoiceModels.model() == null) showAiDjSheet = true
        else if (!player.aiDjListen()) confirm(appString(R.string.ai_dj_mic_denied))
    }
    val aiDjControl: (@Composable () -> Unit)? = if (aiDjState?.active == true) ({
        com.aurora.music.ui.screens.aidj.AiDjPlayerButton(aiDjState, { showAiDjSheet = true }, holdAiDj, player::aiDjHear)
    }) else null
    val aiDjStage: (@Composable (Modifier) -> Unit)? = if (aiDjState != null && (aiDjState.speech != null || aiDjState.listening || aiDjState.thinking)) ({ modifier ->
        com.aurora.music.ui.screens.aidj.AiDjStage(aiDjState, modifier)
    }) else null
    LaunchedEffect(aiDjState?.missed) { if (aiDjState?.missed == true) confirm(appString(R.string.ai_dj_missed)) }
    if (showAiDjSheet && aiDjState?.active == true) com.aurora.music.ui.screens.aidj.AiDjSheet(
        state = aiDjState,
        spoken = aiDjSpoken,
        speakerModels = container.aiDjSpeakerModels.takeIf { com.aurora.music.ai.speakerLanguage(com.aurora.music.localization.AppStrings.locale.language) != null },
        voiceModels = container.aiDjVoiceModels.takeIf { com.aurora.music.data.AiDjDevice.unsupported == null },
        onSteer = player::steerAiDj,
        onSwitch = player::switchAiDj,
        onStop = player::stopAiDj,
        onSpoken = { scope.launch { store.setAiDjSpoken(it) } },
        onDownloadSpeaker = container::downloadAiDjSpeakerModel,
        onDownloadVoice = container::downloadAiDjVoiceModel,
        onDismiss = { showAiDjSheet = false },
    )
    val nowPlayingPane: @Composable (PlayerPane, Modifier) -> Unit = { pane, modifier ->
        when (pane) {
            PlayerPane.LYRICS -> LivePlayer(player) { live -> LyricsPane(live, onSeek = { player.seekTo(it) }, modifier = modifier.paperClip(RoundedCornerShape(themedCorner(20.dp)))) }
            PlayerPane.QUEUE -> QueueContent(
                queue = playerState.queue,
                currentIndex = playerState.currentIndex,
                isPlaying = playerState.isPlaying,
                onJump = { player.jumpTo(it) },
                onRemove = { player.removeFromQueue(it) },
                onMove = { from, to -> player.moveQueueItem(from, to) },
                editable = !playerState.isMix,
                modifier = modifier.padding(horizontal = 4.dp),
                autoplayFrom = playerState.autoplayFrom,
                smartPicks = playerState.smartPicks,
                heard = playerState.shown,
            )
            PlayerPane.RELATED -> com.aurora.music.ui.explore.RelatedPane(container.related, paneHost, playerState.current, modifier)
        }
    }
    val nowPlayingPaneActions: @Composable (PlayerPane) -> Unit = { pane ->
        if (pane == PlayerPane.QUEUE) QueueActions(
            onUndo = queueUndo?.let { token -> { player.undoQueueReplacement(token) } },
            queue = playerState.queue,
            currentIndex = playerState.currentIndex,
            editable = !playerState.isMix,
            onClear = { player.clearQueue() },
            onOpenMix = openMix,
            onSaveAsPlaylist = { name ->
                player.saveQueueAsPlaylist(name) {
                    confirm(it)
                    playlistsVersion++
                }
            },
        )
    }

    val keepsDownloads = !onlyDevice && sessionReady == true
    val detailContent: @Composable (SongFocus?, String, String, DetailViewModel, PaddingValues, () -> Unit, (String, String) -> Unit, (() -> Unit)?) -> Unit =
        { focus, kind, id, detailVM, padding, onBack, onOpen, onExpand ->
            LaunchedEffect(kind, id, accountEpoch) { detailVM.load(kind, id) }
            val detailState by detailVM.state.collectAsStateWithLifecycle()
            val account = remember(session) { session?.accountKey() }
            LaunchedEffect(detailState.data?.tracks?.size) {
                detailState.data?.tracks?.let { ts -> player.checkLikedList(ts) }
            }
            val ownPlaylist = kind == "playlist" && !offlineMode && sessionReady == true && detailState.data?.info?.editable == true
            androidx.compose.runtime.DisposableEffect(kind, id) { onDispose { previews.stop() } }
            DetailScreen(
                contentPadding = padding,
                collectionKey = "$kind:$id",
                focus = focus,
                onFocusMissing = { confirm(appString(R.string.find_song_missing)) },
                onMix = { mixCollection(kind, id, detailState.data?.info?.title ?: appString(R.string.text_collection_30c54a)) },
                state = detailState,
                onEditTags = editTags,
                serverTagEditing = serverTagEditing,
                onVisibleSongs = player::checkVisibleLiked,
                likedIds = playerState.likedIds,
                currentSongId = playerState.current.id,
                isPlaying = playerState.isPlaying,
                onBack = onBack,
                onPlayAll = { songs, index -> player.playCollection(kind, id, songs, index, detailState.data?.info?.songCount ?: songs.size) },
                onShufflePlay = { songs -> player.shuffleCollection(kind, id, songs, detailState.data?.info?.songCount ?: songs.size) },
                onPlayPlaylist = { songs, index, total, mode -> player.playCollection(kind, id, songs, index, total, mode) },
                onAddToQueue = { player.addToQueue(it); confirm(appString(R.string.text_added_to_queue_9d7749)) },
                onPlayNext = { player.playNext(it); confirm(appString(R.string.text_playing_next_b23445)) },
                onToggleLike = { player.toggleLike(it) },
                onOpenDetail = onOpen,
                itemKind = kind,
                hiddenIds = if (kind == "playlist") hiddenSongs[com.aurora.music.data.TrackChoices.collectionKey(kind, id)].orEmpty() else emptySet(),
                onToggleHidden = if (kind == "playlist") ({ song -> container.trackChoices.setHidden(kind, id, song.id, !container.trackChoices.isHidden(kind, id, song.id)) }) else null,
                isItemLiked = playerState.likedIds.contains(id),
                onToggleItemLike = { player.toggleLike(id, kind) },
                canLikeItem = kind == com.aurora.music.foryou.MIX_KIND || container.repository.canLike(id),
                follow = if (kind == "artist") com.aurora.music.ui.components.rememberFollowUi(container.follows, id) else null,
                onToggleFollow = { detailState.data?.info?.let { container.follows.toggle(com.aurora.music.model.Artist(id, it.title, it.artUrl, 0)) } },
                downloadedIds = downloadedIds,
                onDownload = onDownload,
                onRemoveDownload = onRemoveDownload,
                onRemoveSongs = if (ownPlaylist) ({ songs, done -> detailVM.removeSongs(id, songs, done) }) else null,
                onAllTracks = remember(kind, id) { { repository.allTracks(kind, id) } },
                suggestions = if (ownPlaylist) remember(detailVM, id, previews) {
                    com.aurora.music.ui.playlist.SuggestionsUi(detailVM.suggestions(id, SUGGESTIONS), SUGGESTIONS, previews) { song, added ->
                        if (added) playlistsVersion++
                        confirm(if (added) appString(R.string.suggest_added, song.title) else appString(R.string.track_playlists_save_error))
                    }
                } else null,
                onDownloadAll = {
                    detailState.data?.let { data ->
                        scope.launch {
                            confirm(downloadDetail(repository, container.downloadManager,
                                kind, id, data, account, downloadsHeld))
                        }
                    }
                },
                onRemoveDownloads = {
                    val tracks = detailState.data?.tracks.orEmpty()
                    scope.launch(Dispatchers.IO) {
                        if (keepsDownloads && kind == "playlist" && account != null && (!offlineMode || repository.isActivePlaylistDownload(id)))
                            store.setPlaylistAutoDownload(account, id, false)
                        if (account.orEmpty() != container.currentAccountKey()) return@launch
                        val removed = (kind == "album" || kind == "playlist") && repository.removeDownloadedCollection(id, kind)
                        if (!removed && repository.removeLooseDownloads(kind, id, tracks.map { it.id })) confirm(appString(R.string.downloads_kept_listed))
                    }
                },
                onLoadMore = { detailVM.loadMore() },
                canDownload = !onlyDevice,
                artistInfo = detailState.artistInfo,
                onExpand = onExpand,
            )
        }

    val settingsGraph: NavGraphBuilder.(NavHostController, PaddingValues) -> Unit = { nav, padding ->
        // a page beside the settings list is alone in its pane. popped, it would stay on screen but stop updating, so back leaves the settings instead
        val pop: () -> Unit = { if (nav === navController || nav.previousBackStackEntry != null) nav.popBackStack() else navController.popBackStack() }
        composable(Routes.SETTINGS_ADVANCED_AUDIO) {
            AdvancedAudioSettingsScreen(padding, onBack = pop, onOpen = { nav.navigate(it.route) }, available = { it.route !in unportedRoutes })
        }
        composable(Routes.SETTINGS_ACCOUNTS) {
            AccountsScreen(
                contentPadding = padding,
                onBack = pop,
                onSwitch = { s ->
                    scope.launch { container.switchSession(s) }
                    confirm(appString(R.string.text_switched_to_c57200, s.typeLabel.localizedMediaType()))
                    if (nav === navController) nav.popBackStack()
                },
                onForget = { s -> scope.launch { container.forgetSavedSession(s) } },
                onAddAccount = { authVM.reset(); navController.navigate(Routes.SIGN_IN) },
                onSignIn = { type -> authVM.reset(); authVM.selectType(type); navController.navigate(Routes.SIGN_IN) },
            )
        }
        composable(Routes.SETTINGS_PLAYBACK) {
            PlaybackSettingsScreen(
                contentPadding = padding, onBack = pop,
                onOpenOutput = { nav.navigate(Routes.SETTINGS_OUTPUT) },
                onOpenLoudness = { nav.navigate(Routes.SETTINGS_LOUDNESS) },
                onOpenEq = { nav.navigate(Routes.SETTINGS_EQ) },
            )
        }
        composable(Routes.SIGNAL_PATH) {
            SignalPathScreen(padding, player.measuredPath, onBack = pop, onOpenOutput = { nav.navigate(Routes.SETTINGS_OUTPUT) })
        }
        composable(Routes.SETTINGS_OUTPUT) {
            AudioOutputSettingsScreen(padding, onBack = pop, onOpenSignalPath = { nav.navigate(Routes.SIGNAL_PATH) })
        }
        composable(Routes.SETTINGS_LOUDNESS) {
            LoudnessSettingsScreen(padding, onBack = pop, onOpenEq = { nav.navigate(Routes.SETTINGS_EQ) }, onOpenSignalPath = { nav.navigate(Routes.SIGNAL_PATH) })
        }
        composable(Routes.SETTINGS_BACKUP) {
            BackupScreen(padding, container.backupManager, onBack = pop, confirm = { confirm(it) })
        }
        composable(Routes.SETTINGS_HISTORY_IMPORT) {
            com.aurora.music.ui.screens.settings.HistoryImportScreen(padding, onBack = pop, confirm = { confirm(it) })
        }
        composable(Routes.SETTINGS_WHATS_NEW) {
            com.aurora.music.ui.screens.settings.WhatsNewSettingsScreen(padding, onBack = pop)
        }
        composable(Routes.SETTINGS_INSIGHTS) {
            com.aurora.music.ui.screens.settings.DetailedStatsScreen(padding, onBack = pop, onOpenInsights = { nav.navigate(Routes.INSIGHTS) },
                onOpenMap = { nav.navigate(Routes.LISTENING_MAP) })
        }
        composable(Routes.LISTENING_MAP) { com.aurora.music.ui.screens.stats.ListeningMapScreen(padding, onBack = pop) }
        composable(Routes.LISTENING_MAP + "/{songId}/{at}") { entry ->
            com.aurora.music.ui.screens.stats.ListeningMapScreen(padding, onBack = pop, songId = entry.arg("songId").ifBlank { null },
                at = entry.arg("at").toLongOrNull())
        }
        composable(Routes.INSIGHTS) {
            com.aurora.music.ui.screens.stats.InsightsScreen(padding, onBack = pop, onSetup = { nav.navigate(Routes.SETTINGS_INSIGHTS) },
                onOpenMap = { nav.navigate(Routes.LISTENING_MAP) })
        }
        composable(Routes.INSIGHTS + "/{period}/{date}") { entry ->
            val period = runCatching { RecapPeriod.valueOf(entry.arg("period")) }.getOrDefault(RecapPeriod.MONTH)
            val date = runCatching { LocalDate.parse(entry.arg("date")) }.getOrDefault(LocalDate.now())
            com.aurora.music.ui.screens.stats.InsightsScreen(padding, onBack = pop, onSetup = { nav.navigate(Routes.SETTINGS_INSIGHTS) },
                initialWindow = RecapWindow.containing(period, date), onOpenMap = { nav.navigate(Routes.LISTENING_MAP) })
        }
        composable(Routes.SETTINGS_COPY) { com.aurora.music.ui.screens.settings.CopySettingsScreen(padding, onBack = pop) }
        composable(Routes.SETTINGS_DIAGNOSTIC_RUN) { com.aurora.music.ui.screens.settings.DiagnosticRunScreen(padding, onBack = pop, confirm = { confirm(it) }) }
        composable(Routes.SETTINGS_DIAGNOSTIC_LOGS) {
            com.aurora.music.ui.screens.settings.DiagnosticLogsScreen(padding, onBack = pop, onOpen = { nav.navigate(Routes.diagnosticLog(it)) }, confirm = { confirm(it) })
        }
        composable(Routes.SETTINGS_DIAGNOSTIC_LOG) { entry ->
            // deleting takes a moment, in which somebody may already have gone back
            com.aurora.music.ui.screens.settings.DiagnosticLogScreen(padding, entry.arg("name"), onBack = { if (nav.currentBackStackEntry?.id == entry.id) pop() }, confirm = { confirm(it) })
        }
        composable(Routes.SETTINGS_CONNECT) { ConnectSettingsScreen(padding, onBack = pop) }
        composable(Routes.SETTINGS_INTEGRATIONS) {
            IntegrationsSettingsScreen(
                contentPadding = padding,
                onBack = pop,
                onOpenLyrics = { nav.navigate(Routes.SETTINGS_INTEGRATION_LYRICS) },
                onOpenLastfm = { nav.navigate(Routes.SETTINGS_INTEGRATION_LASTFM) },
                onOpenListenBrainz = { nav.navigate(Routes.SETTINGS_INTEGRATION_LISTENBRAINZ) },
                onOpenMusicBrainz = { nav.navigate(Routes.SETTINGS_INTEGRATION_MUSICBRAINZ) },
                onOpenArtistInfo = { nav.navigate(Routes.SETTINGS_INTEGRATION_ARTIST_INFO) },
                onOpenDiscord = { nav.navigate(Routes.SETTINGS_INTEGRATION_DISCORD) },
                onOpenAcoustId = { nav.navigate(Routes.SETTINGS_INTEGRATION_ACOUSTID) },
            )
        }
        composable(Routes.SETTINGS_COMPARISON) {
            val comparisonVM = viewModel { com.aurora.music.viewmodel.ComparisonViewModel(container, player) }
            com.aurora.music.ui.screens.settings.ComparisonScreen(padding, onBack = pop, onOpenPresets = { nav.navigate(Routes.SETTINGS_PROCESSING_PRESETS) },
                currentSong = player.state.value.current, model = comparisonVM)
        }
        composable(Routes.SETTINGS_LISTENING) { com.aurora.music.ui.screens.settings.ListeningLevelsScreen(padding, onBack = pop) }
        composable(Routes.SETTINGS_TUNING) {
            com.aurora.music.ui.screens.settings.TuningProjectsScreen(contentPadding = padding, onBack = pop,
                onOpenRack = { nav.navigate(Routes.SETTINGS_PROCESSING_RACK) })
        }
        composable(Routes.SETTINGS_PRESET_RULES) { com.aurora.music.ui.screens.settings.PresetRulesScreen(padding, onBack = pop) }
        composable(Routes.SETTINGS_SONIC) { com.aurora.music.ui.screens.settings.SonicSettingsScreen(padding, onBack = pop) }
        composable(Routes.SETTINGS_INTEGRATION_ACOUSTID) { com.aurora.music.ui.screens.settings.AcoustIdIntegrationScreen(padding, pop) }
        composable(Routes.SETTINGS_INTEGRATION_DISCORD) {
            val settings = LocalDesktopContainer.current.settingsStore
            val discordScope = rememberCoroutineScope()
            var signingIn by remember { mutableStateOf(false) }
            com.aurora.music.ui.screens.settings.DiscordIntegrationScreen(padding, onBack = pop, onOpenDiscordLogin = { signingIn = true })
            if (signingIn) com.aurora.music.ui.screens.auth.DiscordLoginWindow(onClose = { signingIn = false }) { token ->
                signingIn = false
                discordScope.launch { settings.saveDiscord(token, "") }
            }
        }
        composable(Routes.SETTINGS_INTEGRATION_LYRICS) { LyricsIntegrationScreen(padding, pop) }
        composable(Routes.SETTINGS_INTEGRATION_LASTFM) { LastfmIntegrationScreen(padding, pop) }
        composable(Routes.SETTINGS_INTEGRATION_LISTENBRAINZ) { ListenBrainzIntegrationScreen(padding, pop) }
        composable(Routes.SETTINGS_INTEGRATION_MUSICBRAINZ) {
            val keys by store.musicBrainzKeys.collectAsStateWithLifecycle(initialValue = "" to "")
            com.aurora.music.ui.screens.settings.MusicBrainzIntegrationScreen(padding, pop, keys = keys)
        }
        composable(Routes.SETTINGS_INTEGRATION_ARTIST_INFO) { ArtistInfoIntegrationScreen(padding, pop) }
        Routes.APPEARANCE_PAGES.forEach { route ->
            composable(route) { AppearanceScreen(padding, onBack = pop, page = route, onOpen = { nav.navigate(it) }) }
        }
        composable(Routes.SETTINGS_NAV_MENU) { NavigationMenuScreen(padding, pop) }
        composable(Routes.SETTINGS_EQ) {
            EqualizerScreen(
                contentPadding = padding, signalPath = player.signalPath, onBack = pop,
                onOpenLoudness = { nav.navigate(Routes.SETTINGS_LOUDNESS) },
                onOpenProcessingPresets = { nav.navigate(Routes.SETTINGS_PROCESSING_PRESETS) },
                onOpenProcessingRack = { nav.navigate(Routes.SETTINGS_PROCESSING_RACK) },
                onOpenImpulses = { nav.navigate(Routes.SETTINGS_IMPULSES) },
                onOpenReverb = { nav.navigate(Routes.SETTINGS_REVERB) },
            )
        }
        composable(Routes.SETTINGS_REVERB) { com.aurora.music.ui.screens.settings.ReverbSettingsScreen(padding, onBack = pop) }
        composable(Routes.SETTINGS_LYRICS) { com.aurora.music.ui.screens.settings.LyricsSettingsScreen(padding, onBack = pop) }
        composable(Routes.SETTINGS_MERGE) { com.aurora.music.ui.screens.settings.MergeOptionsScreen(padding, onBack = pop) }
        composable(Routes.SETTINGS_PROCESSING_PRESETS) {
            ProcessingPresetsScreen(padding, onBack = pop, onOpenSignalPath = { nav.navigate(Routes.SIGNAL_PATH) })
        }
        composable(Routes.SETTINGS_PROCESSING_RACK) {
            ProcessingRackScreen(
                contentPadding = padding, signalPath = player.signalPath, onBack = pop,
                onOpenPresets = { nav.navigate(Routes.SETTINGS_PROCESSING_PRESETS) },
                onOpenSignalPath = { nav.navigate(Routes.SIGNAL_PATH) },
                onOpenTuning = null,
                onOpenImpulses = { nav.navigate(Routes.SETTINGS_IMPULSES) },
            )
        }
        composable(Routes.SETTINGS_IMPULSES) { ConvolutionLibraryScreen(padding, player.signalPath, pop) }
        composable(Routes.SETTINGS_VISUALIZER) { VisualizerSettingsScreen(padding, pop, playerState.current) }
        composable(Routes.SETTINGS_SOURCES) { SourcesSettingsScreen(padding, onBack = pop, onArtistSeparators = { nav.navigate(Routes.SETTINGS_ARTIST_SEPARATORS) },
            onHiddenSongs = { nav.navigate(Routes.SETTINGS_HIDDEN_SONGS) }) }
        composable(Routes.SETTINGS_HIDDEN_SONGS) { com.aurora.music.ui.screens.settings.HiddenSongsScreen(padding, onBack = pop) }
        composable(Routes.SETTINGS_ARTIST_SEPARATORS) { com.aurora.music.ui.screens.settings.ArtistSeparatorsScreen(padding, onBack = pop) }
        composable(Routes.SETTINGS_STORAGE) { StorageSettingsScreen(padding, pop, onOpenYouTubeDownload = { nav.navigate(Routes.YOUTUBE_DOWNLOAD) },
            onOpenHistoryImport = { nav.navigate(Routes.SETTINGS_HISTORY_IMPORT) }) }
        composable(Routes.YOUTUBE_DOWNLOAD) {
            com.aurora.music.ui.screens.youtube.YouTubeDownloadScreen(padding, onBack = pop,
                onOpenSettings = { nav.navigate(Routes.SETTINGS_STORAGE) { launchSingleTop = true } })
        }
        composable(Routes.SETTINGS_ABOUT) { AboutSettingsScreen(padding, pop) }
        composable(Routes.SETTINGS_LANGUAGE) { LanguageSettingsScreen(padding, pop) }
    }

    val startRadio: (Song) -> Unit = { song -> player.startSonicRadio(song) { confirm(it) } }
    val hiddenIndex by container.hiddenSongs.collectAsStateWithLifecycle()
    // the server keeps the mark; the place kept here follows it so the next play starts where the mark says
    val spokenFinished: (com.aurora.music.model.Song, Boolean) -> Unit = remember(container) { { song, finished ->
        scope.launch {
            val done = try { container.repository.setSpokenFinished(song, finished) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
            if (done) song.spokenPart?.let { container.resumePoints.markSpokenFinished(it.itemId, finished) }
            else {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(appString(R.string.spoken_mark_failed), duration = androidx.compose.material3.SnackbarDuration.Short)
            }
        }
    } }
    val hideSong: (Song, Boolean) -> Unit = remember(container, player) { { song, hide ->
        val entry = com.aurora.music.data.HiddenSong.of(song)
        scope.launch {
            if (!hide) {
                container.hiddenSongs.value.entriesFor(song).forEach { container.settingsStore.setSongHidden(it, false) }
                return@launch
            }
            container.settingsStore.setSongHidden(entry, true)
            val putBack = player.dropFromQueue(com.aurora.music.data.HiddenSongs(listOf(entry))::hides)
            snackbarHostState.currentSnackbarData?.dismiss()
            if (snackbarHostState.showSnackbar(appString(R.string.hidden_songs_done, song.title), appString(R.string.text_undo_39fc72),
                    duration = androidx.compose.material3.SnackbarDuration.Short) == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                container.settingsStore.setSongHidden(entry, false)
                putBack()
            }
        }
    } }
    val blockArtist: (String, Boolean) -> Unit = remember(container, player) { { name, block ->
        scope.launch {
            container.settingsStore.setArtistBlocked(name, block)
            if (!block) return@launch
            val putBack = player.dropFromQueue(container.hiddenSongs.value.onlyArtist(name)::hides)
            snackbarHostState.currentSnackbarData?.dismiss()
            if (snackbarHostState.showSnackbar(appString(R.string.blocked_artist_done, name), appString(R.string.text_undo_39fc72),
                    duration = androidx.compose.material3.SnackbarDuration.Short) == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                container.settingsStore.setArtistBlocked(name, false)
                putBack()
            }
        }
    } }
    val connection by androidx.compose.runtime.rememberUpdatedState(CollectionConnection(currentServer, remember(session) { session?.accountKey() },
        offlineMode, keepsDownloads, pins = pins))
    val playlistSync = remember(container) { com.aurora.music.ui.copying.PlaylistSync(container.deviceCopies) }
    val collectionMenus = remember(container, player, taps) {
        CollectionMenus(container.repository, container.settingsStore, container.follows, scope, taps,
            connection = { connection },
            likedIds = { player.state.collectAsStateWithLifecycle().value.likedIds },
            play = { kind, id, songs, total, shuffle ->
                if (shuffle) player.shuffleCollection(kind, id, songs, total) else player.playCollection(kind, id, songs, null, total)
            },
            addToQueue = player::addToQueue,
            toggleLike = player::toggleLike,
            open = { kind, id -> player.setExpanded(false); openDetail(kind, id) },
            editSmart = { id -> navController.navigate(Routes.smartEdit(id)) },
            save = { title, text ->
                val file = FilePickers.saveFile(appString(R.string.text_export_as_m3u_5189ed), "${title.replace(Regex("[\\\\/:*?\"<>|]"), "_")}.m3u8")
                if (file != null) {
                    val saved = withContext(Dispatchers.IO) { runCatching { file.writeText(text) }.isSuccess }
                    confirm(appString(if (saved) R.string.text_playlist_exported_0efbda else R.string.text_export_failed_d6c17e))
                }
            },
            message = ::confirm,
        )
    }
    // the sidebar lists playlists too, wherever one was renamed, moved or deleted
    LaunchedEffect(container) { container.repository.playlistChanges.collect { playlistsVersion++ } }
    CompositionLocalProvider(com.aurora.music.ui.components.LocalPagesOpened provides pagesOpened) {
    val showAverage by store.musicBrainzAverage.collectAsStateWithLifecycle(initialValue = true)
    RateHost(remember(container) { LiveRatings(container.ratings) }, average = showAverage, onConnect = { service ->
        uncoverPages()
        relatedSong = null
        player.setExpanded(false)
        showVisualizer = false
        navController.navigate(if (service == RatingService.MUSICBRAINZ) Routes.SETTINGS_INTEGRATION_MUSICBRAINZ else Routes.SETTINGS_INTEGRATION_LISTENBRAINZ) { launchSingleTop = true }
    }) {
    CompositionLocalProvider(
        LocalShownEntry provides androidx.compose.runtime.rememberUpdatedState(backStackEntry?.id),
        com.aurora.music.ui.playlist.LocalSongSelecting provides selection.selecting,
        com.aurora.music.ui.playlist.LocalSelectionController provides selection,
        com.aurora.music.ui.components.LocalStartRadio provides startRadio,
        com.aurora.music.ui.explore.LocalRelated provides remember { { song: Song -> relatedList = null; relatedSong = song } }.takeIf { exploreAvailable },
        com.aurora.music.ui.explore.LocalRelatedList provides remember { { list: com.aurora.music.explore.DigList -> relatedSong = null; relatedList = list } }.takeIf { exploreAvailable },
        com.aurora.music.ui.explore.LocalDig provides remember(container, openDigging) { { song: Song -> container.dig.start(song, elsewhere = true); openDigging() } }.takeIf { exploreAvailable },
        com.aurora.music.ui.explore.LocalDigList provides remember(container, openDigging) { { list: com.aurora.music.explore.DigList -> container.dig.start(list); openDigging() } }.takeIf { exploreAvailable },
        com.aurora.music.ui.components.LocalCanLike provides container.repository::canLikeSong,
        com.aurora.music.ui.components.LocalHiddenSongs provides hiddenIndex,
        com.aurora.music.ui.components.LocalHideSong provides hideSong,
        com.aurora.music.ui.components.LocalSpokenFinished provides spokenFinished,
        com.aurora.music.ui.components.LocalBlockArtist provides blockArtist,
        LocalFindPlayingSong provides rememberFindPlayingSong(playerState.origin, playerState.hasTrack && !playerState.remote,
            playerState.queue.isNotEmpty()) { collection ->
            if (collection == null) {
                playerPaneRequest = PlayerPane.QUEUE
                player.setExpanded(true)
            } else {
                val live = player.state.value
                val focus = SongFocus.fromQueue(player.anchor(live.current), live.queue, live.currentIndex)
                player.setExpanded(false)
                navController.showSongIn(collection.first, collection.second, focus, fromExpandedPlayer = live.expanded)
            }
        },
        LocalCollectionMenus provides collectionMenus,
        com.aurora.music.ui.copying.LocalPlaylistSync provides playlistSync.takeIf { connect != null },
        LocalQueuePlayback provides remember(player, playerState.origin, playerState.isPlaying, playerState.shuffle, playerState.smartShuffle, playerState.remote) {
            QueuePlayback(playerState.origin, playerState.isPlaying, CollectionShuffle.from(playerState.shuffle, playerState.smartShuffle),
                smartAvailable = !playerState.remote, toggle = player::togglePlay,
                cyclePlayingShuffle = { origin ->
                    val live = player.state.value
                    val matches = live.isPlaying && live.origin == origin
                    if (matches) player.toggleShuffle()
                    matches
                })
        },
        com.aurora.music.ui.components.LocalLikeMenu provides remember(player) { com.aurora.music.ui.components.LikeMenu(player::likeOptions, player::setLikedOn, player::likedSources) },
        com.aurora.music.ui.components.LocalRepostMenu provides remember(container) { com.aurora.music.ui.components.RepostMenu(container.repository, scope, ::confirm) },
        com.aurora.music.ui.components.LocalMatchPicker provides remember { { song: Song -> matchSong = song } },
        com.aurora.music.ui.screens.player.LocalSongSources provides remember(player) {
            com.aurora.music.ui.screens.player.SongSources(
                copies = { song -> container.repository.sourceCopies(player.anchor(song), song) },
                releaseType = { song -> container.repository.detail("album", song.albumId)?.info?.typeLabel },
                canRematch = { song -> com.aurora.music.data.TrackChoices.matchKey(song.streamUrl) != null || container.repository.sourceType(song)?.isCatalogue == true },
                playFrom = { song, copy -> player.swapCurrent(copy, replacing = song.id) },
                rematch = { song -> matchSong = song },
                open = { kind, id -> player.setExpanded(false); openDetail(kind, id) },
                manySources = { container.repository.mergedSources.size > 1 },
                linksSongs = { container.repository.linksSongs },
                links = container.repository::songLinks,
                copyLink = { link ->
                    copyText(link.url)
                    confirm(appString(R.string.song_link_copied, link.label))
                },
            )
        },
        com.aurora.music.ui.screens.player.LocalPlayerPanes provides
            (if (exploreAvailable && !playerState.isMix) PlayerPane.entries else listOf(PlayerPane.LYRICS, PlayerPane.QUEUE)).let { if (aiDjActive) it - PlayerPane.QUEUE else it },
    ) {
    com.aurora.music.ui.playlist.SelectionDialogs(selection)
    CollectionMenuHost(collectionMenus)
    relatedSong?.let { song -> com.aurora.music.ui.explore.RelatedSheet(container.related, sheetHost, song, 16.dp) { relatedSong = null } }
    relatedList?.let { list -> com.aurora.music.ui.explore.RelatedSheet(container.related, sheetHost, list, 16.dp) { relatedList = null } }
    matchSong?.let { song -> com.aurora.music.ui.components.MatchPickerDialog(song, ::confirm, onSwap = { player.swapCurrent(it, replacing = song.id) }) { matchSong = null } }
    com.aurora.music.ui.components.GuestLikesPrompt(savedSessions, container.guestLikes, container::moveGuestLikes, container::guestLikesHeld,
        onMoved = { player.refreshLikes() }, notify = ::confirm, canTake = container::acceptsGuestLikes)
    com.aurora.music.ui.components.FollowsPrompt(savedSessions, container.settingsStore.followedArtists.collectAsState(emptyList()).value,
        container::keepsFollows, container::moveFollows, onMoved = { container.follows.refresh() }, notify = ::confirm)
    if (starPrompt && whatsNew == null && sessionReady == true && currentRoute != Routes.SIGN_IN) {
        LaunchedEffect(Unit) { store.setStarPromptSeen() }
        com.aurora.music.ui.components.StarPrompt(onClose = { starPrompt = false })
    }
    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen,
        drawerContent = {
            ModalDrawerSheet(drawerState = drawerState, drawerContainerColor = MaterialTheme.colorScheme.surface) {
                // a closed drawer stays composed for its anchors, so it skips the collection rows until it opens
                val drawerShown = !drawerState.isClosed || drawerState.isAnimationRunning
                TabletSidebar(
                    currentRoute = currentRoute,
                    username = profileAppearance.name,
                    server = serverDisplayName,
                    avatarUrl = profileAppearance.avatarUrl,
                    layout = navLayout,
                    onOpen = { item -> closeDrawerThen { openNavItem(item) } },
                    onProfile = { closeDrawerThen { navController.navigate(Routes.PROFILE) { launchSingleTop = true } } },
                    onSettings = { closeDrawerThen { navController.navigate(Routes.SETTINGS) { launchSingleTop = true } } },
                    playlists = if (drawerShown) sidebarPlaylists else emptyList(),
                    pins = if (drawerShown) sidebarPins else emptyList(),
                    selectedId = detailId,
                    onOpenCollection = { kind, id -> closeDrawerThen { openDetail(kind, id) } },
                    inverse = bars == BarStyle.SPOTLIGHT, soft = bars == BarStyle.COVER,
                )
            }
        },
    ) {
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.type == PointerEventType.Press && event.buttons.isBackPressed) onShortcut(Shortcut.BACK)
                    }
                }
            },
        ) {
            if (rail) {
                Box(Modifier.fillMaxHeight().graphicsLayer { alpha = shellAlpha }
                    .then(if (dockVisible) Modifier.padding(bottom = dockHeight + dockGap + pageFade * 0.6f) else Modifier)) {
                    if (shell.expandedSidebar) {
                        TabletSidebar(
                            currentRoute = currentRoute,
                            username = profileAppearance.name,
                            server = serverDisplayName,
                            avatarUrl = profileAppearance.avatarUrl,
                            layout = navLayout,
                            onOpen = { openNavItem(it) },
                            onProfile = { navController.navigate(Routes.PROFILE) { launchSingleTop = true } },
                            onSettings = { navController.navigate(Routes.SETTINGS) { launchSingleTop = true } },
                            playlists = sidebarPlaylists,
                            pins = sidebarPins,
                            selectedId = detailId,
                            onOpenCollection = { kind, id -> openDetail(kind, id) },
                            inverse = bars == BarStyle.SPOTLIGHT, soft = bars == BarStyle.COVER,
                        )
                    } else {
                        TabletNavigationRail(currentRoute, navLayout.main, { openNavItem(it) }, { openDrawer() },
                            inverse = bars == BarStyle.SPOTLIGHT, edgeMark = bars == BarStyle.CONSOLE, soft = bars == BarStyle.COVER) {
                            navController.navigate(Routes.SETTINGS) { launchSingleTop = true }
                        }
                    }
                }
            }
            Scaffold(
                modifier = Modifier.graphicsLayer { alpha = shellAlpha }.padding(start = if (rail) shell.navWidth + navGap else 0.dp)
                    .then(if (dockVisible) Modifier.padding(bottom = if (lightsFoot) dockHeight else dockHeight + dockGap + panelSpacing) else Modifier),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    if (showChrome && (activeDownloads > 0 || offlineMode || selection.selecting.active)) {
                        Column(
                            Modifier.fillMaxWidth()
                                .padding(start = gutter, end = gutter, top = 8.dp, bottom = if (pageFade > 0.dp) pageFade / 2 else if (dockVisible) 0.dp else 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (activeDownloads > 0 && !offlineMode) {
                                DownloadProgressBanner(count = activeDownloads)
                                Spacer(Modifier.height(8.dp))
                            }
                            com.aurora.music.ui.playlist.SelectionBar(selection, Modifier.padding(bottom = if (offlineMode) 8.dp else 0.dp))
                            if (offlineMode) {
                                Row(
                                    Modifier.paperClip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f))
                                        .padding(horizontal = 14.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Filled.CloudOff, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(appString(R.string.text_offline_mode_66cf31), style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                        }
                    }
                },
            ) { scaffolding ->
                val inner = if (pageFade > 0.dp) remember(scaffolding, pageFade) { RaisedPadding(scaffolding, pageFade) } else scaffolding
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        CompositionLocalProvider(LocalLightsShown provides pagesShown) { NavHost(
                            navController = navController,
                            startDestination = startDestination,
                            // the nav host stays on none; screenEnter fades each page in from outside it
                            modifier = Modifier.fillMaxSize().screenEnter(backStackEntry?.id),
                            enterTransition = { EnterTransition.None },
                            exitTransition = { ExitTransition.None },
                            popEnterTransition = { EnterTransition.None },
                            popExitTransition = { ExitTransition.None },
                        ) {
                            composable(Routes.SIGN_IN) {
                                val onSignedIn: () -> Unit = { navController.navigate(Routes.HOME) { popUpTo(Routes.SIGN_IN) { inclusive = true } } }
                                SignInScreen(
                                    state = authState,
                                    onSelectType = authVM::selectType,
                                    onScheme = authVM::onScheme,
                                    onHost = authVM::onHost,
                                    onUsername = authVM::onUsername,
                                    onPassword = authVM::onPassword,
                                    onBack = authVM::back,
                                    canContinueServer = authVM.canContinueServer,
                                    onContinueServer = authVM::continueToCredentials,
                                    canSubmit = authVM.canSubmit,
                                    onSignIn = {
                                        authVM.signIn {
                                            navController.navigate(Routes.HOME) { popUpTo(Routes.SIGN_IN) { inclusive = true } }
                                        }
                                    },
                                    onLocal = authVM::signInLocal,
                                    musicFolders = musicFolders,
                                    onAddFolder = authVM::addMusicFolder,
                                    onRemoveFolder = authVM::removeMusicFolder,
                                    savedSessions = savedSessions,
                                    onUseSaved = { authVM.useSaved(it) },
                                    onConnectYouTubeMusic = { authVM.connectYouTubeMusic(it, onSignedIn) },
                                    onConnectSpotifyWeb = { cookie, profile -> authVM.connectSpotifyWeb(cookie, profile, onSignedIn) },
                                    onConnectSoundCloud = { authVM.connectSoundCloud(it, onSignedIn) },
                                    onConnectAppleMusic = { authVM.connectAppleMusic(it, onSignedIn) },
                                    onQuickConnect = { authVM.quickConnect(onSignedIn) },
                                    onCancelQuickConnect = authVM::cancelQuickConnect,
                                    onContinueAsGuest = { authVM.continueAsGuest(onSignedIn) },
                                    spotifyOperations = container.spotifyWeb.operations,
                                    onExit = if (sessionReady == true) ({
                                        authVM.reset()
                                        if (!navController.popBackStack()) navController.navigate(Routes.HOME) { popUpTo(Routes.SIGN_IN) { inclusive = true } }
                                    }) else null,
                                )
                            }
                            composable(Routes.NOTIFICATIONS) {
                                RecapInboxScreen(inner, { navController.popBackStack() }) {
                                    navController.navigate("recap/${it.period.name}/${it.start}")
                                }
                            }
                            composable("recap/{period}/{date}") { entry ->
                                val period = runCatching { RecapPeriod.valueOf(entry.arg("period")) }.getOrDefault(RecapPeriod.DAY)
                                val date = runCatching { LocalDate.parse(entry.arg("date")) }.getOrDefault(LocalDate.now().minusDays(1))
                                ListeningStatsScreen(inner, { navController.popBackStack() }, { playById(it) }, { k, i -> openDetail(k, i) },
                                    RecapWindow.containing(period, date),
                                    onOpenInsights = { w -> navController.navigate("${Routes.INSIGHTS}/${w.period.name}/${w.start}") })
                            }
                            composable(Routes.HOME) {
                                val homeVM = viewModel(viewModelStoreOwner = rootOwner) { HomeViewModel(container) }
                                val homeState by homeVM.state.collectAsStateWithLifecycle()
                                val mixes by container.madeForYou.mixes.collectAsStateWithLifecycle()
                                HomeScreen(
                                    mixes = mixes,
                                    contentPadding = inner,
                                    state = homeState,
                                    username = profileAppearance.name,
                                    avatarUrl = profileAppearance.avatarUrl,
                                    onOpenDrawer = { openDrawer() },
                                    onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                                    onOpenDetail = { kind, id -> openDetail(kind, id) },
                                    onPlayAlbum = { playCollection("album", it) },
                                    onPlayAll = { songs, index -> player.playAll(songs, index) },
                                    onLoadMore = homeVM::loadMore,
                                    onRetry = { homeVM.load() },
                                    onSelectFeed = homeVM::selectFeed,
                                    onOpenNotifications = { navController.navigate(Routes.NOTIFICATIONS) },
                                    onAddSource = { authVM.reset(); navController.navigate(Routes.SIGN_IN) },
                                    sourceLabel = session?.typeLabel?.localizedMediaType().orEmpty(),
                                    onOpenSignalPath = { navController.navigate(Routes.SIGNAL_PATH) { launchSingleTop = true } },
                                    onOpenStats = { navController.navigate(Routes.STATS) { launchSingleTop = true } },
                                    onOpenSearch = { navigateTopLevel(Routes.SEARCH) },
                                    onPlayCollection = { kind, id, shuffle -> playCollection(kind, id, shuffle) },
                                )
                            }
                            composable(Routes.EXPLORE) {
                                com.aurora.music.ui.screens.explore.ExploreScreen(container.explore, exploreHost, online = !offlineMode, contentPadding = inner)
                            }
                            composable(Routes.DIG) {
                                com.aurora.music.ui.screens.explore.DigScreen(container.dig, exploreHost, online = !offlineMode, contentPadding = inner, onBack = { navController.popBackStack() })
                            }
                            composable(Routes.TAG_EDIT, arguments = listOf(navArgument("songId") { defaultValue = "" })) { entry ->
                                val songId = entry.arg("songId")
                                val tagVM = viewModel(key = "tag-edit-$songId") { com.aurora.music.viewmodel.TagEditViewModel(container) }
                                LaunchedEffect(songId) { tagVM.load(songId) }
                                val tagState by tagVM.state.collectAsStateWithLifecycle()
                                com.aurora.music.ui.screens.detail.TagEditScreen(contentPadding = inner, state = tagState, onEdit = tagVM::edit, onMatch = tagVM::matchOnline,
                                    onApplyMatch = tagVM::applyMatch, onIdentify = if (container.acoustId.available && tagState.localFile) ({ tagVM.identify() }) else null,
                                    // a save can end while the page is already sliding out
                                    identifying = tagState.identifying, onRetry = { tagVM.load(songId) }, onBack = { if (navController.currentBackStackEntry?.id == entry.id) navController.popBackStack() },
                                    confirm = { confirm(it) })
                            }
                            composable(Routes.AI_PLAYLIST) {
                                com.aurora.music.ui.screens.aidj.AiPlaylistScreen(
                                    contentPadding = inner,
                                    current = playerState.current.takeIf { it.id.isNotEmpty() },
                                    onBack = { navController.popBackStack() },
                                    onPlay = { songs, index -> player.playAll(songs, index) },
                                    onMessage = { confirm(it) },
                                )
                            }
                            composable(Routes.RADIO) {
                                com.aurora.music.ui.screens.radio.RadioScreen(contentPadding = inner, onBack = { navController.popBackStack() }, onPlay = { player.play(it) })
                            }
                            composable(Routes.PODCASTS) {
                                val libraryVM = viewModel(viewModelStoreOwner = rootOwner) { LibraryViewModel(container) }
                                LaunchedEffect(libraryVM) { libraryVM.refreshIfStale() }
                                val libraryState by libraryVM.state.collectAsStateWithLifecycle()
                                com.aurora.music.ui.screens.podcasts.PodcastsScreen(contentPadding = inner, onBack = { navController.popBackStack() },
                                    onOpenPodcast = { p -> navController.navigate(Routes.podcastDetail(p.feedUrl, p.displayTitle, p.imageUrl.orEmpty(), p.author.orEmpty())) },
                                    serverShows = libraryState.spoken.shows, onOpenShow = { openDetail("album", it.id) })
                            }
                            composable(Routes.AUDIOBOOKS) {
                                val libraryVM = viewModel(viewModelStoreOwner = rootOwner) { LibraryViewModel(container) }
                                LaunchedEffect(libraryVM) { libraryVM.refreshIfStale() }
                                val libraryState by libraryVM.state.collectAsStateWithLifecycle()
                                com.aurora.music.ui.screens.podcasts.AudiobooksScreen(contentPadding = inner, books = libraryState.spoken.audiobooks,
                                    loading = libraryState.loading, onBack = { navController.popBackStack() }, onOpenBook = { openDetail("album", it.id) })
                            }
                            composable(Routes.PODCAST_DETAIL, arguments = listOf(navArgument("feed") { defaultValue = "" }, navArgument("title") { defaultValue = "" },
                                navArgument("image") { defaultValue = "" }, navArgument("author") { defaultValue = "" })) { entry ->
                                com.aurora.music.ui.screens.podcasts.PodcastDetailScreen(contentPadding = inner, feedUrl = entry.arg("feed"), title = entry.arg("title"),
                                    imageUrl = entry.arg("image"), author = entry.arg("author"), onBack = { navController.popBackStack() }, onPlay = { player.playAll(listOf(it), 0, it.playbackCollection) })
                            }
                            composable(Routes.EXPLORE_CATEGORY,
                                arguments = listOf(navArgument("params") { defaultValue = "" }, navArgument("title") { defaultValue = "" })) { entry ->
                                com.aurora.music.ui.screens.explore.ExploreShelvesScreen(container.explore, exploreHost, name = entry.arg("title"), params = entry.arg("params"),
                                    contentPadding = inner, onBack = { navController.popBackStack() })
                            }
                            composable(Routes.SEARCH) {
                                val searchVM = viewModel(viewModelStoreOwner = rootOwner) { SearchViewModel(container) }
                                val searchState by searchVM.state.collectAsStateWithLifecycle()
                                val recentSearches by searchVM.recentSearches.collectAsStateWithLifecycle()
                                val homeVM = viewModel(viewModelStoreOwner = rootOwner) { HomeViewModel(container) }
                                val homeState by homeVM.state.collectAsStateWithLifecycle()
                                LaunchedEffect(Unit) { searchVM.open() }
                                LaunchedEffect(searchState.results.songs) {
                                    // results change on every letter, and asking about likes can cost a request
                                    kotlinx.coroutines.delay(400)
                                    player.checkLiked(searchState.results.songs.take(com.aurora.music.search.SearchIndex.SONGS))
                                }
                                SearchScreen(
                                    contentPadding = inner,
                                    state = searchState,
                                    likedIds = playerState.likedIds,
                                    currentSongId = playerState.current.id,
                                    isPlaying = playerState.isPlaying,
                                    onQuery = searchVM::onQuery,
                                    onSelectSource = searchVM::selectSource,
                                    onToggleLongForm = searchVM::toggleLongForm,
                                    onFilters = searchVM::setFilters,
                                    onPlayAll = { songs, index -> player.playAll(songs, index) },
                                    onAddToQueue = { player.addToQueue(it); confirm(appString(R.string.text_added_to_queue_9d7749)) },
                                    onPlayNext = { player.playNext(it); confirm(appString(R.string.text_playing_next_b23445)) },
                                    onToggleLike = { player.toggleLike(it) },
                                    onOpenDetail = { kind, id -> openDetail(kind, id) },
                                    downloadedIds = downloadedIds,
                                    onDownload = onDownload,
                                    onRemoveDownload = onRemoveDownload,
                                    canDownload = !onlyDevice,
                                    recentSearches = recentSearches,
                                    onRecentClick = searchVM::recall,
                                    onRemoveRecent = { searchVM.removeRecent(it) },
                                    onClearRecents = { searchVM.clearRecents() },
                                    onCommitSearch = { searchVM.commit() }, onRetry = searchVM::retry, calls = searchCalls,
                                    jumpBackIn = if (com.aurora.music.data.HomeSection.RECENT in com.aurora.music.ui.theme.LocalUiPrefs.current.hiddenHomeSections) emptyList() else homeState.data.recentlyPlayed,
                                    onPlayCollection = { kind, id, shuffle -> playCollection(kind, id, shuffle) },
                                )
                            }
                            composable(Routes.LIBRARY) {
                                val libraryVM = viewModel(viewModelStoreOwner = rootOwner) { LibraryViewModel(container) }
                                // a fresh tab visit, not a return from a pushed detail, which would reset the scrolled list
                                var visited by rememberSaveable { mutableStateOf(false) }
                                LaunchedEffect(libraryVM) { if (!visited) { visited = true; libraryVM.refreshIfStale() } }
                                val libraryState by libraryVM.state.collectAsStateWithLifecycle()
                                LaunchedEffect(libraryState.songs.size) { player.checkLikedList(libraryState.songs) }
                                var librarySelection by androidx.compose.runtime.key(session?.accountKey()) { rememberSaveable { mutableStateOf<String?>(null) } }
                                LaunchedEffect(collectionMenus) { collectionMenus.deleted.collect { if (librarySelection == "${it.kind}:${it.id}") librarySelection = null } }
                                if (showImport) com.aurora.music.ui.screens.library.ImportPlaylistDialog(container.playlistImporter,
                                    onOpen = { id -> openDetail("playlist", id) },
                                    onImported = { libraryVM.load(); playlistsVersion++ }, onDismiss = { showImport = false })
                                BoxWithConstraints(Modifier.fillMaxSize()) {
                                    val split = rail && maxWidth >= 960.dp
                                    val selected = librarySelection?.split(":", limit = 2)?.takeIf { split && it.size == 2 }
                                    BackHandler(enabled = split && librarySelection != null) { librarySelection = null }
                                    val listPane = rememberPaneWidth(savedLibraryWidth)
                                    val listWidth = listPane.resolve(
                                        default = if (maxWidth >= 1500.dp) 560.dp else 440.dp,
                                        min = TabletMetrics.SplitListMinWidth,
                                        max = maxWidth - TabletMetrics.SplitPaneMinWidth - TabletMetrics.DividerWidth - TabletMetrics.WindowInset,
                                    )
                                    Row(Modifier.fillMaxSize()) {
                                        Box(if (selected != null) Modifier.width(listWidth).fillMaxHeight() else Modifier.weight(1f).fillMaxHeight()) {
                                            LibraryScreen(
                                                contentPadding = inner,
                                                onOpenMix = openMix,
                                                state = libraryState,
                                                onEditTags = editTags,
                                                serverTagEditing = serverTagEditing,
                                                username = profileAppearance.name,
                                                onVisibleSongs = player::checkVisibleLiked,
                                                likedIds = playerState.likedIds,
                                                currentSongId = playerState.current.id,
                                                isPlaying = playerState.isPlaying,
                                                onFilter = libraryVM::setFilter,
                                                onTabs = libraryVM::setTabs,
                                                onSort = libraryVM::setSort,
                                                onToggleLayout = libraryVM::toggleLayout,
                                                onOpenDrawer = { openDrawer() },
                                                onPlayAll = { songs, index -> player.playAll(songs, index) },
                                                onAddToQueue = { player.addToQueue(it); confirm(appString(R.string.text_added_to_queue_9d7749)) },
                                                onPlayNext = { player.playNext(it); confirm(appString(R.string.text_playing_next_b23445)) },
                                                onToggleLike = { player.toggleLike(it) },
                                                onOpenDetail = { kind, id -> if (split && kind in splitKinds) librarySelection = "$kind:$id" else openDetail(kind, id) },
                                                downloadedIds = downloadedIds,
                                                onDownload = onDownload,
                                                onRemoveDownload = onRemoveDownload,
                                                onOpenSearch = { navigateTopLevel(Routes.SEARCH) },
                                                playlistTargets = { repository.playlistTargets(libraryVM.scope()) },
                                                onSelectView = libraryVM::selectView,
                                                onCreatePlaylist = { name, description, target ->
                                                    playlistMutation { repository.createPlaylist(name, libraryVM.scope(), description, target) }.also { created ->
                                                        if (created) {
                                                            libraryVM.load()
                                                            playlistsVersion++
                                                        }
                                                    }
                                                },
                                                onCreateSmart = { navController.navigate(Routes.smartEdit()) },
                                                onImportM3u = { showImport = true },
                                                onOpenFolders = { navController.navigate(Routes.folders()) },
                                                onOpenRadio = { navController.navigate(Routes.RADIO) },
                                                onAiDj = openAiDj.takeIf { player.aiDj != null },
                                                aiDjDetail = aiDjState?.takeIf { it.active }?.let { com.aurora.music.ui.screens.aidj.aiDjLabel(it) } ?: appString(R.string.ai_dj_tile_detail),
                                                onOpenPodcasts = { navController.navigate(Routes.PODCASTS) },
                                                onOpenAudiobooks = { navController.navigate(Routes.AUDIOBOOKS) },
                                                onOpenYouTubeDownload = { navController.navigate(Routes.YOUTUBE_DOWNLOAD) },
                                                onPlayCollection = { id, kind -> playCollection(kind, id) },
                                                onShuffleCollection = { id, kind -> playCollection(kind, id, shuffle = true) },
                                                canDownload = !onlyDevice,
                                                pins = remember(pins, libraryState.playlists, playlistsVersion) { pins.current(libraryState.playlists, container.repository::ownCover, ::playlistCountLabel) },
                                                onLoadMoreSongs = libraryVM::loadMoreSongs,
                                                onAllSongs = libraryVM::allSongs,
                                                onPlayAllSongs = { shuffle -> taps.play({ libraryVM.songQueue() }) { player.playSongs(it, shuffle = shuffle) } },
                                                onPlaySong = { song -> taps.play({ libraryVM.songQueue() }) { player.playSongs(it, song) } },
                                                selectedItem = if (split) librarySelection else null,
                                                sourceLabel = session?.typeLabel?.localizedMediaType().orEmpty(),
                                                onSignIn = { authVM.reset(); navController.navigate(Routes.SIGN_IN) },
                                                folderEdits = remember(libraryVM) {
                                                    com.aurora.music.ui.screens.library.FolderEdits(libraryVM::createFolder, libraryVM::renameFolder, libraryVM::deleteFolder, libraryVM::moveToFolder)
                                                },
                                                followed = container.follows.followed.collectAsState().value,
                                            )
                                        }
                                        if (selected != null) {
                                            PaneDivider(listPane, onSave = { scope.launch { desktopSettings.setLibraryListWidth(it) } })
                                            Box(
                                                Modifier.weight(1f).fillMaxHeight().padding(end = TabletMetrics.WindowInset)
                                                    .paperClip(paneShape(lights))
                                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f)),
                                            ) {
                                                val paneVM = viewModel(key = "library-detail") { DetailViewModel(container) }
                                                // its sky stays in the pane, the list beside it keeps its calm one
                                                CompositionLocalProvider(LocalPageGutter provides PageMetrics.PaneGutter, LocalLightsStage provides null) {
                                                    PagePart(AppPart.DETAIL) {
                                                        detailContent(null, selected[0], selected[1], paneVM, inner, { if (librarySelection == selected.joinToString(":")) librarySelection = null }, { k, i ->
                                                            if (k in listOf("album", "artist", "playlist")) librarySelection = "$k:$i" else openDetail(k, i)
                                                        }) {
                                                            librarySelection = null
                                                            openDetail(selected[0], selected[1])
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            composable(
                                Routes.FOLDERS,
                                arguments = listOf(navArgument("fid") { defaultValue = "" }, navArgument("title") { defaultValue = "" }),
                            ) { entry ->
                                val fid = entry.arg("fid")
                                val folderVM = viewModel { FolderViewModel(container) }
                                LaunchedEffect(fid) { folderVM.load(fid) }
                                val folderState by folderVM.state.collectAsStateWithLifecycle()
                                LaunchedEffect(folderState.content?.songs?.size) {
                                    folderState.content?.songs?.let { ss -> player.checkLiked(ss) }
                                }
                                FolderScreen(
                                    contentPadding = inner,
                                    title = entry.arg("title"),
                                    onEditTags = editTags,
                                    serverTagEditing = serverTagEditing,
                                    loading = folderState.loading,
                                    content = folderState.content,
                                    likedIds = playerState.likedIds,
                                    currentSongId = playerState.current.id,
                                    isPlaying = playerState.isPlaying,
                                    onBack = { navController.popBackStack() },
                                    onOpenFolder = { id, name -> navController.navigate(Routes.folders(id, name)) },
                                    onPlayAll = { songs, index -> player.playCollection("folder", fid, songs, index, songs.size) },
                                    onShufflePlay = { songs -> player.shuffleCollection("folder", fid, songs, songs.size) },
                                    origin = com.aurora.music.data.QueueOrigin.of("folder", fid),
                                    focus = entry.songFocus(),
                                    onFocusMissing = { confirm(appString(R.string.find_song_missing)) },
                                    onAddToQueue = { player.addToQueue(it); confirm(appString(R.string.text_added_to_queue_9d7749)) },
                                    onPlayNext = { player.playNext(it); confirm(appString(R.string.text_playing_next_b23445)) },
                                    onToggleLike = { player.toggleLike(it) },
                                    onOpenDetail = { k, i -> openDetail(k, i) },
                                    downloadedIds = downloadedIds,
                                    onDownload = onDownload,
                                    onRemoveDownload = onRemoveDownload,
                                    canDownload = !onlyDevice,
                                )
                            }
                            composable(Routes.SMART_EDIT, arguments = listOf(navArgument("id") { defaultValue = "" })) { entry ->
                                val smartId = entry.arg("id")
                                val smartVM = viewModel { SmartPlaylistViewModel(container) }
                                LaunchedEffect(smartId) { smartVM.load(smartId) }
                                val smartState by smartVM.state.collectAsStateWithLifecycle()
                                SmartPlaylistEditScreen(
                                    contentPadding = inner,
                                    playlist = smartState,
                                    isNew = smartId.isBlank(),
                                    onUpdate = smartVM::update,
                                    onSave = { smartVM.save { navController.popBackStack() } },
                                    onBack = { navController.popBackStack() },
                                )
                            }
                            composable(Routes.PROFILE) {
                                var editing by remember { mutableStateOf(false) }
                                if (editing && localMode) LocalProfileDialog(onDismiss = { editing = false })
                                // its own model, pinned to the library feed
                                val homeVM = viewModel(viewModelStoreOwner = rootOwner, key = "profile-home") { HomeViewModel(container) }
                                val homeState by homeVM.state.collectAsStateWithLifecycle()
                                ProfileScreen(
                                    contentPadding = inner,
                                    username = profileAppearance.name,
                                    server = serverDisplayName,
                                    serverLabel = session?.typeLabel?.localizedMediaType() ?: "",
                                    avatarUrl = profileAppearance.avatarUrl,
                                    bannerUrl = profileAppearance.bannerUrl,
                                    onEditProfile = if (localMode) ({ editing = true }) else null,
                                    playlists = homeState.data.playlists,
                                    artists = homeState.data.artists,
                                    onBack = { navController.popBackStack() },
                                    onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                                    onOpenDetail = { kind, id -> openDetail(kind, id) },
                                )
                            }
                            composable(Routes.DETAIL) { entry ->
                                detailContent(entry.songFocus(), entry.arg("kind"), entry.arg("id"), viewModel { DetailViewModel(container) }, inner,
                                    // a playlist deleted here can take until this page has been left
                                    { if (navController.currentBackStackEntry?.id == entry.id) navController.popBackStack() }, { k, i -> openDetail(k, i) }, null)
                            }
                            composable(Routes.SETTINGS) {
                                val paneNav = rememberNavController()
                                val paneRoots = remember(paneNav) {
                                    val roots = HashSet<String>()
                                    paneNav.addOnDestinationChangedListener { nav, to, _ ->
                                        com.aurora.music.diagnostics.Diagnostics.action { "settings page ${to.route}" }
                                        val entry = nav.currentBackStackEntry
                                        if (entry != null && nav.previousBackStackEntry == null) roots += entry.id
                                    }
                                    roots
                                }
                                val pane = viewModel { SettingsPane() }
                                var paneRoute by pane::route
                                var paneTouched by pane::touched
                                val openFullPage: (String) -> Unit = remember(navController) { { route -> navController.navigate(route) } }
                                BoxWithConstraints(Modifier.fillMaxSize()) {
                                    val twoPane = maxWidth >= 840.dp
                                    fun open(route: String) {
                                        if (twoPane) {
                                            paneRoute = route
                                            paneTouched = true
                                            paneNav.navigate(route) { popUpTo(paneNav.graph.id) { inclusive = true }; launchSingleTop = true }
                                        } else navController.navigate(route)
                                    }
                                    LaunchedEffect(simpleMode, paneRoute, twoPane) {
                                        if (twoPane && simpleMode && paneRoute in SettingsDestinations.hiddenInSimpleMode) open(Routes.SETTINGS_PLAYBACK)
                                    }
                                    LaunchedEffect(twoPane) {
                                        if (!twoPane && paneTouched && currentRoute == Routes.SETTINGS) {
                                            paneTouched = false
                                            navController.navigate(paneRoute)
                                        }
                                    }
                                    val listPane = rememberPaneWidth(savedSettingsWidth)
                                    val listWidth = listPane.resolve(
                                        default = if (maxWidth >= 1300.dp) 380.dp else 320.dp,
                                        min = TabletMetrics.SettingsListMinWidth,
                                        max = minOf(TabletMetrics.SettingsListMaxWidth,
                                            maxWidth - TabletMetrics.SplitPaneMinWidth - TabletMetrics.DividerWidth - TabletMetrics.WindowInset),
                                    )
                                    Row(Modifier.fillMaxSize()) {
                                        Box(if (twoPane) Modifier.width(listWidth).fillMaxHeight() else Modifier.weight(1f).fillMaxHeight()) {
                                            CompositionLocalProvider(LocalSelectedSettingsRoute provides if (twoPane) paneRoute else null) {
                                                SettingsScreen(
                                                    contentPadding = inner,
                                                    username = profileAppearance.name,
                                                    server = serverDisplayName,
                                                    avatarUrl = profileAppearance.avatarUrl,
                                                    onBack = { navController.popBackStack() },
                                                    onOpenPlayback = { open(Routes.SETTINGS_PLAYBACK) },
                                                    onOpenOutput = { open(Routes.SETTINGS_OUTPUT) },
                                                    onOpenLoudness = { open(Routes.SETTINGS_LOUDNESS) },
                                                    onOpenAdvancedAudio = { open(Routes.SETTINGS_ADVANCED_AUDIO) },
                                                    onOpenSignalPath = { open(Routes.SIGNAL_PATH) },
                                                    onOpenEq = { open(Routes.SETTINGS_EQ) },
                                                    onOpenVisualizer = { open(Routes.SETTINGS_VISUALIZER) },
                                                    onOpenSonic = { open(Routes.SETTINGS_SONIC) },
                                                    onOpenSources = { open(Routes.SETTINGS_SOURCES) },
                                                    onOpenDownloads = { open(Routes.SETTINGS_STORAGE) },
                                                    onOpenAppearance = { open(Routes.SETTINGS_APPEARANCE) },
                                                    onOpenLyricsSettings = { open(Routes.SETTINGS_LYRICS) },
                                                    onOpenMerge = { open(Routes.SETTINGS_MERGE) },
                                                    onOpenLanguage = { open(Routes.SETTINGS_LANGUAGE) },
                                                    onOpenIntegrations = { open(Routes.SETTINGS_INTEGRATIONS) },
                                                    onOpenConnect = { open(Routes.SETTINGS_CONNECT) },
                                                    onOpenAbout = { open(Routes.SETTINGS_ABOUT) },
                                                    onOpenProfile = { navController.navigate(Routes.PROFILE) },
                                                    onOpenAccounts = { open(Routes.SETTINGS_ACCOUNTS) },
                                                    onOpenBackup = { open(Routes.SETTINGS_BACKUP) },
                                                    onOpenInsights = { open(Routes.SETTINGS_INSIGHTS) },
                                                    onLogout = { logout() },
                                                    onOpenRoute = { open(it) },
                                                )
                                            }
                                        }
                                        if (twoPane) {
                                            PaneDivider(listPane, onSave = { scope.launch { desktopSettings.setSettingsListWidth(it) } })
                                            Box(
                                                Modifier.weight(1f).fillMaxHeight().padding(end = TabletMetrics.WindowInset)
                                                    .paperClip(paneShape(lights))
                                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f)),
                                            ) {
                                                CompositionLocalProvider(
                                                    LocalSettingsPaneRoots provides paneRoots,
                                                    LocalPageGutter provides PageMetrics.PaneGutter,
                                                    LocalSettingsPaneExpand provides openFullPage,
                                                    LocalShownEntry provides null,
                                                ) {
                                                    NavHost(
                                                        navController = paneNav,
                                                        startDestination = paneRoute,
                                                        modifier = Modifier.fillMaxSize(),
                                                        enterTransition = { fadeIn(tween(160)) },
                                                        exitTransition = { fadeOut(tween(120)) },
                                                        popEnterTransition = { fadeIn(tween(160)) },
                                                        popExitTransition = { fadeOut(tween(120)) },
                                                    ) { settingsGraph(paneNav, inner) }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            settingsGraph(navController, inner)
                            composable(Routes.HISTORY) {
                                ListeningHistoryScreen(contentPadding = inner, onBack = { navController.popBackStack() }, onPlay = { playById(it) },
                                    onShowOnMap = { id, at -> navController.navigate(Routes.listeningMap(id, at)) })
                            }
                            composable(Routes.DUPLICATES) {
                                val dupVM = viewModel { DuplicatesViewModel(container) }
                                val dupState by dupVM.state.collectAsStateWithLifecycle()
                                DuplicatesScreen(
                                    contentPadding = inner,
                                    loading = dupState.loading,
                                    scanned = dupState.scanned,
                                    groups = dupState.groups,
                                    currentSongId = playerState.current.id,
                                    onBack = { navController.popBackStack() },
                                    onPlay = { s -> player.playAll(listOf(s), 0) },
                                    error = dupState.error,
                                    onRetry = dupVM::scan,
                                )
                            }
                            composable(Routes.STATS) {
                                ListeningStatsScreen(contentPadding = inner, onBack = { navController.popBackStack() }, onPlay = { playById(it) },
                                    onOpenDetail = { k, i -> openDetail(k, i) },
                                    onOpenInsights = { w -> navController.navigate("${Routes.INSIGHTS}/${w.period.name}/${w.start}") })
                            }
                        } }
                    }
                    if (rail) {
                        AnimatedVisibility(
                            visible = shell.sidePanel,
                            enter = expandHorizontally(Motion.enter()) + fadeIn(Motion.enter()),
                            exit = shrinkHorizontally(Motion.exit()) + fadeOut(Motion.exit()),
                        ) {
                            Row(Modifier.fillMaxHeight().padding(top = panelSpacing, bottom = inner.calculateBottomPadding())) {
                                PaneDivider(panelPane, onSave = { scope.launch { desktopSettings.setSidePanelWidth(it) } }, fromEnd = true)
                                PartLook(AppPart.PLAYER) { NowPlayingSidePanel(
                                    pane = sidePane ?: PlayerPane.QUEUE,
                                    onSelect = { sidePaneName = it.name },
                                    onClose = { sidePaneName = null },
                                    content = { target, modifier -> nowPlayingPane(target, modifier) },
                                    actions = { target -> nowPlayingPaneActions(target) },
                                    modifier = Modifier.width(panelWidth).fillMaxHeight().padding(end = TabletMetrics.WindowInset),
                                ) }
                            }
                        }
                    }
                }
            }
            if (dockVisible) CompositionLocalProvider(LocalLightsShown provides pagesShown) { DockPlayer(player) { live ->
                StyledDock(
                    style = bars,
                    djMode = aiDjActive,
                    state = live,
                    openPane = if (shell.sidePanel) sidePane else null,
                    volume = volume,
                    onExpand = { if (live.hasTrack) player.setExpanded(true) else showOutput = true },
                    onFullscreen = { if (live.hasTrack) onShortcut(Shortcut.FULLSCREEN) else showOutput = true },
                    onTogglePlay = { player.togglePlay() },
                    onPrevious = { player.previous() },
                    onNext = { player.next() },
                    onSeek = { player.seekTo(it) },
                    onToggleLike = { player.toggleLikeCurrent() },
                    onToggleShuffle = { player.toggleShuffle() },
                    onCycleRepeat = { player.cycleRepeat() },
                    onVolumeChange = { player.setVolume(it) },
                    onToggleMute = { player.toggleMute() },
                    onOpenOutput = { showOutput = true },
                    onPane = { showPane(it) },
                    onOpenSignalPath = { navController.navigate(Routes.SIGNAL_PATH) { launchSingleTop = true } },
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .graphicsLayer { alpha = shellAlpha }
                        .padding(start = dockGap, end = dockGap, bottom = dockGap)
                        .onSizeChanged { dockHeight = with(density) { it.height.toDp() } },
                )
            } }

            PlayerTheme(playerState.current.artworkUrl, playerState.current.accent) {
                // registered when shown so it outranks the nav hosts yet stays below the player's own lyrics handler
                if (playerState.expanded) BackHandler { player.setExpanded(false) }
                AnimatedVisibility(
                    visible = playerState.expanded,
                    enter = slideInVertically(tween(MotionTokens.SLOW, easing = Motion.Emphasized)) { it } + fadeIn(Motion.enter()),
                    exit = slideOutVertically(Motion.exit(MotionTokens.STANDARD)) { it } + fadeOut(Motion.exit(MotionTokens.STANDARD)),
                ) {
                    val searchVM = viewModel(viewModelStoreOwner = rootOwner) { SearchViewModel(container) }
                    // the song a station announces opens in search, where it can be played or saved
                    val searchFor = remember(searchVM) {
                        { query: String ->
                            searchVM.searchFor(query)
                            player.setExpanded(false)
                            showVisualizer = false
                            navigateTopLevel(Routes.SEARCH)
                        }
                    }
                    LivePlayer(player, searchFor) { live -> PartLook(AppPart.PLAYER) { PlayerScreen(
                        state = live,
                        onOpenMix = openMix,
                        video = player.video.collectAsStateWithLifecycle().value,
                        onRequestVideo = { canvas -> player.requestMusicVideo(canvas) { confirm(it) } },
                        onVideoVisibleChange = { player.setVideoVisible(it) },
                        onVideoQualityChange = { player.setVideoQuality(it) },
                        onCollapse = { player.setExpanded(false) },
                        onTogglePlay = { player.togglePlay() },
                        onNext = { player.next() },
                        onPrevious = { player.previous() },
                        onSeek = { player.seekTo(it) },
                        onSeekChapter = player::seekChapter,
                        onToggleLike = { player.toggleLikeCurrent() },
                        onToggleShuffle = { player.toggleShuffle() },
                        onCycleRepeat = { player.cycleRepeat() },
                        onOpenSpeedPitch = { showSpeedSheet = true },
                        onGoToAlbum = {
                            val id = playerState.current.albumId
                            if (id.isNotBlank()) { player.setExpanded(false); openDetail("album", id) }
                        },
                        onGoToArtist = {
                            val id = playerState.current.artistId
                            if (id.isNotBlank()) { player.setExpanded(false); openDetail("artist", id) }
                        },
                        onOpenOutput = { showOutput = true },
                        onOpenSleep = { showSleep = true },
                        onOpenVisualizer = { showVisualizer = true },
                        onOpenSignalPath = {
                            player.setExpanded(false)
                            showSpeedSheet = false
                            showOutput = false
                            showSleep = false
                            navController.navigate(Routes.SIGNAL_PATH) { launchSingleTop = true }
                        },
                        onSonicRadio = { player.startSonicRadio(onResult = { confirm(it) }) },
                        onAutoDj = { player.startAutoDj(onResult = { confirm(it) }) },
                        djControl = aiDjControl,
                        djStage = aiDjStage,
                        paneContent = nowPlayingPane,
                        gestures = mouseGestures,
                        requestedPane = playerPaneRequest,
                        onPaneRequestHandled = { playerPaneRequest = null },
                        paneActions = nowPlayingPaneActions,
                        onSplitChange = { split -> scope.launch { store.setTabletSetting(TabletSetting.PLAYER_SPLIT, split) } },
                        fullscreen = fullscreen,
                        onFullscreenChange = { on -> if (on) playerFullscreen = true; onFullscreenChange(on) },
                        commentWriter = commentWriter,
                        // full-screen lyrics and music videos take the whole screen too, and hand it back only if they took it
                        onImmersiveLyrics = { on ->
                            if (on && !fullscreen) {
                                lyricsFullscreen = true
                                playerFullscreen = true
                                onFullscreenChange(true)
                            } else if (!on && lyricsFullscreen) {
                                lyricsFullscreen = false
                                onFullscreenChange(false)
                            }
                        },
                    ) } }
                }
            }
            // the shell's snackbar sits under the expanded player, so player messages need their own host above it
            if (playerState.expanded) SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp))

            AnimatedVisibility(visible = showVisualizer, enter = fadeIn(Motion.enter()), exit = fadeOut(Motion.exit())) {
                LivePlayer(player) { live -> VisualizerScreen(state = live, onClose = { showVisualizer = false }) }
            }
            if (showMix) {
                Box(Modifier.fillMaxSize().background(com.aurora.music.ui.theme.solidColors().background)) {
                    com.aurora.music.ui.screens.player.MixScreen(mixVM, mixQueue, onClose = { showMix = false })
                }
            }
            com.aurora.music.ui.copying.CopyAskDialog(container.deviceCopies.desk)
            com.aurora.music.ui.copying.TrustAskDialog(container.deviceCopies.trust)
            com.aurora.music.ui.copying.CopyNews(container.deviceCopies.desk, ::confirm)
            if (connect != null) com.aurora.music.ui.copying.PlaylistSyncHost(playlistSync, { com.aurora.music.ui.screens.settings.copyPeers(connect) }, ::confirm) { icon, label, detail, selected, onClick ->
                com.aurora.music.ui.screens.player.DeviceRow(icon, label, detail, selected, onClick = onClick)
            }
            val tour = whatsNew?.let { versions -> WhatsNewCatalog.releases.filter { it.version in versions }.reversed() }
            if (tour != null) {
                val whatsNewEnabled by store.whatsNewEnabled.collectAsStateWithLifecycle(initialValue = true)
                when {
                    tour.isEmpty() -> LaunchedEffect(Unit) { closeWhatsNew() }
                    whatsNewTrying -> WhatsNewReturnPill(onResume = { whatsNewPage++; whatsNewTrying = false }, onClose = ::closeWhatsNew)
                    else -> AnimatedVisibility(
                        visibleState = remember { androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true } },
                        enter = fadeIn(tween(260)),
                    ) {
                        WhatsNewTour(
                            releases = tour,
                            page = whatsNewPage,
                            onPageChange = { whatsNewPage = it },
                            enabled = whatsNewEnabled,
                            onEnabledChange = { enabled -> scope.launch { store.setWhatsNewEnabled(enabled) } },
                            onTry = { route ->
                                whatsNewTrying = true
                                player.setExpanded(false)
                                navController.navigate(route) { launchSingleTop = true }
                            },
                            onClose = ::closeWhatsNew,
                        )
                    }
                }
            }
        }
    }
    }

    if (showSpeedSheet) {
        SpeedPitchSheet(
            speed = playerState.speed,
            onSpeed = { player.setSpeed(it) },
            onReset = { player.resetSpeedPitch() },
            onOpenReverbSettings = {
                showSpeedSheet = false
                player.setExpanded(false)
                navController.navigate(Routes.SETTINGS_REVERB) { launchSingleTop = true }
            },
            onDismiss = { showSpeedSheet = false },
        )
    }
    if (showOutput) {
        val outputs by player.outputs.collectAsStateWithLifecycle()
        val preferred by player.preferredOutput.collectAsStateWithLifecycle()
        val exclusive by player.exclusiveOutput.collectAsStateWithLifecycle()
        OutputDeviceSheet(
            devices = outputs,
            currentId = preferred,
            exclusive = exclusive,
            exclusiveAvailable = player.exclusiveAvailable,
            volume = volume,
            onSelect = { player.setPreferredDevice(it) },
            onExclusiveChange = { player.setExclusiveOutput(it) },
            onVolumeChange = { player.setVolume(it) },
            onToggleMute = { player.toggleMute() },
            onDismiss = { showOutput = false },
        )
    }
    if (showSleep) {
        SleepTimerSheet(
            currentMinutes = playerState.sleepTimerMinutes,
            endOfTrack = playerState.sleepEndOfTrack,
            onSelect = { player.setSleepTimer(it) },
            onEndOfTrack = { player.setSleepEndOfTrack() },
            onDismiss = { showSleep = false },
        )
    }
    }
    }
}

private fun NavLayout.ported() = NavLayout(main.filterNot { it.route in unportedRoutes }, more.filterNot { it.route in unportedRoutes }, hidden)

private fun NavBackStackEntry.arg(name: String): String = arguments?.read { getStringOrNull(name) }.orEmpty()

@Composable
private fun DownloadProgressBanner(count: Int) {
    val states by LocalDesktopContainer.current.downloadManager.states.collectAsStateWithLifecycle()
    // chunks land every 250 ms per download, so the bar steps rather than restarting a tween each time
    val progress = states.values.mapNotNull { (it as? DownloadState.Downloading)?.progress }
        .let { if (it.isEmpty()) 0f else it.sum() / count.coerceAtLeast(1) }.coerceIn(0f, 1f)
    val classic = softTheme(LocalUiPrefs.current.themeStyle)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (classic) Modifier.paperClip(RoundedCornerShape(themedCorner(18.dp)))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.fade(0.96f))
                .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f), com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(themedCorner(18.dp))))
                .glassEdge(RoundedCornerShape(themedCorner(18.dp)))
                else Modifier.auroraPanel(MaterialTheme.shapes.large))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Downloading, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (count == 1) appString(R.string.text_downloading_1_song_75e402) else appString(R.string.text_downloading_songs_f16c02, count),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().paperClip(RoundedCornerShape(50)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
            )
        }
        Spacer(Modifier.width(12.dp))
        Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    }
}

// what the scaffold leaves free, and the part of a page that fades into the ground
private class RaisedPadding(private val base: PaddingValues, private val by: androidx.compose.ui.unit.Dp) : PaddingValues by base {
    override fun calculateBottomPadding() = base.calculateBottomPadding() + by
}

private suspend fun playlistMutation(block: suspend () -> Boolean): Boolean = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    false
}

private fun paneShape(lights: Boolean) = (if (lights) 14.dp else 28.dp).let { RoundedCornerShape(topStart = it, topEnd = it) }

private const val SUGGESTIONS = 8
private const val SEEK_STEP_SECONDS = 5
private const val KEY_SEEK_WINDOW_MS = 1_000L
private const val KEY_REPEAT_GAP_MS = 150L
private const val KEY_SEEK_SEND_MS = 100L
private const val SCRUB_SECONDS_PER_SECOND = 12f

// position moves ten times a second, so only the views that show it read the live state
@Composable
private fun LivePlayer(player: PlayerController, searchFor: ((String) -> Unit)? = null, content: @Composable (PlayerUiState) -> Unit) {
    val state by player.state.collectAsStateWithLifecycle()
    androidx.compose.runtime.CompositionLocalProvider(
        com.aurora.music.ui.screens.player.LocalRadioNowPlaying provides state.radioNowPlaying,
        com.aurora.music.ui.screens.player.LocalSearchFor provides searchFor,
    ) { content(state) }
}

// the dock bar moves under a pixel per tick, so it follows the position in half seconds
@Composable
private fun DockPlayer(player: PlayerController, content: @Composable (PlayerUiState) -> Unit) {
    val state by remember(player) {
        player.state.map { it.copy(positionSec = floor(it.positionSec * 2) / 2) }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(player.state.value)
    content(state)
}
