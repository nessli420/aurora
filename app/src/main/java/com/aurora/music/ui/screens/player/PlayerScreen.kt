package com.aurora.music.ui.screens.player

import com.aurora.music.data.softTheme
import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.ui.theme.cornerDp
import com.aurora.music.ui.lights.LightsRoom
import com.aurora.music.ui.lights.LightsSeek
import com.aurora.music.ui.lights.LocalLightsShown
import com.aurora.music.ui.components.LightsPlace
import com.aurora.music.ui.components.curtainPlace
import com.aurora.music.ui.components.bleed
import com.aurora.music.ui.components.skyAccent
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.zIndex
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import com.aurora.music.ui.explore.ExploreButton
import com.aurora.music.ui.playing.ChapterDialog
import com.aurora.music.ui.playing.CommentField
import com.aurora.music.ui.playing.CommentWriter
import com.aurora.music.ui.playing.SeekSlider
import com.aurora.music.ui.playing.cover
import com.aurora.music.data.SpokenPlayback
import com.aurora.music.data.SpokenSeek
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.ui.theme.paperClip
import kotlinx.coroutines.flow.map
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Replay10
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.ui.playing.icon
import com.aurora.music.ui.playing.labelRes
import com.aurora.music.ui.playing.overPicture
import com.aurora.music.ui.playing.rememberSeekThumb
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.SpeakerNotes
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.SpeakerNotesOff
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.imePadding
import com.aurora.music.ui.theme.FilledTonalButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.aurora.music.data.CommentFeed
import com.aurora.music.data.CommentTarget
import com.aurora.music.data.MockData
import com.aurora.music.data.PlayerStyle
import com.aurora.music.data.ServerType
import com.aurora.music.data.commentSourceName
import com.aurora.music.data.compactCount
import com.aurora.music.data.offeredCommentSources
import com.aurora.music.data.shownCommentSource
import com.aurora.music.data.isPodcast
import com.aurora.music.ai.isDjSpeech
import com.aurora.music.data.isRadio
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import com.aurora.music.data.SeekStyle
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.isLossless
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.PlayPauseIcon
import com.aurora.music.ui.components.MarqueeText
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.Space
import com.aurora.music.ui.theme.likePop
import com.aurora.music.ui.theme.pressClickable
import com.aurora.music.ui.components.CoverKey
import com.aurora.music.ui.components.Waveform
import com.aurora.music.ui.components.formatTime
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.auroraBackdrop
import com.aurora.music.ui.theme.auroraPanel
import com.aurora.music.ui.theme.liquidGlass
import com.aurora.music.ui.theme.glassChip
import com.aurora.music.util.speedText
import com.kyant.backdrop.backdrops.layerBackdrop
import com.aurora.music.viewmodel.PlayerUiState
import com.aurora.music.viewmodel.RepeatMode
import kotlinx.coroutines.delay
import com.aurora.music.model.accent
import com.aurora.music.ui.layout.cardHeight

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(
    state: PlayerUiState,
    surfaceOffset: androidx.compose.runtime.MutableFloatState? = null,
    onCollapse: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Float) -> Unit,
    onSeekChapter: (SpokenSeek) -> Unit = {},
    onToggleLike: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onOpenSpeedPitch: () -> Unit,
    onOpenQueue: () -> Unit,
    onGoToAlbum: () -> Unit,
    onGoToArtist: () -> Unit,
    onOpenOutput: () -> Unit,
    onOpenSleep: () -> Unit,
    onOpenVisualizer: () -> Unit,
    onOpenSignalPath: () -> Unit,
    onSonicRadio: () -> Unit,
    onAutoDj: () -> Unit,
    djControl: (@Composable () -> Unit)? = null,
    djStage: (@Composable (Modifier) -> Unit)? = null,
    remoteVolume: com.aurora.music.viewmodel.RemoteVolume? = null,
    onRemoteVolume: (Float) -> Unit = {},
    onOpenMix: () -> Unit = {},
    commentWriter: CommentWriter,
    onPostComment: () -> Unit = {},
    onLikeComment: (ServerType, String, Boolean) -> Unit = { _, _, _ -> },
    onToggleComments: (Boolean) -> Unit = {},
    onLoadComments: (ServerType) -> Unit = {},
    onPickCommentSource: (ServerType) -> Unit = {},
    onOpenRelated: (() -> Unit)? = null,
    videoPlayer: androidx.media3.common.Player? = null,
    onVideoQualityChange: (Int?) -> Unit = {},
    onRequestVideo: (canvas: Boolean) -> Unit = {},
    onVideoVisibleChange: (Boolean) -> Unit = {},
    gestures: com.aurora.music.data.GesturePrefs = com.aurora.music.data.GesturePrefs(),
    requestedPane: PlayerPane? = null,
    onPaneRequestHandled: () -> Unit = {},
    paneContent: (@Composable (PlayerPane, Modifier) -> Unit)? = null,
    paneActions: (@Composable (PlayerPane) -> Unit)? = null,
    onSplitChange: (Float) -> Unit = {},
) {
    val song = state.current
    val chapters = remember(state.queue, song.spokenPart?.itemId) {
        SpokenPlayback.chapters(state.queue, song)
    }
    var showChapters by remember(song.spokenPart?.itemId) { mutableStateOf(false) }
    if (showChapters && chapters.isNotEmpty()) {
        ChapterDialog(chapters, onSeekChapter) { showChapters = false }
    }
    val openAlbum = onGoToAlbum.takeIf { song.albumId.isNotBlank() }
    val openArtist = onGoToArtist.takeIf { song.artistId.isNotBlank() }
    val ui = LocalUiPrefs.current
    val classic = ui.themeStyle == ThemeStyle.AURORA
    val glassStyle = ui.themeStyle == ThemeStyle.GLASS
    val lights = isLightsTheme()
    // plain rows and round buttons instead of panels
    val soft = softTheme(ui.themeStyle)
    val playerBackdrop = com.kyant.backdrop.backdrops.rememberLayerBackdrop()
    val windowLayout = com.aurora.music.ui.layout.LocalWindowLayout.current
    val tablet = windowLayout.useNavigationRail && paneContent != null
    // tablets keep the classic player under every layout
    val style = if (tablet) PlayerStyle.CLASSIC else ui.playerStyle
    val styled = style != PlayerStyle.CLASSIC
    val drift = style == PlayerStyle.DRIFT
    // this layout lies on the cover, so it is dark in every theme and has no header
    val onCover = style == PlayerStyle.COVER
    val glassBackdrop = playerBackdrop.takeIf { glassStyle && !onCover && com.aurora.music.ui.theme.liveGlassSupported }
    val artScale = if (style == PlayerStyle.CLASSIC || style == PlayerStyle.SPOTLIGHT) ui.playerArtSize.coerceIn(0.5f, 1f) else 1f
    val artCorner = if (drift) 1000.dp else null
    var styledView by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(StyledView.NOW) }
    var showLyrics by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var showCover by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var showVideo by androidx.compose.runtime.saveable.rememberSaveable(song.id) { mutableStateOf(false) }
    var sidePaneName by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(PlayerPane.LYRICS.name) }
    var portraitTabName by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var showComments by remember { mutableStateOf(false) }
    var focusComment by remember { mutableStateOf<String?>(null) }
    val closeComments = { showComments = false; focusComment = null }
    if (showComments) {
        // a comment being written stays open over a song without any
        if (state.commentSources.isNotEmpty() || commentWriter.draft.target != null) CommentsSheet(state, commentWriter, focusComment,
            onDismiss = { closeComments(); commentWriter.closed() }, onSeek = onSeek, onPost = onPostComment, onLoadMore = onLoadComments,
            onPick = { focusComment = null; onPickCommentSource(it) }, onLike = onLikeComment)
        else LaunchedEffect(Unit) { closeComments() }
    }
    val panes = LocalPlayerPanes.current
    val playbackPosition = com.aurora.music.ui.components.LocalPlaybackPosition.current
    val skipBy = { seconds: Int ->
        if (state.durationSec > 0) onSeek(((playbackPosition.value + seconds) / state.durationSec).coerceIn(0f, 1f))
    }
    val sidePane = PlayerPane.valueOf(sidePaneName).takeIf { it in panes } ?: PlayerPane.LYRICS
    val portraitTab = portraitTabName?.let { PlayerPane.valueOf(it) }?.takeIf { it in panes }
    val openLyrics: () -> Unit = { if (styled) styledView = StyledView.LYRICS else showLyrics = true }
    val openQueue: () -> Unit = if (styled) ({ styledView = StyledView.QUEUE }) else onOpenQueue
    LaunchedEffect(requestedPane) {
        when {
            requestedPane == null -> return@LaunchedEffect
            tablet -> { sidePaneName = requestedPane.name; portraitTabName = requestedPane.name }
            requestedPane == PlayerPane.LYRICS -> { showVideo = false; openLyrics() }
            else -> openQueue()
        }
        onPaneRequestHandled()
    }
    var requestedVideo by remember(song.id) { mutableStateOf(false) }
    var fullscreenVideo by androidx.compose.runtime.saveable.rememberSaveable(song.id) { mutableStateOf(false) }
    var inlineVideoControlsVisible by remember(song.id) { mutableStateOf(false) }
    var inlineVideoChoosing by remember(song.id) { mutableStateOf(false) }
    var inlineVideoInteraction by remember(song.id) { mutableStateOf(0) }
    val view = LocalView.current
    val activity = remember(view) { view.context.findActivity() }
    val fullscreenActive = fullscreenVideo && showVideo && state.hasVideo && videoPlayer != null && !state.videoIsCanvas
    val canvasShown = showVideo && state.hasVideo && state.videoIsCanvas && videoPlayer != null && !styled
    val coverColor = MaterialTheme.colorScheme.cover
    val playerColors = MaterialTheme.colorScheme.let { if (canvasShown || fullscreenActive) it.overPicture() else it }
    val playerAccent = playerColors.primary
    val onPlayerAccent = playerColors.onPrimary
    LaunchedEffect(state.hasVideo, requestedVideo) {
        if (requestedVideo && state.hasVideo) {
            showLyrics = false
            showVideo = true
            requestedVideo = false
        }
    }
    DisposableEffect(showVideo) {
        onVideoVisibleChange(showVideo)
        onDispose { if (showVideo) onVideoVisibleChange(false) }
    }
    LaunchedEffect(showVideo, inlineVideoControlsVisible, inlineVideoInteraction, inlineVideoChoosing) {
        if (!showVideo || !inlineVideoControlsVisible || inlineVideoChoosing) return@LaunchedEffect
        delay(3_000)
        inlineVideoControlsVisible = false
    }
    androidx.compose.runtime.DisposableEffect(activity, fullscreenActive) {
        val window = activity?.window
        val previousOrientation = activity?.requestedOrientation
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (fullscreenActive) {
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (fullscreenActive) {
                activity?.window?.let {
                    WindowCompat.getInsetsController(it, it.decorView).show(WindowInsetsCompat.Type.systemBars())
                }
                if (previousOrientation != null) activity.requestedOrientation = previousOrientation
            }
        }
    }
    // where the ground of the lights' room begins: at the transport, wherever the layout puts it
    var horizon by remember { mutableFloatStateOf(.822f) }
    val room = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val onHorizon = if (!lights || onCover || windowLayout.useLandscapePlayer) Modifier else Modifier.onGloballyPositioned { row ->
        val page = room[0]?.takeIf { it.isAttached && it.size.height > 0 } ?: return@onGloballyPositioned
        val at = (page.localPositionOf(row, Offset.Zero).y / page.size.height).coerceIn(.4f, .95f)
        if (kotlin.math.abs(at - horizon) > .004f) horizon = at
    }
    val g = ui.playerGradient
    val playerBg = MaterialTheme.colorScheme.background
    // the scheme snaps per track; only this wash fades, read in draw so the player doesn't recompose per frame
    val fade by animateColorAsState(coverColor, tween(450), label = "playerWash")
    // 1 lyrics, 2 cover: once an opaque overlay settles the base stops drawing under it
    val overlay = androidx.compose.animation.core.updateTransition(
        when { fullscreenActive -> 0; showLyrics -> 1; showCover -> 2; else -> 0 }, label = "overlay")
    val lyricsOffset = remember { mutableFloatStateOf(0f) }
    val coverOffset = remember { mutableFloatStateOf(0f) }
    val covered = remember {
        androidx.compose.runtime.derivedStateOf {
            overlay.currentState != 0 && overlay.currentState == overlay.targetState && !overlay.isRunning &&
                lyricsOffset.floatValue == 0f && coverOffset.floatValue == 0f
        }
    }
    val underOverlay = remember { Modifier.graphicsLayer { alpha = if (covered.value) 0f else 1f } }
    val playerShown = LocalLightsShown.current
    val lightsShown: () -> Boolean = remember(playerShown) { { playerShown() && !covered.value } }

    // player is outside the scaffold so LocalContentColor defaults to black provide it explicitly
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface,
        com.aurora.music.ui.theme.LocalGlassAmbient provides glassBackdrop, LocalLightsShown provides lightsShown) {
    DragToDismiss(onDismiss = onCollapse, enabled = gestures.swipeDownDismiss && !showLyrics && !showCover, shown = state.expanded, offsetState = surfaceOffset) {
    Box(
        Modifier
            .fillMaxSize()
            .then(
                if (onCover) Modifier.background(Color.Black)
                else if (classic) Modifier.background(playerBg).drawWithCache {
                    val wash = Brush.verticalGradient(listOf(fade.copy(alpha = (0.65f * g).coerceIn(0f, 1f)),
                        fade.copy(alpha = (0.22f * g).coerceIn(0f, 1f)), playerBg, playerBg))
                    onDrawBehind { drawRect(wash) }
                }
                else if (glassBackdrop != null) Modifier.background(MaterialTheme.colorScheme.background)
                else if (lights) Modifier.background(playerBg).onPlaced { room[0] = it }
                else Modifier.auroraBackdrop()
            )
            // consume taps so nothing leaks through to the app behind
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
            ) {},
    ) {
        if (lights && !onCover) LightsRoom(Modifier.matchParentSize(), horizon)
        if (glassBackdrop != null) GlassArtBackdrop(song, Modifier.matchParentSize().layerBackdrop(playerBackdrop))
        androidx.compose.animation.AnimatedVisibility(canvasShown, Modifier.matchParentSize(), fadeIn(tween(400)), fadeOut(tween(250))) {
            videoPlayer?.let { canvasPlayer ->
                Box(Modifier.fillMaxSize()) {
                    PlaybackVideo(canvasPlayer, song.artworkUrl, coverColor, Modifier.fillMaxSize(), cornerRadius = 0.dp, fill = true)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = .45f), .3f to Color.Transparent,
                        .55f to Color.Black.copy(alpha = .3f), 1f to Color.Black.copy(alpha = .88f))))
                }
            }
        }
        CanvasTint(canvasShown || onCover, if (onCover) com.aurora.music.ui.theme.rememberCoverColorScheme() else null) {
        val showVideoModeControl = (state.hasTrack && !state.isMix && !song.isRadio() && !song.isPodcast() &&
            (state.supportsMusicVideo || state.supportsCanvas)) || state.hasVideo
        val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
        val openCanvas: () -> Unit = {
            fullscreenVideo = false
            showVideo = false
            showLyrics = false
            requestedVideo = true
            onRequestVideo(true)
        }
        val toggleVideo: () -> Unit = {
            if (showVideo) {
                fullscreenVideo = false
                showVideo = false
            } else if (state.hasVideo && videoPlayer != null && !state.videoIsCanvas && state.supportsMusicVideo) {
                showLyrics = false
                showVideo = true
                inlineVideoControlsVisible = false
            } else if (!state.videoLoading && (state.supportsMusicVideo || state.supportsCanvas)) {
                // with music videos switched off the tap brings the canvas instead
                requestedVideo = true
                onRequestVideo(!state.supportsMusicVideo)
            }
        }
        val moreMenu: @Composable () -> Unit = {
            // closes with its song, so nothing picked in it goes to the next one
            var showMenu by remember(song.id) { mutableStateOf(false) }
            var page by remember(song.id) { mutableStateOf<SongMenuPage?>(null) }
            Box {
                Icon(
                    if (onCover) Icons.Filled.MoreHoriz else Icons.Filled.MoreVert, appString(R.string.text_more_4bab2d),
                    modifier = Modifier.size(if (onCover) 48.dp else 40.dp).paperClip(CircleShape).clickable { showMenu = true }.padding(if (onCover) 11.dp else 8.dp),
                )
                if (showMenu) page?.let { SongPageMenu(song, it) { page = null; showMenu = false } }
                com.aurora.music.ui.components.SongMenu(expanded = showMenu && page == null, onDismissRequest = { showMenu = false }) {
                    com.aurora.music.ui.components.SongMenuSection(0) {
                        if (onCover) {
                            // this layout keeps its face clean, so these have no buttons of their own
                            DropdownMenuItem(
                                text = { Text(appString(R.string.text_speed_x_72da98, speedText(state.speed))) },
                                onClick = { showMenu = false; onOpenSpeedPitch() },
                                leadingIcon = { Icon(Icons.Filled.Speed, null) },
                            )
                            if (showVideoModeControl) DropdownMenuItem(
                                text = { Text(appString(if (showVideo) R.string.text_audio_acdac2 else R.string.text_video_bc17c1)) },
                                onClick = { showMenu = false; toggleVideo() },
                                leadingIcon = { Icon(if (showVideo) Icons.Filled.MusicNote else Icons.Filled.VideoLibrary, null) },
                            )
                            if (state.supportsCanvas && state.supportsMusicVideo) DropdownMenuItem(
                                text = { Text(appString(R.string.canvas_open)) },
                                enabled = !state.videoLoading,
                                onClick = { showMenu = false; openCanvas() },
                                leadingIcon = { Icon(Icons.Filled.Animation, null) },
                            )
                            if (!ui.playerShowUtilities) DropdownMenuItem(
                                text = { Text(appString(R.string.text_output_device_709178)) },
                                onClick = { showMenu = false; onOpenOutput() },
                                leadingIcon = { Icon(Icons.Filled.Speaker, null) },
                            )
                        }
                        if (state.origin != null || PlayerPane.QUEUE !in panes) {
                            com.aurora.music.ui.playing.FindPlayingSongMenuItem { showMenu = false }
                        }
                        if (state.hasTrack && !state.isMix && !state.isLive && state.durationSec > 0) {
                            com.aurora.music.ui.playing.TrackSeekMenuItems(skipBy) { showMenu = false }
                        }
                        if (chapters.isNotEmpty() && !state.remote) DropdownMenuItem(
                            text = { Text(appString(R.string.spoken_chapters)) },
                            onClick = { showMenu = false; showChapters = true },
                        )
                        if (state.hasTrack && !state.isLive) com.aurora.music.ui.rating.SongRateItem(song) { showMenu = false }
                        DropdownMenuItem(text = { Text(appString(R.string.text_mix_studio_668363)) }, onClick = { showMenu = false; onOpenMix() }, leadingIcon = { Icon(Icons.Filled.GraphicEq, null) })
                        DropdownMenuItem(
                            text = { Text(appString(R.string.text_visualizer_7177c7)) },
                            onClick = { showMenu = false; onOpenVisualizer() },
                            leadingIcon = { Icon(Icons.Filled.GraphicEq, null) },
                        )
                        MusicHapticsMenuItem()
                        DropdownMenuItem(
                            text = { Text(appString(R.string.text_sleep_timer_e90613)) },
                            onClick = { showMenu = false; onOpenSleep() },
                            leadingIcon = { Icon(Icons.Filled.Bedtime, null) },
                        )
                        if (state.hasTrack) PlaybackSourceMenuItems(song, pick = { page = SongMenuPage.SOURCE }) { showMenu = false }
                    }
                    com.aurora.music.ui.components.SongMenuSection(1) {
                        if (PlayerPane.QUEUE in panes) DropdownMenuItem(
                            text = { Text(appString(R.string.text_view_queue_827a90)) },
                            onClick = {
                                showMenu = false
                                if (tablet) { sidePaneName = PlayerPane.QUEUE.name; portraitTabName = PlayerPane.QUEUE.name } else openQueue()
                            },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null) },
                        )
                        DropdownMenuItem(
                            text = { Text(appString(R.string.text_sonic_radio_9b7bff)) },
                            onClick = { showMenu = false; onSonicRadio() },
                            leadingIcon = { Icon(Icons.Filled.Radio, null) },
                        )
                        DropdownMenuItem(
                            text = { Text(appString(R.string.text_auto_dj_774a78)) },
                            onClick = { showMenu = false; onAutoDj() },
                            leadingIcon = { Icon(Icons.Filled.AutoAwesome, null) },
                        )
                        if (onOpenRelated != null) DropdownMenuItem(
                            text = { Text(appString(R.string.discovery_related)) },
                            onClick = { showMenu = false; onOpenRelated() },
                            leadingIcon = { Icon(Icons.Filled.Hub, null) },
                        )
                        com.aurora.music.ui.explore.LocalDig.current?.takeIf { com.aurora.music.explore.ExploreEngine.isSong(song) }?.let { dig ->
                            DropdownMenuItem(
                                text = { Text(appString(R.string.dig_from_song)) },
                                onClick = { showMenu = false; dig(song) },
                                leadingIcon = { Icon(Icons.Filled.Explore, null) },
                            )
                        }
                    }
                    com.aurora.music.ui.components.SongMenuSection(2) {
                        DropdownMenuItem(
                            text = { Text(appString(R.string.text_go_to_album_e2d3b3)) },
                            enabled = song.albumId.isNotBlank(),
                            onClick = { showMenu = false; onGoToAlbum() },
                            leadingIcon = { Icon(Icons.Filled.Album, null) },
                        )
                        DropdownMenuItem(
                            text = { Text(appString(R.string.text_go_to_artist_d8f70c)) },
                            enabled = song.artistId.isNotBlank(),
                            onClick = { showMenu = false; onGoToArtist() },
                            leadingIcon = { Icon(Icons.Filled.Person, null) },
                        )
                    }
                    com.aurora.music.ui.components.SongMenuSection(3) {
                        if (state.hasTrack) com.aurora.music.ui.components.RepostMenuItem(song) { showMenu = false }
                        if (state.hasTrack) CopyLinkMenuItem(song) { page = SongMenuPage.LINK }
                        if (state.supportsComments) DropdownMenuItem(
                            text = { Text(appString(R.string.player_comments)) },
                            onClick = { showMenu = false; showComments = true },
                            leadingIcon = { Icon(Icons.Filled.ChatBubble, null) },
                        )
                        if (state.commentsAvailable) DropdownMenuItem(
                            text = { Text(appString(R.string.player_soundcloud_comments)) },
                            onClick = { onToggleComments(!state.commentsEnabled) },
                            leadingIcon = { Icon(if (state.commentsEnabled) Icons.Filled.SpeakerNotes else Icons.Filled.SpeakerNotesOff, null) },
                            trailingIcon = if (state.commentsEnabled) ({ Icon(Icons.Filled.Check, null) }) else null,
                        )
                    }
                }
            }
        }
        val videoToggle: @Composable () -> Unit = {
            val headerTint = LocalContentColor.current
            // tap is the youtube music video, long press the service's canvas
            Box(
                modifier = Modifier.size(40.dp).then(if (glassStyle && (!styled || drift)) Modifier.glassChip() else Modifier.paperClip(CircleShape)).combinedClickable(
                    role = Role.Button,
                    onClickLabel = appString(if (showVideo) R.string.text_audio_acdac2 else R.string.text_video_bc17c1),
                    onLongClickLabel = if (state.supportsCanvas) appString(R.string.canvas_open) else null,
                    onLongClick = if (!state.supportsCanvas) null else ({
                        if (!state.videoLoading) {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            openCanvas()
                        }
                    }),
                    onClick = toggleVideo,
                ).semantics {
                    contentDescription = appString(
                        if (showVideo) R.string.text_audio_acdac2 else R.string.text_video_bc17c1,
                    )
                },
                contentAlignment = Alignment.Center,
            ) {
                if (state.videoLoading) CircularProgressIndicator(modifier = Modifier.size(20.dp),
                    color = headerTint, strokeWidth = 2.dp)
                else Icon(if (showVideo) Icons.Filled.MusicNote else Icons.Filled.VideoLibrary,
                    contentDescription = null, tint = headerTint, modifier = Modifier.size(22.dp))
            }
        }
        val lightsHeader: @Composable () -> Unit = {
            Row(Modifier.bleed(12.dp).fillMaxWidth().padding(top = 8.dp, bottom = 12.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.KeyboardArrowDown, appString(R.string.text_collapse_9cf188),
                    modifier = Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onCollapse).padding(9.dp))
                Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(appString(R.string.text_playing_from_5f4dc3), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    MarqueeTitle(song.album.ifBlank { appString(R.string.text_aurora_eeee9b) }, MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                if (showVideoModeControl) videoToggle()
                djControl?.invoke()
                PlayerCastButton(Modifier.size(40.dp))
                Icon(Icons.Filled.Speaker, appString(R.string.text_output_device_709178),
                    modifier = Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onOpenOutput).padding(10.dp))
                moreMenu()
            }
        }
        val header: @Composable () -> Unit = if (lights) lightsHeader else ({
            Column(
                Modifier
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier
                        .width(40.dp).height(4.dp)
                        .paperClip(CircleShape)
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)),
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (glassStyle) com.aurora.music.ui.components.glass.GlassIconButton(
                        Icons.Filled.KeyboardArrowDown, appString(R.string.text_collapse_9cf188), onCollapse)
                    else Icon(
                        Icons.Filled.KeyboardArrowDown, appString(R.string.text_collapse_9cf188),
                        modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable(onClick = onCollapse).padding(6.dp),
                    )
                    if (tablet) {
                        Spacer(Modifier.width((if (showVideoModeControl) 120.dp else 80.dp) + if (djControl != null) 40.dp else 0.dp))
                    } else if (djControl != null) {
                        if (showVideoModeControl) videoToggle() else Spacer(Modifier.width(40.dp))
                        djControl()
                    } else if (showVideoModeControl) {
                        Spacer(Modifier.width(20.dp))
                        videoToggle()
                        Spacer(Modifier.width(20.dp))
                    } else {
                        Spacer(Modifier.width(80.dp))
                    }
                    // balances trailing icons so PLAYING FROM stays centered
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(appString(R.string.text_playing_from_5f4dc3), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), maxLines = 1)
                        MarqueeTitle(song.album.ifBlank { appString(R.string.text_aurora_eeee9b) })
                    }
                    if (tablet && showVideoModeControl) videoToggle()
                    if (tablet) djControl?.invoke()
                    // cast route picker tvs/chromecast show here not in the local-output sheet
                    Row(if (glassStyle) Modifier.glassChip() else Modifier, verticalAlignment = Alignment.CenterVertically) {
                    PlayerCastButton(Modifier.size(40.dp))
                    Icon(
                        Icons.Filled.Speaker, appString(R.string.text_output_device_709178),
                        modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable(onClick = onOpenOutput).padding(8.dp),
                    )
                    moreMenu()
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

        })
        val coverArt: @Composable (Modifier) -> Unit = { modifier ->
            BoxWithConstraints(
                modifier
                    .then(
                        if (gestures.swipeArtwork) Modifier.pointerInput(song.id) {
                            var dx = 0f
                            detectHorizontalDragGestures(
                                onDragEnd = { if (dx < -60f) onNext() else if (dx > 60f) onPrevious(); dx = 0f },
                                onDragCancel = { dx = 0f },
                                onHorizontalDrag = { _, amount -> dx += amount },
                            )
                        } else Modifier
                    )
                    .pointerInput(song.id, gestures.doubleTapPause) {
                        detectTapGestures(
                            onDoubleTap = if (gestures.doubleTapPause && !drift) ({ onTogglePlay() }) else null,
                            onLongPress = if (drift) ({ if (!showVideo) showCover = true }) else null,
                            onTap = { if (drift) onTogglePlay() else if (!showVideo && !onCover) showCover = true },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                val artSide = minOf(maxWidth, maxHeight) * artScale
                val videoWidth = minOf(maxWidth, maxHeight * 16f / 9f)
                AnimatedContent(
                    targetState = showVideo,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "artVsVideo",
                ) { video ->
                    if (video && state.hasVideo && videoPlayer != null && state.videoIsCanvas) {
                        if (onCover) PlaybackVideo(videoPlayer, song.artworkUrl, coverColor, Modifier.fillMaxSize(), cornerRadius = 0.dp, fill = true)
                        else if (styled) PlaybackVideo(videoPlayer, song.artworkUrl, coverColor, Modifier.size(artSide), cornerRadius = artCorner ?: 20.dp, fill = true)
                        // the canvas fills the whole player behind this slot
                        else Spacer(Modifier.size(artSide))
                    } else if (video && state.hasVideo && videoPlayer != null) {
                        Box(Modifier.width(videoWidth).aspectRatio(16f / 9f)) {
                            PlaybackVideo(videoPlayer, song.artworkUrl, coverColor, Modifier.fillMaxSize())
                            Box(
                                Modifier.fillMaxSize().clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {
                                        inlineVideoControlsVisible = !inlineVideoControlsVisible
                                        if (inlineVideoControlsVisible) inlineVideoInteraction++
                                    },
                                ),
                            )
                            AnimatedVisibility(
                                visible = inlineVideoControlsVisible,
                                enter = fadeIn(tween(180)),
                                exit = fadeOut(tween(420)),
                                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (state.canSelectVideoQuality) VideoQualityControl(
                                        state.videoQualityHeight,
                                        onVideoQualityChange,
                                        onInteraction = { inlineVideoInteraction++ },
                                        onExpandedChange = { inlineVideoChoosing = it },
                                    )
                                    IconButton(
                                        onClick = { fullscreenVideo = true },
                                        modifier = Modifier.size(44.dp).paperClip(CircleShape)
                                            .background(Color.Black.copy(alpha = .5f))
                                            .semantics { contentDescription = appString(R.string.video_fullscreen_enter) },
                                    ) { Icon(Icons.Filled.Fullscreen, null, tint = Color.White) }
                                }
                            }
                        }
                    } else {
                        // the cover settles back a little while paused
                        val artRest by androidx.compose.animation.core.animateFloatAsState(if (state.isPlaying) 1f else 0.94f,
                            androidx.compose.animation.core.spring(dampingRatio = 0.72f, stiffness = androidx.compose.animation.core.Spring.StiffnessLow), label = "artRest")
                        val artModifier = Modifier.size(artSide).graphicsLayer { scaleX = artRest; scaleY = artRest }
                        val cover = CoverKey(song.album, song.artist, song.path)
                        if (onCover) {
                            Artwork(song.artworkUrl, song.accent, Modifier.fillMaxSize(), corner = 0.dp, animated = cover)
                        } else if (classic || artCorner != null) {
                            Artwork(song.artworkUrl, song.accent, artModifier, corner = artCorner ?: 20.dp, animated = cover)
                        } else if (lights) {
                            Artwork(song.artworkUrl, song.accent, artModifier.shadow(18.dp, RoundedCornerShape(cornerDp(ui.cornerStyle, 8.dp)),
                                ambientColor = Color.Black.copy(alpha = .4f), spotColor = Color.Black.copy(alpha = .4f)), corner = 20.dp, animated = cover)
                        } else if (glassStyle) {
                            Artwork(song.artworkUrl, song.accent, artModifier.shadow(30.dp, RoundedCornerShape(16.dp),
                                ambientColor = Color.Black.copy(alpha = .5f), spotColor = Color.Black.copy(alpha = .5f)), corner = 16.dp, animated = cover)
                        } else {
                            Box(artModifier.auroraPanel(MaterialTheme.shapes.large, emphasized = true).padding(6.dp)) {
                                Artwork(song.artworkUrl, song.accent, Modifier.fillMaxSize(), corner = 20.dp, animated = cover)
                            }
                        }
                    }
                }
            }
        }
        val artwork: @Composable (Modifier) -> Unit = { modifier ->
            if (djStage != null) djStage(modifier) else coverArt(modifier)
        }
        val titleRow: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.isPlaying && !lights) {
                    com.aurora.music.ui.components.LottieEqualizer(
                        modifier = Modifier.size(28.dp)
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .drawWithContent {
                                drawContent()
                                drawRect(playerAccent, blendMode = BlendMode.SrcIn)
                            },
                        isPlaying = !covered.value,
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    if (lights) SongTitles(song, MaterialTheme.typography.displaySmall, MaterialTheme.typography.bodyLarge, openAlbum, openArtist, titleWeight = FontWeight.SemiBold)
                    else SongTitles(song, MaterialTheme.typography.headlineMedium, MaterialTheme.typography.titleMedium, openAlbum, openArtist,
                        titleWeight = if (classic) FontWeight.Bold else MaterialTheme.typography.headlineMedium.fontWeight, gap = 2.dp)
                    BpmLine(state)
                }
                PlayerLike(state, onToggleLike)
            }
        }
        val chips: @Composable () -> Unit = {
            // youtube music and spotify carry no file facts, so the decoder's view of the stream fills in
            val streamFormat by (androidx.compose.ui.platform.LocalContext.current.applicationContext as com.aurora.music.AuroraApplication)
                .container.streamFormat.collectAsStateWithLifecycle()
            val played = streamFormat?.takeIf { it.mediaId == song.id }
            val badge = formatBadge(song).ifEmpty {
                played?.let { formatBadge(song.copy(suffix = codecLabel(it.codec),
                    sampleRateHz = it.sampleRateHz, bitDepth = it.bitDepth, bitrateKbps = it.bitrateKbps)) }.orEmpty()
            }
            val source = sourceLabel(song)
            FlowRow(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .paperClip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClickLabel = appString(R.string.text_open_signal_path_29e042), onClick = onOpenSignalPath)
                    .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                    Icon(Icons.Filled.Route, null, modifier = Modifier.size(16.dp), tint = playerAccent)
                    Spacer(Modifier.width(4.dp))
                    Text(appString(R.string.text_signal_path_c3e29b), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = playerAccent)
                }
                if (source != null) {
                    Box(
                        Modifier.then(
                            if (soft) Modifier.paperClip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f))
                            else if (glassStyle) Modifier.glassChip()
                            else Modifier.auroraPanel(MaterialTheme.shapes.extraSmall)
                        ).padding(horizontal = 10.dp, vertical = 3.dp),
                    ) { Text(source, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                if (isLossless(song.suffix, played?.codec)) {
                    Box(
                        Modifier.then(if (glassStyle) Modifier.glassChip(selected = true)
                            else Modifier.clip(if (soft) RoundedCornerShape(50) else MaterialTheme.shapes.extraSmall).background(playerAccent)).padding(horizontal = 8.dp, vertical = 3.dp),
                    ) { Text(appString(R.string.text_lossless_32e74a), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black, color = onPlayerAccent) }
                }
                if (badge.isNotEmpty()) {
                    Box(
                        Modifier.then(
                            if (soft) Modifier.paperClip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f))
                            else if (glassStyle) Modifier.glassChip()
                            else Modifier.auroraPanel(MaterialTheme.shapes.extraSmall)
                        ).padding(horizontal = 10.dp, vertical = 3.dp),
                    ) { Text(badge, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface) }
                }
            }
        }
        // the curtain gives way to the cover on a short screen, beside large type and with comments under it
        val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        val place = { compact: Boolean ->
            val least = if (compact) 78f else 92f
            val most = when { compact -> 84f; style == PlayerStyle.CONSOLE -> 96f; styled -> 124f; !tablet -> 190f; windowLayout.useLandscapePlayer -> 120f; else -> 150f }
            val short = (880 - windowLayout.heightDp).coerceAtLeast(0) * .6f + (fontScale - 1f).coerceAtLeast(0f) * 120f + if (state.comments.isEmpty()) 0f else 60f
            LightsPlace((most - short).coerceAtLeast(least).dp, when { style == PlayerStyle.CONSOLE -> 14.dp; tablet -> 32.dp; else -> 24.dp },
                soft = windowLayout.widthDp >= 600 && style != PlayerStyle.CONSOLE)
        }
        val signal: @Composable () -> Unit = { SignalLine(song, if (canvasShown) playerAccent else skyAccent(), onOpenSignalPath) }
        val seek: @Composable (Boolean, Color) -> Unit = { compact, accent ->
            SeekBar(
                durationSec = state.durationSec,
                isLive = state.isLive,
                accent = accent,
                seed = song.id.hashCode(),
                seekStyle = ui.playerSeekStyle,
                waveBars = ui.playerWaveBars,
                onSeek = onSeek,
                track = if (styled) accent.copy(alpha = 0.24f) else Color.Unspecified,
                glassTrack = glassStyle && !styled,
                place = place(compact),
                between = signal.takeIf { lights && !styled },
                comments = if (compact) emptyList() else state.comments,
                onOpenComment = { focusComment = it; showComments = true },
            )
        }
        val transport: @Composable (Modifier, Color, Color, Boolean) -> Unit = { play, playFill, playInk, framed ->
            Row(
                onHorizon.fillMaxWidth().then(
                    if (soft || !framed) Modifier
                    else if (glassStyle) Modifier.liquidGlass(glassBackdrop, com.kyant.shapes.Capsule(), refraction = 20.dp).padding(horizontal = 8.dp, vertical = 8.dp)
                    else Modifier.auroraPanel(MaterialTheme.shapes.extraLarge, emphasized = true)
                ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val shuffle = CollectionShuffle.from(state.shuffle, state.smartShuffle)
                val rest = if (lights) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                val repeat: @Composable () -> Unit = {
                    Icon(
                        imageVector = if (state.repeat == RepeatMode.ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                        contentDescription = appString(R.string.text_repeat_659eba),
                        tint = animateColorAsState(if (state.repeat != RepeatMode.OFF) MaterialTheme.colorScheme.primary else rest,
                            Motion.state(), label = "repeatTint").value,
                        modifier = Modifier.size(44.dp).paperClip(CircleShape).clickable(onClick = onCycleRepeat).padding(8.dp),
                    )
                }
                // six buttons still fit on a narrow phone
                val step = if (state.repeatLeftOn) 48.dp else 56.dp
                if (state.skipButtons) Icon(
                    Icons.Filled.Replay10, appString(R.string.skip_back_seconds, com.aurora.music.data.LongForm.SKIP_SEC),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(44.dp).paperClip(CircleShape).clickable { skipBy(-com.aurora.music.data.LongForm.SKIP_SEC) }.padding(8.dp),
                ) else if (djControl != null) Spacer(Modifier.size(44.dp)) else Icon(
                    if (state.isMix) Icons.Filled.GraphicEq else shuffle.icon,
                    appString(if (state.isMix) R.string.text_edit_mix_transitions_76ee01 else shuffle.labelRes),
                    tint = animateColorAsState(if (state.shuffle || state.isMix) MaterialTheme.colorScheme.primary else rest,
                        Motion.state(), label = "shuffleTint").value,
                    modifier = Modifier.size(44.dp).paperClip(CircleShape).clickable(onClick = if (state.isMix) onOpenMix else onToggleShuffle).padding(8.dp),
                )
                Icon(
                    Icons.Filled.SkipPrevious, appString(R.string.text_previous_50f942),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(step).paperClip(CircleShape).clickable(onClick = onPrevious).padding(6.dp),
                )
                if (glassStyle) com.aurora.music.ui.components.glass.GlassButton(
                    onClick = onTogglePlay, backdrop = glassBackdrop, modifier = if (styled) play else Modifier.size(68.dp), tint = playerAccent,
                    contentDescription = appString(R.string.text_play_pause_14a1d0),
                ) {
                    PlayPauseIcon(state.isPlaying, onPlayerAccent, Modifier.size(36.dp))
                } else {
                    val playPause = appString(R.string.text_play_pause_14a1d0)
                    Box(
                        play
                            .pressClickable(role = Role.Button, onClick = onTogglePlay)
                            .background(playFill)
                            .semantics { contentDescription = playPause },
                        contentAlignment = Alignment.Center,
                    ) { PlayPauseIcon(state.isPlaying, playInk, Modifier.size(36.dp)) }
                }
                Icon(
                    Icons.Filled.SkipNext, appString(R.string.text_next_bc9819),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(step).paperClip(CircleShape).clickable(onClick = onNext).padding(6.dp),
                )
                if (state.skipButtons) Icon(
                    Icons.Filled.Forward10, appString(R.string.skip_forward_seconds, com.aurora.music.data.LongForm.SKIP_SEC),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(44.dp).paperClip(CircleShape).clickable { skipBy(com.aurora.music.data.LongForm.SKIP_SEC) }.padding(8.dp),
                ) else if (djControl != null) Spacer(Modifier.size(44.dp)) else repeat()
                if (state.repeatLeftOn) repeat()
            }
        }
        // a layout with its own lyrics and queue views shows the sleep timer in their place, as tablets do
        val utilities: @Composable (Boolean) -> Unit = { ownPanes ->
            if (ui.playerShowUtilities) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    horizontalArrangement = if (styled) Arrangement.SpaceEvenly else if (ownPanes) Arrangement.spacedBy(8.dp) else Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BottomUtil(
                        Icons.Filled.Speed, appString(R.string.text_speed_x_72da98, speedText(state.speed)), onOpenSpeedPitch,
                        active = speedActive(state),
                    )
                    if (ownPanes) {
                        BottomUtil(Icons.Filled.Bedtime, appString(R.string.text_sleep_timer_e90613), onOpenSleep,
                            active = state.sleepTimerMinutes > 0 || state.sleepEndOfTrack)
                    } else {
                        BottomUtil(
                            Icons.Filled.Lyrics,
                            appString(R.string.text_lyrics_8670cb),
                            { showLyrics = !showLyrics },
                            active = showLyrics,
                        )
                        if (PlayerPane.QUEUE in panes) BottomUtil(Icons.AutoMirrored.Filled.QueueMusic, appString(R.string.text_queue_d325fc), onOpenQueue)
                    }
                    // spotlight has it above the cover
                    if (onOpenRelated != null && style != PlayerStyle.SPOTLIGHT) ExploreButton(song, onOpenRelated) { label, open -> BottomUtil(Icons.Filled.Explore, label, open, iconOnly = !ownPanes) }
                }
            } else {
                Spacer(Modifier.height(12.dp))
            }
        }
        val controls: @Composable () -> Unit = {
            titleRow()
            if (!song.isDjSpeech()) {
                Spacer(Modifier.height(10.dp))
                // the northern lights say the format between the two times
                if (!lights) {
                    chips()
                    Spacer(Modifier.height(8.dp))
                }
                seek(false, playerAccent)
            }
            Spacer(Modifier.height(if (lights) 16.dp else 8.dp))
            transport(Modifier.size(72.dp).clip(if (soft) CircleShape else MaterialTheme.shapes.large), playerAccent, onPlayerAccent, true)
            Spacer(Modifier.height(12.dp))
            utilities(tablet)
        }
        val landscape = com.aurora.music.ui.layout.LocalWindowLayout.current.useLandscapePlayer
        if (fullscreenActive) {
            FullscreenMusicVideo(
                player = videoPlayer,
                artworkUrl = song.artworkUrl,
                accent = playerAccent,
                onAccent = onPlayerAccent,
                state = state,
                qualityHeight = state.videoQualityHeight,
                canSelectQuality = state.canSelectVideoQuality,
                onAudio = { fullscreenVideo = false; showVideo = false },
                onExitFullscreen = { fullscreenVideo = false },
                onVideoQualityChange = onVideoQualityChange,
                onTogglePlay = onTogglePlay,
                onPrevious = onPrevious,
                onNext = onNext,
                onSeek = onSeek,
            )
            androidx.activity.compose.BackHandler(enabled = fullscreenActive) { fullscreenVideo = false }
        } else if (tablet && paneContent != null) {
            val paneCard: @Composable (PlayerPane, Modifier) -> Unit = { selected, modifier ->
                AnimatedContent(
                    targetState = selected,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                    label = "playerPane",
                    modifier = modifier,
                ) { target -> Box(Modifier.fillMaxSize()) { paneContent(target, Modifier.fillMaxSize()) } }
            }
            val paneSurface = if (classic) Modifier.paperClip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
                else Modifier.auroraPanel(MaterialTheme.shapes.extraLarge)
            val paneHeaderActions: @Composable (PlayerPane) -> Unit = { pane ->
                if (pane == PlayerPane.LYRICS) {
                    IconButton(onClick = { showVideo = false; showLyrics = true }) {
                        Icon(Icons.Filled.OpenInFull, appString(R.string.tablet_fullscreen_lyrics),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                } else paneActions?.invoke(pane)
            }
            val spacing = ui.tabletPanelSpacing.dp.coerceAtLeast(4.dp)
            if (landscape) {
                var split by remember(ui.tabletPlayerSplit) { mutableFloatStateOf(ui.tabletPlayerSplit) }
                val splitRange = com.aurora.music.data.TabletSetting.PLAYER_SPLIT.range
                Column(
                    Modifier.align(Alignment.TopCenter).then(underOverlay).widthIn(max = 1440.dp).fillMaxSize()
                        .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility).padding(horizontal = 32.dp),
                ) {
                    header()
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(bottom = 24.dp)) {
                        val totalPx = with(androidx.compose.ui.platform.LocalDensity.current) { maxWidth.toPx() }
                        Row(Modifier.fillMaxSize()) {
                            BoxWithConstraints(Modifier.weight(split).fillMaxHeight()) {
                                // leaves room for the whole control stack, so the transport is never cut off on an 800dp-high tablet
                                val artSide = (maxHeight - 410.dp).coerceIn(160.dp, 460.dp).coerceAtMost(maxWidth)
                                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                                    artwork(Modifier.fillMaxWidth().height(artSide))
                                    Spacer(Modifier.height(20.dp))
                                    Column(Modifier.widthIn(max = 520.dp).fillMaxWidth()) { controls() }
                                }
                            }
                            PaneDivider(
                                onDrag = { dx -> if (totalPx > 0f) split = (split + dx / totalPx).coerceIn(splitRange) },
                                onDragEnd = { onSplitChange(split) },
                            )
                            Column(Modifier.weight(1f - split).fillMaxHeight().then(paneSurface).padding(spacing)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    PaneSwitcher(sidePane, { sidePaneName = it.name })
                                    Spacer(Modifier.weight(1f))
                                    paneHeaderActions(sidePane)
                                }
                                Spacer(Modifier.height(spacing))
                                paneCard(sidePane, Modifier.weight(1f).fillMaxWidth())
                            }
                        }
                    }
                }
            } else {
                Column(
                    Modifier.align(Alignment.TopCenter).then(underOverlay).widthIn(max = 720.dp).fillMaxSize()
                        .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility).padding(horizontal = 32.dp),
                ) {
                    header()
                    Box(Modifier.fillMaxWidth()) {
                        PlayerTabs(portraitTab, { portraitTabName = it?.name }, Modifier.align(Alignment.Center))
                        if (portraitTab != null) Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
                            paneHeaderActions(portraitTab)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    if (portraitTab == null) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            artwork(Modifier.sizeIn(maxWidth = 600.dp, maxHeight = 600.dp).fillMaxSize())
                        }
                        Spacer(Modifier.height(16.dp))
                        controls()
                    } else {
                        paneCard(portraitTab, Modifier.weight(1f).fillMaxWidth().then(paneSurface).padding(spacing))
                        Spacer(Modifier.height(16.dp))
                        CompactTransport(state, playerAccent, onPlayerAccent, onPrevious, onTogglePlay, onNext, onSeek,
                            ui.playerSeekStyle, ui.playerWaveBars, place(true), openAlbum, openArtist)
                        Spacer(Modifier.height(20.dp))
                    }
                }
            }
            LyricsOverlay(overlay, lyricsOffset, landscape, state, onClose = { showLyrics = false }, onTogglePlay, onPrevious, onNext, onSeek)
        } else if (styled) {
            val view = styledView.takeUnless { it == StyledView.QUEUE && PlayerPane.QUEUE !in panes } ?: StyledView.NOW
            val parts = PlayerParts(
                state = state, view = view, onView = { styledView = it }, hasQueue = PlayerPane.QUEUE in panes,
                wideArt = djStage != null || (showVideo && state.hasVideo && videoPlayer != null && !state.videoIsCanvas),
                openAlbum = openAlbum, openArtist = openArtist, onCollapse = onCollapse, onToggleLike = onToggleLike, onSeek = onSeek,
                onTogglePlay = onTogglePlay, onNext = onNext, onPrevious = onPrevious, onSkip = skipBy, onToggleShuffle = onToggleShuffle,
                onCycleRepeat = onCycleRepeat, onOpenSignalPath = onOpenSignalPath, remoteVolume = remoteVolume, onRemoteVolume = onRemoteVolume,
                onOpenSpeedPitch = onOpenSpeedPitch, onOpenSleep = onOpenSleep, onOpenVisualizer = onOpenVisualizer, onOpenOutput = onOpenOutput, onOpenRelated = onOpenRelated,
                header = header, videoToggle = videoToggle.takeIf { showVideoModeControl }, djControl = djControl, moreMenu = moreMenu,
                artwork = artwork,
                chips = { if (!song.isDjSpeech()) chips() },
                comments = {
                    CommentTrack(state.comments, state.durationSec, playbackPosition.value, LocalContentColor.current) { focusComment = it; showComments = true }
                },
                seek = { compact, accent -> if (!song.isDjSpeech()) seek(compact, accent) },
                transport = transport,
                utilities = { utilities(true) },
                queue = { paneContent?.invoke(PlayerPane.QUEUE, it) },
                queueActions = { paneActions?.invoke(PlayerPane.QUEUE) },
            )
            androidx.activity.compose.BackHandler(enabled = view != StyledView.NOW) { styledView = StyledView.NOW }
            val stage = Modifier.fillMaxSize().then(underOverlay)
            when (style) {
                PlayerStyle.SPOTLIGHT -> SpotlightPlayer(parts, stage)
                PlayerStyle.CONSOLE -> ConsolePlayer(parts, stage)
                PlayerStyle.COVER -> CoverPlayer(parts, stage)
                else -> DriftPlayer(parts, stage)
            }
        } else {
            Column(
                Modifier.align(Alignment.TopCenter).then(underOverlay).widthIn(max = if (landscape) 1280.dp else 640.dp)
                    .fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)
                    .padding(horizontal = if (landscape) 32.dp else if (lights) 24.dp else 20.dp),
            ) {
                header()
                if (landscape) {
                    Row(Modifier.fillMaxWidth().weight(1f).padding(vertical = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
                        artwork(Modifier.weight(1f).fillMaxHeight())
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) { controls() }
                    }
                } else {
                    artwork(Modifier.fillMaxWidth().weight(1f))
                    Spacer(Modifier.height(16.dp))
                    controls()
                }
            }
            LyricsOverlay(overlay, lyricsOffset, false, state, onClose = { showLyrics = false }, onTogglePlay, onPrevious, onNext, onSeek)
        }
        CoverOverlay(overlay, coverOffset, state, onClose = { showCover = false }, onTogglePlay, onPrevious, onNext, onSeek, onToggleLike, moreMenu,
            openAlbum, openArtist)
        }
    }
    }
    }
}

// over a canvas the player reads white like spotify's, whatever the app theme
@Composable
private fun CanvasTint(active: Boolean, own: androidx.compose.material3.ColorScheme? = null, content: @Composable () -> Unit) {
    val base = own ?: MaterialTheme.colorScheme
    val scheme = if (!active || own != null) base else base.overPicture().copy(onSurface = Color.White, onBackground = Color.White,
        onSurfaceVariant = Color.White.copy(alpha = .78f))
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalContentColor provides if (active) Color.White else LocalContentColor.current,
            LocalUntintedColors provides (LocalUntintedColors.current ?: base), content = content)
    }
}

@Composable
private fun LyricsOverlay(
    overlay: androidx.compose.animation.core.Transition<Int>,
    offset: androidx.compose.runtime.MutableFloatState,
    wide: Boolean,
    state: PlayerUiState,
    onClose: () -> Unit,
    onTogglePlay: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Float) -> Unit,
) {
    val visible = overlay.targetState == 1
    overlay.AnimatedVisibility(
        visible = { it == 1 },
        enter = if (wide) fadeIn(tween(320)) + androidx.compose.animation.scaleIn(tween(380), initialScale = .96f)
            else fadeIn(tween(320)) + androidx.compose.animation.slideInVertically(tween(420)) { it / 10 },
        exit = if (wide) fadeOut(tween(240)) + androidx.compose.animation.scaleOut(tween(260), targetScale = .97f)
            else fadeOut(tween(220)) + androidx.compose.animation.slideOutVertically(tween(280)) { it / 12 },
    ) {
        DragToDismiss(onDismiss = onClose, enabled = !wide, shown = visible, offsetState = offset) {
            LyricsScreen(state, onClose = onClose, onTogglePlay, onPrevious, onNext, onSeek)
        }
    }
    androidx.activity.compose.BackHandler(enabled = visible) { onClose() }
}

// apple-music style full-art view: the cover fills the screen and melts into its own colours behind the controls
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CoverOverlay(
    overlay: androidx.compose.animation.core.Transition<Int>,
    offset: androidx.compose.runtime.MutableFloatState,
    state: PlayerUiState,
    onClose: () -> Unit,
    onTogglePlay: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Float) -> Unit,
    onToggleLike: () -> Unit,
    menu: @Composable () -> Unit,
    onOpenAlbum: (() -> Unit)?,
    onOpenArtist: (() -> Unit)?,
) {
    val visible = overlay.targetState == 2
    overlay.AnimatedVisibility(visible = { it == 2 }, enter = fadeIn(tween(320)), exit = fadeOut(tween(240))) {
        DragToDismiss(onDismiss = onClose, shown = visible, offsetState = offset) {
            Box(Modifier.fillMaxSize()) {
            CanvasTint(true) {
                val song = state.current
                val ui = LocalUiPrefs.current
                val noRipple = remember { MutableInteractionSource() }
                val context = androidx.compose.ui.platform.LocalContext.current
                // "remove animations" in the system settings keeps the cover still
                val motion = remember { android.provider.Settings.Global.getFloat(context.contentResolver,
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }
                val settle = remember(song.id) { androidx.compose.animation.core.Animatable(if (motion) 1.12f else 1f) }
                LaunchedEffect(song.id) { settle.animateTo(1f, tween(1400, easing = androidx.compose.animation.core.FastOutSlowInEasing)) }
                val drift = coverDrift(state.isPlaying && motion)
                BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF17191D)).clickable(noRipple, indication = null) {}) {
                    LyricsBackdrop(song)
                    val wide = maxWidth > maxHeight
                    val side = if (wide) maxHeight else maxWidth
                    val fade = if (wide) Brush.horizontalGradient(.6f to Color.Black, 1f to Color.Transparent)
                        else Brush.verticalGradient(.6f to Color.Black, 1f to Color.Transparent)
                    Artwork(
                        song.artworkUrl, song.accent,
                        Modifier.size(side)
                            .clickable(noRipple, indication = null, onClick = onClose)
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen; clip = true }
                            .drawWithContent { drawContent(); drawRect(fade, blendMode = BlendMode.DstIn) }
                            .graphicsLayer { kenBurns(drift.floatValue, settle.value) },
                        corner = 0.dp, animated = CoverKey(song.album, song.artist, song.path),
                    )
                    Icon(
                        Icons.Filled.KeyboardArrowDown, appString(R.string.text_collapse_9cf188),
                        modifier = Modifier.windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility).padding(12.dp)
                            .size(40.dp).paperClip(CircleShape).background(Color.Black.copy(alpha = .3f)).clickable(onClick = onClose).padding(6.dp),
                    )
                    Column(
                        Modifier.align(if (wide) Alignment.CenterEnd else Alignment.BottomCenter)
                            .then(if (wide) Modifier.width((maxWidth - side * .8f).coerceIn(320.dp, 520.dp)) else Modifier.fillMaxWidth())
                            .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)
                            .padding(horizontal = 28.dp, vertical = 24.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                SongTitles(song, MaterialTheme.typography.headlineSmall, MaterialTheme.typography.titleMedium, onOpenAlbum, onOpenArtist)
                            }
                            if (com.aurora.music.ui.components.LocalCanLike.current(song.id)) {
                                com.aurora.music.ui.components.LikeHeart(song, onToggleLike, Modifier.size(48.dp).paperClip(CircleShape)) {
                                    Icon(if (state.isCurrentLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                        appString(R.string.text_like_c7e02c), Modifier.size(28.dp))
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        // the lights need their own sky, over a cover a plain bar is calmer
                        SeekBar(state.durationSec, state.isLive, Color.White, song.id.hashCode(), if (ui.playerSeekStyle == SeekStyle.LIGHTS) SeekStyle.BAR else ui.playerSeekStyle, ui.playerWaveBars, onSeek)
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.SkipPrevious, appString(R.string.text_previous_50f942),
                                modifier = Modifier.size(64.dp).paperClip(CircleShape).clickable(onClick = onPrevious).padding(8.dp))
                            val playPause = appString(R.string.text_play_pause_14a1d0)
                            Box(Modifier.size(80.dp).paperClip(CircleShape).clickable(role = Role.Button, onClick = onTogglePlay)
                                .semantics { contentDescription = playPause }.padding(8.dp)) {
                                PlayPauseIcon(state.isPlaying, LocalContentColor.current, Modifier.fillMaxSize())
                            }
                            Icon(Icons.Filled.SkipNext, appString(R.string.text_next_bc9819),
                                modifier = Modifier.size(64.dp).paperClip(CircleShape).clickable(onClick = onNext).padding(8.dp))
                        }
                    }
                }
            }
            // outside the white tint so the menu keeps the app's own colours
            CompositionLocalProvider(LocalContentColor provides Color.White) {
                Box(Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility).padding(12.dp)
                    .paperClip(CircleShape).background(Color.Black.copy(alpha = .3f))) { menu() }
            }
            }
        }
    }
    androidx.activity.compose.BackHandler(enabled = visible) { onClose() }
}

// playing time, stepped like the lyrics glow: the cover moves under a pixel per step so a dozen redraws a second look smooth
@Composable
private fun coverDrift(running: Boolean): androidx.compose.runtime.FloatState {
    val drift = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        val from = drift.floatValue
        val start = androidx.compose.runtime.withFrameMillis { it }
        while (true) {
            drift.floatValue = from + (androidx.compose.runtime.withFrameMillis { it } - start) / 1000f
            delay(80)
        }
    }
    return drift
}

// a slow ken burns: zooms up to 12% toward a wandering point, so the cover never shows an edge
private fun androidx.compose.ui.graphics.GraphicsLayerScope.kenBurns(seconds: Float, settle: Float) {
    val zoom = (1f - kotlin.math.cos(seconds * 2f * kotlin.math.PI.toFloat() / 40f)) / 2f
    scaleX = settle * (1f + .12f * zoom)
    scaleY = scaleX
    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(.5f + .4f * kotlin.math.sin(seconds / 11f), .5f + .4f * kotlin.math.cos(seconds / 17f))
}

@Composable
private fun PaneDivider(onDrag: (Float) -> Unit, onDragEnd: () -> Unit) {
    var dragging by remember { mutableStateOf(false) }
    val drag by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onDragEnd)
    val alpha by androidx.compose.animation.core.animateFloatAsState(if (dragging) 0.5f else 0.16f, tween(160), label = "dividerAlpha")
    val length by androidx.compose.animation.core.animateDpAsState(if (dragging) 64.dp else 36.dp, tween(160), label = "dividerLength")
    val description = appString(R.string.tablet_resize_panels)
    Box(
        Modifier.width(24.dp).fillMaxHeight()
            .pointerHoverIcon(androidx.compose.ui.input.pointer.PointerIcon(android.view.PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW))
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false; end() },
                    onDragCancel = { dragging = false; end() },
                ) { change, amount -> change.consume(); drag(amount) }
            }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(3.dp).height(length).paperClip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = alpha)))
    }
}

@Composable
private fun CompactTransport(
    state: PlayerUiState,
    accent: Color,
    onAccent: Color,
    onPrevious: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Float) -> Unit,
    seekStyle: Int = SeekStyle.BAR,
    waveBars: Int = 0,
    place: LightsPlace = LightsPlace(84.dp),
    onOpenAlbum: (() -> Unit)? = null,
    onOpenArtist: (() -> Unit)? = null,
) {
    val song = state.current
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Artwork(song.artworkUrl, song.accent, Modifier.size(56.dp), corner = 12.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                SongTitles(song, MaterialTheme.typography.titleMedium, MaterialTheme.typography.bodyMedium, onOpenAlbum, onOpenArtist)
            }
            if (!state.isMix) IconButton(onClick = onPrevious) {
                Icon(Icons.Filled.SkipPrevious, appString(R.string.text_previous_50f942), tint = MaterialTheme.colorScheme.onSurface)
            }
            FilledIconButton(
                onClick = onTogglePlay,
                modifier = Modifier.size(56.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = accent, contentColor = onAccent),
            ) {
                val playPause = appString(R.string.text_play_pause_14a1d0)
                PlayPauseIcon(state.isPlaying, onAccent, Modifier.size(30.dp).semantics { contentDescription = playPause })
            }
            if (!state.isMix) IconButton(onClick = onNext) {
                Icon(Icons.Filled.SkipNext, appString(R.string.text_next_bc9819), tint = MaterialTheme.colorScheme.onSurface)
            }
        }
        SeekBar(
            durationSec = state.durationSec,
            isLive = state.isLive,
            accent = accent,
            seed = song.id.hashCode(),
            seekStyle = seekStyle,
            waveBars = waveBars,
            onSeek = onSeek,
            place = place,
        )
    }
}

@Composable
private fun PlayerVideoModeButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val container by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
        label = "videoModeContainer",
    )
    val content = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White
    Row(
        Modifier.paperClip(CircleShape).background(container)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = content)
        Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = content)
    }
}

@Composable
internal fun VideoQualityControl(
    qualityHeight: Int?,
    onQualityChange: (Int?) -> Unit,
    onInteraction: () -> Unit = {},
    onExpandedChange: (Boolean) -> Unit = {},
) {
    var expanded by remember { mutableStateOf(false) }
    DisposableEffect(expanded) {
        onExpandedChange(expanded)
        onDispose { onExpandedChange(false) } // the video can go away under an open menu
    }
    val label = qualityHeight?.let { "${it}p" } ?: appString(R.string.video_quality_auto)
    Box {
        FilledTonalButton(
            onClick = { onInteraction(); expanded = true },
            modifier = Modifier.height(44.dp),
            contentPadding = PaddingValues(horizontal = 12.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = Color.Black.copy(alpha = .5f), contentColor = Color.White,
            ),
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Icon(Icons.Filled.ArrowDropDown, null, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            listOf(null, 360, 480, 720, 1080, 1440, 2160, 4320).forEach { height ->
                val selected = height == qualityHeight
                DropdownMenuItem(
                    text = { Text(height?.let { "${it}p" } ?: appString(R.string.video_quality_auto)) },
                    leadingIcon = { if (selected) Icon(Icons.Filled.Check, null) },
                    onClick = { expanded = false; onInteraction(); onQualityChange(height) },
                )
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun FullscreenMusicVideo(
    player: androidx.media3.common.Player,
    artworkUrl: String,
    accent: Color,
    onAccent: Color,
    state: PlayerUiState,
    qualityHeight: Int?,
    canSelectQuality: Boolean,
    onAudio: () -> Unit,
    onExitFullscreen: () -> Unit,
    onVideoQualityChange: (Int?) -> Unit,
    onTogglePlay: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Float) -> Unit,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    var seeking by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var interactionVersion by remember { mutableStateOf(0) }
    val registerInteraction: () -> Unit = {
        controlsVisible = true
        interactionVersion++
    }

    LaunchedEffect(controlsVisible, seeking, choosing, interactionVersion) {
        if (!controlsVisible || seeking || choosing) return@LaunchedEffect
        delay(3_000)
        controlsVisible = false
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        PlaybackVideo(player, artworkUrl, accent, Modifier.fillMaxSize(), cornerRadius = 0.dp)
        Box(
            Modifier.fillMaxSize().clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    if (controlsVisible) {
                        controlsVisible = false
                    } else {
                        registerInteraction()
                    }
                },
            ),
        )
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(420)),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .78f), Color.Transparent)))
                    .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.paperClip(CircleShape).background(Color.Black.copy(alpha = .48f)).padding(4.dp)) {
                    PlayerVideoModeButton(appString(R.string.text_audio_acdac2), Icons.Filled.MusicNote, false) {
                        registerInteraction()
                        onAudio()
                    }
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(state.current.title, color = Color.White, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(state.current.artist, color = Color.White.copy(alpha = .72f),
                        style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (canSelectQuality) VideoQualityControl(
                    qualityHeight,
                    onQualityChange = { registerInteraction(); onVideoQualityChange(it) },
                    onInteraction = registerInteraction,
                    onExpandedChange = { choosing = it },
                )
                IconButton(
                    onClick = { registerInteraction(); onExitFullscreen() },
                    modifier = Modifier.padding(start = 4.dp).size(44.dp).paperClip(CircleShape)
                        .background(Color.Black.copy(alpha = .48f))
                        .semantics { contentDescription = appString(R.string.video_fullscreen_exit) },
                ) { Icon(Icons.Filled.FullscreenExit, null, tint = Color.White) }
            }
        }
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(420)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .82f))))
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            ) {
                SeekBar(
                    durationSec = state.durationSec,
                    isLive = state.isLive,
                    accent = Color.White,
                    seed = state.current.id.hashCode(),
                    seekStyle = SeekStyle.BAR,
                    waveBars = 0,
                    onSeek = { registerInteraction(); onSeek(it) },
                    onSeekingChanged = { seeking = it; if (it) registerInteraction() },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { registerInteraction(); onPrevious() }) {
                        Icon(Icons.Filled.SkipPrevious, appString(R.string.text_previous_50f942), tint = Color.White)
                    }
                    IconButton(
                        onClick = { registerInteraction(); onTogglePlay() },
                        modifier = Modifier.padding(horizontal = 18.dp).size(54.dp).paperClip(CircleShape).background(accent),
                    ) {
                        val playPause = appString(R.string.text_play_pause_14a1d0)
                        PlayPauseIcon(state.isPlaying, onAccent, Modifier.size(24.dp).semantics { contentDescription = playPause })
                    }
                    IconButton(onClick = { registerInteraction(); onNext() }) {
                        Icon(Icons.Filled.SkipNext, appString(R.string.text_next_bc9819), tint = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun MarqueeTitle(
    text: String,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.labelLarge,
    color: Color = MaterialTheme.colorScheme.onSurface,
    fontWeight: FontWeight? = FontWeight.Bold,
    onClickLabel: String? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    menu: @Composable () -> Unit = {},
) {
    val tap = onClick ?: onLongClick
    Box {
        MarqueeText(
            text, style, color, fontWeight = fontWeight,
            modifier = if (tap != null) Modifier.combinedClickable(onClickLabel = onClickLabel, role = Role.Button,
                onLongClickLabel = onLongClick?.let { appString(R.string.song_menu_more) }, onLongClick = onLongClick, onClick = tap) else Modifier,
        )
        menu()
    }
}

@Composable
internal fun BpmLine(state: PlayerUiState) {
    if (state.keyName.isNotEmpty()) {
        Spacer(Modifier.height(3.dp))
        Text(
            "${state.keyName} · ${state.camelot}" + if (state.bpm > 0) " · ${state.bpm} BPM" else "",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary, maxLines = 1,
        )
    }
}

@Composable
internal fun PlayerLike(
    state: PlayerUiState,
    onToggleLike: () -> Unit,
    modifier: Modifier = Modifier.size(48.dp).paperClip(CircleShape),
    glyph: androidx.compose.ui.unit.Dp = 32.dp,
) {
    val song = state.current
    val likeTint by animateColorAsState(
        if (state.isCurrentLiked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, label = "like",
    )
    if (com.aurora.music.ui.components.LocalCanLike.current(song.id)) {
        com.aurora.music.ui.components.LikeHeart(song, onToggleLike, modifier) {
            Icon(
                imageVector = if (state.isCurrentLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                contentDescription = appString(R.string.text_like_c7e02c),
                tint = likeTint,
                modifier = Modifier.size(glyph).likePop(state.isCurrentLiked, song.id),
            )
        }
    }
}

@Composable
internal fun speedActive(state: PlayerUiState): Boolean {
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val reverbStore = remember { (appContext as com.aurora.music.AuroraApplication).container.settingsStore }
    val reverbOn by remember(reverbStore) { reverbStore.reverbPrefs.map { it.enabled } }.collectAsStateWithLifecycle(initialValue = false)
    return kotlin.math.abs(state.speed - 1f) > 0.001f || reverbOn ||
        (!state.matchPitch && kotlin.math.abs(state.pitch) > 0.001f)
}

// the song a playing station announces, and what opens a search for it
val LocalRadioNowPlaying = androidx.compose.runtime.compositionLocalOf<com.aurora.music.data.RadioNowPlaying?> { null }
val LocalSearchFor = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

// a tap opens the album or artist; a long press, or a tap with nothing to open, the song's menu
@Composable
internal fun SongTitles(
    song: com.aurora.music.model.Song,
    titleStyle: androidx.compose.ui.text.TextStyle,
    artistStyle: androidx.compose.ui.text.TextStyle,
    openAlbum: (() -> Unit)?,
    openArtist: (() -> Unit)?,
    titleWeight: FontWeight? = FontWeight.Bold,
    gap: androidx.compose.ui.unit.Dp = 0.dp,
) {
    // the names crossfade on a track change; edits to the same track update in place
    AnimatedContent(song, transitionSpec = { fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit()) using null },
        contentKey = { it.id }, label = "songTitles") { track ->
        Column { SongTitleLines(track, titleStyle, artistStyle, openAlbum, openArtist, titleWeight, gap) }
    }
}

@Composable
private fun SongTitleLines(
    song: com.aurora.music.model.Song,
    titleStyle: androidx.compose.ui.text.TextStyle,
    artistStyle: androidx.compose.ui.text.TextStyle,
    openAlbum: (() -> Unit)?,
    openArtist: (() -> Unit)?,
    titleWeight: FontWeight?,
    gap: androidx.compose.ui.unit.Dp,
) {
    val announced = LocalRadioNowPlaying.current?.takeIf { song.isRadio() }
    if (announced != null) {
        // the station's song on top, its artist and the station under it; a tap looks the song up
        val search = LocalSearchFor.current
        MarqueeTitle(announced.title, titleStyle, fontWeight = titleWeight, onClickLabel = appString(R.string.radio_find_song),
            onClick = search?.let { { it(announced.query) } })
        Spacer(Modifier.height(gap))
        MarqueeTitle(listOf(announced.artist, song.title).filter { it.isNotBlank() }.joinToString(" · "), artistStyle,
            MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = null)
        return
    }
    val sources = LocalSongSources.current?.takeIf { songMenusFor(song) }
    var menu by remember(song.id) { mutableStateOf<SongMenuPage?>(null) }
    MarqueeTitle(song.title, titleStyle, fontWeight = titleWeight, onClickLabel = appString(R.string.text_go_to_album_e2d3b3), onClick = openAlbum,
        onLongClick = sources?.let { { menu = SongMenuPage.ROOT } }) {
        if (menu == SongMenuPage.ROOT && sources != null) SongSourcesMenu(song, sources, SongMenuPage.ROOT) { menu = null }
    }
    Spacer(Modifier.height(gap))
    MarqueeTitle(song.artist, artistStyle, MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = null,
        onClickLabel = appString(R.string.text_go_to_artist_d8f70c), onClick = openArtist,
        onLongClick = sources?.let { { menu = SongMenuPage.ARTIST } }) {
        if (menu == SongMenuPage.ARTIST && sources != null) SongSourcesMenu(song, sources, SongMenuPage.ARTIST) { menu = null }
    }
}

private fun sourceLabel(song: com.aurora.music.model.Song): String? = when {
    song.streamUrl.isBlank() -> null
    song.streamUrl.startsWith("content://") -> appString(R.string.text_local_dc99d5)
    song.streamUrl.startsWith("file://") -> appString(R.string.text_downloaded_c61970)
    else -> appString(R.string.text_streaming_1e8325)
}

private fun formatBadge(song: com.aurora.music.model.Song): String {
    val parts = mutableListOf<String>()
    if (song.suffix.isNotBlank()) parts.add(song.suffix.uppercase())
    if (song.sampleRateHz > 0) parts.add(appString(R.string.text_1f_khz_92ed69).format(song.sampleRateHz / 1000f))
    if (song.bitDepth > 0) parts.add(appString(R.string.text_bit_fd7850, (song.bitDepth)))
    if (song.bitrateKbps > 0) parts.add(appString(R.string.text_kbps_f89f2e, (song.bitrateKbps)))
    return parts.joinToString(" · ")
}

private fun codecLabel(codec: String): String = when (codec) {
    "MP4A-LATM", "MP4A" -> "AAC"
    "MPEG" -> "MP3"
    "RAW" -> "PCM"
    else -> codec
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun BottomUtil(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, active: Boolean = false, iconOnly: Boolean = false) {
    Row(
        Modifier.then(
            if (softTheme(LocalUiPrefs.current.themeStyle)) Modifier.paperClip(RoundedCornerShape(50))
            else if (LocalUiPrefs.current.themeStyle == ThemeStyle.GLASS) Modifier.glassChip()
            else Modifier.auroraPanel(MaterialTheme.shapes.small)
        ).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint by animateColorAsState(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, Motion.state(), label = "utilTint")
        Icon(icon, label.takeIf { iconOnly }, tint = tint, modifier = Modifier.size(20.dp))
        if (iconOnly) return@Row
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = tint, maxLines = 1)
    }
}

@Composable
internal fun SeekBar(
    durationSec: Int,
    isLive: Boolean,
    accent: Color,
    seed: Int,
    seekStyle: Int,
    waveBars: Int,
    onSeek: (Float) -> Unit,
    onSeekingChanged: (Boolean) -> Unit = {},
    comments: List<com.aurora.music.model.TrackComment> = emptyList(),
    onOpenComment: (String) -> Unit = {},
    track: Color = Color.Unspecified,
    glassTrack: Boolean = false,
    place: LightsPlace = LightsPlace(120.dp),
    // stands between the two times
    between: (@Composable () -> Unit)? = null,
) {
    val position = com.aurora.music.ui.components.LocalPlaybackPosition.current.value
    val positionSec = position.toInt()
    val progress = if (durationSec == 0) 0f else (position / durationSec).coerceIn(0f, 1f)
    val lit = seekStyle == SeekStyle.LIGHTS
    // the rays rise behind the title above
    Column(if (lit) Modifier.zIndex(-1f) else Modifier) {
        if (durationSec <= 0) {
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (isLive) Box(Modifier.size(8.dp).paperClip(CircleShape).background(accent))
                Spacer(Modifier.width(8.dp))
                Text(if (isLive) appString(R.string.text_live_6990f0) else appString(R.string.text_streaming_1e8325), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black, color = accent)
                Spacer(Modifier.weight(1f))
                Text(formatTime(positionSec), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (between != null) Box(Modifier.fillMaxWidth(), Alignment.Center) { between() }
            return@Column
        }
        if (lit) {
            LightsSeek(progress, onSeek, Modifier.curtainPlace(place), seed = seed, height = place.height, inset = place.inset, durationSec = durationSec, onSeekingChanged = onSeekingChanged) { preview ->
                CurtainComments(comments, durationSec, position, accent, seed, place, onOpenComment)
                SeekTimecodes(positionSec, durationSec, preview, between = between)
            }
            return@Column
        }
        CommentTrack(comments, durationSec, position, accent, onOpenComment)
        if (seekStyle == SeekStyle.BAR) {
            val thumb = rememberSeekThumb(seed, progress)
            Box(contentAlignment = Alignment.Center) {
                if (glassTrack) Box(Modifier.fillMaxWidth().height(16.dp).glassChip())
                SeekSlider(
                    thumb, progress, onSeek, Modifier.fillMaxWidth(),
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = if (glassTrack) Color.Transparent else track),
                    onDragging = onSeekingChanged,
                )
            }
            SeekTimecodes(positionSec, durationSec, thumb.held, between = between)
        } else {
            Waveform(
                progress = progress,
                accent = accent,
                onSeek = onSeek,
                seed = seed,
                barCount = waveBars.coerceIn(16, 120),
                durationSec = durationSec,
                modifier = Modifier.fillMaxWidth(),
            ) { preview -> SeekTimecodes(positionSec, durationSec, preview, between = between) }
        }
    }
}

// the file's facts and the way to the signal path, on one line
@Composable
private fun SignalLine(song: com.aurora.music.model.Song, accent: Color, onOpen: () -> Unit) {
    val streamFormat by (androidx.compose.ui.platform.LocalContext.current.applicationContext as com.aurora.music.AuroraApplication)
        .container.streamFormat.collectAsStateWithLifecycle()
    val played = streamFormat?.takeIf { it.mediaId == song.id }
    val facts = shortFormat(song).ifEmpty {
        played?.let { shortFormat(song.copy(suffix = codecLabel(it.codec), sampleRateHz = it.sampleRateHz, bitDepth = it.bitDepth, bitrateKbps = it.bitrateKbps)) }.orEmpty()
    }
    Row(
        Modifier.clip(CircleShape).clickable(role = Role.Button, onClickLabel = appString(R.string.text_open_signal_path_29e042), onClick = onOpen).heightIn(min = 48.dp).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (facts.isNotEmpty()) Text(facts, Modifier.weight(1f, fill = false), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(appString(R.string.text_signal_path_c3e29b), color = accent, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp), accent)
        }
    }
}

// flac 96 khz 24 bit; a lossy file says its bitrate instead of the depth
private fun shortFormat(song: com.aurora.music.model.Song): String = listOf(
    song.suffix.uppercase(),
    if (song.sampleRateHz <= 0) "" else appString(R.string.text_1f_khz_92ed69).let { if (song.sampleRateHz % 1000 == 0) it.replace("%.1f", "%.0f") else it }.format(song.sampleRateHz / 1000f),
    if (song.bitDepth > 0) appString(R.string.text_bit_fd7850, song.bitDepth) else if (song.bitrateKbps > 0) appString(R.string.text_kbps_f89f2e, song.bitrateKbps) else "",
).filter { it.isNotBlank() }.joinToString(" ")

@Composable
internal fun SeekTimecodes(
    positionSec: Int,
    durationSec: Int,
    previewFraction: Float? = null,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.labelMedium,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    between: (@Composable () -> Unit)? = null,
) {
    val elapsed = previewFraction?.let { (it * durationSec).toInt() } ?: positionSec
    if (between != null) {
        // large type gives it a line of its own
        val beside = androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.15f
        val digits = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
        Row(Modifier.fillMaxWidth().heightIn(min = if (beside) 48.dp else 32.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(formatTime(elapsed), style = digits, maxLines = 1)
            Box(Modifier.weight(1f).padding(horizontal = 4.dp), Alignment.Center) { if (beside) between() }
            Text(formatTime(durationSec), style = digits, maxLines = 1)
        }
        if (!beside) Box(Modifier.fillMaxWidth(), Alignment.Center) { between() }
        return
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(formatTime(elapsed), style = style, color = color)
        Text(formatTime(durationSec), style = style, color = color)
    }
}

// apple-music style: the cover itself, blurred into a soft wash the glass controls can bend
@Composable
private fun GlassArtBackdrop(song: com.aurora.music.model.Song, modifier: Modifier) {
    val dark = com.aurora.music.ui.theme.glassIsDark()
    val base = MaterialTheme.colorScheme.background
    Box(modifier.background(base).clipToBounds()) {
        Artwork(song.artworkUrl, song.accent, Modifier.fillMaxSize().graphicsLayer { scaleX = 1.35f; scaleY = 1.35f }
            .blur(110.dp, BlurredEdgeTreatment.Rectangle), corner = 0.dp, decodeSize = 128)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            if (dark) listOf(Color.Black.copy(alpha = .12f), Color.Black.copy(alpha = .3f), Color.Black.copy(alpha = .5f))
            else listOf(Color.White.copy(alpha = .3f), Color.White.copy(alpha = .52f), Color.White.copy(alpha = .72f)))))
    }
}

// soundcloud-style: the comment just passed pops up, and every commenter sits along the timeline
@Composable
private fun CommentTrack(comments: List<com.aurora.music.model.TrackComment>, durationSec: Int, positionSec: Float, accent: Color,
    onOpen: (String) -> Unit) {
    if (comments.isEmpty() || durationSec <= 0) return
    PassingComment(comments, positionSec, accent, onOpen)
    CommentLine(comments, durationSec, accent, onOpen)
}

// under the curtain, where no ray crosses the words; the avatars follow the line, which runs a little faster and slower than the song
@Composable
private fun CurtainComments(comments: List<com.aurora.music.model.TrackComment>, durationSec: Int, positionSec: Float, accent: Color, seed: Int, place: LightsPlace, onOpen: (String) -> Unit) {
    if (comments.isEmpty() || durationSec <= 0) return
    val line = com.aurora.music.ui.lights.rememberSong(seed)
    CommentLine(comments, durationSec, accent, onOpen, Modifier.padding(horizontal = (place.inset - place.side).coerceAtLeast(0.dp)), line::x, line::find)
    PassingComment(comments, positionSec, accent, onOpen)
}

@Composable
private fun PassingComment(comments: List<com.aurora.music.model.TrackComment>, positionSec: Float, accent: Color, onOpen: (String) -> Unit) {
    val passing = comments.lastOrNull { it.timestampMs / 1000f in (positionSec - 4f)..positionSec }
    Box(Modifier.fillMaxWidth().height(cardHeight(44.dp, MaterialTheme.typography.labelSmall, MaterialTheme.typography.bodySmall)), contentAlignment = Alignment.BottomStart) {
        androidx.compose.animation.Crossfade(passing, label = "comment") { comment ->
            if (comment != null) Row(verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clip(MaterialTheme.shapes.small).clickable { onOpen(comment.id) }.padding(bottom = 2.dp, end = 8.dp)) {
                Artwork(comment.avatarUrl, accent, Modifier.size(24.dp), corner = 12.dp, decodeSize = 64)
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(comment.user, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(comment.body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// [across] is where a moment stands on the line, [moment] the other way round
@Composable
private fun CommentLine(comments: List<com.aurora.music.model.TrackComment>, durationSec: Int, accent: Color, onOpen: (String) -> Unit, modifier: Modifier = Modifier,
    across: (Float) -> Float = { it }, moment: (Float) -> Float = { it }) {
    val current by rememberUpdatedState(comments)
    val find by rememberUpdatedState(moment)
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    BoxWithConstraints(modifier.fillMaxWidth().height(20.dp).pointerInput(durationSec, rtl) {
        // the avatars are small, so a tap anywhere on the strip opens the comment nearest to it
        detectTapGestures { tap ->
            val atMs = find((tap.x / size.width).let { if (rtl) 1f - it else it }) * durationSec * 1000f
            current.minByOrNull { kotlin.math.abs(it.timestampMs - atMs) }?.let { onOpen(it.id) }
        }
    }, contentAlignment = Alignment.CenterStart) {
        // one avatar per small slice of the timeline, so a busy track stays readable
        val slices = (maxWidth / 14.dp).toInt().coerceAtLeast(1)
        val shown = remember(comments, slices, durationSec) {
            comments.distinctBy { (it.timestampMs / 1000f / durationSec * slices).toInt().coerceIn(0, slices - 1) }
        }
        shown.forEach { comment ->
            val at = across((comment.timestampMs / 1000f / durationSec).coerceIn(0f, 1f))
            Artwork(comment.avatarUrl, accent, Modifier.offset(x = (maxWidth - 14.dp) * at).size(14.dp), corner = 7.dp, decodeSize = 48)
        }
    }
}

// a fixed height keeps the sheet from resizing while rows load and scroll
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun CommentsSheet(state: PlayerUiState, writer: CommentWriter, focusId: String?, onDismiss: () -> Unit, onSeek: (Float) -> Unit, onPost: () -> Unit,
    onLoadMore: (ServerType) -> Unit, onPick: (ServerType) -> Unit, onLike: (ServerType, String, Boolean) -> Unit) {
    val playbackPosition = com.aurora.music.ui.components.LocalPlaybackPosition.current
    var pickedHere by remember(state.current.id) { mutableStateOf(false) }
    val postable = state.commentPostable
    // a comment opened from the waveform shows among the timed ones
    val shown = state.commentSources.firstOrNull { focusId != null && it.timedComments }
        ?: shownCommentSource(state.commentSources, state.commentFeeds, state.commentPick, pickedHere, postable)
    val offered = offeredCommentSources(state.commentSources, state.commentFeeds, shown, postable)
    val feed = state.commentFeeds[shown] ?: CommentFeed()
    val comments = feed.comments
    val list = remember(shown) { androidx.compose.foundation.lazy.LazyListState() }
    // an untimed post lands on top, above where the list is anchored
    var postedOnTop by remember { mutableStateOf(false) }
    LaunchedEffect(comments.firstOrNull()?.id) { if (postedOnTop) { postedOnTop = false; list.animateScrollToItem(0) } }
    val sheet = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // each service's first page loads as the sheet opens, so the switch offers only those with comments
    LaunchedEffect(state.current.id, state.commentSources) { state.commentSources.filter { state.commentFeeds[it] == null }.forEach(onLoadMore) }
    LaunchedEffect(focusId, comments.size) {
        val index = comments.indexOfFirst { it.id == focusId }
        if (index >= 0) list.scrollToItem(index)
    }
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.8f).padding(horizontal = 16.dp).imePadding()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(appString(R.string.player_comments), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                AnimatedVisibility(offered.size > 1, enter = fadeIn(Motion.enter()), exit = fadeOut(Motion.exit())) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        offered.forEach { source ->
                            androidx.compose.material3.FilterChip(source == shown, {
                                pickedHere = true
                                if (source in postable) writer.moveTo(CommentTarget.at(state.current, source, (playbackPosition.value * 1000).toLong()))
                                onPick(source)
                            }, label = { Text(commentSourceName(source)) })
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
                items(comments.size, key = { comments[it].id }) { index ->
                    val comment = comments[index]
                    CommentRow(comment, comment.id == focusId, state.current.accent,
                        if (comment.timestampMs >= 0) ({ onSeek(state.progressAt(comment.timestampMs / 1000f)) }) else null,
                        if (shown != null && shown in state.commentLikeable) ({ on -> onLike(shown, comment.id, on) }) else null)
                }
                // the next page loads as this row scrolls near; unkeyed, so the list keeps its place when a page lands above it
                if (shown != null && feed.hasMore) item {
                    LaunchedEffect(shown, feed.next, feed.loaded) { onLoadMore(shown) }
                    if (comments.isEmpty()) com.aurora.music.ui.components.LoadingState()
                    else Box(Modifier.fillMaxWidth().padding(Space.m), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                } else if (comments.isEmpty()) item {
                    com.aurora.music.ui.components.EmptyState(Icons.Filled.ChatBubbleOutline,
                        appString(if (shown in postable) R.string.comments_empty else R.string.comments_none))
                }
            }
            CommentField(writer, state.current, shown?.takeIf { it in postable }, playbackPosition::value) {
                postedOnTop = shown != null && !shown.timedComments && writer.draft.target?.sameAs(state.current, shown) == true
                onPost()
            }
        }
    }
}

// timed comments seek to their moment; the others show their age and likes
@Composable
private fun CommentRow(comment: com.aurora.music.model.TrackComment, focused: Boolean, accent: Color, onClick: (() -> Unit)?, onLike: ((Boolean) -> Unit)?) {
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
        .background(if (focused) MaterialTheme.colorScheme.primary.copy(alpha = .12f) else Color.Transparent)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(8.dp)) {
        Artwork(comment.avatarUrl, accent, Modifier.size(32.dp), corner = 16.dp, decodeSize = 96)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(comment.user, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(6.dp))
                if (comment.timestampMs >= 0) Text(formatTime((comment.timestampMs / 1000).toInt()), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary)
                else Text(comment.age, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            Text(comment.body, style = MaterialTheme.typography.bodyMedium)
            val likeTint = if (comment.liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            // signed in, the count turns into the like toggle
            if (onLike != null || comment.likes > 0) Row(Modifier.padding(top = Space.xs)
                .then(if (onLike == null) Modifier else Modifier.offset(x = (-8).dp).heightIn(min = 36.dp).clip(CircleShape)
                    .toggleable(comment.liked, role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = onLike).padding(horizontal = 8.dp)),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(if (comment.liked) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
                    if (onLike != null) appString(R.string.text_like_c7e02c) else null, Modifier.size(if (onLike != null) 16.dp else 14.dp), tint = likeTint)
                if (comment.likes > 0) {
                    Spacer(Modifier.width(Space.xs))
                    Text(compactCount(comment.likes), style = MaterialTheme.typography.labelSmall, color = likeTint)
                }
            }
        }
    }
}
