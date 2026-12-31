package com.aurora.music.ui.screens.detail

import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.ui.components.LitTop
import com.aurora.music.ui.components.OpenSky
import com.aurora.music.ui.components.melt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.CoverGutter
import com.aurora.music.ui.components.CoverIcon
import com.aurora.music.ui.playing.DetailPlayback
import com.aurora.music.ui.playing.PlayingBars
import com.aurora.music.ui.components.PlayPauseIcon
import com.aurora.music.ui.playing.LocalQueuePlayback
import com.aurora.music.ui.theme.PaperTokens
import com.aurora.music.ui.theme.isPaperTheme
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperFrame
import com.aurora.music.ui.theme.pressClickable

internal class CoverDetail(
    val title: String,
    val subtitle: String,
    val description: String,
    val meta: String,
    val artist: Boolean,
    // the name under an album opens the artist when there is one to open
    val onSubtitle: (() -> Unit)?,
    val stars: (@Composable (centered: Boolean) -> Unit)? = null,
)

// artwork from edge to edge, melting into the page above its title like the cover player
@Composable
internal fun DetailCoverHeader(
    info: CoverDetail,
    wide: Boolean,
    topInset: Dp,
    onBack: () -> Unit,
    artwork: @Composable (Modifier, Dp) -> Unit,
    menu: @Composable () -> Unit,
    title: @Composable (@Composable (Modifier) -> Unit) -> Unit,
    seed: Int = 0,
    actions: @Composable (centered: Boolean) -> Unit,
) {
    val page = MaterialTheme.colorScheme.background
    // a phone has the artwork up there, a wide page the sky
    if (wide && isLightsTheme()) return LitTop(seed = seed) { WideHeader(info, topInset, onBack, artwork, menu, title, OpenSky, actions) }
    if (wide) return WideHeader(info, topInset, onBack, artwork, menu, title, 0.dp, actions)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // a phone on its side gets less artwork, so the title stays on screen
        val art = (maxWidth + topInset * 0.5f).coerceAtMost(440.dp)
        artwork(Modifier.fillMaxWidth().height(art).melt(), 0.dp)
        // keeps the clock readable on any cover
        Spacer(Modifier.fillMaxWidth().height(topInset + 24.dp).drawBehind {
            drawRect(Brush.verticalGradient(0f to page.copy(alpha = 0.6f), 1f to page.copy(alpha = 0f)))
        })
        Row(Modifier.fillMaxWidth().padding(top = topInset + 4.dp, start = 12.dp, end = 12.dp)) {
            OnCover { CoverIcon(Icons.AutoMirrored.Rounded.ArrowBack, appString(R.string.text_back_b52b36), onClick = onBack) }
            Spacer(Modifier.weight(1f))
            OnCover { menu() }
        }
        Column(Modifier.fillMaxWidth().padding(start = CoverGutter, end = CoverGutter, top = art - if (info.artist) 72.dp else 40.dp, bottom = 8.dp),
            horizontalAlignment = if (info.artist) Alignment.Start else Alignment.CenterHorizontally) {
            Texts(info, centered = !info.artist, title)
            Spacer(Modifier.height(16.dp))
            actions(!info.artist)
        }
    }
}

@Composable
private fun WideHeader(info: CoverDetail, topInset: Dp, onBack: () -> Unit, artwork: @Composable (Modifier, Dp) -> Unit, menu: @Composable () -> Unit,
    title: @Composable (@Composable (Modifier) -> Unit) -> Unit, sky: Dp, actions: @Composable (centered: Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = topInset + 4.dp, bottom = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            CoverIcon(Icons.AutoMirrored.Rounded.ArrowBack, appString(R.string.text_back_b52b36), onClick = onBack)
            Spacer(Modifier.weight(1f))
            menu()
        }
        Spacer(Modifier.height(sky))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val art = (maxWidth * 0.32f).coerceIn(176.dp, 300.dp)
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
                artwork(Modifier.size(art), if (info.artist) art / 2 else 14.dp)
                Column(Modifier.weight(1f).padding(start = 32.dp)) {
                    Texts(info, centered = false, title)
                    Spacer(Modifier.height(20.dp))
                    actions(false)
                }
            }
        }
    }
}

// a disc of the page's own colour, so an icon reads on any artwork
@Composable
private fun OnCover(content: @Composable () -> Unit) {
    val page = MaterialTheme.colorScheme.background
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(38.dp).paperClip(CircleShape).background(page.copy(alpha = 0.6f)))
        content()
    }
}

@Composable
private fun ColumnScope.Texts(info: CoverDetail, centered: Boolean, title: @Composable (@Composable (Modifier) -> Unit) -> Unit) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val align = if (centered) TextAlign.Center else TextAlign.Start
    title { modifier ->
        Text(info.title, style = if (info.artist) type.displayLarge else type.displaySmall, fontWeight = FontWeight.Bold, textAlign = align,
            maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = modifier.semantics { heading() })
    }
    if (info.subtitle.isNotBlank()) Text(info.subtitle, style = type.titleLarge, fontWeight = FontWeight.Normal, textAlign = align,
        color = if (info.onSubtitle != null) colors.primary else colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = if (info.onSubtitle != null) Modifier.paperClip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = info.onSubtitle)
            .heightIn(min = 40.dp).padding(horizontal = if (centered) 12.dp else 0.dp, vertical = 6.dp) else Modifier.padding(top = 2.dp))
    if (info.meta.isNotBlank()) Text(info.meta, style = type.bodyMedium, color = colors.onSurfaceVariant, textAlign = align, modifier = Modifier.padding(top = 2.dp))
    info.stars?.invoke(centered)
    if (info.description.isNotBlank()) Text(info.description, style = type.bodyMedium, color = colors.onSurfaceVariant, textAlign = align,
        maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 520.dp).padding(top = 8.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailCoverActions(playback: DetailPlayback, enabled: Boolean, centered: Boolean, onMix: () -> Unit, follow: (@Composable () -> Unit)?, tools: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start) {
        Row(Modifier.widthIn(max = 420.dp).fillMaxWidth().alpha(if (enabled) 1f else 0.4f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PlayPill(playback, enabled, Modifier.weight(1f))
            ShufflePill(playback, enabled, Modifier.weight(1f))
        }
        FlowRow(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
            if (follow != null) Box(Modifier.padding(end = 8.dp)) { follow() }
            tools()
            CoverIcon(Icons.Rounded.GraphicEq, appString(R.string.text_mix_fd7391), MaterialTheme.colorScheme.onSurfaceVariant) { if (enabled) onMix() }
        }
    }
}

@Composable
private fun PlayPill(playback: DetailPlayback, enabled: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val queue = LocalQueuePlayback.current
    val here = playback.playButtonOrigin != null && playback.playButtonOrigin == queue.origin
    val playing = here && queue.playing
    val nowPlaying = playing && playback.playlist
    val ink = if (isPaperTheme()) PaperTokens.ink else colors.inverseOnSurface
    val label = appString(if (nowPlaying) R.string.tablet_now_playing else if (playing) R.string.text_pause_781961 else R.string.text_play_5d12bd)
    Pill(modifier, colors.inverseSurface, PaperTokens.rose, enabled, if (nowPlaying) appString(R.string.text_pause_781961) else null,
        onClick = if (here && !playback.playlist) queue.toggle else playback.clickPlay) {
        if (nowPlaying) PlayingBars(ink, Modifier.size(20.dp), animated = true) else PlayPauseIcon(playing, ink, Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun ShufflePill(playback: DetailPlayback, enabled: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val ink = if (playback.shuffleEnabled) colors.primary else colors.onSurface
    val label = appString(playback.shuffleLabel)
    Pill(modifier.semantics { contentDescription = label }, colors.onSurface.copy(alpha = 0.1f), PaperTokens.plate, enabled, null, playback.clickShuffle) {
        Icon(playback.shuffleIcon, null, tint = ink, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(6.dp))
        Text(appString(R.string.text_shuffle_5b772b), style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Pill(modifier: Modifier, fill: Color, paperFill: Color, enabled: Boolean, action: String?, onClick: () -> Unit, content: @Composable () -> Unit) = Row(
    modifier.heightIn(min = 48.dp).paperFrame(CircleShape, { background(fill) }, paperFill)
        .pressClickable(enabled, onClickLabel = action, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
) { content() }
