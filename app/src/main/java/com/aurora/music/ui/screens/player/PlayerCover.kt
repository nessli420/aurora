package com.aurora.music.ui.screens.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.BitmapDrawable
import android.media.AudioManager
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.VolumeMute
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.ai.isDjSpeech
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.data.LongForm
import com.aurora.music.data.isLossless
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.LikeHeart
import com.aurora.music.ui.components.LocalCanLike
import com.aurora.music.ui.components.LocalPlaybackPosition
import com.aurora.music.ui.components.PlayPauseIcon
import com.aurora.music.ui.components.formatTime
import com.aurora.music.ui.explore.ExploreButton
import com.aurora.music.ui.playing.SeekSlider
import com.aurora.music.ui.playing.icon
import com.aurora.music.ui.playing.labelRes
import com.aurora.music.ui.playing.rememberSeekThumb
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.likePop
import com.aurora.music.ui.theme.useDarkTheme
import com.aurora.music.util.MotionTokens
import com.aurora.music.viewmodel.PlayerUiState
import com.aurora.music.viewmodel.RepeatMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val Gutter = 32.dp

// the cover runs to the edges and melts into its own blur, with plain white controls on top
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CoverPlayer(p: PlayerParts, modifier: Modifier = Modifier) {
    val state = p.state
    val song = state.current
    val showsArt = p.view == StyledView.NOW && !p.wideArt
    WhiteSystemBars()
    BoxWithConstraints(modifier) {
        // ends about where the titles begin
        val art = minOf(maxWidth * 1.25f, maxHeight - 350.dp).coerceAtLeast(maxWidth * 0.6f)
        val seam = (art / maxHeight.coerceAtLeast(1.dp)).coerceIn(0.3f, 0.9f)
        // the gaps shrink on a short phone so the art keeps its share
        val air = (maxHeight / 850.dp).coerceIn(0.4f, 1.15f)
        CoverBlur(song, seam)
        AnimatedVisibility(showsArt, enter = fadeIn(Motion.enter()), exit = fadeOut(Motion.exit())) {
            p.artwork(Modifier.fillMaxWidth().height(art).graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0.62f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
            })
        }
        CoverShade(song.artworkUrl, seam, showsArt)
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
            Grabber(state.videoLoading, p.onCollapse)
            AnimatedContent(
                targetState = p.view,
                transitionSpec = { fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit()) },
                label = "coverView",
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) { view ->
                Column(Modifier.fillMaxSize()) {
                    when (view) {
                        StyledView.NOW -> {
                            if (p.wideArt) p.artwork(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 20.dp, vertical = 12.dp))
                            else Spacer(Modifier.weight(1f))
                            Titles(p)
                        }
                        StyledView.LYRICS -> {
                            Strip(p, track = true) { LyricsTranslateKey() }
                            LyricsPane(state, p.onSeek, Modifier.weight(1f).fillMaxWidth(), compact = false, ink = Color.White)
                        }
                        StyledView.QUEUE -> {
                            Strip(p, track = false) { p.queueActions() }
                            if (state.skipButtons) QueueModes(p)
                            p.queue(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp))
                        }
                    }
                }
            }
            if (!song.isDjSpeech()) {
                Spacer(Modifier.height(12.dp * air))
                Timeline(p)
            }
            Spacer(Modifier.height(14.dp * air))
            Transport(p)
            Spacer(Modifier.height(29.dp * air))
            VolumeRow(p)
            Spacer(Modifier.height(15.dp * air))
            if (LocalUiPrefs.current.playerShowUtilities) BottomKeys(p)
            Spacer(Modifier.height(22.dp * air))
        }
    }
}

// the clock sits on the cover, so it stays white on a light theme too
@Composable
private fun WhiteSystemBars() {
    val view = LocalView.current
    val dark by rememberUpdatedState(LocalUiPrefs.current.useDarkTheme())
    DisposableEffect(view) {
        val bars = view.context.findActivity()?.window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            bars?.isAppearanceLightStatusBars = !dark
            bars?.isAppearanceLightNavigationBars = !dark
        }
    }
}

// the cover again under itself, upside down, so the blur carries on where the art ends
@Composable
private fun CoverBlur(song: Song, seam: Float) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return LyricsBackdrop(song)
    Column(Modifier.fillMaxSize().blur(70.dp, BlurredEdgeTreatment.Rectangle)) {
        Artwork(song.artworkUrl, song.accent, Modifier.fillMaxWidth().weight(seam), corner = 0.dp, decodeSize = 128)
        Artwork(song.artworkUrl, song.accent, Modifier.fillMaxWidth().weight(1f - seam).graphicsLayer { scaleY = -1f }, corner = 0.dp, decodeSize = 128)
    }
}

// darkens the lower half, more so on a pale cover; lyrics and the queue need it all the way up
@Composable
private fun CoverShade(artworkUrl: String, seam: Float, showsArt: Boolean) {
    val (top, bottom) = rememberBrightness(artworkUrl)
    val shade by animateFloatAsState(coverShade(bottom), Motion.state(MotionTokens.SLOW), label = "coverShade")
    val clock by animateFloatAsState((coverShade(top) * 0.8f).coerceAtLeast(0.28f), Motion.state(MotionTokens.SLOW), label = "clockShade")
    val cover by animateFloatAsState(if (showsArt) 0f else 1f, Motion.state(MotionTokens.STANDARD), label = "coverShadeUp")
    Box(Modifier.fillMaxSize().drawBehind {
        val deep = shade + (1f - shade) * 0.4f
        fun black(alpha: Float) = Color.Black.copy(alpha = lerp(alpha, deep, cover))
        drawRect(Brush.verticalGradient(0f to black(clock), 0.04f to black(clock), 0.16f to black(0f), seam * 0.6f to black(0f), seam * 0.95f to black(shade), 1f to black(deep)))
    })
}

// how much black keeps white text well over 4.5:1 on a cover this bright
internal fun coverShade(brightness: Float): Float = (1f - 0.42f / brightness.coerceAtLeast(0.01f)).coerceIn(0.2f, 0.58f)

// the brightest part of the cover behind the clock, and of its lower half behind the controls
@Composable
private fun rememberBrightness(artworkUrl: String): Pair<Float, Float> {
    val context = LocalContext.current
    val unknown = 0.7f to 0.7f
    return produceState(unknown, artworkUrl) {
        if (artworkUrl.isBlank()) return@produceState
        value = withContext(Dispatchers.IO) {
            val request = ImageRequest.Builder(context).data(artworkUrl).allowHardware(false).size(64).build()
            val cover = ((context.imageLoader.execute(request) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap ?: return@withContext unknown
            fun at(x: Float, y: Float): Int = cover.getPixel((x * cover.width).toInt(), (y * cover.height).toInt())
            brightest(0f, 0.15f, ::at) to maxOf(brightest(0.5f, 0.75f, ::at), brightest(0.75f, 1f, ::at))
        }
    }.value
}

private fun brightest(top: Float, bottom: Float, pixel: (Float, Float) -> Int): Float = (0 until 4).maxOf { quarter ->
    var sum = 0f
    for (row in 0 until 8) for (column in 0 until 8) {
        val at = pixel((quarter + (column + 0.5f) / 8) / 4, lerp(top, bottom, (row + 0.5f) / 8))
        sum += (0.299f * (at shr 16 and 0xFF) + 0.587f * (at shr 8 and 0xFF) + 0.114f * (at and 0xFF)) / 255f
    }
    sum / 64f
}

@Composable
private fun Grabber(loading: Boolean, onCollapse: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(28.dp), contentAlignment = Alignment.TopCenter) {
        val label = appString(R.string.text_collapse_9cf188)
        Box(Modifier.width(120.dp).fillMaxHeight().clickable(null, null, role = Role.Button, onClick = onCollapse)
            .semantics { contentDescription = label }.padding(top = 6.dp), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.size(56.dp, 5.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.45f)))
        }
        if (loading) CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 20.dp).size(18.dp), Color.White, 2.dp)
    }
}

@Composable
private fun Titles(p: PlayerParts) {
    val state = p.state
    val style = MaterialTheme.typography.headlineSmall
    Row(Modifier.fillMaxWidth().padding(start = Gutter, end = Gutter - 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            SongTitles(state.current, style, style.copy(fontWeight = FontWeight.Normal), p.openAlbum, p.openArtist, titleWeight = FontWeight.SemiBold)
        }
        if (LocalCanLike.current(state.current.id)) LikeHeart(state.current, p.onToggleLike, Modifier.size(48.dp).clip(CircleShape)) {
            Icon(if (state.isCurrentLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, appString(R.string.text_like_c7e02c),
                Modifier.size(26.dp).likePop(state.isCurrentLiked, state.current.id), Color.White)
        }
        p.moreMenu()
    }
}

// the small cover leads back to the big one
@Composable
private fun Strip(p: PlayerParts, track: Boolean, keys: @Composable RowScope.() -> Unit) {
    val song = p.state.current
    val back = appString(R.string.text_close_bbfa77)
    NowStrip(p, Modifier.padding(start = Gutter, end = Gutter - 12.dp), track, cover = {
        Artwork(song.artworkUrl, song.accent, Modifier.size(56.dp).clickable(onClickLabel = back, role = Role.Button) { p.onView(StyledView.NOW) }
            .semantics { contentDescription = back }, corner = 8.dp)
    }, keys = keys)
}

@Composable
private fun Timeline(p: PlayerParts) {
    val state = p.state
    val duration = state.durationSec
    val position = LocalPlaybackPosition.current.value
    val progress = if (duration > 0) (position / duration).coerceIn(0f, 1f) else 0f
    val thumb = rememberSeekThumb(state.current.id.hashCode(), progress)
    val elapsed = (thumb.held?.let { it * duration } ?: position).toInt()
    val style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum", letterSpacing = 0.sp)
    val ink = Color.White.copy(alpha = 0.7f)
    Column(Modifier.padding(horizontal = Gutter)) {
        p.comments()
        Box(Modifier.fillMaxWidth().height(60.dp)) {
            SeekSlider(thumb, progress, p.onSeek, Modifier.fillMaxWidth().height(44.dp), enabled = duration > 0, bar = { Bar(it, thumb.dragging) })
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(formatTime(elapsed), Modifier.weight(1f), ink, style = style, maxLines = 1)
                Quality(state.current, style, p.onOpenSignalPath)
                Text(
                    if (duration > 0) "\u2212" + formatTime(duration - elapsed) else appString(if (state.isLive) R.string.text_live_6990f0 else R.string.text_streaming_1e8325),
                    Modifier.weight(1f), ink, style = style, maxLines = 1, textAlign = TextAlign.End,
                )
            }
        }
    }
}

// bitrate, and whether it is lossless; everything else about the sound is behind it in the signal path
@Composable
private fun Quality(song: Song, style: TextStyle, onOpen: () -> Unit) {
    val format by (LocalContext.current.applicationContext as AuroraApplication).container.streamFormat.collectAsStateWithLifecycle()
    val played = format?.takeIf { it.mediaId == song.id }
    val kbps = song.bitrateKbps.takeIf { it > 0 } ?: played?.bitrateKbps?.takeIf { it > 0 }
    val label = listOfNotNull(
        kbps?.let { appString(R.string.text_kbps_f89f2e, it) },
        appString(R.string.text_lossless_32e74a).takeIf { isLossless(song.suffix, played?.codec) },
    ).joinToString(" · ")
    Text(
        label.ifEmpty { appString(R.string.text_signal_path_c3e29b) },
        Modifier.fillMaxHeight().clip(CircleShape).clickable(onClickLabel = appString(R.string.text_open_signal_path_29e042), role = Role.Button, onClick = onOpen)
            .padding(horizontal = 12.dp).wrapContentHeight(),
        Color.White.copy(alpha = 0.7f), style = style, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

// one flat bar for the song and the volume; it swells under the finger
@Composable
private fun Bar(level: Float, held: Boolean) {
    val height by animateDpAsState(if (held) 12.dp else 7.dp, Motion.state(), label = "bar")
    Box(Modifier.layout { bar, room ->
        // the slider keeps 2dp free at both ends for half of the thumb this one has not got
        val extra = 4.dp.roundToPx()
        val placed = bar.measure(room.copy(minWidth = room.maxWidth + extra, maxWidth = room.maxWidth + extra))
        layout(room.maxWidth, placed.height) { placed.place(-extra / 2, 0) }
    }.height(height).clip(CircleShape).background(Color.White.copy(alpha = 0.28f))) {
        Box(Modifier.fillMaxWidth(level.coerceIn(0f, 1f)).fillMaxHeight().background(Color.White.copy(alpha = if (held) 1f else 0.88f)))
    }
}

// shuffle and repeat at the ends, like the other layouts; a book has its skips there and the two sit with the queue
@Composable
private fun Transport(p: PlayerParts) {
    val state = p.state
    val skip = state.skipButtons
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        if (skip) TransportKey(Icons.Rounded.Replay10, appString(R.string.skip_back_seconds, LongForm.SKIP_SEC), 48.dp, 30.dp) { p.onSkip(-LongForm.SKIP_SEC) }
        else if (p.djControl != null || state.isMix) Spacer(Modifier.size(48.dp))
        else CollectionShuffle.from(state.shuffle, state.smartShuffle).let {
            ToggleKey(if (it == CollectionShuffle.SMART) it.icon else Icons.Rounded.Shuffle, appString(it.labelRes), state.shuffle, p.onToggleShuffle)
        }
        TransportKey(Icons.Rounded.FastRewind, appString(R.string.text_previous_50f942), 60.dp, 58.dp, p.onPrevious)
        val playPause = appString(R.string.text_play_pause_14a1d0)
        Box(Modifier.size(72.dp).clip(CircleShape).clickable(role = Role.Button, onClick = p.onTogglePlay).semantics { contentDescription = playPause },
            contentAlignment = Alignment.Center) {
            PlayPauseIcon(state.isPlaying, Color.White, Modifier.size(68.dp), Icons.Rounded.PlayArrow, SoftPause)
        }
        TransportKey(Icons.Rounded.FastForward, appString(R.string.text_next_bc9819), 60.dp, 58.dp, p.onNext)
        if (skip) TransportKey(Icons.Rounded.Forward10, appString(R.string.skip_forward_seconds, LongForm.SKIP_SEC), 48.dp, 30.dp) { p.onSkip(LongForm.SKIP_SEC) }
        else if (p.djControl != null) Spacer(Modifier.size(48.dp))
        else ToggleKey(repeatIcon(state), appString(R.string.text_repeat_659eba), state.repeat != RepeatMode.OFF, p.onCycleRepeat)
    }
}

@Composable
private fun TransportKey(icon: ImageVector, label: String, size: Dp, glyph: Dp, onClick: () -> Unit) =
    Box(Modifier.size(size).clip(CircleShape).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(glyph), Color.White)
    }

// the phone's media volume, or that of the device the music went to
@Composable
private fun VolumeRow(p: PlayerParts) {
    val remote = p.remoteVolume
    if (remote != null) {
        if (remote.steps > 0) VolumeSlider(remote.level, p.onRemoteVolume)
        return
    }
    val context = LocalContext.current.applicationContext
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    // a dac fed directly has its own volume, so this one would do nothing
    val route by (context as AuroraApplication).container.settingsStore.processingRoutes.observations.collectAsStateWithLifecycle()
    if (audio.isVolumeFixed || route.route.bypassesProcessing) return
    val steps = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var step by remember { mutableIntStateOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC)) }
    DisposableEffect(audio) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { step = audio.getStreamVolume(AudioManager.STREAM_MUSIC) }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter("android.media.VOLUME_CHANGED_ACTION"), ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    VolumeSlider(step / steps.toFloat()) { level ->
        val wanted = (level * steps).roundToInt()
        if (wanted != step) runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, wanted, 0) }
        step = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VolumeSlider(level: Float, onLevel: (Float) -> Unit) {
    // the phone has few steps, so the bar follows the finger until it is let go
    var dragged by remember { mutableStateOf<Float?>(null) }
    val shown by animateFloatAsState(dragged ?: level, if (dragged != null) snap() else Motion.enter(), label = "volume")
    // 1 while it gets louder, -1 while it gets quieter, 0 at rest
    var turn by remember { mutableIntStateOf(0) }
    var last by remember { mutableFloatStateOf(level) }
    LaunchedEffect(level) {
        turn = level.compareTo(last)
        last = level
        if (turn != 0) { delay(600); turn = 0 }
    }
    val quieter by animateFloatAsState(if (turn < 0) 1.25f else 1f, Motion.Pop, label = "quieter")
    val louder by animateFloatAsState(if (turn > 0) 1.25f else 1f, Motion.Pop, label = "louder")
    val label = appString(R.string.player_volume)
    val ink = Color.White.copy(alpha = 0.7f)
    Row(Modifier.fillMaxWidth().padding(horizontal = Gutter), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        // the glyph is mostly air, so its slot is only as wide as what it draws
        Box(Modifier.width(9.dp), Alignment.Center) { Icon(Icons.AutoMirrored.Rounded.VolumeMute, null, Modifier.requiredSize(18.dp).graphicsLayer { scaleX = quieter; scaleY = quieter }, ink) }
        Slider(
            value = dragged ?: level,
            onValueChange = { dragged = it; onLevel(it) },
            modifier = Modifier.weight(1f).height(44.dp).semantics { contentDescription = label },
            onValueChangeFinished = { dragged = null },
            thumb = {},
            track = { Bar(dragged ?: shown, dragged != null || turn != 0) },
        )
        Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, Modifier.size(18.dp).graphicsLayer { scaleX = louder; scaleY = louder }, ink)
    }
}

@Composable
private fun BottomKeys(p: PlayerParts) {
    val state = p.state
    Row(Modifier.fillMaxWidth().padding(horizontal = Gutter), Arrangement.SpaceAround, Alignment.CenterVertically) {
        ToggleKey(QuoteBubble, appString(R.string.text_lyrics_8670cb), p.view == StyledView.LYRICS) {
            p.onView(if (p.view == StyledView.LYRICS) StyledView.NOW else StyledView.LYRICS)
        }
        ToggleKey(Icons.Outlined.Speaker, appString(R.string.text_output_device_709178), false, p.onOpenOutput)
        p.onOpenRelated?.let { ExploreButton(state.current, it) { label, open -> ToggleKey(Icons.Outlined.Explore, label, false, open) } }
        if (p.hasQueue) Box {
            ToggleKey(Icons.AutoMirrored.Rounded.FormatListBulleted, appString(R.string.text_queue_d325fc), p.view == StyledView.QUEUE) {
                p.onView(if (p.view == StyledView.QUEUE) StyledView.NOW else StyledView.QUEUE)
            }
            // with the skips in their place, what is on still shows here
            val modes = if (!state.skipButtons) emptyList() else listOfNotNull(Icons.Rounded.Shuffle.takeIf { state.shuffle && !state.isMix }, repeatIcon(state).takeIf { state.repeat != RepeatMode.OFF })
            if (modes.isNotEmpty()) Row(Modifier.align(Alignment.TopEnd).clip(CircleShape).background(if (p.view == StyledView.QUEUE) Color.DarkGray else Color.White.copy(alpha = 0.3f)).padding(4.dp),
                Arrangement.spacedBy(3.dp)) {
                modes.forEach { Icon(it, null, Modifier.size(11.dp), Color.White) }
            }
        } else p.djControl?.invoke()
    }
}

@Composable
private fun ToggleKey(icon: ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    val fill by animateFloatAsState(if (on) 1f else 0f, Motion.state(), label = "toggleKey")
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { selected = on }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.85f * fill)), contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(24.dp), lerp(Color.White.copy(alpha = 0.8f), Color.Black.copy(alpha = 0.75f), fill))
        }
    }
}

private fun repeatIcon(state: PlayerUiState) = if (state.repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat

@Composable
private fun QueueModes(p: PlayerParts) {
    val state = p.state
    val shuffle = CollectionShuffle.from(state.shuffle, state.smartShuffle)
    Row(Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 10.dp), Arrangement.spacedBy(10.dp)) {
        if (!state.isMix) ModeKey(if (state.smartShuffle) shuffle.icon else Icons.Rounded.Shuffle, appString(if (state.smartShuffle) shuffle.labelRes else R.string.text_shuffle_5b772b), state.shuffle, p.onToggleShuffle)
        ModeKey(repeatIcon(state), appString(R.string.text_repeat_659eba), state.repeat != RepeatMode.OFF, p.onCycleRepeat)
    }
}

@Composable
private fun RowScope.ModeKey(icon: ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    val fill by animateFloatAsState(if (on) 1f else 0f, Motion.state(), label = "modeKey")
    val ink = lerp(Color.White, Color.Black.copy(alpha = 0.8f), fill)
    Row(
        Modifier.weight(1f).heightIn(min = 40.dp).clip(CircleShape).background(Color.White.copy(alpha = lerp(0.14f, 0.85f, fill)))
            .clickable(role = Role.Button, onClick = onClick).semantics { selected = on }.padding(horizontal = 12.dp, vertical = 8.dp),
        Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), ink)
        Text(label, color = ink, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val SoftPause by lazy {
    ImageVector.Builder("SoftPause", 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes("M7 5h2a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1h-2a1 1 0 0 1-1-1v-12a1 1 0 0 1 1-1zM15 5h2a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1h-2a1 1 0 0 1-1-1v-12a1 1 0 0 1 1-1z"),
            fill = SolidColor(Color.Black)).build()
}

private val QuoteBubble by lazy {
    ImageVector.Builder("QuoteBubble", 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes("M6.2 4h11.6a3 3 0 0 1 3 3v7.2a3 3 0 0 1-3 3h-6.2l-3.4 3.1a.5.5 0 0 1-.8-.4v-2.7h-1.2a3 3 0 0 1-3-3v-7.2a3 3 0 0 1 3-3z"),
            stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f, strokeLineJoin = StrokeJoin.Round)
        .addPath(addPathNodes("M9.3 8.3a1.5 1.5 0 1 0 .3 2.97c-.15.55-.5.95-1 1.25-.55.35-.15 1.05.4.8 1.3-.6 1.95-1.8 1.95-3.3 0-1-.7-1.72-1.65-1.72zM14.1 8.3a1.5 1.5 0 1 0 .3 2.97c-.15.55-.5.95-1 1.25-.55.35-.15 1.05.4.8 1.3-.6 1.95-1.8 1.95-3.3 0-1-.7-1.72-1.65-1.72z"),
            fill = SolidColor(Color.Black)).build()
}
