package com.aurora.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.ui.playing.PlayingBars
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.ui.playing.LocalQueuePlayback
import com.aurora.music.ui.theme.onAccent
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.pressClickable

// a collection header's play button; on the page whose queue is playing it pauses and resumes instead of starting over
@Composable
fun CollectionPlayButton(
    origin: String?,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Color = MaterialTheme.colorScheme.primary,
    label: String = appString(R.string.text_play_5d12bd),
    iconOnly: Boolean = false,
    showNowPlaying: Boolean = false,
) {
    val queue = LocalQueuePlayback.current
    val here = origin != null && origin == queue.origin
    val playing = here && queue.playing
    val click = if (here && !showNowPlaying) queue.toggle else onPlay
    val nowPlaying = playing && showNowPlaying
    val text = when {
        nowPlaying -> appString(R.string.tablet_now_playing)
        playing -> appString(R.string.text_pause_781961)
        else -> label
    }
    val pause = if (nowPlaying) appString(R.string.text_pause_781961) else null
    if (iconOnly) {
        FilledIconButton(onClick = click, enabled = enabled, modifier = modifier.pointerHoverIcon(PointerIcon.Hand).semantics { contentDescription = text }) {
            PlayPauseIcon(playing, LocalContentColor.current, Modifier.size(24.dp))
        }
        return
    }
    val lights = isLightsTheme()
    val ink = if (lights) MaterialTheme.colorScheme.onPrimary else onAccent(accent)
    Row(
        modifier
            .paperClip(RoundedCornerShape(50))
            .pressClickable(enabled, onClickLabel = pause, role = Role.Button, onClick = click)
            .then(if (lights) Modifier.background(MaterialTheme.colorScheme.primary) else Modifier.background(Brush.horizontalGradient(listOf(accent, accent.copy(alpha = 0.78f)))))
            .pointerHoverIcon(PointerIcon.Hand)
            .then(if (lights) Modifier.padding(start = 18.dp, end = 22.dp, top = 11.dp, bottom = 11.dp) else Modifier.padding(horizontal = 28.dp, vertical = 13.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (nowPlaying) PlayingBars(ink, Modifier.size(20.dp)) else PlayPauseIcon(playing, ink, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Black, color = ink)
    }
}
