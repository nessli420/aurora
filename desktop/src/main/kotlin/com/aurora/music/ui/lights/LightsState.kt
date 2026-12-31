package com.aurora.music.ui.lights

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.lights.LightsClock
import com.aurora.music.lights.LightsColorSource
import com.aurora.music.lights.LightsColors
import com.aurora.music.lights.LightsPalette
import com.aurora.music.lights.LightsPrefs
import com.aurora.music.lights.LightsScheme
import com.aurora.music.lights.LightsSong
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.util.rememberCoverTones
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlin.math.sin

// what the lights know about the music, their colours and the one loop that moves them all
@Stable
class LightsState {
    // the playing song's cover and seed, see LightsPlaying
    var cover by mutableStateOf("")
        internal set
    var song by mutableIntStateOf(0)
        internal set
    var playing by mutableStateOf(false)
        internal set
    // what the lights are drawn with; changes many times while one song fades into the next, so read it while drawing
    var scheme by mutableStateOf<LightsScheme?>(null)
        internal set
    internal var still by mutableStateOf(false)
    internal val sky = LightsPulse()

    private val pulses = ArrayList<LightsPulse>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val bands = FloatArray(LightsClock.BANDS)
    private var heard = 0.0
    private var painter: RayPainter? = null

    internal fun painter(of: LightsScheme): RayPainter = painter?.takeIf { it.scheme === of || it.scheme == of } ?: RayPainter(of).also { painter = it }

    internal fun watch(pulse: LightsPulse) { if (pulse.watchers++ == 0) pulses += pulse; nudge() }
    internal fun leave(pulse: LightsPulse) { if (--pulse.watchers == 0) pulses -= pulse }
    // something changed, so a resting loop has to look again
    internal fun nudge() { wake.trySend(Unit) }

    internal suspend fun run() {
        nudge()
        for (it in wake) {
            val pace = LightsPace()
            var more = true
            while (more) {
                withFrameNanos { now -> pace.frame(now)?.let { more = beat(it) } }
                if (more) delay(pace.wait)
            }
        }
    }

    // moves everything that is watched; false when nothing moves any more
    private fun beat(seconds: Float): Boolean {
        if (playing) heard += seconds.coerceAtMost(.1f)
        for (b in bands.indices) bands[b] = level(b)
        var more = false
        for (i in pulses.indices) if (pulses[i].step(seconds, still, bands)) more = true
        return more
    }

    // no analysis of the sound, that would cost battery: soft swells, slower in the bass
    private fun level(b: Int): Float = (.5 + .27 * sin(heard * (1.1 + b * .55) + b * 2.4) + .2 * sin(heard * (2.7 + b * .8) + b * 5.1)).toFloat()
}

// about thirty steps a second on every screen, and hardly a frame that is asked for in vain: on desktop each of those paints the window
internal class LightsPace {
    private var last = 0L
    private var pause = PAUSE
    // milliseconds until the next frame is worth asking for
    var wait = PAUSE
        private set

    // seconds since the last step, or null when it is too early for another
    fun frame(now: Long): Float? {
        val gone = if (last == 0L) 0L else now - last
        if (last != 0L && gone < FRAME) {
            // so little can't be slept through on time, so the next frame is asked for at once
            wait = if (FRAME - gone > SOON) (FRAME - gone) / 1_000_000 + 1 else 0
            pause = (pause + 2).coerceAtMost(FRAME / 1_000_000)
            return null
        }
        if (gone > LATE) pause = SHORT
        wait = pause
        last = now
        return gone / 1e9f
    }

    private companion object {
        // windows wakes a sleeper only every 15.6 ms, so two of those have to be enough
        const val FRAME = 30_000_000L
        const val LATE = 45_000_000L
        const val SOON = 6_000_000L
        const val PAUSE = 24L
        const val SHORT = 16L
    }
}

// one picture's clock; frame is read while drawing, so a step draws that picture again and nothing else
@Stable
internal class LightsPulse {
    val clock = LightsClock().apply { rest() }
    var frame by mutableIntStateOf(0)
        private set
    var watchers = 0
    var song = 0
    var place = 0f
    var playing = false
    var prefs = LightsPrefs()

    fun step(seconds: Float, still: Boolean, bands: FloatArray): Boolean {
        clock.song(song)
        if (still) clock.rest(place) else clock.step(seconds, playing, place, prefs, bands = bands)
        frame++
        return !clock.still
    }

    // where a picture starts from, before its first frame
    fun start(song: Int, place: Float) { this.song = song; this.place = place; clock.song(song); clock.rest(place) }
}

val LocalLights = staticCompositionLocalOf { LightsState() }

// false while something covers the lights, such as the open player over home
val LocalLightsShown = staticCompositionLocalOf<() -> Boolean> { { true } }

// true draws one still picture wherever this is provided, null asks the system
val LocalLightsStill = staticCompositionLocalOf<Boolean?> { null }

// called once in each app's root, inside AuroraTheme: what plays decides the folds, the movement and the colours from the cover
@Composable
fun LightsPlaying(songId: String, coverUrl: String, playing: Boolean) {
    val state = LocalLights.current
    SideEffect { state.song = LightsSong.seed(songId); state.cover = coverUrl; state.playing = playing; state.nudge() }
}

// the theme's colours now, and the loop; the result changes in a few steps, the drawings follow smoothly
@Composable
internal fun rememberLightsScheme(state: LightsState, prefs: LightsPrefs, dark: Boolean, amoled: Boolean): LightsScheme {
    val target = lightsTarget(prefs, state.cover, dark, amoled)
    var shown by remember { mutableStateOf(target) }
    remember(target.dark) { if (state.scheme?.dark != target.dark) state.scheme = target }
    val still = LocalLightsStill.current ?: rememberLightsStill()
    val awake = rememberLightsAwake()
    SideEffect { state.still = still; state.nudge() }
    LaunchedEffect(state, awake) { if (awake) state.run() }
    LaunchedEffect(state, target) {
        val from = state.scheme ?: target
        if (from.dark == target.dark && from != target && !still) {
            var drawn = 0
            animate(0f, 1f, animationSpec = tween(FADE, easing = LinearEasing)) { k, _ ->
                val step = (k * DRAWN_STEPS).toInt()
                if (step > drawn && step < DRAWN_STEPS) {
                    state.scheme = from.toward(target, k)
                    if (step / (DRAWN_STEPS / THEME_STEPS) > drawn / (DRAWN_STEPS / THEME_STEPS)) shown = state.scheme!!
                    drawn = step
                }
            }
        }
        state.scheme = target
        shown = target
    }
    // day and night never mix, their inks would be unreadable on each other
    return if (shown.dark == target.dark) shown else target
}

@Composable
internal fun lightsTarget(prefs: LightsPrefs, cover: String, dark: Boolean, amoled: Boolean): LightsScheme {
    val tones = if (prefs.colorSource == LightsColorSource.COVER && cover.isNotBlank()) rememberCoverTones(cover).value else NO_TONES
    return remember(prefs.colorSource, prefs.palette, prefs.ownMain, prefs.ownSecond, dark, amoled, tones) { LightsColors.scheme(prefs, dark, amoled, tones) }
}

// for what is dark while the app is light: the chosen colours too, and the default palette outside the northern lights theme
@Composable
internal fun plainScheme(state: LightsState, dark: Boolean): LightsScheme {
    val prefs = LocalUiPrefs.current
    if (prefs.themeStyle != ThemeStyle.LIGHTS) return remember(dark) { LightsColors.palette(LightsPalette.AURORA, dark) }
    return lightsTarget(prefs.lights, state.cover, dark, dark && prefs.themeMode == ThemeMode.AMOLED)
}

// keeps a picture's clock going while it is on screen
@Composable
internal fun Watch(state: LightsState, pulse: LightsPulse, onScreen: Boolean) {
    val shown = LocalLightsShown.current
    val seen = onScreen && shown()
    DisposableEffect(state, pulse, seen) {
        if (seen) state.watch(pulse)
        onDispose { if (seen) state.leave(pulse) }
    }
}

private val NO_TONES = IntArray(0)
private const val FADE = 600
private const val DRAWN_STEPS = 18
// the whole app takes new colours in each of these
private const val THEME_STEPS = 3
