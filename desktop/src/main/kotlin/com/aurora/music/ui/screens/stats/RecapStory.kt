package com.aurora.music.ui.screens.stats

import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.audio.DesktopPlaybackEngine
import com.aurora.music.desktop.audio.PlaybackEngine
import com.aurora.music.desktop.audio.RepeatMode
import com.aurora.music.desktop.audio.EnginePhase
import com.aurora.music.desktop.audio.availableDevice
import com.aurora.music.desktop.audio.defaultOutputBackend
import com.aurora.music.desktop.player.PausedForPreview
import com.aurora.music.desktop.player.PlayerController
import com.aurora.music.desktop.player.volumeGain
import com.aurora.music.desktop.ui.FilePickers
import com.aurora.music.desktop.ui.LocalDesktopContainer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import com.aurora.music.R
import com.aurora.music.data.*
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.LoadingState
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.OutlinedButton
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperSquare
import com.aurora.music.util.MotionTokens
import com.aurora.music.util.accentFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle as DateStyle
import java.util.Locale
import kotlin.math.roundToLong

private const val SLIDE_MS = 7_000

// player is the app's own; the story pauses it and resumes it afterwards when one is given
@Composable
fun RecapStoryDialog(window: RecapWindow, onDismiss: () -> Unit, onOpenStats: (() -> Unit)? = null, player: PlayerController? = null) {
    val container = LocalDesktopContainer.current
    val prefs by container.settingsStore.insightsPrefs.collectAsStateWithLifecycle<InsightsPrefs?>(initialValue = null)
    val story by produceState<Pair<List<StorySlide>, List<List<PlayEvent>>>?>(null, window, prefs) {
        val insights = prefs ?: return@produceState
        value = withContext(Dispatchers.Default) {
            val zone = ZoneId.systemDefault()
            val from = window.start.atStartOfDay(zone).toInstant().toEpochMilli()
            val plays = if (!insights.enabled) emptyList() else runCatching {
                container.listeningDetails.plays(from, window.end.atStartOfDay(zone).toInstant().toEpochMilli())
            }.getOrDefault(emptyList())
            val report = if (!insights.enabled) null else runCatching { Insights.build(plays, container.listeningDetails.firstArtistPlays(), from, zone) }.getOrNull()
            val history = container.playHistory.snapshot()
            val slides = RecapStories.build(history, window, report, insights.enabled && insights.places, zone = zone)
            slides to RecapStories.soundtrack(history, window, slides, plays, zone)
        }
    }
    val scope = rememberCoroutineScope()
    val soundtrack = remember {
        StorySoundtrack(scope, container::storySong, container::storyDevice, player?.volume ?: MutableStateFlow(1f)) {
            DesktopPlaybackEngine(resolver = container.streamResolver)
        }
    }
    // the music that was playing pauses for the story and carries on after it
    DisposableEffect(Unit) {
        val wasPlaying = player?.state?.value?.isPlaying == true
        val waiting = player?.let(::PausedForPreview)
        waiting?.hold()
        onDispose {
            soundtrack.close()
            waiting?.release(resume = wasPlaying)
        }
    }
    var status by remember { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val loaded = story
        when {
            loaded == null -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { LoadingState(Modifier.align(Alignment.Center)) }
            loaded.first.isEmpty() -> LaunchedEffect(Unit) { onDismiss() }
            else -> StoryPlayer(window, loaded.first, loaded.second, soundtrack, status, onDismiss, onOpenStats) { image ->
                val file = FilePickers.saveFile(appString(R.string.text_save_picture_ccdb19), "Aurora-story-${window.key.replace(':', '-')}.png") ?: return@StoryPlayer
                scope.launch {
                    status = withContext(Dispatchers.IO) {
                        runCatching { file.writeBytes(requireNotNull(Image.makeFromBitmap(image.asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)).bytes) }
                            .fold({ appString(R.string.text_picture_saved_32803b) }, { appString(R.string.text_could_not_save_picture_please_try_again_80043a) })
                    }
                }
            }
        }
    }
}

// one engine per song, queued at its start point before its slide comes up, so music starts with the slide;
// engines of their own, so story songs never touch the queue, the play history or scrobbling. They play on the
// device the listener chose and at the player's volume, which nothing else would apply to them
internal class StorySoundtrack(
    private val scope: CoroutineScope,
    private val lookup: suspend (PlayEvent) -> Song?,
    private val device: suspend () -> String?,
    private val volume: StateFlow<Float>,
    private val open: () -> PlaybackEngine,
) {
    private val engines = HashMap<String, PlaybackEngine>()
    private val levels = HashMap<PlaybackEngine, Float>()
    private val playing = HashSet<PlaybackEngine>()
    private val found = HashMap<String, Song>()
    private var job: Job? = null
    private var wanted: List<PlayEvent>? = null
    private var current: PlaybackEngine? = null
    var muted = false
        set(value) { field = value; engines.values.forEach { level(it, if (value || it !== current) 0f else 1f) } }

    init { scope.launch { volume.collect { engines.values.forEach { level(it, levels[it] ?: 0f) } } } }

    // starts inside the song rather than at its intro, and loops so a long story never runs out of music
    private suspend fun engineFor(song: Song): PlaybackEngine {
        engines[song.id]?.let { return it }
        val deviceId = device()
        // the story may have closed while its song was looked up
        currentCoroutineContext().ensureActive()
        return engines.getOrPut(song.id) {
            open().apply {
                setOutput(deviceId, exclusive = false)
                setVolume(0f)
                setRepeat(RepeatMode.ONE)
                setQueue(listOf(song), 0, song.durationSec * 400L, play = false)
            }
        }
    }

    // finds every slide's song up front and queues it
    fun warm(tracks: List<List<PlayEvent>>) {
        scope.launch { tracks.distinct().take(MAX_SONGS).forEach { list -> list.firstNotNullOfOrNull { find(it) }?.let { engineFor(it) } } }
    }

    // a slide sharing the playing song lets it run on
    fun play(candidates: List<PlayEvent>) {
        if (candidates.isEmpty() || candidates == wanted) return
        wanted = candidates
        job?.cancel()
        job = scope.launch {
            val song = candidates.firstNotNullOfOrNull { find(it) } ?: return@launch
            val next = engineFor(song)
            if (next === current && next in playing) return@launch
            val mark = next.state.value.positionMs
            next.play()
            playing += next
            // the song before keeps playing until this one's position moves, so a slide never falls silent between songs
            val ready = withTimeoutOrNull(15_000) {
                next.state.first { it.phase == EnginePhase.READY && it.playWhenReady && it.positionMs !in mark until mark + 200 }
            } ?: return@launch
            current = next
            if (song.durationSec <= 0 && ready.durationMs > 0 && ready.positionMs < 1_000) next.seekTo(ready.durationMs * 2 / 5)
            // fades out whatever else still sounds, a slide swiped past mid-fade included
            val others = playing.filter { it !== next }
            val from = others.associateWith { levels[it] ?: 0f }
            val start = levels[next] ?: 0f
            for (step in 1..16) {
                val t = step / 16f
                others.forEach { level(it, from.getValue(it) * (1 - t)) }
                level(next, if (muted) 0f else start + (1f - start) * t)
                delay(25)
            }
            others.forEach { it.pause(); playing -= it }
        }
    }

    private fun level(engine: PlaybackEngine, value: Float) {
        levels[engine] = value
        engine.setVolume(volumeGain(volume.value) * value)
    }

    private suspend fun find(play: PlayEvent): Song? = found[play.songId] ?: lookup(play)?.also { found[play.songId] = it }

    fun close() { job?.cancel(); engines.values.forEach { it.close() } }

    private companion object { const val MAX_SONGS = 6 }
}

// its own id first, then the same recording on the active source
private suspend fun DesktopContainer.storySong(play: PlayEvent): Song? = (if (isImportedSongId(play.songId)) null
    else runCatching { repository.songFor(play.songId) }.getOrNull())
    ?: repository.findOnActive(Song(play.songId, play.title, play.artist, play.album, play.artworkUrl, play.durationSec))

// the player falls back to the system's device by itself when the chosen one is unplugged, a new engine doesn't
private suspend fun DesktopContainer.storyDevice(): String? {
    val chosen = desktopSettings.output.first().deviceId
    return withContext(Dispatchers.IO) { defaultOutputBackend().availableDevice(chosen) }
}

// desktop windows have no system bars to recolour
@Composable
private fun SystemBarInk(darkIcons: Boolean) = Unit

// three colour moods the slides take turns in, all built from the theme accent
private enum class Tone { ACCENT, PAPER, INK }

private data class StoryColors(val bg: Color, val ink: Color, val accent: Color, val block: Color, val blockInk: Color)

private val PaperTone = Color(0xFFF2EFE6)
private val InkTone = Color(0xFF141414)
private val LocalStory = staticCompositionLocalOf { StoryColors(InkTone, PaperTone, PaperTone, PaperTone, InkTone) }

private fun inkOn(color: Color) = if (color.luminance() > .42f) InkTone else PaperTone

@Composable
private fun colorsFor(tone: Tone): StoryColors {
    val accent = MaterialTheme.colorScheme.primary
    return when (tone) {
        Tone.ACCENT -> inkOn(accent).let { StoryColors(accent, it, it, it, accent) }
        Tone.PAPER -> StoryColors(PaperTone, InkTone, if (accent.luminance() > .45f) lerp(accent, InkTone, .45f) else accent, InkTone,
            if (accent.luminance() < .2f) lerp(accent, PaperTone, .5f) else accent)
        Tone.INK -> (if (accent.luminance() < .25f) lerp(accent, PaperTone, .45f) else accent).let { StoryColors(InkTone, PaperTone, it, it, inkOn(it)) }
    }
}

private fun toneOf(slide: StorySlide): Tone = when (slide) {
    is StorySlide.Intro, is StorySlide.TopArtist, is StorySlide.Clock, is StorySlide.Places, is StorySlide.Outro -> Tone.ACCENT
    is StorySlide.Minutes, is StorySlide.Genres, is StorySlide.Discoveries, is StorySlide.Facts -> Tone.INK
    is StorySlide.Top -> when (slide.kind) { StoryTop.SONGS -> Tone.INK; StoryTop.ARTISTS -> Tone.ACCENT; StoryTop.ALBUMS -> Tone.PAPER }
    else -> Tone.PAPER
}

@Composable
private fun StoryPlayer(window: RecapWindow, slides: List<StorySlide>, tracks: List<List<PlayEvent>>, soundtrack: StorySoundtrack, status: String?,
    onClose: () -> Unit, onOpenStats: (() -> Unit)?, onSave: (ImageBitmap) -> Unit) {
    val pager = rememberPagerState { slides.size }
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    var paused by remember { mutableStateOf(false) }
    var replay by remember { mutableIntStateOf(0) }
    var timed by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val page = pager.settledPage
    var muted by remember { mutableStateOf(soundtrack.muted) }
    LaunchedEffect(tracks) { soundtrack.warm(tracks) }
    LaunchedEffect(page) { soundtrack.play(tracks.getOrNull(page).orEmpty()) }
    // the timer runs only while the story is open and nobody holds it, the last slide stays put
    LaunchedEffect(page, replay, paused) {
        if (timed != page to replay) { timed = page to replay; progress.snapTo(0f) }
        if (paused) return@LaunchedEffect
        progress.animateTo(1f, tween(((1f - progress.value) * SLIDE_MS).toInt().coerceAtLeast(1), easing = LinearEasing))
        if (page < slides.lastIndex) pager.animateScrollToPage(page + 1)
    }
    fun step(delta: Int) {
        val target = pager.currentPage + delta
        if (target in slides.indices) scope.launch { pager.animateScrollToPage(target) } else if (delta < 0) replay++
    }
    val ink by animateColorAsState(colorsFor(toneOf(slides[pager.currentPage])).ink, Motion.state(), label = "storyInk")
    SystemBarInk(colorsFor(toneOf(slides[pager.currentPage])).ink == InkTone)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Box(Modifier.fillMaxSize().background(colorsFor(toneOf(slides[page])).bg).focusRequester(focus).focusable().onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (event.key) {
            Key.DirectionLeft -> { step(-1); true }
            Key.DirectionRight, Key.Spacebar -> { step(1); true }
            Key.Escape -> { onClose(); true }
            else -> false
        }
    }) {
        Box(Modifier.fillMaxSize().pointerInput(slides.size) {
            // letting go of a slide that was held to read it is no tap
            var held = false
            detectTapGestures(
                onPress = {
                    held = false
                    val hold = scope.launch { delay(220); held = true; paused = true }
                    tryAwaitRelease()
                    hold.cancel()
                    paused = false
                },
                onTap = { if (held) held = false else step(if (it.x < size.width * .3f) -1 else 1) },
            )
        }) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { index ->
                val slide = slides[index]
                CompositionLocalProvider(LocalStory provides colorsFor(toneOf(slide))) {
                    StorySlideContent(window, slide, index == page, status, onOpenStats?.let { open -> { onClose(); open() } }, onSave) {
                        scope.launch { pager.scrollToPage(0) }
                        replay++
                    }
                }
            }
        }
        IconButton(onClick = { step(-1) }, Modifier.align(Alignment.CenterStart).padding(12.dp).background(colorsFor(toneOf(slides[pager.currentPage])).bg, CircleShape)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, appString(R.string.text_previous_50f942), tint = ink)
        }
        if (page < slides.lastIndex) IconButton(onClick = { step(1) }, Modifier.align(Alignment.CenterEnd).padding(12.dp).background(colorsFor(toneOf(slides[pager.currentPage])).bg, CircleShape)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, appString(R.string.text_next_bc9819), tint = ink)
        }
        Column(Modifier.fillMaxWidth().systemBarsPadding().padding(top = 8.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                slides.indices.forEach { i ->
                    Box(Modifier.weight(1f).fillMaxHeight().background(ink.copy(alpha = .25f)).drawBehind {
                        val filled = when { i < page -> 1f; i > page -> 0f; else -> progress.value }
                        drawRect(ink, size = size.copy(width = size.width * filled))
                    })
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(appString(R.string.text_aurora_eeee9b), Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Black,
                    letterSpacing = 3.sp, color = ink)
                IconButton(onClick = { muted = !muted; soundtrack.muted = muted }) {
                    Icon(if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        appString(if (muted) R.string.story_unmute else R.string.text_mute_0f0973), tint = ink)
                }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, appString(R.string.text_close_bbfa77), tint = ink) }
            }
        }
    }
}

// plays each time its slide settles, the first one included, and hides at once when the slide leaves
@Composable
private fun entrance(active: Boolean, delay: Int, duration: Int = MotionTokens.SLOW, easing: Easing = Motion.Emphasized): State<Float> {
    val value = remember { Animatable(0f) }
    LaunchedEffect(active) { if (active) value.animateTo(1f, tween(duration, delay, easing)) else value.snapTo(0f) }
    return value.asState()
}

@Composable
private fun Modifier.reveal(active: Boolean, order: Int): Modifier {
    val shown by entrance(active, 120 + order * 110)
    return graphicsLayer { alpha = shown; translationY = (1f - shown) * 36.dp.toPx() }
}

@Composable
private fun Modifier.wipe(active: Boolean, order: Int): Modifier {
    val shown by entrance(active, 80 + order * 110)
    return drawWithContent { clipRect(right = size.width * shown) { this@drawWithContent.drawContent() } }
}

@Composable
private fun grow(active: Boolean, order: Int = 0): State<Float> = entrance(active, 250 + order * 45, MotionTokens.SLOW * 2)

@Composable
private fun CountUp(value: Long, active: Boolean, modifier: Modifier = Modifier, size: TextUnit = 104.sp, color: Color = LocalStory.current.accent) {
    val shown by entrance(active, 250, 1_400, Motion.EaseOut)
    Text(NumberFormat.getIntegerInstance().format((value * shown).roundToLong()), modifier,
        style = MaterialTheme.typography.displayLarge.copy(fontSize = size, lineHeight = size, letterSpacing = (-2).sp),
        fontWeight = FontWeight.Black, color = color, maxLines = 1)
}

@Composable
private fun SlideFrame(eyebrow: String?, active: Boolean, decor: @Composable BoxScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(LocalStory.current.bg)) {
        decor()
        // scrolls only when a large font or a short window leaves no room
        BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(start = 80.dp, end = 80.dp, top = 72.dp, bottom = 40.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    eyebrow?.let { Label(it, active, 0) }
                    content()
                }
            }
        }
    }
}

// the highlighted box that labels a slide, wiped in from the left
@Composable
private fun Label(text: String, active: Boolean, order: Int, big: Boolean = false, spaced: Boolean = true, modifier: Modifier = Modifier) {
    val c = LocalStory.current
    Text(text,
        modifier.wipe(active, order).background(c.block).padding(horizontal = if (big) 14.dp else 10.dp, vertical = if (big) 6.dp else 4.dp),
        style = if (big) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Black,
        color = c.blockInk, letterSpacing = if (spaced) 1.5.sp else 0.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Big(text: String, active: Boolean, order: Int, size: TextUnit = 46.sp, color: Color = LocalStory.current.ink, modifier: Modifier = Modifier) =
    Text(text, modifier.reveal(active, order), style = MaterialTheme.typography.displayMedium.copy(fontSize = size, lineHeight = size * 1.05f, letterSpacing = (-.5).sp),
        fontWeight = FontWeight.Black, color = color, maxLines = 3, overflow = TextOverflow.Ellipsis)

@Composable
private fun Body(text: String, active: Boolean, order: Int, style: TextStyle = MaterialTheme.typography.titleMedium) =
    Text(text, Modifier.reveal(active, order), style = style, fontWeight = FontWeight.SemiBold, color = LocalStory.current.ink.copy(alpha = .82f))

// two loose ovals drawn around the slide, like pen on a poster
@Composable
private fun Ovals(color: Color, active: Boolean) {
    val t by entrance(active, 0, MotionTokens.SLOW * 3, Motion.EaseOut)
    Canvas(Modifier.fillMaxSize()) {
        val stroke = Stroke(1.5.dp.toPx())
        drawArc(color, 200f, 360f * t, false, Offset(-size.width * .35f, size.height * .27f), Size(size.width * 1.5f, size.height * .42f), style = stroke)
        drawArc(color, 20f, 360f * t, false, Offset(-size.width * .08f, size.height * .34f), Size(size.width * 1.4f, size.height * .33f), style = stroke)
    }
}

// staggered rows of tall keys that drop in from the top left
@Composable
private fun Keys(color: Color, active: Boolean, modifier: Modifier = Modifier.fillMaxSize(), key: Dp = 22.dp, row: Dp = 66.dp) {
    val t by entrance(active, 0, MotionTokens.SLOW * 2, LinearEasing)
    Canvas(modifier) {
        val w = key.toPx()
        val h = row.toPx()
        val rows = (size.height / h).toInt() + 1
        for (r in 0 until rows) {
            var x = if (r % 2 == 0) 0f else w
            while (x < size.width) {
                val p = ((t - (x / size.width + r.toFloat() / rows) * .3f) / .4f).coerceIn(0f, 1f)
                if (p > 0f) drawRect(color, Offset(x, r * h), Size(w, h * p))
                x += w * 2
            }
        }
    }
}

@Composable
private fun Stripes(a: Color, b: Color, active: Boolean, modifier: Modifier) {
    val t by entrance(active, 80, MotionTokens.SLOW * 2, LinearEasing)
    Canvas(modifier) {
        val w = 10.dp.toPx()
        var x = 0f
        var i = 0
        while (x < size.width) {
            val p = ((t - x / size.width * .5f) / .5f).coerceIn(0f, 1f)
            drawRect(if (i % 2 == 0) a else b, Offset(x, size.height * (1f - p)), Size(w * .55f, size.height * p))
            x += w
            i++
        }
    }
}

// artwork with an ink outline and a solid offset shadow block
@Composable
private fun Framed(url: String, seed: String, circle: Boolean, modifier: Modifier) {
    val c = LocalStory.current
    val shape = paperSquare(if (circle) CircleShape else RectangleShape)
    Box(modifier) {
        Box(Modifier.matchParentSize().offset(8.dp, 8.dp).background(c.block, shape))
        Artwork(url, accentFor(seed), Modifier.matchParentSize().border(3.dp, c.ink, shape), corner = if (circle) 400.dp else 0.dp)
    }
}

private fun day(date: LocalDate) = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
private fun percent(value: Int) = "$value%"
private fun hourLabel(h: Int) = "%02d:00".format(h)
private fun song(title: String, artist: String) = if (artist.isBlank()) title else "$title · $artist"

@Composable
private fun StorySlideContent(window: RecapWindow, slide: StorySlide, active: Boolean, status: String?, onOpenStats: (() -> Unit)?,
    onSave: (ImageBitmap) -> Unit, onReplay: () -> Unit) {
    val c = LocalStory.current
    val type = MaterialTheme.typography
    when (slide) {
        is StorySlide.Intro -> SlideFrame(null, active, decor = {
            Ovals(c.ink.copy(alpha = .6f), active)
            Keys(c.ink, active, Modifier.align(Alignment.BottomEnd).fillMaxWidth(.5f).height(198.dp))
        }) {
            Label(if (slide.inProgress) appString(R.string.story_so_far) else slide.window.period.label, active, 0)
            Big(slide.window.label, active, 1, 76.sp)
            Body(appString(if (slide.window.period == RecapPeriod.YEAR) R.string.story_intro_year else R.string.story_intro_month), active, 2, type.titleLarge)
        }
        is StorySlide.Minutes -> SlideFrame(appString(if (slide.minutes > 0) R.string.story_listened_for else R.string.story_played), active, decor = {
            Stripes(c.accent, c.ink, active, Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.2f))
        }) {
            CountUp(if (slide.minutes > 0) slide.minutes else slide.plays.toLong(), active, Modifier.reveal(active, 1))
            Big(appString(if (slide.minutes > 0) R.string.text_minutes_092f99 else R.string.text_plays_a6bc73), active, 2, 40.sp)
            Body(appString(R.string.story_plays_days, appPlural(R.plurals.play_count, slide.plays), appPlural(R.plurals.day_count, slide.activeDays)), active, 3)
            // a period before aurora was in use would make any comparison meaningless
            slide.previousMinutes?.takeIf { it * 4 >= slide.minutes }?.let { prev ->
                val change = ((slide.minutes - prev) * 100 / prev).toInt()
                val before = window.move(-1).label
                Label(when {
                    change >= 5 -> appString(R.string.story_more, change, before)
                    change <= -5 -> appString(R.string.story_less, -change, before)
                    else -> appString(R.string.story_same, before)
                }, active, 4, spaced = false)
            }
            if (slide.unknownTime > 0) Body(appString(R.string.history_import_stats_unknown), active, 5, type.bodySmall)
        }
        is StorySlide.TopSong -> SlideFrame(appString(R.string.story_top_song), active, decor = {
            Stripes(c.ink, c.accent, active, Modifier.align(Alignment.Center).offset(y = (-70).dp).fillMaxWidth().height(250.dp))
        }) {
            Framed(slide.song.artwork, slide.song.id.ifBlank { slide.song.name }, false,
                Modifier.reveal(active, 1).align(Alignment.CenterHorizontally).fillMaxWidth(.66f).widthIn(max = 300.dp).aspectRatio(1f))
            Spacer(Modifier.height(4.dp))
            Big(slide.song.name, active, 2, 40.sp)
            if (slide.song.artist.isNotBlank()) Body(slide.song.artist, active, 3, type.titleLarge)
            Label(appPlural(R.plurals.play_count, slide.song.plays) + " · " + listeningDuration(slide.song.millis), active, 4, spaced = false)
        }
        is StorySlide.TopArtist -> SlideFrame(appString(R.string.story_top_artist), active, decor = { Ovals(c.ink.copy(alpha = .6f), active) }) {
            Framed(slide.artist.artwork, slide.artist.id.ifBlank { slide.artist.name }, true,
                Modifier.reveal(active, 1).align(Alignment.CenterHorizontally).fillMaxWidth(.6f).widthIn(max = 280.dp).aspectRatio(1f))
            Spacer(Modifier.height(4.dp))
            Big(slide.artist.name, active, 2, 48.sp)
            Label(listOfNotNull(appPlural(R.plurals.play_count, slide.artist.plays),
                slide.percent.takeIf { it > 0 }?.let { appString(R.string.story_artist_share, it) }).joinToString(" · "), active, 3, spaced = false)
        }
        is StorySlide.Top -> SlideFrame(null, active, decor = { Keys(c.ink, active, Modifier.fillMaxSize().systemBarsPadding().padding(top = 66.dp)) }) { RankCard(slide, active) }
        is StorySlide.Months -> SlideFrame(appString(R.string.text_your_year_month_by_month_e19b5f), active, decor = {
            Keys(c.ink, active, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(66.dp))
        }) {
            Big(appString(R.string.story_months_best, Month.of(slide.best + 1).getDisplayName(DateStyle.FULL_STANDALONE, Locale.getDefault())), active, 1, 40.sp)
            Label(listeningDuration(slide.millis[slide.best]), active, 2, spaced = false)
            val max = slide.millis.max().coerceAtLeast(1)
            Row(Modifier.fillMaxWidth().height(210.dp).padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                slide.millis.forEachIndexed { i, ms ->
                    val height by grow(active, i)
                    val color = if (i == slide.best) c.accent else c.ink
                    Box(Modifier.weight(1f).fillMaxHeight().drawBehind {
                        val h = size.height * (ms.toFloat() / max).coerceAtLeast(.02f) * height
                        drawRect(color, Offset(0f, size.height - h), size.copy(height = h))
                    })
                }
            }
            Box(Modifier.fillMaxWidth().height(3.dp).background(c.ink))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                (1..12).forEach { m ->
                    Text(Month.of(m).getDisplayName(DateStyle.NARROW_STANDALONE, Locale.getDefault()), Modifier.weight(1f), style = type.labelMedium,
                        fontWeight = FontWeight.Black, color = c.ink, textAlign = TextAlign.Center, maxLines = 1)
                }
            }
        }
        is StorySlide.Genres -> SlideFrame(appString(R.string.story_genres), active, decor = {
            Stripes(c.accent, c.ink, active, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(110.dp))
        }) {
            val top = slide.genres.first().fraction.coerceAtLeast(.0001f)
            slide.genres.forEachIndexed { i, g ->
                val width by grow(active, i * 3)
                Row(Modifier.reveal(active, i + 1), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", Modifier.width(44.dp), style = type.displaySmall, fontWeight = FontWeight.Black, color = c.accent)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(g.label, style = if (i == 0) type.headlineMedium else type.titleLarge, fontWeight = FontWeight.Black, color = c.ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Box(Modifier.fillMaxWidth().height(12.dp).drawBehind { drawRect(c.accent, size = size.copy(width = size.width * g.fraction / top * width)) })
                    }
                    Text(percent((g.fraction * 100).toInt()), Modifier.padding(start = 12.dp), style = type.titleLarge, fontWeight = FontWeight.Black, color = c.ink)
                }
            }
        }
        is StorySlide.Clock -> SlideFrame(appString(R.string.text_listening_clock_ec2eb4), active, decor = { Ovals(c.ink.copy(alpha = .45f), active) }) {
            Big(appString(when (slide.part) {
                PartOfDay.MORNING -> R.string.story_part_morning
                PartOfDay.AFTERNOON -> R.string.story_part_afternoon
                PartOfDay.EVENING -> R.string.story_part_evening
                PartOfDay.NIGHT -> R.string.story_part_night
            }), active, 1, 44.sp)
            Body(appString(R.string.story_clock_body, slide.percent, hourLabel(slide.peakHour)), active, 2)
            RadialClock(slide.hourly, slide.peakHour, active, Modifier.padding(top = 8.dp).align(Alignment.CenterHorizontally).fillMaxWidth(.8f).widthIn(max = 320.dp).aspectRatio(1f))
        }
        is StorySlide.Streak -> SlideFrame(appString(R.string.story_streak), active, decor = { Ovals(c.ink.copy(alpha = .35f), active) }) {
            CountUp(slide.days.toLong(), active, Modifier.reveal(active, 1), 128.sp)
            Big(appString(R.string.story_streak_body), active, 2, 40.sp)
            Body(appString(R.string.story_streak_dates, day(slide.from), day(slide.to)), active, 3)
            DayGrid(slide.days, active)
        }
        is StorySlide.Discoveries -> SlideFrame(appString(R.string.story_discoveries), active, decor = { Ovals(c.ink.copy(alpha = .35f), active) }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                listOf(slide.artists to R.string.insights_new_artists, slide.songs to R.string.story_new_songs).forEachIndexed { i, (n, label) ->
                    Column(Modifier.weight(1f).reveal(active, i + 1)) {
                        CountUp(n.toLong(), active, size = 76.sp)
                        Text(appString(label), style = type.titleMedium, fontWeight = FontWeight.Black, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (slide.top.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy((-20).dp)) {
                    slide.top.forEachIndexed { i, r ->
                        Framed(r.artwork, r.id.ifBlank { r.name }, true, Modifier.reveal(active, i + 3).size(104.dp))
                    }
                }
                Body(appString(R.string.story_discoveries_top), active, 6, type.bodyMedium)
                slide.top.forEachIndexed { i, r ->
                    Row(Modifier.reveal(active, i + 7), verticalAlignment = Alignment.CenterVertically) {
                        Label(r.name, active, i + 7, spaced = false)
                        Text(appPlural(R.plurals.play_count, r.plays), Modifier.padding(start = 10.dp), style = type.bodyMedium, fontWeight = FontWeight.Bold,
                            color = c.ink.copy(alpha = .75f), maxLines = 1)
                    }
                }
            }
        }
        is StorySlide.Habits -> SlideFrame(appString(R.string.story_habits), active) {
            val tiles = listOfNotNull(slide.finished?.let { percent(it) to R.string.insights_finished }, slide.skipped?.let { percent(it) to R.string.insights_skipped },
                slide.shuffled?.let { percent(it) to R.string.insights_shuffled }, "${slide.sessions}" to R.string.insights_sessions)
            tiles.chunked(2).forEachIndexed { row, pair ->
                Row(Modifier.fillMaxWidth().reveal(active, row + 1).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEach { (value, label) ->
                        Column(Modifier.weight(1f).fillMaxHeight().border(3.dp, c.ink).padding(16.dp)) {
                            Text(value, style = type.displaySmall, fontWeight = FontWeight.Black, color = c.accent, maxLines = 1)
                            Text(appString(label), style = type.titleSmall, fontWeight = FontWeight.Bold, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            if (slide.longestSessionMinutes > 0) Body(appString(R.string.insights_longest_session, listeningDuration(slide.longestSessionMinutes * 60_000L)), active, 4)
            slide.badges.take(3).forEachIndexed { i, badge ->
                val (title, fact) = badgeText(badge)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Label(title, active, i + 5, spaced = false)
                    Body(fact, active, i + 5, type.bodySmall)
                }
            }
        }
        is StorySlide.Places -> SlideFrame(appString(R.string.story_places), active, decor = {
            Keys(c.ink, active, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(66.dp))
        }) {
            slide.zones.forEachIndexed { i, z ->
                val width by grow(active, i * 3)
                Column(Modifier.reveal(active, i + 1), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(zoneName(z.zone), Modifier.weight(1f), style = type.displaySmall, fontWeight = FontWeight.Black, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(percent((z.fraction * 100).toInt()), style = type.headlineMedium, fontWeight = FontWeight.Black, color = c.ink)
                    }
                    Box(Modifier.fillMaxWidth().height(16.dp).border(2.dp, c.ink).drawBehind { drawRect(c.ink, size = size.copy(width = size.width * z.fraction * width)) })
                    listOfNotNull(z.topArtist, z.topGenre).takeIf { it.isNotEmpty() }?.let {
                        Text(it.joinToString(" · "), style = type.titleSmall, fontWeight = FontWeight.Bold, color = c.ink.copy(alpha = .8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        is StorySlide.Facts -> SlideFrame(appString(R.string.story_facts), active, decor = {
            Stripes(c.accent, c.ink, active, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(90.dp))
        }) {
            slide.facts.forEachIndexed { i, fact ->
                Row(Modifier.reveal(active, i + 1).graphicsLayer { rotationZ = listOf(-1.8f, 1.4f, -.8f)[i % 3] }.fillMaxWidth().background(PaperTone).padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(42.dp).background(c.accent, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(when (fact) {
                            is FunFact.FirstPlay -> Icons.Filled.Flag
                            is FunFact.OnRepeat -> Icons.Filled.Repeat
                            is FunFact.BusiestDay -> Icons.Filled.Event
                            is FunFact.WholeDays -> Icons.Filled.Schedule
                        }, null, Modifier.size(24.dp), tint = inkOn(c.accent))
                    }
                    Text(factText(fact), Modifier.padding(start = 14.dp), style = if (slide.facts.size == 1) type.headlineSmall else type.titleMedium,
                        fontWeight = FontWeight.Bold, color = InkTone)
                }
            }
        }
        is StorySlide.Outro -> SlideFrame(appString(R.string.story_outro, slide.window.label), active) {
            val layer = rememberGraphicsLayer()
            val scope = rememberCoroutineScope()
            Box(Modifier.reveal(active, 1).drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
            }) { Poster(slide, active) }
            Spacer(Modifier.height(4.dp))
            Column(Modifier.reveal(active, 2).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { scope.launch { onSave(layer.toImageBitmap()) } }, Modifier.fillMaxWidth(), shape = RectangleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = c.block, contentColor = c.blockInk)) {
                    Text(appString(R.string.text_save_picture_ccdb19), fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (onOpenStats != null) OutlinedButton(onClick = onOpenStats, Modifier.fillMaxWidth(), shape = RectangleShape, border = BorderStroke(2.dp, c.ink),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = c.ink)) {
                    Text(appString(R.string.story_full_recap), fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            TextButton(onClick = onReplay, Modifier.reveal(active, 3).align(Alignment.CenterHorizontally), colors = ButtonDefaults.textButtonColors(contentColor = c.ink)) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
                Text(appString(R.string.story_replay), Modifier.padding(start = 6.dp), fontWeight = FontWeight.Black)
            }
            AnimatedVisibility(status != null, enter = fadeIn(Motion.enter()), exit = fadeOut(Motion.exit())) {
                Text(status.orEmpty(), style = type.bodyMedium, fontWeight = FontWeight.Bold, color = c.ink)
            }
        }
    }
}

@Composable
private fun RankCard(slide: StorySlide.Top, active: Boolean) {
    val card = colorsFor(Tone.PAPER).let { if (LocalStory.current.bg == PaperTone) it.copy(bg = Color.White) else it }
    val circle = slide.kind == StoryTop.ARTISTS
    val type = MaterialTheme.typography
    val shape = if (LocalUiPrefs.current.themeStyle == ThemeStyle.GLASS) RoundedCornerShape(28.dp) else RectangleShape
    fun sub(r: RecapRank) = if (slide.kind == StoryTop.ARTISTS || r.artist.isBlank()) appPlural(R.plurals.play_count, r.plays) else r.artist
    CompositionLocalProvider(LocalStory provides card) {
        Column(Modifier.reveal(active, 1).fillMaxWidth().paperClip(shape).background(card.bg).border(2.dp, card.ink, paperSquare(shape)).padding(vertical = 18.dp)) {
            Text(appString(when (slide.kind) {
                StoryTop.SONGS -> R.string.text_top_songs_ad7864
                StoryTop.ARTISTS -> R.string.text_top_artists_4920f8
                StoryTop.ALBUMS -> R.string.text_top_albums_4dfdc0
            }), Modifier.fillMaxWidth().padding(horizontal = 16.dp), style = type.headlineSmall, fontWeight = FontWeight.Black, color = card.ink, textAlign = TextAlign.Center)
            val lead = slide.items.first()
            Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 18.dp, start = 16.dp, end = 16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Framed(lead.artwork, lead.id.ifBlank { lead.name }, circle, Modifier.reveal(active, 2).size(124.dp))
                Spacer(Modifier.height(2.dp))
                Label(lead.name, active, 3, big = true, spaced = false)
                Text(sub(lead), style = type.titleSmall, fontWeight = FontWeight.Bold, color = card.ink.copy(alpha = .75f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            slide.items.drop(1).forEachIndexed { i, r ->
                Box(Modifier.fillMaxWidth().height(2.dp).background(card.ink))
                Row(Modifier.reveal(active, i + 4).fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("#${i + 2}", Modifier.width(44.dp), style = type.titleMedium, fontWeight = FontWeight.Black, color = card.ink)
                    Artwork(r.artwork, accentFor(r.id.ifBlank { r.name }), Modifier.size(42.dp).border(2.dp, card.ink, paperSquare(if (circle) CircleShape else RectangleShape)),
                        corner = if (circle) 42.dp else 0.dp)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(r.name, style = type.titleMedium, fontWeight = FontWeight.Black, color = card.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(sub(r), style = type.bodySmall, fontWeight = FontWeight.SemiBold, color = card.ink.copy(alpha = .7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

// the card that is saved as a picture, so it paints its own background
@Composable
private fun Poster(slide: StorySlide.Outro, active: Boolean) {
    val outer = colorsFor(Tone.ACCENT)
    val card = colorsFor(Tone.PAPER)
    val type = MaterialTheme.typography
    Box(Modifier.fillMaxWidth().background(outer.bg)) {
        Keys(outer.ink, active, Modifier.matchParentSize())
        Column(Modifier.padding(24.dp).fillMaxWidth().background(card.bg).border(2.dp, card.ink).padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(appString(R.string.recap_share_title, slide.window.period.label), style = type.labelMedium, letterSpacing = 2.sp, fontWeight = FontWeight.Black,
                color = card.ink.copy(alpha = .7f))
            Text(slide.window.label, style = type.headlineMedium, fontWeight = FontWeight.Black, color = card.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(NumberFormat.getIntegerInstance().format(slide.minutes), Modifier.padding(top = 6.dp),
                style = type.displayLarge.copy(fontSize = 64.sp, lineHeight = 64.sp, letterSpacing = (-2).sp), fontWeight = FontWeight.Black, color = card.accent, maxLines = 1)
            Text(appString(R.string.text_minutes_092f99) + " · " + appPlural(R.plurals.play_count, slide.plays), style = type.titleSmall, fontWeight = FontWeight.Bold,
                color = card.ink.copy(alpha = .8f))
            Spacer(Modifier.height(8.dp))
            listOfNotNull(slide.artist?.let { appString(R.string.insights_top_artist) to it.name }, slide.song?.let { appString(R.string.story_card_song) to song(it.name, it.artist) },
                slide.genre?.let { appString(R.string.story_card_genre) to it }).forEach { (label, value) ->
                Box(Modifier.fillMaxWidth().height(2.dp).background(card.ink))
                Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.width(104.dp), style = type.labelSmall, letterSpacing = 1.sp, fontWeight = FontWeight.Black,
                        color = card.ink.copy(alpha = .7f), maxLines = 2)
                    Text(value, Modifier.weight(1f), style = type.titleMedium, fontWeight = FontWeight.Black, color = card.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// one square per day of the streak, a week per column
@Composable
private fun DayGrid(days: Int, active: Boolean) {
    val c = LocalStory.current
    val t by entrance(active, 350, MotionTokens.SLOW * 2, LinearEasing)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (days + 6) / 7
        val cell = minOf(22.dp, maxWidth / columns)
        Canvas(Modifier.width(cell * columns).height(cell * 7)) {
            val s = cell.toPx()
            val gap = s * .2f
            val shown = (days * t).toInt()
            for (i in 0 until shown) drawRect(if (i == days - 1) c.accent else c.ink, Offset(i / 7 * s, i % 7 * s), Size(s - gap, s - gap))
        }
    }
}

@Composable
private fun RadialClock(hourly: List<Long>, peak: Int, active: Boolean, modifier: Modifier) {
    val progress by grow(active)
    val c = LocalStory.current
    val max = hourly.max().coerceAtLeast(1)
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2
            val inner = r * .36f
            drawCircle(c.ink, inner * .86f, style = Stroke(2.dp.toPx()))
            for (h in 0 until 24) {
                val angle = Math.toRadians(h * 15.0 - 90)
                val dir = Offset(kotlin.math.cos(angle).toFloat(), kotlin.math.sin(angle).toFloat())
                val length = (r - inner) * (hourly[h].toFloat() / max) * progress
                val start = center + dir * inner
                val color = when { h == peak -> c.ink; hourly[h] > 0 -> c.ink.copy(alpha = .55f); else -> c.ink.copy(alpha = .18f) }
                drawLine(color, start, start + dir * length.coerceAtLeast(r * .015f), strokeWidth = r * .08f, cap = StrokeCap.Butt)
            }
        }
        Text(hourLabel(peak), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = c.ink)
    }
}

private fun factText(fact: FunFact): String = when (fact) {
    is FunFact.FirstPlay -> appString(R.string.story_fact_first, song(fact.title, fact.artist), day(fact.day))
    is FunFact.OnRepeat -> appString(R.string.story_fact_repeat, song(fact.title, fact.artist), fact.plays, day(fact.day))
    is FunFact.BusiestDay -> appString(R.string.story_fact_busiest, day(fact.day), listeningDuration(fact.minutes * 60_000))
    is FunFact.WholeDays -> appString(R.string.story_fact_days, appPlural(R.plurals.day_count, fact.days.toInt()))
}
