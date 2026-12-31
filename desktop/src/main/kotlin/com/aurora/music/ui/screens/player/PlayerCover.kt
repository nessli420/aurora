package com.aurora.music.ui.screens.player

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import com.aurora.music.ui.explore.ExploreButton
import com.aurora.music.ui.playing.cover
import com.aurora.music.ui.theme.solidColors
import com.aurora.music.ui.theme.LocalSolidColors
import com.aurora.music.ui.theme.playerColorScheme
import androidx.compose.ui.graphics.luminance
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.LocalPlatformContext
import com.aurora.music.R
import com.aurora.music.data.isLossless
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.playing.SeekSlider
import com.aurora.music.ui.playing.rememberSeekThumb
import com.aurora.music.ui.components.nightSkyTop
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.util.MotionTokens
import com.aurora.music.util.artworkPalette
import com.aurora.music.ui.components.formatTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Quiet = Color.White.copy(alpha = 0.78f)
private val ControlsWidth = 400.dp
private val ControlsMaxWidth = 560.dp

// the cover on its own blur with plain white controls under it, and the words or the queue beside them
@Composable
internal fun PlayerCover(p: PlayerParts) {
    val own = MaterialTheme.colorScheme
    val dark = own.onBackground.luminance() > 0.5f
    val white = remember(own) {
        // the menus and rows inside need dark surfaces under the white too
        (if (dark) own else playerColorScheme(own.cover, dark = true)).copy(primary = Color.White, onPrimary = Color.Black, onSurface = Color.White, onSurfaceVariant = Quiet, onBackground = Color.White,
            outlineVariant = Color.White.copy(alpha = 0.2f))
    }
    MaterialTheme(colorScheme = white) {
        CompositionLocalProvider(LocalContentColor provides Color.White, LocalSolidColors provides if (dark) solidColors() else white) {
            Box(Modifier.fillMaxSize()) {
                if (!p.canvas) Backdrop(p.state.current)
                Column(Modifier.fillMaxSize()) {
                    PlayerTopBar(p, Modifier.padding(start = 24.dp, top = 16.dp, end = 24.dp, bottom = 8.dp))
                    PlayerViews(p.paneOpen, Modifier.weight(1f)) { open ->
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val gutter = if (maxWidth >= 1200.dp) 64.dp else 32.dp
                            Row(Modifier.fillMaxSize().padding(start = gutter, end = gutter, bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(gutter)) {
                                Stage(p, Modifier.weight(1f).fillMaxHeight())
                                if (open) PlayerPaneSlot(p, p.pane, listOf(p.pane), {}, expanded = false, Modifier.weight(1f).fillMaxHeight(), onExpand = p.onShowLyrics.takeIf { p.pane == PlayerPane.LYRICS })
                            }
                        }
                    }
                }
            }
        }
    }
}

// how much black keeps the quiet text over 4.5:1 on a cover this bright
internal fun coverShade(brightness: Float): Float = (1f - 0.3f / brightness.coerceAtLeast(0.01f)).coerceIn(0.24f, 0.65f)

@Composable
private fun Backdrop(song: Song) {
    val context = LocalPlatformContext.current
    val bright = produceState(0.7f, song.artworkUrl) {
        if (song.artworkUrl.isBlank()) return@produceState
        value = withContext(Dispatchers.IO) {
            // a colour that covers little of the picture is gone once it is blurred
            val swatches = artworkPalette(context, song.artworkUrl)?.swatches.orEmpty()
            val whole = swatches.sumOf { it.population }
            swatches.filter { it.population * 12 >= whole }.maxOfOrNull {
                (0.299f * (it.rgb shr 16 and 0xFF) + 0.587f * (it.rgb shr 8 and 0xFF) + 0.114f * (it.rgb and 0xFF)) / 255f
            } ?: 0.7f
        }
    }.value
    val shade by animateFloatAsState(coverShade(bright), Motion.state(MotionTokens.SLOW), label = "coverShade")
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Artwork(song.artworkUrl, song.accent, Modifier.fillMaxSize().blur(140.dp, BlurredEdgeTreatment.Rectangle), corner = 0.dp)
        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = shade) })
        // the night sky of the title bar runs on into the cover
        if (isLightsTheme()) Box(Modifier.fillMaxWidth().height(160.dp).background(Brush.verticalGradient(nightSkyTop().let { listOf(it, it.copy(alpha = 0f)) })))
    }
}

@Composable
private fun Stage(p: PlayerParts, modifier: Modifier) {
    val density = LocalDensity.current
    val scale = LocalUiPrefs.current.playerArtSize.coerceIn(0.5f, 1.2f) / 0.86f
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        var controls by remember { mutableStateOf(300.dp) }
        val art = minOf(maxHeight - controls - 24.dp, maxWidth, 640.dp * scale).coerceAtLeast(160.dp)
        val width = minOf(art.coerceIn(ControlsWidth, ControlsMaxWidth), maxWidth)
        Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            p.cover(Modifier.size(art), Modifier, null)
            Spacer(Modifier.height(24.dp))
            Column(Modifier.width(width).onSizeChanged { controls = with(density) { it.height.toDp() } }) {
                p.titles()
                if (!p.speech) Timeline(p)
                p.transport(Modifier.fillMaxWidth(), Color.Transparent, Color.White, CircleShape)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    p.tools()
                    Spacer(Modifier.weight(1f))
                    p.volume()
                    Spacer(Modifier.weight(1f))
                    LocalPlayerPanes.current.forEach { pane ->
                        val open = p.paneOpen && p.pane == pane
                        if (pane != PlayerPane.RELATED || open) PaneKey(pane, open) { p.showPane(pane, !open) }
                        else ExploreButton(p.state.current, { p.showPane(pane, true) }) { label, pick -> PaneKey(pane, false, label, pick) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PaneKey(pane: PlayerPane, open: Boolean, label: String = pane.label, onClick: () -> Unit) = Icon(
    if (pane == PlayerPane.RELATED) Icons.Filled.Explore else pane.icon, label, tint = if (open) Color.White else Quiet,
    modifier = Modifier.size(40.dp).paperClip(CircleShape).background(Color.White.copy(alpha = if (open) 0.18f else 0f)).semantics { selected = open }
        .clickable(role = Role.Button, onClick = onClick).pointerHoverIcon(PointerIcon.Hand).padding(9.dp),
)

@Composable
private fun Timeline(p: PlayerParts) {
    val state = p.state
    val duration = state.durationSec
    val thumb = rememberSeekThumb(state.current.id.hashCode(), state.progress)
    val elapsed = (thumb.held?.let { it * duration } ?: state.positionSec).toInt()
    val style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum", letterSpacing = 0.sp)
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Column(Modifier.padding(top = 8.dp)) {
        p.comments()
        SeekSlider(thumb, state.progress, p.onSeek, Modifier.fillMaxWidth().height(28.dp).hoverable(hover), enabled = duration > 0, bar = { Bar(it, thumb.dragging || hovered) })
        Row(Modifier.fillMaxWidth().height(28.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(formatTime(elapsed), Modifier.weight(1f), Quiet, style = style, maxLines = 1)
            Quality(state.current, style, p.onOpenSignalPath)
            Text(
                if (duration > 0) "\u2212" + formatTime(duration - elapsed) else appString(if (state.isLive) R.string.text_live_6990f0 else R.string.text_streaming_1e8325),
                Modifier.weight(1f), Quiet, style = style, maxLines = 1, textAlign = TextAlign.End,
            )
        }
    }
}

// bitrate, and whether it is lossless; everything else about the sound is behind it in the signal path
@Composable
private fun Quality(song: Song, style: TextStyle, onOpen: () -> Unit) {
    val label = listOfNotNull(
        song.bitrateKbps.takeIf { it > 0 }?.let { appString(R.string.text_kbps_f89f2e, it) },
        appString(R.string.text_lossless_32e74a).takeIf { isLossless(song.suffix, playedCodec(song)) },
    ).joinToString(" · ")
    Text(
        label.ifEmpty { appString(R.string.text_signal_path_c3e29b) },
        Modifier.fillMaxHeight().paperClip(CircleShape).clickable(onClickLabel = appString(R.string.text_open_signal_path_29e042), role = Role.Button, onClick = onOpen)
            .pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 12.dp).wrapContentHeight(),
        Quiet, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

// one flat bar without a thumb; it swells under the pointer
@Composable
private fun Bar(level: Float, held: Boolean) {
    val height by animateDpAsState(if (held) 10.dp else 6.dp, Motion.state(), label = "bar")
    Box(Modifier.fillMaxWidth().height(height).paperClip(CircleShape).background(Color.White.copy(alpha = 0.28f))) {
        Box(Modifier.fillMaxWidth(level.coerceIn(0f, 1f)).fillMaxHeight().background(Color.White.copy(alpha = if (held) 1f else 0.88f)))
    }
}
