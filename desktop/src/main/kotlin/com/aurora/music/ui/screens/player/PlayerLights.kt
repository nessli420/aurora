package com.aurora.music.ui.screens.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.zIndex
import com.aurora.music.R
import com.aurora.music.data.SeekStyle
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.LightsTimeline
import com.aurora.music.ui.components.PaneDivider
import com.aurora.music.ui.components.SignalPathLink
import com.aurora.music.ui.components.lightsInset
import com.aurora.music.ui.components.lightsTitle
import com.aurora.music.ui.components.soundFormat
import com.aurora.music.ui.lights.LightsHeader
import com.aurora.music.ui.lights.LightsRoom
import com.aurora.music.ui.lights.LocalLights
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.colorScheme
import com.aurora.music.util.MotionTokens
import com.aurora.music.ui.lights.lightsTarget

// the night colours of the chosen palette, for what is dark in the morning too
@Composable
internal fun lightsNight(): ColorScheme {
    val scheme = lightsTarget(LocalUiPrefs.current.lights, LocalLights.current.cover, dark = true, amoled = false)
    return remember(scheme) { scheme.colorScheme() }
}

// the curtain runs through the whole width of the window as the seek bar: the cover and the words in the sky over it, the keys on the snow below
@Composable
internal fun PlayerLights(p: PlayerParts, split: Float, onSplit: (Float) -> Unit, onSplitEnd: () -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val ui = LocalUiPrefs.current
    val colors = MaterialTheme.colorScheme
    val room = ((maxHeight - 560.dp) / 320.dp).coerceIn(0f, 1f)
    val edge = lightsInset(if (maxWidth >= 1100.dp) 72.dp else 64.dp)
    val land = lerp(88.dp, 116.dp, room)
    val curtain = lerp(104.dp, 190.dp, room)
    LightsRoom(Modifier.matchParentSize(), horizon = 1f - (land + 2.dp) / maxHeight)
    if (maxWidth >= 1000.dp && maxHeight >= 640.dp) HighCurtain(shown = !p.paneOpen && !p.video, tall = maxHeight * 0.42f)
    Column(Modifier.fillMaxSize()) {
        PlayerTopBar(p, Modifier.padding(start = 24.dp, top = lerp(6.dp, 16.dp, room), end = 24.dp, bottom = 4.dp)) {
            HeaderButton(Icons.Filled.Lyrics, PlayerPane.LYRICS.label, active = p.paneOpen && p.pane == PlayerPane.LYRICS) { p.showPane(PlayerPane.LYRICS, !(p.paneOpen && p.pane == PlayerPane.LYRICS)) }
            if (PlayerPane.QUEUE in LocalPlayerPanes.current) HeaderButton(Icons.AutoMirrored.Filled.QueueMusic, PlayerPane.QUEUE.label, active = p.paneOpen && p.pane != PlayerPane.LYRICS) {
                p.showPane(PlayerPane.QUEUE, !(p.paneOpen && p.pane != PlayerPane.LYRICS))
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(start = edge, end = if (p.paneOpen) 24.dp else edge)) {
            val total = maxWidth
            Row(Modifier.fillMaxSize()) {
                NowPlaying(p, Modifier.weight(if (p.paneOpen) split else 1f).fillMaxHeight())
                if (p.paneOpen) {
                    PaneDivider(onDrag = { dx -> if (total > 0.dp) onSplit(split + dx / total) }, onDragEnd = onSplitEnd, width = 24.dp)
                    Pane(p, Modifier.weight(1f - split).fillMaxHeight())
                }
            }
        }
        if (p.speech) Spacer(Modifier.height(curtain + TimesHeight))
        else if (ui.playerSeekStyle == SeekStyle.LIGHTS) {
            Box(Modifier.fillMaxWidth().padding(horizontal = edge)) { p.comments() }
            // the rays rise behind the cover and the words
            LightsTimeline(p.state, p.onSeek, curtain, edge, Modifier.zIndex(-1f).height(curtain + TimesHeight)) { elapsed, total ->
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(TimesHeight).padding(horizontal = edge)) {
                    val digits = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum")
                    Text(elapsed, Modifier.align(Alignment.CenterStart), colors.onSurface, style = digits, maxLines = 1)
                    Sound(p, Modifier.align(Alignment.Center).padding(horizontal = 64.dp))
                    Text(total, Modifier.align(Alignment.CenterEnd), colors.onSurface, style = digits, maxLines = 1)
                }
            }
        } else Column(Modifier.fillMaxWidth().padding(start = edge, end = edge, top = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            p.seek()
            Sound(p, Modifier.height(TimesHeight))
        }
        Box(Modifier.fillMaxWidth().height(land).padding(horizontal = 24.dp)) {
            Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) { p.tools() }
            p.transport(Modifier.align(Alignment.Center).width(368.dp), colors.primary, colors.onPrimary, CircleShape)
            Box(Modifier.align(Alignment.CenterEnd)) { p.volume() }
        }
    }
}

// a faint curtain high in an open sky; it leaves when words or a video take that place
@Composable
internal fun HighCurtain(shown: Boolean, tall: Dp) {
    val on by animateFloatAsState(if (shown) 1f else 0f, Motion.state(MotionTokens.SLOW), label = "highCurtain")
    if (on > 0f) LightsHeader(Modifier.graphicsLayer { alpha = on * 0.6f; compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        // no edge at the title bar, and its land stays out of the picture
        drawRect(Brush.verticalGradient(.03f to Color.Transparent, .22f to Color.Black, .55f to Color.Black, .86f to Color.Transparent), blendMode = BlendMode.DstIn)
    }, height = tall)
}

private val TimesHeight = 40.dp

@Composable
private fun Sound(p: PlayerParts, modifier: Modifier) {
    val song = p.state.current
    val colors = MaterialTheme.colorScheme
    val words = listOfNotNull(sourceLabel(song), soundFormat(song).ifBlank { null }, song.bitrateKbps.takeIf { it > 0 }?.let { appString(R.string.text_kbps_f89f2e, it) }).joinToString(" · ")
    // on the sky the accent has a tone of its own
    val accent = LocalLights.current.scheme?.accentOnSky?.let(::Color) ?: colors.secondary
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (words.isNotEmpty()) Text(words, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        SignalPathLink(p.onOpenSignalPath, accent, Modifier.padding(start = 4.dp))
    }
}

@Composable
private fun NowPlaying(p: PlayerParts, modifier: Modifier) = BoxWithConstraints(modifier) {
    val state = p.state
    val type = MaterialTheme.typography
    val scale = LocalUiPrefs.current.playerArtSize.coerceIn(0.5f, 1.2f) / 0.86f
    // a narrower place would cut the name off beside the cover
    val beside = maxWidth >= if (p.paneOpen) 760.dp else 620.dp
    val gap = if (beside) 36.dp else 18.dp
    val words = 104.dp * LocalUiPrefs.current.fontScale.coerceAtLeast(1f)
    val room = (if (beside) maxHeight - 12.dp else maxHeight - words - gap).coerceAtLeast(96.dp)
    val tall = minOf(room, 560.dp) * scale.coerceAtMost(1f)
    val wide = if (p.video) minOf(tall * 16f / 9f, maxWidth * if (beside) 0.6f else 1f) else minOf(tall, maxWidth * if (beside) 0.5f else 1f)
    // the heart stands beside the name
    val nameRoom = maxWidth - wide - gap - 72.dp
    val cover: @Composable () -> Unit = { p.cover(Modifier.width(wide).height(if (p.video) minOf(tall, wide * 9f / 16f) else wide), Modifier, null) }
    val titles: @Composable (Modifier) -> Unit = { place ->
        Column(place) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f, fill = false)) {
                    SongTitles(state.current, if (!beside) type.headlineLarge else if (room >= 260.dp) lightsTitle(state.current.title, nameRoom) else type.displayMedium, if (beside) type.titleLarge.copy(fontWeight = type.bodyLarge.fontWeight) else type.titleMedium,
                        p.openAlbum, p.openArtist, titleWeight = null, gap = 4.dp)
                }
                Spacer(Modifier.width(16.dp))
                p.like()
            }
            if (state.keyName.isNotEmpty()) Text("${state.keyName} · ${state.camelot}" + if (state.bpm > 0) " · ${state.bpm} BPM" else "", style = type.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
        }
    }
    if (beside) Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.Bottom) {
        cover()
        titles(Modifier.weight(1f).padding(start = gap, bottom = 8.dp).widthIn(max = 760.dp))
    } else Column(Modifier.fillMaxSize(), Arrangement.Bottom) {
        cover()
        titles(Modifier.fillMaxWidth().padding(top = gap))
    }
}

// the words or the queue stand in the sky, without a box around them
@Composable
private fun Pane(p: PlayerParts, modifier: Modifier) = Column(modifier) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PaneSwitcher(p.pane, { p.showPane(it, true) })
        Spacer(Modifier.weight(1f))
        if (p.pane == PlayerPane.LYRICS) IconButton(onClick = p.onShowLyrics) {
            Icon(Icons.Filled.OpenInFull, appString(R.string.tablet_fullscreen_lyrics), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        } else p.paneActions?.invoke(p.pane)
    }
    // rows sink into the sky above the rays instead of being cut off
    val sink = Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        drawRect(Brush.verticalGradient(0f to Color.Black, 1f to Color.Transparent, startY = size.height - 28.dp.toPx(), endY = size.height), blendMode = BlendMode.DstIn)
    }
    AnimatedContent(p.pane, Modifier.weight(1f).fillMaxWidth().then(sink), transitionSpec = { fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit()) }, label = "playerPane") { target ->
        CompositionLocalProvider(LocalLyricsInk provides MaterialTheme.colorScheme.onSurface) { Box(Modifier.fillMaxSize()) { p.paneContent(target, Modifier.fillMaxSize()) } }
    }
}
