package com.aurora.music.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.MiniProgress
import com.aurora.music.data.MiniStyle
import com.aurora.music.data.TabletSetting
import com.aurora.music.data.UiPrefs
import com.aurora.music.desktop.player.PlayerUiState
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.ui.layout.LocalWindowLayout
import com.aurora.music.ui.lights.LightsSeek
import com.aurora.music.ui.screens.player.PlayerPane
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.paperClip

// the dock takes the whole width with the lights as its timeline, unless they or its progress are off or a thick bar is chosen
internal fun UiPrefs.lightsTimeline(): Boolean = lights.inMiniPlayer && miniProgress == MiniProgress.LINE

// how high the keys stand on their hill
@Composable
internal fun lightsKeysHeight(): Dp = LocalUiPrefs.current.let { ui ->
    (when (ui.miniStyle) { MiniStyle.COMPACT -> 64.dp; MiniStyle.PROMINENT -> 94.dp; else -> 76.dp }) * (ui.tabletDockScale / TabletSetting.DOCK.default)
}

// room beside the line for the times, in the size the words have
@Composable
internal fun lightsInset(base: Dp): Dp = base * LocalUiPrefs.current.fontScale.coerceIn(1f, 1.6f)

// a song without a known length has lights that can't be moved
@Composable
internal fun LightsTimeline(state: PlayerUiState, onSeek: (Float) -> Unit, height: Dp, inset: Dp, modifier: Modifier = Modifier, times: @Composable BoxScope.(elapsed: String, total: String) -> Unit) {
    val duration = state.durationSec
    val seed = state.current.id.hashCode()
    // the line runs from left to right in every language, and its times with it
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(modifier.fillMaxWidth()) {
            if (duration > 0) LightsSeek(state.progress, onSeek, seed = seed, height = height, inset = inset, durationSec = duration, playing = state.isPlaying) { held ->
                times(formatTime(held?.let { (it * duration).toInt() } ?: state.positionSec.toInt()), formatTime(duration))
            } else {
                LightsSeek(1f, null, seed = seed, height = height, inset = inset, playing = state.isPlaying)
                times(formatTime(state.positionSec), appString(if (state.isLive) R.string.text_live_6990f0 else R.string.text_streaming_1e8325))
            }
        }
    }
}

// what the file is, in as few words as say it
internal fun soundFormat(song: Song): String = listOfNotNull(
    song.suffix.uppercase().takeIf { it.isNotBlank() },
    song.sampleRateHz.takeIf { it > 0 }?.let { appString(R.string.text_1f_khz_92ed69, it / 1000f).replace(Regex("[.,]0(?!\\d)"), "") },
    song.bitDepth.takeIf { it > 0 }?.let { appString(R.string.text_bit_fd7850, it) },
).joinToString(" ")

@Composable
internal fun SignalPathLink(onOpen: () -> Unit, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier.paperClip(MaterialTheme.shapes.small).clickable(onClickLabel = appString(R.string.text_open_signal_path_29e042), role = Role.Button, onClick = onOpen)
            .pointerHoverIcon(PointerIcon.Hand).padding(start = 8.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(appString(R.string.text_signal_path_c3e29b), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = color, modifier = Modifier.size(18.dp))
    }
}

@Composable
internal fun LightsDock(
    djMode: Boolean, state: PlayerUiState, openPane: PlayerPane?, volume: Float,
    onExpand: () -> Unit, onTogglePlay: () -> Unit, onPrevious: () -> Unit, onNext: () -> Unit, onSeek: (Float) -> Unit,
    onToggleLike: () -> Unit, onToggleShuffle: () -> Unit, onCycleRepeat: () -> Unit, onVolumeChange: (Float) -> Unit,
    onToggleMute: () -> Unit, onOpenOutput: () -> Unit, onPane: (PlayerPane) -> Unit, modifier: Modifier, onOpenArtist: (() -> Unit)?, onFullscreen: () -> Unit, onOpenSignalPath: (() -> Unit)?,
) {
    val song = state.current
    val ui = LocalUiPrefs.current
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val scale = ui.tabletDockScale / TabletSetting.DOCK.default
    val keys = lightsKeysHeight()
    val low = LocalWindowLayout.current.heightDp in 1 until 700
    BoxWithConstraints(modifier.fillMaxWidth().lightsFoot(keys)) {
        val room = maxWidth
        val showExpand = room >= 1400.dp
        val volumeWidth = if (room >= 1100.dp) 112.dp else 96.dp
        val center = if (state.repeatLeftOn) 312.dp else 288.dp
        val side = (room - 32.dp - center) / 2
        // the icons at the end keep their place, the words before them come with the room
        val spare = side - DockButton * (if (showExpand) 5 else 4) - volumeWidth
        val words = ui.fontScale.coerceAtLeast(1f)
        Column {
            LightsTimeline(state, onSeek, if (low) 60.dp else 78.dp, lightsInset(72.dp), Modifier.padding(bottom = if (low) 0.dp else 2.dp)) { elapsed, total ->
                Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(34.dp).padding(horizontal = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    val digits = type.labelLarge.copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.Medium)
                    Text(elapsed, style = digits, color = colors.onSurface, maxLines = 1)
                    Text(total, style = digits, color = colors.onSurface, maxLines = 1)
                }
            }
            Row(Modifier.fillMaxWidth().height(keys).padding(start = 12.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    DockTrack(state, onExpand, onOpenArtist, Modifier.weight(1f, fill = false), MaterialTheme.shapes.small) {
                        Artwork(song.artworkUrl, song.accent, Modifier.size((when (ui.miniStyle) { MiniStyle.COMPACT -> 40.dp; MiniStyle.PROMINENT -> 64.dp; else -> 48.dp }) * scale), corner = 8.dp)
                    }
                    if (ui.miniStyle != MiniStyle.COMPACT) DockLike(state, onToggleLike)
                }
                DockTransport(djMode, state, onTogglePlay, onPrevious, onNext, onSeek, onToggleShuffle, onCycleRepeat, playSize = 56.dp)
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    if (onOpenSignalPath != null && state.hasTrack && spare >= 124.dp * words) {
                        val format = soundFormat(song)
                        if (format.isNotEmpty() && spare >= 270.dp * words) Text(format, style = type.labelLarge, fontWeight = FontWeight.Normal, color = colors.onSurfaceVariant, maxLines = 1)
                        SignalPathLink(onOpenSignalPath, colors.secondary, Modifier.padding(horizontal = 4.dp))
                    }
                    PaneToggle(PlayerPane.LYRICS, Icons.Filled.Lyrics, openPane == PlayerPane.LYRICS) { onPane(PlayerPane.LYRICS) }
                    if (!djMode) PaneToggle(PlayerPane.QUEUE, Icons.AutoMirrored.Filled.QueueMusic, openPane == PlayerPane.QUEUE) { onPane(PlayerPane.QUEUE) }
                    if (room >= 760.dp) {
                        IconButton(onClick = onOpenOutput) { Icon(Icons.Filled.Speaker, appString(R.string.text_output_device_709178), tint = colors.onSurfaceVariant) }
                        VolumeControl(volume, onVolumeChange, onToggleMute, volumeWidth, fill = colors.onSurface)
                    }
                    if (showExpand) IconButton(onClick = onFullscreen) { Icon(Icons.Filled.OpenInFull, appString(R.string.player_fullscreen), tint = colors.onSurfaceVariant) }
                }
            }
        }
    }
}
