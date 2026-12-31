package com.aurora.music.ui

import com.aurora.music.data.SongFocus
import com.aurora.music.ui.playing.LocalFindPlayingSong
import com.aurora.music.ui.playing.rememberFindPlayingSong
import com.aurora.music.ui.playing.showSongIn
import com.aurora.music.ui.playing.songFocus
import com.aurora.music.ui.rating.LiveRatings
import com.aurora.music.ui.rating.RateHost
import com.aurora.music.ui.rating.RatingService

import androidx.compose.material.icons.outlined.Check
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.chromeScrim
import com.aurora.music.ui.theme.Motion
import com.aurora.music.util.MotionTokens
import com.aurora.music.ui.theme.screenEnter
import com.aurora.music.ui.components.longPressFirst
import com.aurora.music.localization.localizedMediaType

import com.aurora.music.ui.collection.CollectionConnection
import com.aurora.music.ui.collection.CollectionMenuHost
import com.aurora.music.ui.collection.CollectionMenus
import com.aurora.music.ui.collection.LocalCollectionMenus
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.ui.playing.LocalQueuePlayback
import com.aurora.music.ui.playing.QueuePlayback
import com.aurora.music.ui.offline.downloadDetail

import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import com.aurora.music.ui.components.PlaybackDock
import com.aurora.music.ui.components.TabletNavigationRail
import com.aurora.music.ui.components.TabletSidebar
import com.aurora.music.ui.layout.TabletMetrics
import com.aurora.music.ui.layout.shell
import com.aurora.music.ui.screens.player.LyricsPane
import com.aurora.music.ui.screens.player.NowPlayingSidePanel
import com.aurora.music.ui.screens.player.PlayerPane
import com.aurora.music.ui.screens.player.QueueContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.Menu
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import com.aurora.music.ui.layout.LocalWindowLayout
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable as navComposable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.aurora.music.AuroraApplication
import com.aurora.music.navigation.Routes
import com.aurora.music.navigation.topLevelDestinations
import com.aurora.music.ui.components.AmbientBackground
import com.aurora.music.ui.components.MiniPlayer
import com.aurora.music.ui.components.SidebarContent
import com.aurora.music.ui.screens.auth.SignInScreen
import com.aurora.music.ui.screens.detail.DetailScreen
import com.aurora.music.ui.screens.home.HomeScreen
import com.aurora.music.ui.screens.library.LibraryScreen
import com.aurora.music.ui.screens.player.PlayerScreen
import com.aurora.music.ui.screens.player.SpeedPitchSheet
import com.aurora.music.ui.screens.profile.ProfileScreen
import com.aurora.music.ui.screens.search.SearchScreen
import com.aurora.music.ui.theme.auroraPanel
import com.aurora.music.ui.theme.liquidGlass
import com.kyant.backdrop.backdrops.layerBackdrop
import com.aurora.music.ui.theme.rememberPlayerColorScheme
import com.aurora.music.ui.screens.settings.PlaybackSettingsScreen
import com.aurora.music.ui.screens.settings.SettingsScreen
import com.aurora.music.ui.onboarding.AuroraOnboarding
import com.aurora.music.ui.onboarding.ListeningMode
import com.aurora.music.ui.onboarding.SetupPhase
import com.aurora.music.ui.onboarding.SetupSource
import com.aurora.music.ui.onboarding.SetupTask
import com.aurora.music.ui.onboarding.rememberOnboardingState
import com.aurora.music.ui.whatsnew.WhatsNewCatalog
import com.aurora.music.ui.whatsnew.WhatsNewLauncher
import com.aurora.music.ui.whatsnew.WhatsNewReturnPill
import com.aurora.music.ui.whatsnew.WhatsNewTour
import com.aurora.music.viewmodel.AuthViewModel
import com.aurora.music.viewmodel.DetailViewModel
import com.aurora.music.viewmodel.HomeViewModel
import com.aurora.music.viewmodel.shown
import com.aurora.music.data.current
import com.aurora.music.ui.screens.library.playlistCountLabel
import com.aurora.music.viewmodel.LibraryViewModel
import com.aurora.music.viewmodel.PlayerViewModel
import com.aurora.music.viewmodel.SearchViewModel
import com.aurora.music.viewmodel.SongTaps
import com.aurora.music.viewmodel.loadErrorText
import com.aurora.music.data.accountKey
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import com.aurora.music.model.accent
import com.aurora.music.ui.components.launchOrTell

private const val LIKES_RESUME_INTERVAL_MS = 5 * 60_000L

// past this the rows of the related list start, and their art 8 further
private val RelatedGutter = 12.dp

internal fun likesResumeDue(pulledAt: Long?, now: Long, sessionReady: Boolean?, offline: Boolean): Boolean =
    sessionReady == true && !offline && pulledAt?.let { now - it < LIKES_RESUME_INTERVAL_MS } != true

internal enum class LaunchTurn { NOTICE, TOUR, STAR }

// one at a time after a start
internal fun launchTurn(notice: Boolean, tour: Boolean, star: Boolean): LaunchTurn? = when {
    notice -> LaunchTurn.NOTICE
    tour -> LaunchTurn.TOUR
    star -> LaunchTurn.STAR
    else -> null
}

// the lights under a whole page stand still from when it has come in until it starts to go
@Composable
private fun RestLightsBelow(pagesOver: androidx.compose.runtime.MutableIntState, settled: Boolean = true) {
    if (settled) androidx.compose.runtime.DisposableEffect(pagesOver) { pagesOver.intValue++; onDispose { pagesOver.intValue-- } }
}

@Composable
private fun androidx.compose.animation.AnimatedVisibilityScope.settled(): Boolean =
    transition.currentState == androidx.compose.animation.EnterExitState.Visible && transition.targetState == androidx.compose.animation.EnterExitState.Visible

private val LocalShownEntry = androidx.compose.runtime.compositionLocalOf<androidx.compose.runtime.State<String?>?> { null }

// a page beside the settings list is alone in its pane. popped, it would stay there without updating, so back leaves the settings instead
internal class SettingsNav(private val host: androidx.navigation.NavHostController, private val main: androidx.navigation.NavHostController) {
    fun navigate(route: String, options: androidx.navigation.NavOptionsBuilder.() -> Unit = {}) = host.navigate(route, options)

    fun popBackStack() = if (host === main || host.previousBackStackEntry != null) host.popBackStack() else main.popBackStack()
}

// the host keeps the page it is leaving for a few frames, so only the current entry draws and the old page never shows through the next
private fun androidx.navigation.NavGraphBuilder.composable(
    route: String,
    arguments: List<androidx.navigation.NamedNavArgument> = emptyList(),
    content: @Composable androidx.compose.animation.AnimatedContentScope.(androidx.navigation.NavBackStackEntry) -> Unit,
) = navComposable(route, arguments) { entry ->
    val shown = LocalShownEntry.current
    Box(Modifier.graphicsLayer { alpha = if (shown == null || shown.value == entry.id) 1f else 0f }, propagateMinConstraints = true) {
        com.aurora.music.ui.theme.PartLook(partOf(route)) { content(entry) }
    }
}

private fun partOf(route: String): com.aurora.music.ui.theme.AppPart = when {
    route == Routes.HOME || route == Routes.LIBRARY -> com.aurora.music.ui.theme.AppPart.MAIN
    route == Routes.SEARCH -> com.aurora.music.ui.theme.AppPart.SEARCH
    route == Routes.DETAIL || route == Routes.PODCAST_DETAIL -> com.aurora.music.ui.theme.AppPart.DETAIL
    route.startsWith("settings") || route == Routes.SIGNAL_PATH || route == Routes.DISCORD_LOGIN -> com.aurora.music.ui.theme.AppPart.SETTINGS
    else -> com.aurora.music.ui.theme.AppPart.OTHER
}

@Composable
fun AuroraApp() {
    val context = LocalContext.current
    val imeInsets = WindowInsets.ime.asPaddingValues()
    // only the crossing recomposes, not every frame of the keyboard animation
    val imeVisible by remember(imeInsets) { derivedStateOf { imeInsets.calculateBottomPadding() > 120.dp } }
    val container = (context.applicationContext as AuroraApplication).container

    val navController = rememberNavController()
    val playerVM: PlayerViewModel = viewModel(viewModelStoreOwner = context.applicationContext as AuroraApplication)
    val activityOwner = checkNotNull(androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current)
    val authVM: AuthViewModel = viewModel()

    val playerState by playerVM.state.collectAsStateWithLifecycle()
    val authState by authVM.state.collectAsStateWithLifecycle()
    val sessionReady by container.sessionReady.collectAsStateWithLifecycle()
    val coversVersion by androidx.compose.runtime.produceState(0, container) { container.repository.playlistChanges.collect { value++ } }
    com.aurora.music.ui.screens.auth.SoundCloudCaptchaDialog(container.soundcloudWriter)
    val onboarding = rememberOnboardingState()
    // versions in the open what's new tour, the page it's on, and whether "Try it" has the real screen up
    var whatsNew by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var whatsNewPage by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    var whatsNewTrying by rememberSaveable { mutableStateOf(false) }
    var starPrompt by rememberSaveable { mutableStateOf(false) }
    // a file of its own, so restoring a backup doesn't bring the notice back
    val answers = remember { context.getSharedPreferences("fdroid", android.content.Context.MODE_PRIVATE) }
    var notice by remember { mutableStateOf(com.aurora.music.BuildConfig.FDROID && !answers.getBoolean("notice_seen", false)) }
    androidx.compose.runtime.LaunchedEffect(container) {
        if (onboarding.phase == SetupPhase.HIDDEN && container.settingsStore.onboardingSeen.first() == null) {
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            if (packageInfo.firstInstallTime == packageInfo.lastUpdateTime) {
                onboarding.restart()
                navController.navigate(Routes.SETUP) { launchSingleTop = true }
            }
            else container.settingsStore.setOnboardingSeen()
        }
        if (whatsNew == null) {
            val store = container.settingsStore
            val current = com.aurora.music.BuildConfig.VERSION_NAME
            val lastSeen = store.whatsNewSeen.first()
            val unseen = com.aurora.music.data.WhatsNew.unseen(WhatsNewCatalog.releases, lastSeen, current) { it.version }
            when (com.aurora.music.data.WhatsNew.onLaunch(onboarding.phase != SetupPhase.HIDDEN, store.whatsNewEnabled.first(),
                lastSeen, current, unseen.isNotEmpty())) {
                com.aurora.music.data.WhatsNew.Launch.SHOW -> { whatsNew = unseen.map { it.version }; whatsNewPage = 0 }
                com.aurora.music.data.WhatsNew.Launch.MARK_SEEN -> store.setWhatsNewSeen(current)
                com.aurora.music.data.WhatsNew.Launch.NOTHING -> Unit
            }
        }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        WhatsNewLauncher.opened.collect { version ->
            whatsNew = listOf(version)
            whatsNewPage = 0
            whatsNewTrying = false
        }
    }
    // a newer release on GitHub gets one toast at launch; the same release never comes up again
    androidx.compose.runtime.LaunchedEffect(container) {
        val updater = container.appUpdater
        if (!updater.supportsReleaseUpdates) return@LaunchedEffect
        // switched off, nothing is asked and only the star ask is left
        if (updater.enabled.value) {
            updater.checkForUpdate()
            val checked = kotlinx.coroutines.withTimeoutOrNull(60_000) {
                updater.state.first { !it.checking && (it.checked || it.error != null) }
            } ?: return@LaunchedEffect
            val tag = checked.release?.tag
            if (com.aurora.music.data.updates.UpdateNotice.shouldAnnounce(checked.updateAvailable, tag,
                    container.settingsStore.updateAnnounced.first()) && tag != null) {
                container.settingsStore.setUpdateAnnounced(tag)
                val version = com.aurora.music.data.WhatsNew.shortVersion(tag)
                // android cuts a toast off after two lines
                if (updater.throughFdroid) container.report(appString(R.string.github_updates_through_fdroid, version))
                else android.widget.Toast.makeText(context, appString(R.string.update_available_toast, version), android.widget.Toast.LENGTH_LONG).show()
                kotlinx.coroutines.delay(3_500)
            }
        }
        // the one-time star ask follows the toast and this version's tour; setup and sign-in hold it further down
        if (!container.settingsStore.starPromptSeen.first()) {
            container.settingsStore.whatsNewSeen.first { it == com.aurora.music.BuildConfig.VERSION_NAME }
            starPrompt = true
        }
    }
    val session by container.session.collectAsStateWithLifecycle()
    val savedSessions by container.savedSessions.collectAsStateWithLifecycle()
    val downloadsMap by container.downloadManager.downloads.collectAsStateWithLifecycle()
    val localMode = session?.type == com.aurora.music.data.ServerType.LOCAL
    val onlyDevice by container.onlyDevice.collectAsStateWithLifecycle()
    val localAppearance by container.localProfileAppearance.collectAsStateWithLifecycle()
    val profileAppearance = remember(session, localAppearance) { com.aurora.music.data.profileAppearance(session, localAppearance) }
    val serverTagEditing = session?.let { container.repository.supportsServerTagEdit } ?: false
    // pins scoped to the active connection
    val currentServer = session?.server ?: ""
    val serverDisplayName = if (localMode) appString(R.string.text_on_this_device_a7f962) else currentServer
    val allPins by container.pins.collectAsStateWithLifecycle()
    val pins = remember(allPins, currentServer) { allPins.filter { it.serverId == currentServer } }
    val gesturePrefs by container.gesturePrefs.collectAsStateWithLifecycle()
    val offlineMode by container.offline.collectAsStateWithLifecycle()
    val downloadAccountEpoch by container.accountEpoch.collectAsStateWithLifecycle()
    val downloadLibraryEpoch by container.libraryReload.collectAsStateWithLifecycle()
    val downloadedIds by androidx.compose.runtime.produceState(emptySet<String>(), downloadsMap, session, sessionReady, offlineMode, downloadAccountEpoch, downloadLibraryEpoch) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { container.repository.downloadedIds() }
    }

    // only the count lives at the root; per-chunk progress recomposes just the banner
    val activeDownloads by remember(container) {
        container.downloadManager.states.map { states ->
            states.values.count { it is com.aurora.music.data.DownloadState.Queued || it is com.aurora.music.data.DownloadState.Downloading }
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = 0)
    val downloadsAllowed by container.playlistNetworkAllowed.collectAsStateWithLifecycle()
    // songs that wait for the right connection don't keep the banner up
    val showDownloads = activeDownloads > 0 && downloadsAllowed == true

    val snackbarHostState = remember { SnackbarHostState() }
    val queueUndo by playerVM.queueUndo.collectAsStateWithLifecycle()
    val undoReplacement: (() -> Unit)? = queueUndo?.let { token -> { playerVM.undoQueueReplacement(token) } }
    var sourceError by remember { mutableStateOf("") }
    androidx.compose.runtime.LaunchedEffect(container) {
        container.sourceErrors.collect { message ->
            sourceError = message
            if (snackbarHostState.currentSnackbarData == null) snackbarHostState.showSnackbar(message)
        }
    }
    val scope = rememberCoroutineScope()
    fun confirm(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message, duration = androidx.compose.material3.SnackbarDuration.Short)
        }
    }
    fun copyText(label: String, text: String) {
        (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
            ?.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
    }
    val selection = remember(container, playerVM) {
        com.aurora.music.ui.playlist.SelectionController(com.aurora.music.ui.playlist.SongSelecting(), com.aurora.music.ui.playlist.SelectionActions(
            playNext = { playerVM.playNext(it); confirm(appString(R.string.text_playing_next_b23445)) },
            addToQueue = { playerVM.addToQueue(it); confirm(appString(R.string.text_added_to_queue_88e96c, appPlural(R.plurals.track_count, it.size))) },
            editor = container.repository::playlistEditor,
            message = ::confirm,
            offers = com.aurora.music.ui.playlist.selectionOffers(container.repository, container.downloadManager, scope, { copyText(appString(R.string.song_menu_copy_link), it) }, ::confirm),
        ))
    }
    var matchSong by remember { mutableStateOf<com.aurora.music.model.Song?>(null) }
    val hiddenSongs by container.trackChoices.hidden.collectAsStateWithLifecycle()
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
    val hideSong: (com.aurora.music.model.Song, Boolean) -> Unit = remember(container, playerVM) { { song, hide ->
        val entry = com.aurora.music.data.HiddenSong.of(song)
        scope.launch {
            if (!hide) {
                container.hiddenSongs.value.entriesFor(song).forEach { container.settingsStore.setSongHidden(it, false) }
                return@launch
            }
            container.settingsStore.setSongHidden(entry, true)
            val putBack = playerVM.dropFromQueue(com.aurora.music.data.HiddenSongs(listOf(entry))::hides)
            snackbarHostState.currentSnackbarData?.dismiss()
            if (snackbarHostState.showSnackbar(appString(R.string.hidden_songs_done, song.title), appString(R.string.text_undo_39fc72),
                    duration = androidx.compose.material3.SnackbarDuration.Short) == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                container.settingsStore.setSongHidden(entry, false)
                putBack()
            }
        }
    } }
    val blockArtist: (String, Boolean) -> Unit = remember(container, playerVM) { { name, block ->
        scope.launch {
            container.settingsStore.setArtistBlocked(name, block)
            if (!block) return@launch
            val putBack = playerVM.dropFromQueue(container.hiddenSongs.value.onlyArtist(name)::hides)
            snackbarHostState.currentSnackbarData?.dismiss()
            if (snackbarHostState.showSnackbar(appString(R.string.blocked_artist_done, name), appString(R.string.text_undo_39fc72),
                    duration = androidx.compose.material3.SnackbarDuration.Short) == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                container.settingsStore.setArtistBlocked(name, false)
                putBack()
            }
        }
    } }

    val downloadsHeld: () -> String? = {
        when {
            container.playlistNetworkAllowed.value == true -> null
            container.offline.value || container.noNetwork.value -> appString(R.string.playlist_offline_network)
            else -> appString(R.string.download_needs_wifi, appString(R.string.storage_mobile_data), appString(R.string.text_downloads_storage_f7c580))
        }
    }
    val onDownload: (com.aurora.music.model.Song) -> Unit = {
        confirm(com.aurora.music.ui.offline.downloadSong(container.repository, container.downloadManager, it, downloadsHeld))
    }
    val onRemoveDownload: (String) -> Unit = {
        if (container.repository.removeDownload(it)) confirm(appString(R.string.text_removed_download_8ad8f9))
    }

    // stars from other devices re-pull on foreground at most every 5 min, never offline or before sign-in
    var likesPulledAt by remember { mutableStateOf<Long?>(null) }
    fun pullLikes(restart: Boolean = false) { likesPulledAt = android.os.SystemClock.elapsedRealtime(); playerVM.refreshLikes(restart) }
    // the player pulls on sign-in itself, so that counts as the latest pull
    androidx.compose.runtime.LaunchedEffect(sessionReady) {
        if (sessionReady == true && !container.offline.value) likesPulledAt = android.os.SystemClock.elapsedRealtime()
    }
    // a unified or merge toggle renames every id, so its hearts can't wait for the window
    androidx.compose.runtime.LaunchedEffect(container) {
        container.libraryReload.drop(1).collect {
            likesPulledAt = null
            if (container.sessionReady.value == true && !container.offline.value) pullLikes(restart = true)
        }
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                if (likesResumeDue(likesPulledAt, android.os.SystemClock.elapsedRealtime(), container.sessionReady.value, container.offline.value)) pullLikes()
                container.networkOutput.restoreReceiver()
                container.playlistAutoDownloads.refresh()
                container.downloadManager.resumeDownloads()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    androidx.compose.runtime.LaunchedEffect(container) {
        container.downloadManager.batchEnds.collectLatest { failed ->
            snackbarHostState.showSnackbar(
                if (failed > 0) appString(R.string.text_download_finished_failed_21e6b1, (failed)) else appString(R.string.text_download_complete_95efb3),
                duration = androidx.compose.material3.SnackbarDuration.Short,
            )
        }
    }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var drawerNavigationPending by remember { mutableStateOf(false) }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    androidx.compose.runtime.LaunchedEffect(currentRoute) {
        // the pattern of the page, which says nothing about what is on it
        currentRoute?.let { com.aurora.music.diagnostics.Diagnostics.action { "page $it" } }
    }
    val navRoute = if (currentRoute == Routes.EXPLORE_CATEGORY || currentRoute == Routes.DIG) Routes.EXPLORE else currentRoute
    androidx.compose.runtime.LaunchedEffect(savedSessions, onboarding.phase, onboarding.connectingSource) {
        val source = onboarding.connectingSource
        if (onboarding.phase == SetupPhase.AUTH && source != null && savedSessions.any { it.type == source.type }) {
            onboarding.connectingSource = null
            onboarding.phase = SetupPhase.SOURCES
            navController.navigate(Routes.SETUP) { launchSingleTop = true }
        }
    }
    fun finishOnboarding() {
        onboarding.phase = SetupPhase.HIDDEN
        onboarding.activeTask = null
        onboarding.connectingSource = null
        scope.launch { container.settingsStore.setOnboardingSeen() }
        val destination = if (sessionReady == true) Routes.HOME else Routes.SIGN_IN
        if (currentRoute != destination) navController.navigate(destination) { popUpTo(0) }
    }
    fun leaveOnboardingAuth(skip: Boolean) {
        if (skip) onboarding.connectingSource?.let { onboarding.skippedSources = onboarding.skippedSources + it }
        onboarding.connectingSource = null
        onboarding.phase = SetupPhase.SOURCES
        authVM.reset()
        navController.navigate(Routes.SETUP) { launchSingleTop = true }
    }
    fun leaveOnboardingTask(done: Boolean?) {
        onboarding.activeTask?.let { task ->
            if (done == true) onboarding.completedTasks = onboarding.completedTasks + task
            if (done == false) onboarding.skippedTasks = onboarding.skippedTasks + task
        }
        onboarding.activeTask = null
        onboarding.phase = SetupPhase.TASKS
        navController.navigate(Routes.SETUP) { launchSingleTop = true }
    }
    val onTopLevel = currentRoute in topLevelDestinations.map { it.route }
    val showChrome = currentRoute != null && currentRoute != Routes.SIGN_IN && currentRoute != Routes.SETUP
    val windowLayout = LocalWindowLayout.current
    val rail = windowLayout.useNavigationRail && showChrome
    var sidePaneName by rememberSaveable { mutableStateOf<String?>(null) }
    val exploreAvailable = remember(sessionReady, downloadAccountEpoch, downloadLibraryEpoch, offlineMode) { container.repository.canExplore }
    val aiDjActive = playerVM.aiDj.state.collectAsStateWithLifecycle().value.active
    val playerPanes = (if (exploreAvailable && !playerState.isMix) PlayerPane.entries else listOf(PlayerPane.LYRICS, PlayerPane.QUEUE)).let { if (aiDjActive) it - PlayerPane.QUEUE else it }
    val sidePane = sidePaneName?.let { runCatching { PlayerPane.valueOf(it) }.getOrNull() }?.takeIf { it in playerPanes }
    val shell = windowLayout.shell(panelRequested = rail && sidePane != null && playerState.hasTrack)
    val uiPrefs = com.aurora.music.ui.theme.LocalUiPrefs.current
    val simpleMode by container.simpleMode.collectAsStateWithLifecycle()
    val navLayout = remember(uiPrefs.navLayout, simpleMode, exploreAvailable) {
        com.aurora.music.navigation.NavMenu.parse(uiPrefs.navLayout).visible(simpleMode, discovery = exploreAvailable)
    }
    val navGap = if (rail) uiPrefs.tabletNavGap.dp else 0.dp
    val barMargin = if (uiPrefs.themeStyle == com.aurora.music.data.ThemeStyle.GLASS) 16.dp else 10.dp
    val pageMargin = if (rail) uiPrefs.tabletPageMargin.dp else 0.dp
    val panelSpacing = uiPrefs.tabletPanelSpacing.dp.coerceAtLeast(4.dp)
    val density = androidx.compose.ui.platform.LocalDensity.current
    var dockHeight by remember { mutableStateOf(0.dp) }
    val dockVisible = showChrome && rail && playerState.showsBar && !imeVisible
    val pageWidth = when {
        currentRoute == Routes.SIGN_IN || currentRoute == Routes.SETUP -> androidx.compose.ui.unit.Dp.Unspecified
        currentRoute in topLevelDestinations.map { it.route } -> 1280.dp
        currentRoute == Routes.SETTINGS && windowLayout.useNavigationRail -> 1280.dp
        currentRoute?.startsWith("settings") == true -> 840.dp
        else -> 960.dp
    }

    var showSpeedSheet by rememberSaveable { mutableStateOf(false) }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    var relatedSong by remember { mutableStateOf<com.aurora.music.model.Song?>(null) }
    var relatedList by remember { mutableStateOf<com.aurora.music.explore.DigList?>(null) }
    var showMix by remember { mutableStateOf(false) }
    var mixRequest by remember { mutableStateOf<com.aurora.music.mix.MixCollectionRequest?>(null) }
    var mixQueue by remember { mutableStateOf<List<com.aurora.music.model.Song>>(emptyList()) }
    var showVisualizer by rememberSaveable { mutableStateOf(false) }
    var showOutput by rememberSaveable { mutableStateOf(false) }
    var showSleep by rememberSaveable { mutableStateOf(false) }
    var showNavMore by remember { mutableStateOf(false) }
    var playerPaneRequest by remember { mutableStateOf<PlayerPane?>(null) }
    fun showPane(pane: PlayerPane) {
        if (windowLayout.canShowSidePanel) {
            sidePaneName = if (sidePane == pane && shell.sidePanel) null else pane.name
        } else {
            playerPaneRequest = pane
            playerVM.setExpanded(true)
        }
    }

    val mixVM: com.aurora.music.viewmodel.MixViewModel = viewModel(key = "mix-${session?.server}-${session?.username}")
    // only the message and error reach the root; mix playback publishes every frame
    val mixMessage by remember(mixVM) { mixVM.state.map { it.message }.distinctUntilChanged() }.collectAsStateWithLifecycle(initialValue = null)
    val mixError by remember(mixVM) { mixVM.playback.map { it.error }.distinctUntilChanged() }.collectAsStateWithLifecycle(initialValue = null)
    androidx.compose.runtime.LaunchedEffect(mixRequest?.token) {
        mixRequest?.let { request ->
            mixVM.mixCollection(request.kind, request.id, request.name, playInPlayer = true) {
                playerVM.setExpanded(true)
            }
            mixRequest = null
        }
    }
    androidx.compose.runtime.LaunchedEffect(mixMessage, showMix) {
        if (!showMix) mixMessage?.let { confirm(it); mixVM.dismissMessage() }
    }
    androidx.compose.runtime.LaunchedEffect(mixError) {
        if (!showMix) mixError?.let { confirm(it) }
    }

    val playerColors = rememberPlayerColorScheme(playerState.current.artworkUrl, playerState.current.accent)
    // the opaque expanded player hides the page and glass chrome so they stop rendering under it
    val playerTransition = androidx.compose.animation.core.updateTransition(playerState.expanded, label = "player")
    val playerSurfaceOffset = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val besidePlayer: () -> Boolean = remember(playerTransition) {
        { !(playerTransition.currentState && playerTransition.targetState && !playerTransition.isRunning && playerSurfaceOffset.floatValue == 0f) }
    }
    // whole pages that lie over the player and the others
    val pagesOver = remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val lightsOnPlayer: () -> Boolean = remember { { pagesOver.intValue == 0 } }
    val lightsOnPages: () -> Boolean = remember(besidePlayer) { { pagesOver.intValue == 0 && besidePlayer() } }
    val hiddenBehindPlayer = Modifier.graphicsLayer { alpha = if (besidePlayer()) 1f else 0f }
    com.aurora.music.ui.lights.LightsPlaying(playerState.current.id, playerState.current.artworkUrl, playerState.isPlaying)

    // the entry under a page opened from the full player: going back to it reopens the player
    var playerReturn by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(backStackEntry?.id) {
        if (playerReturn != null && backStackEntry?.id == playerReturn) { playerReturn = null; playerVM.setExpanded(true) }
    }

    fun navigateTopLevel(route: String) {
        if (navController.currentDestination?.route == route) return
        playerReturn = null
        container.haptic()
        // tab press lands on the tab root pop pushed detail/settings dont restore the sub-stack
        navController.navigate(route) {
            // the page the app started on can be the sign-in, which is gone by now
            popUpTo(Routes.HOME) { saveState = false }
            launchSingleTop = true
            restoreState = false
        }
    }

    var homeFeedMenu by remember { mutableStateOf<Pair<List<com.aurora.music.data.HomeFeedChoice>, String>?>(null) }
    val voiceSearch = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        val spoken = result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!spoken.isNullOrBlank()) {
            androidx.lifecycle.ViewModelProvider(activityOwner)[SearchViewModel::class.java].voiceSearch(spoken)
            navigateTopLevel(Routes.SEARCH)
        }
    }
    // holding search goes straight to speech, holding home picks which merged feed opens
    fun onNavLongPress(route: String) {
        when (route) {
            Routes.SEARCH -> {
                container.haptic()
                val intent = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, appString(R.string.text_speak_to_search_91f0aa))
                }
                runCatching { voiceSearch.launch(intent) }.onFailure { navigateTopLevel(Routes.SEARCH) }
            }
            Routes.HOME -> {
                val home = androidx.lifecycle.ViewModelProvider(activityOwner)[HomeViewModel::class.java].state.value
                if (home.feeds.size > 1) { container.haptic(); homeFeedMenu = home.feeds to home.selectedFeed }
            }
        }
    }

    fun openNavItem(item: com.aurora.music.navigation.NavMenuItem) {
        if (item.topLevel) navigateTopLevel(item.route)
        else if (navController.currentDestination?.route != item.route) navController.navigate(item.route) { launchSingleTop = true }
    }

    fun openDrawer() {
        if (rail && shell.expandedSidebar) {
            navController.navigate(Routes.PROFILE) { launchSingleTop = true }
            return
        }
        if (!drawerNavigationPending && !drawerState.isAnimationRunning) {
            scope.launch { drawerState.open() }
        }
    }
    fun closeDrawerThen(action: () -> Unit) {
        if (drawerNavigationPending) return
        drawerNavigationPending = true
        scope.launch {
            try {
                // Finish dismissing before changing routes. Otherwise the scrim can
                // outlive its screen and intercept taps over a blank destination.
                drawerState.close()
                action()
            } finally {
                drawerNavigationPending = false
            }
        }
    }
    fun openDetail(kind: String, id: String) = navController.navigate(Routes.detail(kind, id))
    val exploreHost = remember(container, playerVM, navController) {
        com.aurora.music.ui.explore.ExploreHost(
            previews = playerVM.previews,
            open = ::openDetail,
            play = { songs, index -> playerVM.playAll(songs, index) },
            playNext = { playerVM.playNext(it); confirm(appString(R.string.text_playing_next_b23445)) },
            addToQueue = { playerVM.addToQueue(it); confirm(appString(R.string.text_added_to_queue_9d7749)) },
            isLiked = { playerVM.state.collectAsStateWithLifecycle().value.likedIds.contains(it.id) },
            toggleLike = { playerVM.toggleLike(it.id) },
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
            shelf = { section -> com.aurora.music.ui.components.FeedSection(section, ::openDetail, { songs, index -> playerVM.playAll(songs, index) }) },
        )
    }

    fun leavePlayer(open: () -> Unit) {
        val below = navController.currentBackStackEntry?.id
        val fromPlayer = playerState.expanded
        playerVM.setExpanded(false)
        open()
        if (fromPlayer && below != null && navController.currentBackStackEntry?.id != below) playerReturn = below
    }
    fun leaveSheets(open: () -> Unit) {
        relatedSong = null
        relatedList = null
        showQueue = false
        leavePlayer(open)
    }
    val relatedHost = remember(exploreHost) {
        exploreHost.over(::leaveSheets) { section, open -> com.aurora.music.ui.components.FeedSection(section, open, { songs, index -> playerVM.playAll(songs, index) }, gutter = RelatedGutter + 8.dp) }
    }
    val openDigging = remember(navController, playerVM) { { leaveSheets { navController.navigate(Routes.DIG) { launchSingleTop = true } } } }
    // a source that says itself what went wrong knows more, so its message stays
    fun loadFailed(error: Throwable) {
        scope.launch {
            if (snackbarHostState.currentSnackbarData?.visuals?.message != sourceError) confirm(loadErrorText(error, container.repository.activeSession))
        }
    }
    val taps = remember(container, scope) { SongTaps(scope, { playerVM.starts }) { loadFailed(it) } }
    fun playCollection(kind: String, id: String, shuffle: Boolean = false) = taps.play({ container.repository.detail(kind, id) ?: throw java.io.IOException() }) { d ->
        if (d.tracks.isEmpty()) return@play
        if (shuffle) playerVM.shuffleCollection(kind, id, d.tracks, d.info.songCount) else playerVM.playCollection(kind, id, d.tracks, null, d.info.songCount)
    }
    fun playById(id: String) = taps.play({ container.repository.songFor(id) ?: throw java.io.IOException() }) { playerVM.play(it) }
    fun logout() {
        // dont stop playback here the account-change observer saves the queue first then stops
        scope.launch { container.signOut() }
        navController.navigate(Routes.SIGN_IN) { popUpTo(0) }
    }

    // wait for the persisted session check before choosing a start destination
    if (sessionReady == null) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
            com.aurora.music.ui.components.LottieLoader(modifier = Modifier.size(90.dp))
        }
        return
    }
    val startDestination = rememberSaveable {
        if (onboarding.phase in setOf(SetupPhase.QUESTIONS, SetupPhase.SOURCES, SetupPhase.TASKS))
            Routes.SETUP else if (sessionReady == true) Routes.HOME else Routes.SIGN_IN
    }

    // session ready while still on sign-in eg async spotify oauth redirect advance to home
    androidx.compose.runtime.LaunchedEffect(sessionReady) {
        if (sessionReady == true && onboarding.phase != SetupPhase.AUTH &&
            navController.currentDestination?.route == Routes.SIGN_IN) {
            navController.navigate(Routes.HOME) { popUpTo(Routes.SIGN_IN) { inclusive = true } }
        }
    }

    // adding an account reuses sign-in while logged in so sessionReady doesnt change account epoch advances to home
    // guard on sessionReady true so logout which also bumps the epoch doesnt bounce off sign-in
    val accountEpoch by container.accountEpoch.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(accountEpoch) {
        if (accountEpoch > 0 && sessionReady == true && onboarding.phase != SetupPhase.AUTH &&
            navController.currentDestination?.route == Routes.SIGN_IN) {
            navController.navigate(Routes.HOME) { popUpTo(Routes.SIGN_IN) { inclusive = true } }
        }
    }

    // backfill avatar for sessions created before we stored it; the epoch moves once the new account's library answers
    androidx.compose.runtime.LaunchedEffect(sessionReady, session?.imageUrl, accountEpoch) {
        val account = session
        if (sessionReady == true && account != null && account.imageUrl.isBlank()) {
            val url = runCatching { container.repository.profileImageUrl(account) }.getOrNull()
            if (!url.isNullOrBlank()) container.settingsStore.updateUserImage(account, url)
        }
    }

    val setupUi: @Composable () -> Unit = {
        AuroraOnboarding(
            state = onboarding,
            connected = savedSessions.map { it.type }.toSet(),
            hasSession = sessionReady == true,
            onConnectSource = { source ->
                onboarding.connectingSource = source
                onboarding.phase = SetupPhase.AUTH
                authVM.reset()
                if (source != SetupSource.LOCAL) authVM.selectType(source.type)
                navController.navigate(Routes.SIGN_IN) { launchSingleTop = true }
            },
            onLeaveAuth = ::leaveOnboardingAuth,
            onOpenTask = { task ->
                onboarding.activeTask = task
                onboarding.phase = SetupPhase.TASK
                navController.navigate(task.route) { launchSingleTop = true }
            },
            onLeaveTask = ::leaveOnboardingTask,
            onFinish = ::finishOnboarding,
            onChoicesConfirmed = {
                scope.launch { container.settingsStore.setSimpleMode(onboarding.mode == ListeningMode.EVERYDAY) }
            },
        )
    }

    val aiDjState by playerVM.aiDj.state.collectAsStateWithLifecycle()
    val openAiDj: () -> Unit = { if (aiDjState.active) playerVM.setExpanded(true) else playerVM.startAiDj { confirm(it) } }
    androidx.compose.runtime.LaunchedEffect(aiDjState.active) { if (aiDjState.active) showQueue = false }
    var showAiDjSheet by remember { mutableStateOf(false) }
    val aiDjSpoken by container.settingsStore.aiDjSpoken.collectAsStateWithLifecycle(true)
    val aiDjMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) confirm(com.aurora.music.localization.appString(R.string.ai_dj_mic_denied))
    }
    val holdAiDj: () -> Unit = {
        when {
            container.aiDjUnsupported != null -> confirm(com.aurora.music.localization.appString(R.string.ai_dj_model_unsupported))
            container.aiDjVoiceModels.model() == null -> showAiDjSheet = true
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED ->
                aiDjMic.launch(android.Manifest.permission.RECORD_AUDIO)
            !playerVM.listenAiDj() -> confirm(com.aurora.music.localization.appString(R.string.ai_dj_mic_denied))
        }
    }
    val aiDjControl: (@Composable () -> Unit)? = if (aiDjState.active) ({
        com.aurora.music.ui.screens.aidj.AiDjPlayerButton(aiDjState, { showAiDjSheet = true }, holdAiDj, playerVM::hearAiDj)
    }) else null
    val aiDjStage: (@Composable (Modifier) -> Unit)? = if (aiDjState.speech != null || aiDjState.listening || aiDjState.thinking) ({ modifier ->
        com.aurora.music.ui.screens.aidj.AiDjStage(aiDjState, modifier)
    }) else null
    androidx.compose.runtime.LaunchedEffect(aiDjState.missed) { if (aiDjState.missed) confirm(com.aurora.music.localization.appString(R.string.ai_dj_missed)) }
    if (showAiDjSheet && aiDjState.active) com.aurora.music.ui.screens.aidj.AiDjSheet(
        state = aiDjState,
        spoken = aiDjSpoken,
        speakerModels = container.aiDjSpeakerModels.takeIf {
            !com.aurora.music.BuildConfig.FDROID && container.aiDjUnsupported == null && com.aurora.music.ai.speakerLanguage(com.aurora.music.localization.AppStrings.context.resources.configuration.locales[0].language) != null
        },
        voiceModels = container.aiDjVoiceModels.takeIf { container.aiDjUnsupported == null },
        onSteer = playerVM::steerAiDj,
        onSwitch = playerVM::switchAiDj,
        onStop = playerVM::stopAiDj,
        onSpoken = { scope.launch { container.settingsStore.setAiDjSpoken(it) } },
        onDownloadSpeaker = container::downloadAiDjSpeakerModel,
        onDownloadVoice = container::downloadAiDjVoiceModel,
        onDismiss = { showAiDjSheet = false },
    )
    val nowPlayingPane: @Composable (PlayerPane, Modifier) -> Unit = { pane, modifier ->
        when (pane) {
            PlayerPane.LYRICS -> LyricsPane(playerState, onSeek = { playerVM.seekTo(it) }, modifier = modifier.paperClip(RoundedCornerShape(20.dp)))
            PlayerPane.QUEUE -> QueueContent(
                queue = playerState.queue,
                currentIndex = playerState.currentIndex,
                isPlaying = playerState.isPlaying,
                onJump = { playerVM.jumpTo(it) },
                onRemove = { playerVM.removeFromQueue(it) },
                onMove = { from, to -> playerVM.moveQueueItem(from, to) },
                onClear = { playerVM.clearQueue() },
                onSaveAsPlaylist = { name -> playerVM.saveQueueAsPlaylist(name) { confirm(it) } },
                onOpenMix = { playerVM.setExpanded(false); mixQueue = playerState.queue.filterNot { it.id.startsWith("aurora-mix:") }; showMix = true },
                editable = !playerState.isMix,
                autoplayFrom = playerState.autoplayFrom,
                smartPicks = playerState.smartPicks,
                heard = playerState.shown,
                showTitle = false,
                showActions = false,
                modifier = modifier.padding(horizontal = 4.dp),
            )
            PlayerPane.RELATED -> com.aurora.music.ui.explore.RelatedPane(container.related, relatedHost, playerState.current, modifier, RelatedGutter)
        }
    }
    val nowPlayingPaneActions: @Composable (PlayerPane) -> Unit = { pane ->
        if (pane == PlayerPane.QUEUE) com.aurora.music.ui.screens.player.QueueActions(
            onUndo = undoReplacement,
            queue = playerState.queue,
            currentIndex = playerState.currentIndex,
            editable = !playerState.isMix,
            onClear = { playerVM.clearQueue() },
            onSaveAsPlaylist = { name -> playerVM.saveQueueAsPlaylist(name) { confirm(it) } },
        )
    }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        container.madeForYou.saved.collect { confirm(appString(if (it) R.string.foryou_saved else R.string.foryou_removed)) }
    }

    val keepsDownloads = !onlyDevice && sessionReady == true
    val detailContent: @Composable (SongFocus?, String, String, DetailViewModel, androidx.compose.foundation.layout.PaddingValues, () -> Unit, (String, String) -> Unit) -> Unit =
        { focus, kind, id, detailVM, padding, onBack, onOpen ->
            androidx.compose.runtime.LaunchedEffect(kind, id, accountEpoch) { detailVM.load(kind, id) }
            val detailState by detailVM.state.collectAsStateWithLifecycle()
            val account = remember(session) { session?.accountKey() }
            val ownPlaylist = kind == "playlist" && !offlineMode && sessionReady == true && detailState.data?.info?.editable == true
            androidx.compose.runtime.DisposableEffect(kind, id) { onDispose { playerVM.previews.stop() } }
            // resolve liked state for visible tracks so hearts show beyond page 1
            androidx.compose.runtime.LaunchedEffect(detailState.data?.tracks?.size) {
                detailState.data?.tracks?.let { ts -> playerVM.checkLikedList(ts) }
            }
            com.aurora.music.ui.theme.PartLook(com.aurora.music.ui.theme.AppPart.DETAIL) { DetailScreen(
                contentPadding = padding,
                state = detailState,
                collectionKey = "$kind:$id",
                focus = focus,
                onFocusMissing = { confirm(appString(R.string.find_song_missing)) },
                likedIds = playerState.likedIds,
                currentSongId = playerState.current.id,
                isPlaying = playerState.isPlaying,
                onBack = onBack,
                onPlayAll = { songs, index -> playerVM.playCollection(kind, id, songs, index, detailState.data?.info?.songCount ?: songs.size) },
                onShufflePlay = { songs -> playerVM.shuffleCollection(kind, id, songs, detailState.data?.info?.songCount ?: songs.size) },
                onPlayPlaylist = { songs, index, total, mode -> playerVM.playCollection(kind, id, songs, index, total, mode) },
                onMix = {
                    playerVM.setExpanded(false)
                    mixRequest = com.aurora.music.mix.MixCollectionRequest(kind, id, detailState.data?.info?.title ?: appString(R.string.text_collection_30c54a))
                    showMix = false
                    confirm(appString(R.string.text_preparing_mix_83b489))
                },
                onAddToQueue = { playerVM.addToQueue(it); confirm(appString(R.string.text_added_to_queue_9d7749)) },
                onPlayNext = { playerVM.playNext(it); confirm(appString(R.string.text_playing_next_b23445)) },
                onToggleLike = { playerVM.toggleLike(it) },
                onOpenDetail = onOpen,
                itemKind = kind,
                hiddenIds = if (kind == "playlist") hiddenSongs[com.aurora.music.data.TrackChoices.collectionKey(kind, id)].orEmpty() else emptySet(),
                onToggleHidden = if (kind == "playlist") ({ song -> container.trackChoices.setHidden(kind, id, song.id, !container.trackChoices.isHidden(kind, id, song.id)) }) else null,
                isItemLiked = playerState.likedIds.contains(id),
                onToggleItemLike = { playerVM.toggleLike(id, kind) },
                canLikeItem = kind == com.aurora.music.foryou.MIX_KIND || container.repository.canLike(id),
                follow = if (kind == "artist") com.aurora.music.ui.components.rememberFollowUi(playerVM.follows, id) else null,
                onToggleFollow = { detailState.data?.info?.let { playerVM.follows.toggle(com.aurora.music.model.Artist(id, it.title, it.artUrl, 0)) } },
                downloadedIds = downloadedIds,
                onDownload = onDownload,
                onRemoveDownload = onRemoveDownload,
                onDownloadAll = {
                    detailState.data?.let { data ->
                        scope.launch {
                            confirm(downloadDetail(container.repository, container.downloadManager,
                                kind, id, data, account, downloadsHeld))
                        }
                    }
                },
                onRemoveDownloads = {
                    val tracks = detailState.data?.tracks.orEmpty()
                    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        if (keepsDownloads && kind == "playlist" && account != null && (!offlineMode || container.repository.isActivePlaylistDownload(id)))
                            container.settingsStore.setPlaylistAutoDownload(account, id, false)
                        if (container.backend?.session?.accountKey() != account) return@launch
                        if ((kind != "album" && kind != "playlist") || !container.repository.removeDownloadedCollection(id, kind)) {
                            if (container.repository.removeLooseDownloads(kind, id, tracks.map { it.id })) confirm(appString(R.string.downloads_kept_listed))
                        }
                    }
                },
                onRemoveSongs = if (ownPlaylist) ({ songs, done -> detailVM.removeSongs(id, songs, done) }) else null,
                onAllTracks = remember(kind, id) { { container.repository.allTracks(kind, id) } },
                suggestions = if (ownPlaylist) remember(detailVM, id) {
                    com.aurora.music.ui.playlist.SuggestionsUi(detailVM.suggestions(id, SUGGESTIONS), SUGGESTIONS, playerVM.previews) { song, added ->
                        confirm(if (added) appString(R.string.suggest_added, song.title) else appString(R.string.track_playlists_save_error))
                    }
                } else null,
                onLoadMore = { detailVM.loadMore() },
                onVisibleSongs = playerVM::checkVisibleLiked,
                canDownload = !onlyDevice,
                onEditTags = { song -> navController.navigate(Routes.tagEdit(song.id)) },
                serverTagEditing = serverTagEditing,
                artistInfo = detailState.artistInfo,
            ) }
        }

    val settingsGraph: androidx.navigation.NavGraphBuilder.(androidx.navigation.NavHostController, androidx.compose.foundation.layout.PaddingValues) -> Unit =
        { host, padding ->
                val nav = SettingsNav(host, navController)
                composable(Routes.SETTINGS_ADVANCED_AUDIO) {
                    com.aurora.music.ui.screens.settings.AdvancedAudioSettingsScreen(
                        contentPadding = padding,
                        onBack = { nav.popBackStack() },
                        onOpen = { destination -> nav.navigate(destination.route) },
                    )
                }
                composable(Routes.SETTINGS_LISTENING) {
                    com.aurora.music.ui.screens.settings.ListeningLevelsScreen(contentPadding = padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.SETTINGS_EXTENSIONS) {
                    com.aurora.music.ui.screens.settings.ExtensionsScreen(contentPadding = padding, onBack = { nav.popBackStack() },
                        onRack = { nav.navigate(Routes.SETTINGS_PROCESSING_RACK) })
                }
                composable(Routes.SETTINGS_ACCOUNTS) {
                    com.aurora.music.ui.screens.settings.AccountsScreen(
                        contentPadding = padding,
                        onBack = { nav.popBackStack() },
                        onSwitch = { s ->
                            scope.launch { container.switchSession(s) }   // playback stop and reload via accountEpoch
                            confirm(appString(R.string.text_switched_to_c57200, (s.typeLabel.localizedMediaType())))
                            if (host === navController) nav.popBackStack()
                        },
                        onForget = { s -> scope.launch { container.forgetSavedSession(s) } },
                        onAddAccount = { authVM.reset(); navController.navigate(Routes.SIGN_IN) },
                        onSignIn = { type -> authVM.reset(); authVM.selectType(type); navController.navigate(Routes.SIGN_IN) },
                    )
                }
                composable(Routes.SETTINGS_PLAYBACK) {
                    PlaybackSettingsScreen(
                        contentPadding = padding, onBack = { nav.popBackStack() },
                        onOpenOutput = { nav.navigate(Routes.SETTINGS_OUTPUT) },
                        onOpenLoudness = { nav.navigate(Routes.SETTINGS_LOUDNESS) },
                        onOpenEq = { nav.navigate(Routes.SETTINGS_EQ) },
                    )
                }
                composable(Routes.SETTINGS_ALARM) {
                    com.aurora.music.ui.screens.settings.AlarmSettingsScreen(
                        contentPadding = padding, onBack = { nav.popBackStack() },
                        onOpenPermissions = { nav.navigate(Routes.SETTINGS_PERMISSIONS) },
                    )
                }
                composable(Routes.SIGNAL_PATH) {
                    com.aurora.music.ui.screens.settings.SignalPathScreen(
                        contentPadding = padding, onBack = { nav.popBackStack() },
                        onOpenOutput = { nav.navigate(Routes.SETTINGS_OUTPUT) },
                    )
                }
                composable(Routes.SETTINGS_NETWORK) {
                    com.aurora.music.ui.screens.settings.NetworkOutputScreen(padding, onBack = { nav.popBackStack() },
                        onOpenConnect = { nav.navigate(Routes.SETTINGS_CONNECT) })
                }
                composable(Routes.SETTINGS_COPY) {
                    com.aurora.music.ui.screens.settings.CopySettingsScreen(padding) { nav.popBackStack() }
                }
                composable(Routes.SETTINGS_DIAGNOSTIC_RUN) {
                    com.aurora.music.ui.screens.settings.DiagnosticRunScreen(padding, onBack = { nav.popBackStack() }, confirm = { confirm(it) })
                }
                composable(Routes.SETTINGS_DIAGNOSTIC_LOGS) {
                    com.aurora.music.ui.screens.settings.DiagnosticLogsScreen(padding, onBack = { nav.popBackStack() },
                        onOpen = { nav.navigate(Routes.diagnosticLog(it)) }, confirm = { confirm(it) })
                }
                composable(Routes.SETTINGS_DIAGNOSTIC_LOG) { entry ->
                    com.aurora.music.ui.screens.settings.DiagnosticLogScreen(padding, entry.arguments?.getString("name").orEmpty(),
                        // deleting takes a moment, in which somebody may already have gone back
                        onBack = { if (host.currentBackStackEntry?.id == entry.id) nav.popBackStack() }, confirm = { confirm(it) })
                }
                composable(Routes.SETTINGS_CONNECT) {
                    com.aurora.music.ui.screens.settings.ConnectSettingsScreen(padding) { nav.popBackStack() }
                }
                composable(Routes.SETTINGS_OUTPUT) {
                    com.aurora.music.ui.screens.settings.AudioOutputSettingsScreen(
                        contentPadding = padding, onBack = { nav.popBackStack() },
                        onOpenSignalPath = { nav.navigate(Routes.SIGNAL_PATH) },
                    )
                }
                composable(Routes.SETTINGS_LOUDNESS) {
                    com.aurora.music.ui.screens.settings.LoudnessSettingsScreen(
                        contentPadding = padding, onBack = { nav.popBackStack() },
                        onOpenEq = { nav.navigate(Routes.SETTINGS_EQ) },
                        onOpenSignalPath = { nav.navigate(Routes.SIGNAL_PATH) },
                    )
                }
                composable(Routes.SETTINGS_BACKUP) {
                    com.aurora.music.ui.screens.settings.BackupScreen(
                        contentPadding = padding,
                        onBack = { nav.popBackStack() },
                        confirm = { confirm(it) },
                    )
                }
                composable(Routes.SETTINGS_HISTORY_IMPORT) {
                    com.aurora.music.ui.screens.settings.HistoryImportScreen(padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.SETTINGS_WHATS_NEW) {
                    com.aurora.music.ui.screens.settings.WhatsNewSettingsScreen(padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.SETTINGS_INSIGHTS) {
                    com.aurora.music.ui.screens.settings.DetailedStatsScreen(contentPadding = padding, onBack = { nav.popBackStack() },
                        onOpenInsights = { nav.navigate(Routes.INSIGHTS) }, onOpenMap = { nav.navigate(Routes.LISTENING_MAP) })
                }
                composable(Routes.INSIGHTS) {
                    com.aurora.music.ui.screens.stats.InsightsScreen(padding, onBack = { nav.popBackStack() }, onSetup = { nav.navigate(Routes.SETTINGS_INSIGHTS) },
                        onOpenMap = { nav.navigate(Routes.LISTENING_MAP) })
                }
                composable(Routes.LISTENING_MAP) {
                    com.aurora.music.ui.screens.stats.ListeningMapScreen(padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.LISTENING_MAP + "/{songId}/{at}") { entry ->
                    com.aurora.music.ui.screens.stats.ListeningMapScreen(padding, onBack = { nav.popBackStack() },
                        songId = entry.arguments?.getString("songId"), at = entry.arguments?.getString("at")?.toLongOrNull())
                }
                composable(Routes.INSIGHTS + "/{period}/{date}") { entry ->
                    val period = runCatching { com.aurora.music.data.RecapPeriod.valueOf(entry.arguments?.getString("period").orEmpty()) }.getOrDefault(com.aurora.music.data.RecapPeriod.MONTH)
                    val date = runCatching { java.time.LocalDate.parse(entry.arguments?.getString("date")) }.getOrDefault(java.time.LocalDate.now())
                    com.aurora.music.ui.screens.stats.InsightsScreen(padding, onBack = { nav.popBackStack() }, onSetup = { nav.navigate(Routes.SETTINGS_INSIGHTS) },
                        initialWindow = com.aurora.music.data.RecapWindow.containing(period, date), onOpenMap = { nav.navigate(Routes.LISTENING_MAP) })
                }
                composable(Routes.SETTINGS_GESTURES) {
                    com.aurora.music.ui.screens.settings.GesturesSettingsScreen(contentPadding = padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.SETTINGS_INTEGRATIONS) {
                    com.aurora.music.ui.screens.settings.IntegrationsSettingsScreen(
                        contentPadding = padding,
                        onBack = { nav.popBackStack() },
                        onOpenLyrics = { nav.navigate(Routes.SETTINGS_INTEGRATION_LYRICS) },
                        onOpenLastfm = { nav.navigate(Routes.SETTINGS_INTEGRATION_LASTFM) },
                        onOpenListenBrainz = { nav.navigate(Routes.SETTINGS_INTEGRATION_LISTENBRAINZ) },
                        onOpenMusicBrainz = { nav.navigate(Routes.SETTINGS_INTEGRATION_MUSICBRAINZ) },
                        onOpenDiscord = { nav.navigate(Routes.SETTINGS_INTEGRATION_DISCORD) },
                        onOpenArtistInfo = { nav.navigate(Routes.SETTINGS_INTEGRATION_ARTIST_INFO) },
                        onOpenAcoustId = { nav.navigate(Routes.SETTINGS_INTEGRATION_ACOUSTID) },
                        onOpenStorage = { nav.navigate(Routes.SETTINGS_STORAGE) { launchSingleTop = true } },
                    )
                }
                composable(Routes.SETTINGS_INTEGRATION_LYRICS) {
                    com.aurora.music.ui.screens.settings.LyricsIntegrationScreen(padding) { nav.popBackStack() }
                }
                composable(Routes.SETTINGS_INTEGRATION_LASTFM) {
                    com.aurora.music.ui.screens.settings.LastfmIntegrationScreen(padding) { nav.popBackStack() }
                }
                composable(Routes.SETTINGS_INTEGRATION_LISTENBRAINZ) {
                    com.aurora.music.ui.screens.settings.ListenBrainzIntegrationScreen(padding) { nav.popBackStack() }
                }
                composable(Routes.SETTINGS_INTEGRATION_MUSICBRAINZ) {
                    val keys by container.settingsStore.musicBrainzKeys.collectAsStateWithLifecycle(initialValue = "" to "")
                    com.aurora.music.ui.screens.settings.MusicBrainzIntegrationScreen(padding, onBack = { nav.popBackStack() }, keys = keys)
                }
                composable(Routes.SETTINGS_INTEGRATION_DISCORD) {
                    com.aurora.music.ui.screens.settings.DiscordIntegrationScreen(
                        contentPadding = padding,
                        onBack = { nav.popBackStack() },
                        onOpenDiscordLogin = { nav.navigate(Routes.DISCORD_LOGIN) },
                    )
                }
                composable(Routes.SETTINGS_INTEGRATION_ARTIST_INFO) {
                    com.aurora.music.ui.screens.settings.ArtistInfoIntegrationScreen(padding) { nav.popBackStack() }
                }
                composable(Routes.SETTINGS_INTEGRATION_ACOUSTID) {
                    com.aurora.music.ui.screens.settings.AcoustIdIntegrationScreen(padding) { nav.popBackStack() }
                }
                Routes.APPEARANCE_PAGES.forEach { route ->
                    composable(route) {
                        com.aurora.music.ui.screens.settings.AppearanceScreen(contentPadding = padding, onBack = { nav.popBackStack() },
                            page = route, onOpen = { nav.navigate(it) })
                    }
                }
                composable(Routes.SETTINGS_NAV_MENU) {
                    com.aurora.music.ui.screens.settings.NavigationMenuScreen(contentPadding = padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.DISCORD_LOGIN) {
                    com.aurora.music.ui.screens.settings.DiscordLoginScreen(
                        contentPadding = padding,
                        onBack = { nav.popBackStack() },
                        onToken = { token ->
                            scope.launch { container.settingsStore.saveDiscord(token, "") }
                            nav.popBackStack()
                        },
                    )
                }
                composable(Routes.SETTINGS_EQ) {
                    com.aurora.music.ui.screens.settings.EqualizerScreen(
                        contentPadding = padding, onBack = { nav.popBackStack() },
                        onOpenLoudness = { nav.navigate(Routes.SETTINGS_LOUDNESS) },
                        onOpenProcessingPresets = { nav.navigate(Routes.SETTINGS_PROCESSING_PRESETS) },
                        onOpenProcessingRack = { nav.navigate(Routes.SETTINGS_PROCESSING_RACK) },
                        onOpenImpulses = { nav.navigate(Routes.SETTINGS_IMPULSES) },
                        onOpenReverb = { nav.navigate(Routes.SETTINGS_REVERB) },
                    )
                }
                composable(Routes.SETTINGS_REVERB) {
                    com.aurora.music.ui.screens.settings.ReverbSettingsScreen(contentPadding = padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.SETTINGS_PROCESSING_PRESETS) {
                    com.aurora.music.ui.screens.settings.ProcessingPresetsScreen(
                        contentPadding = padding, onBack = { nav.popBackStack() },
                        onOpenSignalPath = { nav.navigate(Routes.SIGNAL_PATH) },
                    )
                }
                composable(Routes.SETTINGS_PROCESSING_RACK) {
                    com.aurora.music.ui.screens.settings.ProcessingRackScreen(
                        contentPadding = padding, onBack = { nav.popBackStack() },
                        onOpenPresets = { nav.navigate(Routes.SETTINGS_PROCESSING_PRESETS) },
                        onOpenSignalPath = { nav.navigate(Routes.SIGNAL_PATH) },
                        onOpenTuning = { nav.navigate(Routes.SETTINGS_TUNING) },
                        onOpenImpulses = { nav.navigate(Routes.SETTINGS_IMPULSES) },
                    )
                }
                composable(Routes.SETTINGS_TUNING) {
                    com.aurora.music.ui.screens.settings.TuningProjectsScreen(
                        contentPadding = padding, onBack = { nav.popBackStack() },
                        onOpenRack = { nav.navigate(Routes.SETTINGS_PROCESSING_RACK) },
                    )
                }
                composable(Routes.SETTINGS_IMPULSES) {
                    com.aurora.music.ui.screens.settings.ConvolutionLibraryScreen(
                        contentPadding = padding, onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.SETTINGS_COMPARISON) {
                    com.aurora.music.ui.screens.settings.ComparisonScreen(
                        contentPadding = padding, onBack = { nav.popBackStack() },
                        onOpenPresets = { nav.navigate(Routes.SETTINGS_PROCESSING_PRESETS) },
                        currentSource = playerState.current.streamUrl, currentTitle = playerState.current.title,
                    )
                }
                composable(Routes.SETTINGS_PRESET_RULES) {
                    com.aurora.music.ui.screens.settings.PresetRulesScreen(padding) { nav.popBackStack() }
                }
                composable(Routes.SETTINGS_VISUALIZER) {
                    com.aurora.music.ui.screens.settings.VisualizerSettingsScreen(contentPadding = padding, onBack = { nav.popBackStack() }, song = playerState.current)
                }
                composable(Routes.SETTINGS_SONIC) {
                    com.aurora.music.ui.screens.settings.SonicSettingsScreen(contentPadding = padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.SETTINGS_SOURCES) {
                    com.aurora.music.ui.screens.settings.SourcesSettingsScreen(contentPadding = padding, onBack = { nav.popBackStack() },
                        onArtistSeparators = { nav.navigate(Routes.SETTINGS_ARTIST_SEPARATORS) },
                        onHiddenSongs = { nav.navigate(Routes.SETTINGS_HIDDEN_SONGS) })
                }
                composable(Routes.SETTINGS_HIDDEN_SONGS) {
                    com.aurora.music.ui.screens.settings.HiddenSongsScreen(contentPadding = padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.SETTINGS_LYRICS) {
                    com.aurora.music.ui.screens.settings.LyricsSettingsScreen(contentPadding = padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.SETTINGS_MERGE) {
                    com.aurora.music.ui.screens.settings.MergeOptionsScreen(contentPadding = padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.SETTINGS_ARTIST_SEPARATORS) {
                    com.aurora.music.ui.screens.settings.ArtistSeparatorsScreen(contentPadding = padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.SETTINGS_PERMISSIONS) {
                    com.aurora.music.ui.screens.settings.PermissionsScreen(contentPadding = padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.SETTINGS_STORAGE) {
                    com.aurora.music.ui.screens.settings.StorageSettingsScreen(contentPadding = padding, onBack = { nav.popBackStack() },
                        onOpenYouTubeDownload = { nav.navigate(Routes.YOUTUBE_DOWNLOAD) }, onOpenHistoryImport = { nav.navigate(Routes.SETTINGS_HISTORY_IMPORT) })
                }
                composable(Routes.YOUTUBE_DOWNLOAD) {
                    com.aurora.music.ui.screens.youtube.YouTubeDownloadScreen(contentPadding = padding, onBack = { nav.popBackStack() },
                        onOpenSettings = { nav.navigate(Routes.SETTINGS_STORAGE) { launchSingleTop = true } })
                }
                composable(Routes.SETTINGS_ABOUT) {
                    com.aurora.music.ui.screens.settings.AboutSettingsScreen(contentPadding = padding, onBack = { nav.popBackStack() })
                }
                composable(Routes.SETTINGS_LANGUAGE) {
                    com.aurora.music.ui.screens.settings.LanguageSettingsScreen(contentPadding = padding, onBack = { nav.popBackStack() })
                }
        }

    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val networkAllowed by container.playlistNetworkAllowed.collectAsStateWithLifecycle()
    val connection by androidx.compose.runtime.rememberUpdatedState(CollectionConnection(currentServer, remember(session) { session?.accountKey() },
        offlineMode, keepsDownloads, networkAllowed == true, pins))
    // an m3u export is staged here and written once a file is picked
    val stagedM3u = remember { com.aurora.music.util.StagedExport(java.io.File(context.cacheDir, "playlist-export.m3u8")) }
    val exportM3uLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri ->
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (uri == null) { stagedM3u.discard(); return@launch }
            val ok = stagedM3u.moveTo { context.contentResolver.openOutputStream(uri, "wt") }
            confirm(appString(if (ok) R.string.text_playlist_exported_0efbda else R.string.text_export_failed_d6c17e))
        }
    }
    val playlistSync = remember(container) { com.aurora.music.ui.copying.PlaylistSync(container.deviceCopies) }
    val collectionMenus = remember(container, playerVM, taps) {
        CollectionMenus(container.repository, container.settingsStore, playerVM.follows, scope, taps,
            connection = { connection },
            likedIds = { playerVM.state.collectAsStateWithLifecycle().value.likedIds },
            play = { kind, id, songs, total, shuffle ->
                if (shuffle) playerVM.shuffleCollection(kind, id, songs, total) else playerVM.playCollection(kind, id, songs, null, total)
            },
            addToQueue = playerVM::addToQueue,
            toggleLike = playerVM::toggleLike,
            open = { kind, id -> leavePlayer { openDetail(kind, id) } },
            editSmart = { id -> navController.navigate(Routes.smartEdit(id)) },
            save = { title, text ->
                val staged = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { stagedM3u.write(text) }.isSuccess }
                if (staged) exportM3uLauncher.launchOrTell(context, "$title.m3u8") else confirm(appString(R.string.text_export_failed_d6c17e))
            },
            message = ::confirm,
        )
    }
    val showAverage by container.settingsStore.musicBrainzAverage.collectAsStateWithLifecycle(initialValue = true)
    RateHost(remember(container) { LiveRatings(container.ratings) }, average = showAverage, onConnect = { service ->
        showMix = false
        leaveSheets { navController.navigate(if (service == RatingService.MUSICBRAINZ) Routes.SETTINGS_INTEGRATION_MUSICBRAINZ else Routes.SETTINGS_INTEGRATION_LISTENBRAINZ) { launchSingleTop = true } }
    }) {
    androidx.compose.runtime.CompositionLocalProvider(
        LocalShownEntry provides androidx.compose.runtime.rememberUpdatedState(backStackEntry?.id),
        com.aurora.music.ui.playlist.LocalSongSelecting provides selection.selecting,
        com.aurora.music.ui.screens.player.LocalPlayerPanes provides playerPanes,
        com.aurora.music.ui.components.LocalStartRadio provides remember(playerVM) { { song: com.aurora.music.model.Song -> playerVM.startSonicRadio(song) { confirm(it) } } },
        com.aurora.music.ui.explore.LocalRelated provides remember { { song: com.aurora.music.model.Song -> relatedList = null; relatedSong = song } }.takeIf { exploreAvailable },
        com.aurora.music.ui.explore.LocalRelatedList provides remember { { list: com.aurora.music.explore.DigList -> relatedSong = null; relatedList = list } }.takeIf { exploreAvailable },
        com.aurora.music.ui.explore.LocalDig provides remember(container, openDigging) { { song: com.aurora.music.model.Song -> container.dig.start(song, elsewhere = true); openDigging() } }.takeIf { exploreAvailable },
        com.aurora.music.ui.explore.LocalDigList provides remember(container, openDigging) { { list: com.aurora.music.explore.DigList -> container.dig.start(list); openDigging() } }.takeIf { exploreAvailable },
        com.aurora.music.ui.components.LocalCanLike provides container.repository::canLikeSong,
        com.aurora.music.ui.components.LocalHiddenSongs provides hiddenIndex,
        com.aurora.music.ui.components.LocalHideSong provides hideSong,
        com.aurora.music.ui.components.LocalSpokenFinished provides spokenFinished,
        com.aurora.music.ui.components.LocalBlockArtist provides blockArtist,
        LocalFindPlayingSong provides rememberFindPlayingSong(playerState.origin, playerState.hasTrack && !playerState.remote,
            playerState.queue.isNotEmpty()) { collection ->
            if (collection == null) {
                showQueue = true
            } else {
                val live = playerVM.state.value
                val focus = SongFocus.fromQueue(playerVM.anchor(live.current), live.queue, live.currentIndex)
                leavePlayer { navController.showSongIn(collection.first, collection.second, focus, fromExpandedPlayer = live.expanded) }
            }
        },
        LocalCollectionMenus provides collectionMenus,
        com.aurora.music.ui.copying.LocalPlaylistSync provides playlistSync,
        LocalQueuePlayback provides remember(playerVM, playerState.origin, playerState.isPlaying, playerState.shuffle, playerState.smartShuffle, playerState.remote) {
            QueuePlayback(playerState.origin, playerState.isPlaying, CollectionShuffle.from(playerState.shuffle, playerState.smartShuffle),
                smartAvailable = !playerState.remote, toggle = playerVM::togglePlay,
                cyclePlayingShuffle = { origin ->
                    val live = playerVM.state.value
                    val matches = live.isPlaying && live.origin == origin
                    if (matches) playerVM.toggleShuffle()
                    matches
                })
        },
        com.aurora.music.ui.components.LocalLikeMenu provides remember(playerVM) { com.aurora.music.ui.components.LikeMenu(playerVM::likeOptions, playerVM::setLikedOn, playerVM::likedSources) },
        com.aurora.music.ui.components.LocalRepostMenu provides remember(container) { com.aurora.music.ui.components.RepostMenu(container.repository, scope, ::confirm) },
        com.aurora.music.ui.lights.LocalLightsShown provides lightsOnPages,
        com.aurora.music.ui.components.LocalMatchPicker provides remember { { song: com.aurora.music.model.Song -> matchSong = song } },
        com.aurora.music.ui.screens.player.LocalSongSources provides remember(playerVM) {
            com.aurora.music.ui.screens.player.SongSources(
                copies = { song -> container.repository.sourceCopies(playerVM.anchor(song), song) },
                releaseType = { song -> container.repository.detail("album", song.albumId)?.info?.typeLabel },
                canRematch = { song -> playerVM.queued(song).let { com.aurora.music.data.TrackChoices.matchKey(it.streamUrl) != null || container.repository.sourceType(it)?.isCatalogue == true } },
                playFrom = { song, copy -> playerVM.swapCurrent(copy, replacing = song.id) },
                rematch = { song -> matchSong = playerVM.queued(song) },
                open = { kind, id -> leavePlayer { openDetail(kind, id) } },
                manySources = { container.repository.mergedSources.size > 1 },
                linksSongs = { container.repository.linksSongs },
                links = container.repository::songLinks,
                copyLink = { link ->
                    // a search field left focused under the menu would take the keyboard back when it closes
                    focusManager.clearFocus()
                    copyText(link.label, link.url)
                    confirm(appString(R.string.song_link_copied, link.label))
                },
            )
        },
    ) {
    // in here, as its menu needs everything provided above
    CollectionMenuHost(collectionMenus)
    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen || drawerState.targetValue == DrawerValue.Open ||
            (showChrome && onTopLevel && !(rail && shell.expandedSidebar)),
        drawerContent = {
            // the same themed backdrop as the pages, so the drawer carries the theme's glow, lines or streaks
            ModalDrawerSheet(drawerState = drawerState, drawerContainerColor = Color.Transparent) {
                Box(Modifier.fillMaxHeight()) {
                AmbientBackground(Modifier.matchParentSize())
                SidebarContent(
                    username = profileAppearance.name,
                    server = serverDisplayName,
                    avatarUrl = profileAppearance.avatarUrl,
                    layout = navLayout,
                    currentRoute = navRoute,
                    onProfile = { closeDrawerThen { navController.navigate(Routes.PROFILE) } },
                    onSettings = { closeDrawerThen { navController.navigate(Routes.SETTINGS) } },
                    onOpen = { item -> closeDrawerThen { openNavItem(item) } },
                    onLogout = { closeDrawerThen { logout() } },
                )
                }
            }
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            val glassLayers = com.aurora.music.ui.theme.LocalGlassLayers.current
            AmbientBackground(glassLayers?.let { Modifier.layerBackdrop(it.ambient) } ?: Modifier)
            if (rail) {
                Box(
                    hiddenBehindPlayer.fillMaxHeight().then(
                        if (dockVisible) Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(androidx.compose.foundation.layout.WindowInsetsSides.Bottom))
                            .padding(bottom = dockHeight + 12.dp) else Modifier
                    ),
                ) {
                com.aurora.music.ui.theme.PartLook(com.aurora.music.ui.theme.AppPart.BARS) {
                if (shell.expandedSidebar) {
                    TabletSidebar(
                        currentRoute = navRoute,
                        username = profileAppearance.name,
                        server = serverDisplayName,
                        avatarUrl = profileAppearance.avatarUrl,
                        layout = navLayout,
                        onOpen = { openNavItem(it) },
                        onProfile = { navController.navigate(Routes.PROFILE) { launchSingleTop = true } },
                        onSettings = { navController.navigate(Routes.SETTINGS) { launchSingleTop = true } },
                    )
                } else {
                    TabletNavigationRail(navRoute, navLayout.main, { openNavItem(it) }, { openDrawer() }) {
                        navController.navigate(Routes.SETTINGS) { launchSingleTop = true }
                    }
                }
                }
                }
            }
            Scaffold(
                modifier = hiddenBehindPlayer.padding(start = if (rail) shell.navWidth + navGap else 0.dp).then(
                    if (dockVisible) Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(androidx.compose.foundation.layout.WindowInsetsSides.Bottom))
                        .padding(bottom = dockHeight + 12.dp + panelSpacing) else Modifier
                ),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    com.aurora.music.ui.theme.PartLook(com.aurora.music.ui.theme.AppPart.BARS) {
                    val barStyle = if (rail) com.aurora.music.data.BarStyle.CLASSIC else com.aurora.music.ui.components.activeBarStyle()
                    val chromeNotices: @Composable () -> Unit = {
                        if (showDownloads) {
                            DownloadProgressBanner(count = activeDownloads)
                            Spacer(Modifier.height(8.dp))
                        }
                        if (offlineMode) {
                            Row(
                                Modifier.paperClip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)).padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Filled.CloudOff, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(appString(R.string.text_offline_mode_66cf31), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                    val homeFeedDropdown: @Composable () -> Unit = {
                        androidx.compose.material3.DropdownMenu(expanded = homeFeedMenu != null, onDismissRequest = { homeFeedMenu = null },
                            shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(18.dp))) {
                            val (feeds, selected) = homeFeedMenu ?: (emptyList<com.aurora.music.data.HomeFeedChoice>() to "")
                            feeds.forEach { feed ->
                                androidx.compose.material3.DropdownMenuItem(
                                    leadingIcon = { Icon(com.aurora.music.ui.components.sourceViewIcon(feed.id), null) },
                                    text = { Text(feed.label, fontWeight = if (feed.id == selected) FontWeight.Bold else FontWeight.Medium) },
                                    trailingIcon = { if (feed.id == selected) Icon(androidx.compose.material.icons.Icons.Outlined.Check, null, tint = MaterialTheme.colorScheme.primary) },
                                    onClick = {
                                        homeFeedMenu = null
                                        androidx.lifecycle.ViewModelProvider(activityOwner)[HomeViewModel::class.java].selectFeed(feed.id)
                                        navigateTopLevel(Routes.HOME)
                                    },
                                )
                            }
                        }
                    }
                    com.aurora.music.ui.playlist.SelectionChrome(selection, bar = {
                        com.aurora.music.ui.playlist.SelectionBar(selection, Modifier.then(if (rail) Modifier else Modifier.chromeScrim())
                            .then(if (dockVisible) Modifier else Modifier.windowInsetsPadding(WindowInsets.navigationBars))
                            .padding(start = if (rail) pageMargin.coerceAtLeast(12.dp) else barMargin, end = if (rail) pageMargin.coerceAtLeast(12.dp) else barMargin,
                                top = 8.dp, bottom = if (dockVisible) 0.dp else if (rail) 12.dp else 8.dp))
                    }) {
                    if (showChrome && (barStyle != com.aurora.music.data.BarStyle.CLASSIC || !rail && com.aurora.music.ui.theme.isLightsTheme())) {
                        com.aurora.music.ui.components.StyledBars(
                            style = barStyle, state = playerState, currentRoute = navRoute, tabs = navLayout.bar, moreTab = navLayout.barMore,
                            onExpand = { if (!playerState.hasTrack) showOutput = true else if (playerState.current.id.startsWith("aurora-mix:")) showMix = true else playerVM.setExpanded(true) },
                            onTogglePlay = { playerVM.togglePlay() },
                            onToggleLike = { playerVM.toggleLikeCurrent() },
                            onNext = { playerVM.next() },
                            onNavigate = { navigateTopLevel(it) }, onMore = { showNavMore = true }, onLongPress = ::onNavLongPress,
                            notices = chromeNotices.takeIf { showDownloads || offlineMode }, navMenu = homeFeedDropdown,
                        )
                    } else if (showChrome) {
                        Box(Modifier.fillMaxWidth().then(if (rail) Modifier else Modifier.chromeScrim()), contentAlignment = Alignment.Center) {
                        Column(
                            Modifier
                                .then(if (rail) Modifier.fillMaxWidth() else Modifier.widthIn(max = 960.dp))
                                .windowInsetsPadding(WindowInsets.navigationBars)
                                .padding(start = if (rail) pageMargin else barMargin, end = if (rail) pageMargin.coerceAtLeast(12.dp) else barMargin,
                                    top = 8.dp, bottom = if (dockVisible) 0.dp else if (rail) 12.dp else 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            chromeNotices()
                            // the bar keeps its full height while it fades in, so the page is laid out once
                            AnimatedVisibility(
                                visible = playerState.showsBar && !rail,
                                enter = fadeIn(Motion.enter()) + slideInVertically(Motion.enter()) { it / 3 },
                                exit = ExitTransition.None,
                            ) {
                                Column {
                                // The mini player belongs to the app chrome, so it uses the app palette.
                                MiniPlayer(
                                    state = playerState,
                                    onExpand = { if (!playerState.hasTrack) showOutput = true else if (playerState.current.id.startsWith("aurora-mix:")) showMix = true else playerVM.setExpanded(true) },
                                    onTogglePlay = { playerVM.togglePlay() },
                                    onToggleLike = { playerVM.toggleLikeCurrent() },
                                    onNext = { playerVM.next() },
                                )
                                Spacer(Modifier.height(8.dp))
                                }
                            }
                            if (!rail) Box {
                                FloatingNav(navRoute, navLayout.bar, navLayout.barMore,
                                    onNavigate = { navigateTopLevel(it) }, onMore = { showNavMore = true }, onLongPress = ::onNavLongPress)
                                Box(Modifier.align(Alignment.TopStart).padding(start = 8.dp)) { homeFeedDropdown() }
                            }
                        }
                        }
                    }
                    }
                    }
                },
            ) { inner ->
                Row(Modifier.fillMaxSize().then(glassLayers?.let { Modifier.layerBackdrop(it.page) } ?: Modifier)) {
                Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = pageMargin), contentAlignment = Alignment.TopCenter) {
                NavHost(
                    navController = navController,
                    startDestination = startDestination,
                    modifier = Modifier.widthIn(max = pageWidth).fillMaxSize().screenEnter(backStackEntry?.id),
                    // A drawer action followed quickly by Back interrupts Navigation
                    // 2.8's default 700 ms fade and can leave the returned page invisible.
                    // The drawer and player animate independently; route content stays visible.
                    // screenEnter fades each page in from outside the nav host instead
                    enterTransition = { EnterTransition.None },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None },
                ) {
                    composable(Routes.SETUP) { setupUi() }
                    composable(Routes.SIGN_IN) {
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
                                    navController.navigate(Routes.HOME) {
                                        popUpTo(Routes.SIGN_IN) { inclusive = true }
                                    }
                                }
                            },
                            onAuthUrlOpened = authVM::authUrlOpened,
                            onLocal = authVM::signInLocal,
                            onConnectSpotify = authVM::connectSpotify,
                            onConnectSpotifyWeb = authVM::connectSpotifyWeb,
                            onConnectYouTubeMusic = authVM::connectYouTubeMusic,
                            onConnectSoundCloud = authVM::connectSoundCloud,
                            onConnectAppleMusic = authVM::connectAppleMusic,
                            onContinueAsGuest = authVM::continueAsGuest,
                            savedSessions = savedSessions,
                            onUseSaved = { s -> authVM.useSaved(s) },   // nav to home handled by the sessionReady effect
                            onQuickConnect = {
                                authVM.quickConnect {
                                    navController.navigate(Routes.HOME) {
                                        popUpTo(Routes.SIGN_IN) { inclusive = true }
                                    }
                                }
                            },
                            onCancelQuickConnect = authVM::cancelQuickConnect,
                        )
                    }
                    composable(Routes.NOTIFICATIONS) {
                        com.aurora.music.ui.screens.stats.RecapInboxScreen(inner, { navController.popBackStack() },
                            { navController.navigate("recap/${it.period.name}/${it.start}") })
                    }
                    composable("recap/{period}/{date}") { entry ->
                        val period = runCatching { com.aurora.music.data.RecapPeriod.valueOf(entry.arguments?.getString("period").orEmpty()) }.getOrDefault(com.aurora.music.data.RecapPeriod.DAY)
                        val date = runCatching { java.time.LocalDate.parse(entry.arguments?.getString("date")) }.getOrDefault(java.time.LocalDate.now().minusDays(1))
                        com.aurora.music.ui.screens.stats.ListeningStatsScreen(inner, { navController.popBackStack() }, { playById(it) }, { k, i -> openDetail(k, i) }, com.aurora.music.data.RecapWindow.containing(period, date),
                            onOpenInsights = { w -> navController.navigate("${Routes.INSIGHTS}/${w.period.name}/${w.start}") })
                    }
                    composable(Routes.HOME) {
                        val homeVM: HomeViewModel = viewModel(viewModelStoreOwner = activityOwner)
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
                            onPlayAll = { songs, index -> playerVM.playAll(songs, index) },
                            onLoadMore = homeVM::loadMore,
                            onSelectFeed = homeVM::selectFeed,
                            onOpenNotifications = { navController.navigate(Routes.NOTIFICATIONS) },
                            onRetry = { homeVM.load() },
                            onAddSource = { authVM.reset(); navController.navigate(Routes.SIGN_IN) },
                            onPlayCollection = { kind, id, shuffle -> playCollection(kind, id, shuffle) },
                            sourceLabel = session?.typeLabel?.localizedMediaType().orEmpty(),
                            onOpenSignalPath = { navController.navigate(Routes.SIGNAL_PATH) { launchSingleTop = true } },
                            onOpenStats = { navController.navigate(Routes.STATS) { launchSingleTop = true } },
                        )
                    }
                    composable(Routes.SEARCH) {
                        val searchVM: SearchViewModel = viewModel(viewModelStoreOwner = activityOwner)
                        val searchState by searchVM.state.collectAsStateWithLifecycle()
                        val recentSearches by searchVM.recentSearches.collectAsStateWithLifecycle()
                        val homeVM: HomeViewModel = viewModel(viewModelStoreOwner = activityOwner)
                        val homeState by homeVM.state.collectAsStateWithLifecycle()
                        androidx.compose.runtime.LaunchedEffect(Unit) { searchVM.open() }
                        androidx.compose.runtime.LaunchedEffect(searchState.results.songs) {
                            // results change on every letter, and asking about likes can cost a request
                            kotlinx.coroutines.delay(400)
                            playerVM.checkLiked(searchState.results.songs.take(com.aurora.music.search.SearchIndex.SONGS))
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
                            onPlayAll = { songs, index -> playerVM.playAll(songs, index) },
                            onAddToQueue = { playerVM.addToQueue(it); confirm(appString(R.string.text_added_to_queue_9d7749)) },
                            onPlayNext = { playerVM.playNext(it); confirm(appString(R.string.text_playing_next_b23445)) },
                            onToggleLike = { playerVM.toggleLike(it) },
                            onOpenDetail = { kind, id -> openDetail(kind, id) },
                            downloadedIds = downloadedIds,
                            onDownload = onDownload,
                            onRemoveDownload = onRemoveDownload,
                            canDownload = !onlyDevice,
                            recentSearches = recentSearches,
                            onRecentClick = searchVM::recall,
                            onRemoveRecent = { searchVM.removeRecent(it) },
                            onClearRecents = { searchVM.clearRecents() },
                            onCommitSearch = { searchVM.commit() }, onRetry = searchVM::retry,
                            jumpBackIn = if (com.aurora.music.data.HomeSection.RECENT in com.aurora.music.ui.theme.LocalUiPrefs.current.hiddenHomeSections) emptyList() else homeState.data.recentlyPlayed,
                            onPlayCollection = { kind, id -> playCollection(kind, id) },
                        )
                    }
                    composable(Routes.LIBRARY) {
                        // activity scoped so switching tabs doesn't refetch and rebuild the whole library
                        val libraryVM: LibraryViewModel = viewModel(viewModelStoreOwner = activityOwner)
                        val libraryState by libraryVM.state.collectAsStateWithLifecycle()
                        androidx.compose.runtime.LaunchedEffect(libraryState.songs.size) {
                            playerVM.checkLikedList(libraryState.songs)
                        }
                        var showImport by rememberSaveable { mutableStateOf(false) }
                        if (showImport) com.aurora.music.ui.screens.library.ImportPlaylistSheet(container.playlistImporter,
                            onOpen = { id -> navController.navigate(Routes.detail("playlist", id)) },
                            onImported = { libraryVM.load() }, onDismiss = { showImport = false })
                        var librarySelection by androidx.compose.runtime.key(session?.accountKey()) { rememberSaveable { mutableStateOf<String?>(null) } }
                        androidx.compose.runtime.LaunchedEffect(collectionMenus) { collectionMenus.deleted.collect { if (librarySelection == "${it.kind}:${it.id}") librarySelection = null } }
                        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                        val split = rail && maxWidth >= 960.dp
                        BackHandler(enabled = split && librarySelection != null) { librarySelection = null }
                        Row(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                            LibraryScreen(
                                contentPadding = inner,
                                state = libraryState,
                                onRefresh = libraryVM::refresh,
                                onSelectView = libraryVM::selectView,
                                username = profileAppearance.name,
                                likedIds = playerState.likedIds,
                                currentSongId = playerState.current.id,
                                isPlaying = playerState.isPlaying,
                                onFilter = libraryVM::setFilter,
                                onTabs = libraryVM::setTabs,
                                onSort = libraryVM::setSort,
                                onToggleLayout = libraryVM::toggleLayout,
                                onOpenDrawer = { openDrawer() },
                                onPlayAll = { songs, index -> playerVM.playAll(songs, index) },
                                onAddToQueue = { playerVM.addToQueue(it); confirm(appString(R.string.text_added_to_queue_9d7749)) },
                                onPlayNext = { playerVM.playNext(it); confirm(appString(R.string.text_playing_next_b23445)) },
                                onToggleLike = { playerVM.toggleLike(it) },
                                onOpenDetail = { kind, id -> if (split && kind in listOf("album", "artist", "playlist", "liked", "smart")) librarySelection = "$kind:$id" else openDetail(kind, id) },
                                downloadedIds = downloadedIds,
                                onDownload = onDownload,
                                onRemoveDownload = onRemoveDownload,
                                onOpenSearch = { navigateTopLevel(Routes.SEARCH) },
                                onOpenMix = { playerVM.setExpanded(false); mixQueue = playerState.queue.filterNot { it.id.startsWith("aurora-mix:") }; showMix = true },
                                onCreatePlaylist = { name, description, target ->
                                    playlistMutation { container.repository.createPlaylist(name, libraryVM.scope(), description, target) }.also { created ->
                                        if (created) libraryVM.load()
                                    }
                                },
                                playlistTargets = remember(libraryState.view, libraryState.views, libraryState.loading) { container.repository.playlistTargets(libraryVM.scope()) },
                                playlistHome = session?.typeLabel?.localizedMediaType() ?: "",
                                onCreateSmart = { navController.navigate(Routes.smartEdit()) },
                                onImportM3u = { showImport = true },
                                onCreateWithAi = { navController.navigate(Routes.AI_PLAYLIST) { launchSingleTop = true } },
                                onAiDj = openAiDj,
                                aiDjDetail = if (aiDjState.active) com.aurora.music.ui.screens.aidj.aiDjLabel(aiDjState) else com.aurora.music.localization.appString(R.string.ai_dj_tile_detail),
                                onOpenFolders = { navController.navigate(Routes.folders()) },
                                onOpenRadio = { navController.navigate(Routes.RADIO) },
                                onOpenYouTubeDownload = { navController.navigate(Routes.YOUTUBE_DOWNLOAD) },
                                onOpenPodcasts = { navController.navigate(Routes.PODCASTS) },
                                onOpenAudiobooks = { navController.navigate(Routes.AUDIOBOOKS) },
                                onShuffleCollection = { id, kind -> playCollection(kind, id, shuffle = true) },
                                canDownload = !onlyDevice,
                                pins = remember(pins, libraryState.playlists, coversVersion) { pins.current(libraryState.playlists, container.repository::ownCover, ::playlistCountLabel) },
                                onEditTags = { song -> navController.navigate(Routes.tagEdit(song.id)) },
                                serverTagEditing = serverTagEditing,
                                onLoadMoreSongs = libraryVM::loadMoreSongs,
                                onAllSongs = libraryVM::allSongs,
                                onPlayAllSongs = { shuffle -> taps.play({ libraryVM.songQueue() }) { playerVM.playSongs(it, shuffle = shuffle) } },
                                onPlaySong = { song -> taps.play({ libraryVM.songQueue() }) { playerVM.playSongs(it, song) } },
                                onVisibleSongs = playerVM::checkVisibleLiked,
                                selectedItem = if (split) librarySelection else null,
                                onSignIn = { authVM.reset(); navController.navigate(Routes.SIGN_IN) },
                                folderEdits = remember(libraryVM) {
                                    com.aurora.music.ui.screens.library.FolderEdits(libraryVM::createFolder, libraryVM::renameFolder, libraryVM::deleteFolder, libraryVM::moveToFolder)
                                },
                                followed = playerVM.follows.followed.collectAsStateWithLifecycle().value,
                            )
                            }
                            val selected = librarySelection?.split(":", limit = 2)
                            if (split && selected != null && selected.size == 2) {
                                Spacer(Modifier.width(16.dp))
                                Box(
                                    Modifier.weight(1.1f).fillMaxHeight().padding(top = 8.dp)
                                        .paperClip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f)),
                                ) {
                                    val paneVM: DetailViewModel = viewModel(key = "library-detail")
                                    detailContent(null, selected[0], selected[1], paneVM, inner, { if (librarySelection == selected.joinToString(":")) librarySelection = null }) { k, i ->
                                        if (k in listOf("album", "artist", "playlist")) librarySelection = "$k:$i" else openDetail(k, i)
                                    }
                                }
                            }
                        }
                        }
                    }
                    composable(
                        Routes.FOLDERS,
                        arguments = listOf(
                            androidx.navigation.navArgument("fid") { defaultValue = "" },
                            androidx.navigation.navArgument("title") { defaultValue = "" },
                        ),
                    ) { entry ->
                        val fid = entry.arguments?.getString("fid").orEmpty()
                        val folderTitle = entry.arguments?.getString("title").orEmpty()
                        val folderVM: com.aurora.music.viewmodel.FolderViewModel = viewModel()
                        androidx.compose.runtime.LaunchedEffect(fid) { folderVM.load(fid) }
                        val folderState by folderVM.state.collectAsStateWithLifecycle()
                        androidx.compose.runtime.LaunchedEffect(folderState.content?.songs?.size) {
                            folderState.content?.songs?.let { ss -> playerVM.checkLiked(ss) }
                        }
                        com.aurora.music.ui.screens.library.FolderScreen(
                            contentPadding = inner,
                            title = folderTitle,
                            loading = folderState.loading,
                            content = folderState.content,
                            refreshing = folderState.refreshing,
                            onRefresh = folderVM::refresh,
                            likedIds = playerState.likedIds,
                            currentSongId = playerState.current.id,
                            isPlaying = playerState.isPlaying,
                            onBack = { navController.popBackStack() },
                            onOpenFolder = { id, name -> navController.navigate(Routes.folders(id, name)) },
                            onPlayAll = { songs, index -> playerVM.playCollection("folder", fid, songs, index, songs.size) },
                            onShufflePlay = { songs -> playerVM.shuffleCollection("folder", fid, songs, songs.size) },
                            origin = com.aurora.music.data.QueueOrigin.of("folder", fid),
                            focus = entry.songFocus(),
                            onFocusMissing = { confirm(appString(R.string.find_song_missing)) },
                            onAddToQueue = { playerVM.addToQueue(it); confirm(appString(R.string.text_added_to_queue_9d7749)) },
                            onPlayNext = { playerVM.playNext(it); confirm(appString(R.string.text_playing_next_b23445)) },
                            onToggleLike = { playerVM.toggleLike(it) },
                            onOpenDetail = { k, i -> openDetail(k, i) },
                            downloadedIds = downloadedIds,
                            onDownload = onDownload,
                            onRemoveDownload = onRemoveDownload,
                            canDownload = !onlyDevice,
                            onEditTags = { song -> navController.navigate(Routes.tagEdit(song.id)) },
                            serverTagEditing = serverTagEditing,
                        )
                    }
                    composable(
                        Routes.SMART_EDIT,
                        arguments = listOf(androidx.navigation.navArgument("id") { defaultValue = "" }),
                    ) { entry ->
                        val smartId = entry.arguments?.getString("id").orEmpty()
                        val smartVM: com.aurora.music.viewmodel.SmartPlaylistViewModel = viewModel()
                        androidx.compose.runtime.LaunchedEffect(smartId) { smartVM.load(smartId) }
                        val smartState by smartVM.state.collectAsStateWithLifecycle()
                        com.aurora.music.ui.screens.library.SmartPlaylistEditScreen(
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
                        if (editing && localMode) com.aurora.music.ui.screens.profile.LocalProfileDialog(onDismiss = { editing = false })
                        val homeVM: HomeViewModel = viewModel(viewModelStoreOwner = activityOwner)
                        val homeState by homeVM.state.collectAsStateWithLifecycle()
                        ProfileScreen(
                            contentPadding = inner,
                            username = profileAppearance.name,
                            server = serverDisplayName,
                            serverLabel = session?.typeLabel?.localizedMediaType() ?: "",
                            bannerUrl = profileAppearance.bannerUrl,
                            onEditProfile = if (localMode) ({ editing = true }) else null,
                            avatarUrl = profileAppearance.avatarUrl,
                            playlists = homeState.data.playlists,
                            artists = homeState.data.artists,
                            onBack = { navController.popBackStack() },
                            onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                            onOpenDetail = { kind, id -> openDetail(kind, id) },
                        )
                    }
                    composable(Routes.DETAIL) { entry ->
                        val kind = entry.arguments?.getString("kind").orEmpty()
                        val id = entry.arguments?.getString("id").orEmpty()
                        // a playlist deleted here can take until this page has been left
                        detailContent(entry.songFocus(), kind, id, viewModel(), inner,
                            { if (navController.currentBackStackEntry?.id == entry.id) navController.popBackStack() }, { k, i -> openDetail(k, i) })
                    }
                    composable(
                        Routes.TAG_EDIT,
                        arguments = listOf(androidx.navigation.navArgument("songId") { defaultValue = "" }),
                    ) { entry ->
                        val songId = entry.arguments?.getString("songId").orEmpty()
                        val tagVM: com.aurora.music.viewmodel.TagEditViewModel = viewModel()
                        androidx.compose.runtime.LaunchedEffect(songId) { tagVM.load(songId) }
                        val tagState by tagVM.state.collectAsStateWithLifecycle()
                        com.aurora.music.ui.screens.detail.TagEditScreen(
                            contentPadding = inner,
                            state = tagState,
                            onEdit = tagVM::edit,
                            onMatch = tagVM::matchOnline,
                            onApplyMatch = tagVM::applyMatch,
                            // auto-identify fingerprints the decodable local file not for server items
                            onIdentify = if (container.acoustId.available && tagState.localFile) ({ tagVM.identify() }) else null,
                            identifying = tagState.identifying,
                            onRetry = { tagVM.load(songId) },
                            // a save can end while the page is already sliding out
                            onBack = { if (navController.currentBackStackEntry?.id == entry.id) navController.popBackStack() },
                            confirm = { confirm(it) },
                            releasing = { uri, write -> playerVM.releasingFile(uri, write) },
                        )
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
                        var paneRoute by rememberSaveable { mutableStateOf(Routes.SETTINGS_PLAYBACK) }
                        var paneTouched by rememberSaveable { mutableStateOf(false) }
                        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                        val twoPane = windowLayout.useNavigationRail && maxWidth >= 840.dp
                        fun open(route: String) {
                            if (twoPane) {
                                paneRoute = route
                                paneTouched = true
                                paneNav.navigate(route) { popUpTo(0) { inclusive = true }; launchSingleTop = true }
                            } else navController.navigate(route)
                        }
                        androidx.compose.runtime.LaunchedEffect(simpleMode, paneRoute, twoPane) {
                            if (twoPane && simpleMode && paneRoute in com.aurora.music.ui.screens.settings.SettingsDestinations.hiddenInSimpleMode) open(Routes.SETTINGS_PLAYBACK)
                        }
                        androidx.compose.runtime.LaunchedEffect(twoPane) {
                            if (!twoPane && paneTouched && navController.currentDestination?.route == Routes.SETTINGS) {
                                paneTouched = false
                                navController.navigate(paneRoute)
                            }
                        }
                        Row(Modifier.fillMaxSize()) {
                            Box(if (twoPane) Modifier.width(360.dp).fillMaxHeight() else Modifier.weight(1f).fillMaxHeight()) {
                                androidx.compose.runtime.CompositionLocalProvider(
                                    com.aurora.music.ui.screens.settings.LocalSelectedSettingsRoute provides if (twoPane) paneRoute else null,
                                ) {
                                SettingsScreen(
                                    avatarUrl = profileAppearance.avatarUrl,
                                    contentPadding = inner,
                                    username = profileAppearance.name,
                                    server = serverDisplayName,
                                    onBack = { navController.popBackStack() },
                                    onOpenPlayback = { open(Routes.SETTINGS_PLAYBACK) },
                                    onOpenOutput = { open(Routes.SETTINGS_OUTPUT) },
                                    onOpenNetwork = { open(Routes.SETTINGS_NETWORK) },
                                    onOpenConnect = { open(Routes.SETTINGS_CONNECT) },
                                    onOpenLoudness = { open(Routes.SETTINGS_LOUDNESS) },
                                    onOpenAdvancedAudio = { open(Routes.SETTINGS_ADVANCED_AUDIO) },
                                    onOpenAlarm = { open(Routes.SETTINGS_ALARM) },
                                    onOpenSignalPath = { open(Routes.SIGNAL_PATH) },
                                    onOpenEq = { open(Routes.SETTINGS_EQ) },
                                    onOpenVisualizer = { open(Routes.SETTINGS_VISUALIZER) },
                                    onOpenSonic = { open(Routes.SETTINGS_SONIC) },
                                    onOpenSources = { open(Routes.SETTINGS_SOURCES) },
                                    onOpenMerge = { open(Routes.SETTINGS_MERGE) },
                                    onOpenDownloads = { open(Routes.SETTINGS_STORAGE) },
                                    onOpenAppearance = { open(Routes.SETTINGS_APPEARANCE) },
                                    onOpenLyricsSettings = { open(Routes.SETTINGS_LYRICS) },
                                    onOpenLanguage = { open(Routes.SETTINGS_LANGUAGE) },
                                    onOpenGestures = { open(Routes.SETTINGS_GESTURES) },
                                    onOpenInsights = { open(Routes.SETTINGS_INSIGHTS) },
                                    onOpenIntegrations = { open(Routes.SETTINGS_INTEGRATIONS) },
                                    onOpenPermissions = { open(Routes.SETTINGS_PERMISSIONS) },
                                    onOpenAbout = { open(Routes.SETTINGS_ABOUT) },
                                    onOpenProfile = { navController.navigate(Routes.PROFILE) },
                                    onOpenAccounts = { open(Routes.SETTINGS_ACCOUNTS) },
                                    onOpenBackup = { open(Routes.SETTINGS_BACKUP) },
                                    onLogout = { logout() },
                                    onReplayTour = { onboarding.restart(); navController.navigate(Routes.SETUP) },
                                    onOpenRoute = { open(it) },
                                )
                                }
                            }
                            if (twoPane) {
                                Spacer(Modifier.width(16.dp))
                                Box(
                                    Modifier.weight(1f).fillMaxHeight().padding(top = 8.dp)
                                        .paperClip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f)),
                                ) {
                                    androidx.compose.runtime.CompositionLocalProvider(
                                        com.aurora.music.ui.screens.settings.LocalSettingsPaneRoots provides paneRoots,
                                        LocalShownEntry provides null,
                                    ) {
                                    NavHost(
                                        navController = paneNav,
                                        startDestination = paneRoute,
                                        modifier = Modifier.widthIn(max = 840.dp).fillMaxSize(),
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
                        com.aurora.music.ui.screens.stats.ListeningHistoryScreen(contentPadding = inner, onBack = { navController.popBackStack() }, onPlay = { playById(it) },
                            onShowOnMap = { id, at -> navController.navigate("${Routes.LISTENING_MAP}/${android.net.Uri.encode(id)}/$at") })
                    }
                    composable(Routes.AI_PLAYLIST) {
                        com.aurora.music.ui.screens.aidj.AiPlaylistScreen(
                            contentPadding = inner,
                            current = playerState.current.takeIf { it.id.isNotEmpty() },
                            onBack = { navController.popBackStack() },
                            onPlay = { songs, index -> playerVM.playAll(songs, index) },
                            onMessage = { confirm(it) },
                        )
                    }
                    composable(Routes.DUPLICATES) {
                        val dupVM: com.aurora.music.viewmodel.DuplicatesViewModel = viewModel()
                        val dupState by dupVM.state.collectAsStateWithLifecycle()
                        com.aurora.music.ui.screens.library.DuplicatesScreen(
                            contentPadding = inner,
                            loading = dupState.loading,
                            scanned = dupState.scanned,
                            groups = dupState.groups,
                            currentSongId = playerState.current.id,
                            onBack = { navController.popBackStack() },
                            onPlay = { s -> playerVM.playAll(listOf(s), 0) },
                            error = dupState.error,
                            onRetry = dupVM::scan,
                        )
                    }
                    composable(Routes.STATS) {
                        com.aurora.music.ui.screens.stats.ListeningStatsScreen(contentPadding = inner, onBack = { navController.popBackStack() }, onPlay = { playById(it) }, onOpenDetail = { k, i -> openDetail(k, i) },
                            onOpenInsights = { w -> navController.navigate("${Routes.INSIGHTS}/${w.period.name}/${w.start}") })
                    }
                    composable(Routes.RADIO) {
                        com.aurora.music.ui.screens.radio.RadioScreen(
                            contentPadding = inner,
                            onBack = { navController.popBackStack() },
                            onPlay = { playerVM.play(it) },
                        )
                    }
                    composable(Routes.EXPLORE) {
                        com.aurora.music.ui.screens.explore.ExploreScreen(container.explore, exploreHost, online = !offlineMode, contentPadding = inner,
                            onBack = { navController.popBackStack() })
                    }
                    composable(Routes.DIG) {
                        com.aurora.music.ui.screens.explore.DigScreen(container.dig, exploreHost, online = !offlineMode, contentPadding = inner, onBack = { navController.popBackStack() })
                    }
                    composable(
                        Routes.EXPLORE_CATEGORY,
                        arguments = listOf(
                            androidx.navigation.navArgument("params") { defaultValue = "" },
                            androidx.navigation.navArgument("title") { defaultValue = "" },
                        ),
                    ) { entry ->
                        com.aurora.music.ui.screens.explore.ExploreShelvesScreen(container.explore, exploreHost, name = entry.arguments?.getString("title").orEmpty(),
                            params = entry.arguments?.getString("params").orEmpty(), contentPadding = inner, onBack = { navController.popBackStack() })
                    }
                    composable(Routes.PODCASTS) {
                        val libraryVM: LibraryViewModel = viewModel(viewModelStoreOwner = activityOwner)
                        val libraryState by libraryVM.state.collectAsStateWithLifecycle()
                        com.aurora.music.ui.screens.podcasts.PodcastsScreen(
                            contentPadding = inner,
                            onBack = { navController.popBackStack() },
                            onOpenPodcast = { p ->
                                navController.navigate(Routes.podcastDetail(p.feedUrl, p.displayTitle, p.imageUrl.orEmpty(), p.author.orEmpty()))
                            },
                            serverShows = libraryState.spoken.shows,
                            onOpenShow = { openDetail("album", it.id) },
                        )
                    }
                    composable(Routes.AUDIOBOOKS) {
                        val libraryVM: LibraryViewModel = viewModel(viewModelStoreOwner = activityOwner)
                        val libraryState by libraryVM.state.collectAsStateWithLifecycle()
                        com.aurora.music.ui.screens.podcasts.AudiobooksScreen(
                            contentPadding = inner,
                            books = libraryState.spoken.audiobooks,
                            loading = libraryState.loading,
                            onBack = { navController.popBackStack() },
                            onOpenBook = { openDetail("album", it.id) },
                        )
                    }
                    composable(
                        Routes.PODCAST_DETAIL,
                        arguments = listOf(
                            androidx.navigation.navArgument("feed") { defaultValue = "" },
                            androidx.navigation.navArgument("title") { defaultValue = "" },
                            androidx.navigation.navArgument("image") { defaultValue = "" },
                            androidx.navigation.navArgument("author") { defaultValue = "" },
                        ),
                    ) { entry ->
                        com.aurora.music.ui.screens.podcasts.PodcastDetailScreen(
                            contentPadding = inner,
                            feedUrl = entry.arguments?.getString("feed").orEmpty(),
                            title = entry.arguments?.getString("title").orEmpty(),
                            imageUrl = entry.arguments?.getString("image").orEmpty(),
                            author = entry.arguments?.getString("author").orEmpty(),
                            onBack = { navController.popBackStack() },
                            onPlay = { playerVM.playAll(listOf(it), 0, it.playbackCollection) },
                        )
                    }
                }
                }
                if (rail) {
                    AnimatedVisibility(
                        visible = shell.sidePanel,
                        enter = expandHorizontally(Motion.enter()) + fadeIn(Motion.enter()),
                        exit = shrinkHorizontally(Motion.exit()) + fadeOut(Motion.exit()),
                    ) {
                        val pane = sidePane ?: PlayerPane.QUEUE
                        NowPlayingSidePanel(
                            pane = pane,
                            onSelect = { sidePaneName = it.name },
                            onClose = { sidePaneName = null },
                            content = { target, modifier -> nowPlayingPane(target, modifier) },
                            actions = { target -> nowPlayingPaneActions(target) },
                            modifier = Modifier.width(TabletMetrics.SidePanelWidth).fillMaxHeight()
                                .windowInsetsPadding(WindowInsets.statusBars)
                                .padding(top = panelSpacing, end = pageMargin.coerceAtLeast(12.dp),
                                    bottom = inner.calculateBottomPadding()),
                        )
                    }
                }
                }
            }
            if (dockVisible) com.aurora.music.ui.theme.PartLook(com.aurora.music.ui.theme.AppPart.BARS) {
                PlaybackDock(
                    state = playerState,
                    openPane = if (shell.sidePanel) sidePane else null,
                    onExpand = { if (!playerState.hasTrack) showOutput = true else if (playerState.current.id.startsWith("aurora-mix:")) showMix = true else playerVM.setExpanded(true) },
                    onTogglePlay = { playerVM.togglePlay() },
                    onPrevious = { playerVM.previous() },
                    onNext = { playerVM.next() },
                    onSeek = { playerVM.seekTo(it) },
                    onToggleLike = { playerVM.toggleLikeCurrent() },
                    onOpenOutput = { showOutput = true },
                    onPane = { showPane(it) },
                    modifier = Modifier.align(Alignment.BottomCenter).then(hiddenBehindPlayer)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                        .onSizeChanged { dockHeight = with(density) { it.height.toDp() } },
                )
            }

            MaterialTheme(colorScheme = playerColors) { com.aurora.music.ui.theme.PartLook(com.aurora.music.ui.theme.AppPart.PLAYER) {
            playerTransition.AnimatedVisibility(
                visible = { it },
                enter = slideInVertically(tween(MotionTokens.SLOW, easing = Motion.Emphasized)) { it } + fadeIn(Motion.enter()),
                exit = slideOutVertically(Motion.exit(MotionTokens.STANDARD)) { it } + fadeOut(Motion.exit(MotionTokens.STANDARD)),
            ) {
                // registered as the player opens: after the nav host so it wins, before the player's own overlays so they still do
                BackHandler(enabled = playerState.expanded && !showMix) { playerVM.setExpanded(false) }
                androidx.compose.runtime.CompositionLocalProvider(
                    com.aurora.music.ui.lights.LocalLightsShown provides lightsOnPlayer,
                    com.aurora.music.ui.screens.player.LocalRadioNowPlaying provides playerState.radioNowPlaying,
                    // the song a station announces opens in search, where it can be played or saved
                    com.aurora.music.ui.screens.player.LocalSearchFor provides { query: String ->
                        androidx.lifecycle.ViewModelProvider(activityOwner)[SearchViewModel::class.java].voiceSearch(query)
                        playerVM.setExpanded(false)
                        navigateTopLevel(Routes.SEARCH)
                    },
                ) {
                val remoteVolume by playerVM.remoteVolume.collectAsStateWithLifecycle()
                PlayerScreen(
                    state = playerState,
                    remoteVolume = remoteVolume,
                    onRemoteVolume = playerVM::setRemoteVolume,
                    surfaceOffset = playerSurfaceOffset,
                    videoPlayer = playerVM.videoPlayer,
                    onVideoQualityChange = playerVM::setVideoQuality,
                    onRequestVideo = { canvas -> playerVM.requestMusicVideo(canvas) { confirm(it) } },
                    onVideoVisibleChange = playerVM::setMusicVideoVisible,
                    onCollapse = { playerVM.setExpanded(false) },
                    onTogglePlay = { playerVM.togglePlay() },
                    onNext = { playerVM.next() },
                    onPrevious = { playerVM.previous() },
                    onSeek = { playerVM.seekTo(it) },
                    onSeekChapter = playerVM::seekChapter,
                    onToggleLike = { playerVM.toggleLikeCurrent() },
                    onToggleShuffle = { playerVM.toggleShuffle() },
                    onCycleRepeat = { playerVM.cycleRepeat() },
                    onOpenSpeedPitch = { showSpeedSheet = true },
                    onOpenQueue = { showQueue = true },
                    onGoToAlbum = {
                        val id = playerState.current.albumId
                        if (id.isNotBlank()) leavePlayer { openDetail("album", id) }
                    },
                    onGoToArtist = {
                        val id = playerState.current.artistId
                        if (id.isNotBlank()) leavePlayer { openDetail("artist", id) }
                    },
                    onOpenOutput = { showOutput = true },
                    onOpenSleep = { showSleep = true },
                    onOpenVisualizer = { showVisualizer = true },
                    onOpenSignalPath = {
                        showQueue = false
                        showSpeedSheet = false
                        showOutput = false
                        showSleep = false
                        leavePlayer { navController.navigate(Routes.SIGNAL_PATH) { launchSingleTop = true } }
                    },
                    onSonicRadio = { playerVM.startSonicRadio(onResult = { confirm(it) }) },
                    onAutoDj = { playerVM.startAutoDj(onResult = { confirm(it) }) },
                    djControl = aiDjControl,
                    djStage = aiDjStage,
                    onOpenMix = { playerVM.setExpanded(false); mixQueue = playerState.queue.filterNot { it.id.startsWith("aurora-mix:") }; showMix = true },
                    commentWriter = playerVM.commentWriter,
                    onPostComment = playerVM::postComment,
                    onLikeComment = playerVM::likeComment,
                    onToggleComments = playerVM::setCommentsEnabled,
                    onLoadComments = playerVM::loadMoreComments,
                    onPickCommentSource = playerVM::pickCommentSource,
                    onOpenRelated = if (PlayerPane.RELATED in playerPanes && !windowLayout.useNavigationRail && com.aurora.music.explore.ExploreEngine.isSong(playerState.current)) ({ relatedSong = playerState.current }) else null,
                    gestures = gesturePrefs,
                    requestedPane = playerPaneRequest,
                    onPaneRequestHandled = { playerPaneRequest = null },
                    paneContent = nowPlayingPane,
                    paneActions = nowPlayingPaneActions,
                    onSplitChange = { split ->
                        scope.launch { container.settingsStore.setTabletSetting(com.aurora.music.data.TabletSetting.PLAYER_SPLIT, split) }
                    },
                )
                }
            }

            AnimatedVisibility(
                visible = showQueue,
                enter = slideInVertically(tween(MotionTokens.SLOW, easing = Motion.Emphasized)) { it } + fadeIn(Motion.enter()),
                exit = slideOutVertically(Motion.exit(MotionTokens.STANDARD)) { it } + fadeOut(Motion.exit(MotionTokens.STANDARD)),
            ) {
                RestLightsBelow(pagesOver, settled())
                com.aurora.music.ui.theme.PartLook(com.aurora.music.ui.theme.AppPart.PLAYER, retype = true) { com.aurora.music.ui.screens.player.QueueScreen(
                    onUndo = undoReplacement,
                    queue = playerState.queue,
                    currentIndex = playerState.currentIndex,
                    editable = !playerState.isMix,
                    isPlaying = playerState.isPlaying,
                    onJump = { playerVM.jumpTo(it) },
                    onRemove = { playerVM.removeFromQueue(it) },
                    onMove = { from, to -> playerVM.moveQueueItem(from, to) },
                    onClear = { playerVM.clearQueue() },
                    onSaveAsPlaylist = { name -> playerVM.saveQueueAsPlaylist(name) { confirm(it) } },
                    onClose = { showQueue = false },
                    onOpenMix = { playerVM.setExpanded(false); mixQueue = playerState.queue.filterNot { it.id.startsWith("aurora-mix:") }; showQueue = false; showMix = true },
                    shown = showQueue,
                    autoplayFrom = playerState.autoplayFrom,
                    smartPicks = playerState.smartPicks,
                    heard = playerState.shown,
                ) }
            }
            } }
            // the scaffold's snackbar sits under the expanded player, so player messages need their own host above it
            if (playerState.expanded || showQueue) SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp))

            AnimatedVisibility(
                visible = showVisualizer,
                enter = fadeIn(Motion.enter()),
                exit = fadeOut(Motion.exit()),
            ) {
                BackHandler(enabled = showVisualizer && !showMix) { showVisualizer = false }
                RestLightsBelow(pagesOver, settled())
                com.aurora.music.ui.screens.visualizer.VisualizerScreen(
                    state = playerState,
                    onClose = { showVisualizer = false },
                )
            }
            if (onboarding.phase == SetupPhase.AUTH || onboarding.phase == SetupPhase.TASK) setupUi()
        }
    }
    }

    if (showNavMore) {
        val inBar = navLayout.bar.map { it.id }.toSet()
        NavMoreSheet(
            items = (navLayout.main + navLayout.more).filter { it.id !in inBar }.distinctBy { it.id },
            currentRoute = navRoute,
            onOpen = { item -> showNavMore = false; openNavItem(item) },
            onSettings = { showNavMore = false; navController.navigate(Routes.SETTINGS) { launchSingleTop = true } },
            onDismiss = { showNavMore = false },
        )
    }

    MaterialTheme(colorScheme = playerColors) {
    if (showSpeedSheet) {
        SpeedPitchSheet(
            speed = playerState.speed,
            pitch = playerState.pitch,
            matchPitch = playerState.matchPitch,
            onSpeed = { playerVM.setSpeed(it) },
            onPitch = { playerVM.setPitch(it) },
            onMatchPitch = { playerVM.setMatchPitch(it) },
            onReset = { playerVM.resetSpeedPitch() },
            onOpenReverbSettings = {
                showSpeedSheet = false
                leavePlayer { navController.navigate(Routes.SETTINGS_REVERB) { launchSingleTop = true } }
            },
            onDismiss = { showSpeedSheet = false },
        )
    }

    if (showOutput) {
        com.aurora.music.ui.screens.player.OutputDeviceSheet(
            currentId = playerVM.preferredDeviceId(),
            onSelect = { playerVM.setPreferredDevice(it) },
            onDismiss = { showOutput = false },
        )
    }
    if (showSleep) {
        com.aurora.music.ui.screens.player.SleepTimerSheet(
            currentMinutes = playerState.sleepTimerMinutes,
            endOfTrack = playerState.sleepEndOfTrack,
            onSelect = { playerVM.setSleepTimer(it) },
            onEndOfTrack = { playerVM.setSleepEndOfTrack() },
            onDismiss = { showSleep = false },
        )
    }
    }
    relatedSong?.let { song ->
        // from the player it keeps to the colours of the cover
        MaterialTheme(colorScheme = if (playerState.expanded) playerColors else MaterialTheme.colorScheme) {
            com.aurora.music.ui.explore.RelatedSheet(container.related, relatedHost, song, RelatedGutter) { relatedSong = null }
        }
    }
    relatedList?.let { list -> com.aurora.music.ui.explore.RelatedSheet(container.related, relatedHost, list, RelatedGutter) { relatedList = null } }

    // the queue sheet stays composed, so its handler re-registers on open to beat the nav host's
    androidx.compose.runtime.key(showQueue) { BackHandler(enabled = showQueue) { showQueue = false } }
    BackHandler(enabled = onboarding.phase != SetupPhase.HIDDEN) {
        when (onboarding.phase) {
            SetupPhase.QUESTIONS -> if (onboarding.page > 0) onboarding.page-- else finishOnboarding()
            SetupPhase.SOURCES -> { onboarding.phase = SetupPhase.QUESTIONS; onboarding.page = 2 }
            SetupPhase.TASKS -> onboarding.phase = SetupPhase.SOURCES
            SetupPhase.AUTH -> leaveOnboardingAuth(false)
            SetupPhase.TASK -> leaveOnboardingTask(null)
            else -> Unit
        }
    }
    if (showMix) {
        RestLightsBelow(pagesOver)
        com.aurora.music.ui.screens.player.MixScreen(mixVM, mixQueue, onClose = { showMix = false })
    }
    // composed as a selection starts, after the nav host, so back ends the selection before it leaves the page
    if (selection.selecting.active && !playerState.expanded && !showQueue) BackHandler { selection.selecting.clear() }
    com.aurora.music.ui.playlist.SelectionDialogs(selection)
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { playerVM.previews.stop() }
    matchSong?.let { song -> com.aurora.music.ui.components.MatchPickerSheet(song, onSwap = { playerVM.swapCurrent(it, replacing = song.id) }) { matchSong = null } }
    com.aurora.music.ui.components.GuestLikesPrompt(savedSessions, container.guestLikes, container::moveGuestLikes, container::guestLikesHeld,
        onMoved = { playerVM.refreshLikes() }, notify = ::confirm, canTake = container::acceptsGuestLikes)
    com.aurora.music.ui.components.TagRepairPrompt(container.tagEditor, container::finishTagEdits, notify = ::confirm)
    com.aurora.music.ui.components.FollowsPrompt(savedSessions, container.settingsStore.followedArtists.collectAsStateWithLifecycle(emptyList()).value,
        container::keepsFollows, container::moveFollows, onMoved = { playerVM.follows.refresh() }, notify = ::confirm)

    com.aurora.music.ui.copying.CopyAskDialog(container.deviceCopies.desk)
    com.aurora.music.ui.copying.TrustAskDialog(container.deviceCopies.trust)
    com.aurora.music.ui.copying.CopyNews(container.deviceCopies.desk, ::confirm)
    com.aurora.music.ui.copying.PlaylistSyncHost(playlistSync, { com.aurora.music.ui.screens.settings.copyPeers(container.networkOutput) }, ::confirm) { icon, label, detail, selected, onClick ->
        com.aurora.music.ui.screens.player.ConnectRow(icon, label, detail, selected, onClick)
    }
    val turn = launchTurn(notice, tour = whatsNew != null,
        star = starPrompt && onboarding.phase == SetupPhase.HIDDEN && sessionReady == true && currentRoute != Routes.SIGN_IN)
    val tour = whatsNew?.takeIf { turn == LaunchTurn.TOUR }?.let { versions -> WhatsNewCatalog.releases.filter { it.version in versions }.reversed() }
    if (tour != null) {
        val whatsNewEnabled by container.settingsStore.whatsNewEnabled.collectAsStateWithLifecycle(initialValue = true)
        fun closeWhatsNew() {
            whatsNew = null
            whatsNewTrying = false
            scope.launch { container.settingsStore.setWhatsNewSeen(com.aurora.music.BuildConfig.VERSION_NAME) }
        }
        when {
            tour.isEmpty() -> androidx.compose.runtime.LaunchedEffect(Unit) { closeWhatsNew() }
            whatsNewTrying -> WhatsNewReturnPill(onResume = { whatsNewPage++; whatsNewTrying = false }, onClose = ::closeWhatsNew)
            else -> AnimatedVisibility(
                visibleState = remember { androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true } },
                enter = fadeIn(tween(260)),
            ) {
                RestLightsBelow(pagesOver, settled())
                androidx.compose.runtime.CompositionLocalProvider(com.aurora.music.ui.lights.LocalLightsShown provides { true }) { WhatsNewTour(
                    releases = tour,
                    page = whatsNewPage,
                    onPageChange = { whatsNewPage = it },
                    enabled = whatsNewEnabled,
                    onEnabledChange = { enabled -> scope.launch { container.settingsStore.setWhatsNewEnabled(enabled) } },
                    onTry = { route ->
                        whatsNewTrying = true
                        playerVM.setExpanded(false)
                        navController.navigate(route) { launchSingleTop = true }
                    },
                    onClose = ::closeWhatsNew,
                ) }
            }
        }
    }
    if (turn == LaunchTurn.NOTICE) com.aurora.music.ui.components.FdroidNotice(onSeen = {
        answers.edit().putBoolean("notice_seen", true).apply()
        notice = false
    })
    if (turn == LaunchTurn.STAR) {
        androidx.compose.runtime.LaunchedEffect(Unit) { container.settingsStore.setStarPromptSeen() }
        com.aurora.music.ui.components.StarPrompt(onClose = { starPrompt = false })
    }
    }
}

@Composable
private fun DownloadProgressBanner(count: Int) {
    val container = (LocalContext.current.applicationContext as AuroraApplication).container
    val states by container.downloadManager.states.collectAsStateWithLifecycle()
    // active means still queued or in flight
    val progress = states.values.mapNotNull { (it as? com.aurora.music.data.DownloadState.Downloading)?.progress }
        .let { if (it.isEmpty()) 0f else it.sum() / count.coerceAtLeast(1) }
    val classic = com.aurora.music.ui.theme.LocalUiPrefs.current.themeStyle == com.aurora.music.data.ThemeStyle.AURORA
    val animated by androidx.compose.animation.core.animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(300),
        label = "dlProgress",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (classic) Modifier.paperClip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f))
                .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f), com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(18.dp)))
                else if (com.aurora.music.ui.theme.isGlassTheme()) Modifier.liquidGlass(com.aurora.music.ui.theme.LocalGlassBackdrop.current, com.kyant.shapes.RoundedRectangle(24.dp), refraction = 16.dp)
                else Modifier.auroraPanel(MaterialTheme.shapes.large))
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Downloading, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (count == 1) appString(R.string.text_downloading_1_song_75e402) else appString(R.string.text_downloading_songs_f16c02, (count)),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { animated },
                modifier = Modifier.fillMaxWidth().paperClip(RoundedCornerShape(50)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            "${(animated * 100).toInt()}%",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

private const val SUGGESTIONS = 5

private suspend fun playlistMutation(block: suspend () -> Boolean): Boolean = try {
    block()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (_: Exception) {
    false
}

@Composable
private fun FloatingNav(
    currentRoute: String?,
    tabs: List<com.aurora.music.navigation.NavMenuItem>,
    moreTab: Boolean,
    onNavigate: (String) -> Unit,
    onMore: () -> Unit,
    onLongPress: (String) -> Unit = {},
) {
    if (com.aurora.music.ui.theme.isGlassTheme()) {
        GlassFloatingNav(currentRoute, tabs, moreTab, onNavigate, onMore, onLongPress)
        return
    }
    val classic = com.aurora.music.ui.theme.LocalUiPrefs.current.themeStyle == com.aurora.music.data.ThemeStyle.AURORA
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (classic) Modifier.paperClip(RoundedCornerShape(26.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f))
                .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f), com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(26.dp)))
                else Modifier.auroraPanel(MaterialTheme.shapes.extraLarge, emphasized = true))
            .padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { tab ->
            val selected = currentRoute == tab.route
            NavTab(tab.shortLabel, if (selected) tab.selectedIcon else tab.icon, selected, classic,
                Modifier.weight(if (selected) 1.4f else 1f).longPressFirst(tab.route) { _, _ -> onLongPress(tab.route) }) {
                onNavigate(tab.route)
            }
        }
        if (moreTab) NavTab(appString(R.string.text_more_4bab2d), Icons.Filled.MoreHoriz, false, classic, Modifier.weight(1f), onMore)
    }
}

@Composable
private fun NavTab(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, selected: Boolean, classic: Boolean,
    modifier: Modifier, onClick: () -> Unit) {
    val bg by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, label = "navBg")
    val content = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .clip(if (classic) RoundedCornerShape(50) else MaterialTheme.shapes.small)
            .background(bg)
            .clickable(onClickLabel = label, onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, label, tint = content, modifier = Modifier.size(22.dp))
        AnimatedVisibility(visible = selected) {
            Row {
                Spacer(Modifier.width(8.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = content,
                    maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}

// ios 26 layout: tabs in one glass capsule, search as its own glass circle
@Composable
private fun GlassFloatingNav(
    currentRoute: String?,
    tabs: List<com.aurora.music.navigation.NavMenuItem>,
    moreTab: Boolean,
    onNavigate: (String) -> Unit,
    onMore: () -> Unit,
    onLongPress: (String) -> Unit,
) {
    val backdrop = com.aurora.music.ui.theme.LocalGlassBackdrop.current
    val search = tabs.firstOrNull { it.route == Routes.SEARCH }
    val capsule = tabs.filter { it != search }
    val moreLabel = appString(R.string.text_more_4bab2d)
    val glassTabs = capsule.map { com.aurora.music.ui.components.glass.GlassTab(it.shortLabel, it.selectedIcon) } +
        if (moreTab) listOf(com.aurora.music.ui.components.glass.GlassTab(moreLabel, Icons.Filled.MoreHoriz)) else emptyList()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        com.aurora.music.ui.components.glass.GlassTabBar(
            tabs = glassTabs,
            selectedIndex = capsule.indexOfFirst { it.route == currentRoute },
            onSelect = { index -> capsule.getOrNull(index)?.let { onNavigate(it.route) } ?: onMore() },
            backdrop = backdrop,
            modifier = Modifier.weight(1f),
            onLongPress = { index -> capsule.getOrNull(index)?.let { onLongPress(it.route) } },
        )
        if (search != null) {
            val selected = currentRoute == search.route
            Spacer(Modifier.width(12.dp))
            com.aurora.music.ui.components.glass.GlassButton(
                onClick = { onNavigate(search.route) },
                backdrop = backdrop,
                modifier = Modifier.size(64.dp),
                selected = selected,
                contentDescription = search.shortLabel,
                onLongClick = { onLongPress(search.route) },
            ) {
                Icon(search.selectedIcon, null, Modifier.size(28.dp),
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

// everything the tab bar leaves out so a phone never depends on finding the side menu
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun NavMoreSheet(
    items: List<com.aurora.music.navigation.NavMenuItem>,
    currentRoute: String?,
    onOpen: (com.aurora.music.navigation.NavMenuItem) -> Unit,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text(appString(R.string.text_more_4bab2d), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp))
            items.forEach { item -> NavSheetRow(item.icon, item.label, currentRoute == item.route) { onOpen(item) } }
            NavSheetRow(Icons.Filled.Settings, appString(R.string.text_settings_c7f73b), currentRoute == Routes.SETTINGS, onSettings)
        }
    }
}

@Composable
private fun NavSheetRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val content = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = content, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, color = content)
    }
}
