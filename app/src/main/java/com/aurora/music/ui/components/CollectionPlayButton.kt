package com.aurora.music.ui.components

import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.data.PageLayout
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.isCoverLook
import com.aurora.music.ui.theme.isPaperTheme
import com.aurora.music.ui.theme.look
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurora.music.ui.playing.PlayingBars
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.ui.playing.LocalQueuePlayback
import com.aurora.music.ui.components.glass.GlassButton
import com.aurora.music.ui.theme.GlassColors
import com.aurora.music.ui.theme.LocalGlassAmbient
import com.aurora.music.ui.theme.glassIsDark
import com.aurora.music.ui.theme.isGlassTheme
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
    // the other layouts play from an inverse button; cover keeps the accent
    val inverse = !isClassicLook() && !isCoverLook() && !isPaperTheme() && !iconOnly
    val fill = if (inverse) MaterialTheme.colorScheme.inverseSurface else accent
    val flat = !isClassicLook() || isLightsTheme()
    val ink = if (inverse) MaterialTheme.colorScheme.inverseOnSurface else if (accent == MaterialTheme.colorScheme.primary && isLightsTheme()) MaterialTheme.colorScheme.onPrimary else onAccent(accent)
    when {
        iconOnly -> Box(
            modifier.size(44.dp).paperClip(CircleShape).pressClickable(enabled, role = Role.Button, onClick = click)
                .semantics { contentDescription = text }.padding(8.dp),
        ) { PlayPauseIcon(playing, accent, Modifier.fillMaxSize()) }
        isGlassTheme() -> GlassButton(click, LocalGlassAmbient.current, modifier.alpha(if (enabled) 1f else .5f),
            surface = GlassColors.accent(accent, glassIsDark()), enabled = enabled,
            contentDescription = pause?.let { "$text, $it" }) {
            Row(Modifier.padding(horizontal = 22.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (nowPlaying) PlayingBars(ink, Modifier.size(20.dp), animated = true) else PlayPauseIcon(playing, ink, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = ink, maxLines = 1)
            }
        }
        else -> Row(
            modifier
                .paperClip(if (inverse && look() == PageLayout.CONSOLE) MaterialTheme.shapes.small else RoundedCornerShape(50))
                .pressClickable(enabled, onClickLabel = pause, role = Role.Button, onClick = click)
                .background(Brush.horizontalGradient(listOf(fill, if (flat) fill else accent.copy(alpha = 0.78f))))
                .padding(horizontal = 24.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (nowPlaying) PlayingBars(ink, Modifier.size(20.dp), animated = true) else PlayPauseIcon(playing, ink, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = if (isClassicLook()) FontWeight.Black else FontWeight.Bold, color = ink)
        }
    }
}
