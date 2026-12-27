package com.aurora.music.ui.playing

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.aurora.music.R
import com.aurora.music.localization.appString
import kotlinx.coroutines.delay
import kotlin.math.abs

private const val LANDING_MS = 1_500L

/** Where a seek slider stands on its own: under the finger, then where it was let go until playback is there. */
@Stable
internal class SeekThumb {
    private var dragged by mutableStateOf<Float?>(null)
    private var from = 0f
    var landing by mutableStateOf<Float?>(null)
        private set
    val dragging: Boolean get() = dragged != null

    /** Null while it follows playback. */
    val held: Float? get() = dragged ?: landing

    fun drag(to: Float) { dragged = to }

    /** The place to seek to; [progress] is where playback still is. */
    fun drop(progress: Float): Float? = dragged?.also { landing = it; from = progress; dragged = null }

    fun cancel() { dragged = null }

    fun follow(progress: Float) {
        val at = landing ?: return
        if (at == from || progress >= at - 0.002f && abs(progress - at) < abs(progress - from)) landing = null
    }

    fun settle() { landing = null }
}

@Composable
internal fun rememberSeekThumb(track: Any?, progress: Float): SeekThumb {
    val thumb = remember(track) { SeekThumb() }
    LaunchedEffect(thumb, progress) { thumb.follow(progress) }
    LaunchedEffect(thumb, thumb.landing) {
        if (thumb.landing != null) { delay(LANDING_MS); thumb.settle() }
    }
    return thumb
}

/** Seeks once, when the thumb is let go, instead of at every step on the way. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SeekSlider(
    thumb: SeekThumb,
    progress: Float,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String = appString(R.string.tablet_seek),
    colors: SliderColors = SliderDefaults.colors(),
    onDragging: (Boolean) -> Unit = {},
    // drawn instead of the thumb and track, given how far along it is
    bar: (@Composable (Float) -> Unit)? = null,
) {
    // the next song has a thumb of its own, which neither follows a drag that began before it nor seeks when that ends
    var grabbed by remember { mutableStateOf<SeekThumb?>(null) }
    val report by rememberUpdatedState(onDragging)
    LaunchedEffect(thumb, thumb.dragging) { report(thumb.dragging) }
    DisposableEffect(thumb) { onDispose { thumb.cancel(); report(false) } }
    val touch = remember { MutableInteractionSource() }
    Slider(
        value = (thumb.held ?: progress).coerceIn(0f, 1f),
        onValueChange = { to -> (grabbed ?: thumb.also { grabbed = it }).drag(to) },
        modifier = modifier.semantics { contentDescription = label },
        enabled = enabled,
        onValueChangeFinished = { if (grabbed === thumb) thumb.drop(progress)?.let(onSeek); grabbed = null },
        colors = colors,
        interactionSource = touch,
        thumb = { if (bar == null) SliderDefaults.Thumb(touch, colors = colors, enabled = enabled) },
        track = { if (bar == null) SliderDefaults.Track(it, colors = colors, enabled = enabled) else bar(it.value) },
    )
}
