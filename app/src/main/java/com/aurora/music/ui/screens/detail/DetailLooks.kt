package com.aurora.music.ui.screens.detail

import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.ui.components.LitTop
import com.aurora.music.ui.components.TallSky
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PageLayout
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.BackKey
import com.aurora.music.ui.components.CollectionPlayButton
import com.aurora.music.ui.components.CoverIcon
import com.aurora.music.ui.components.Eyebrow
import com.aurora.music.ui.components.PlayPauseIcon
import com.aurora.music.ui.playing.DetailPlayback
import com.aurora.music.ui.playing.LocalQueuePlayback
import com.aurora.music.ui.screens.home.driftType
import com.aurora.music.ui.screens.home.spotSurface
import com.aurora.music.ui.theme.PaperTokens
import com.aurora.music.ui.theme.isPaperTheme
import com.aurora.music.ui.theme.leadPanel
import com.aurora.music.ui.theme.look
import com.aurora.music.ui.theme.lookPanel
import com.aurora.music.ui.theme.pageSide
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperFrame
import com.aurora.music.ui.theme.pressClickable

// everything a header of spotlight, console and drift shows and does
internal class DetailHead(
    val info: CoverDetail,
    val kind: String,
    // the counts under the title, one by one
    val facts: List<String>,
    val stack: Boolean,
    val tint: Color,
    val enabled: Boolean,
    val playback: DetailPlayback,
    val onBack: () -> Unit,
    val onMix: () -> Unit,
    val artwork: @Composable (Modifier, Dp) -> Unit,
    val menu: @Composable () -> Unit,
    val title: @Composable (@Composable (Modifier) -> Unit) -> Unit,
    val follow: (@Composable () -> Unit)?,
    val tools: @Composable () -> Unit,
    // which folds the northern lights hang over the page
    val seed: Int = 0,
)

@Composable
internal fun DetailLookHeader(head: DetailHead, wide: Boolean, topInset: Dp) = when (look()) {
    PageLayout.SPOTLIGHT -> SpotlightHeader(head, wide, topInset)
    PageLayout.CONSOLE -> ConsoleHeader(head, wide, topInset)
    else -> DriftHeader(head, wide, topInset)
}

@Composable
private fun HeadBar(head: DetailHead) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    BackKey(head.onBack)
    Spacer(Modifier.weight(1f))
    head.menu()
}

@Composable
private fun HeadTexts(head: DetailHead, title: TextStyle, facts: Boolean, modifier: Modifier = Modifier) {
    val info = head.info
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    Column(modifier) {
        Eyebrow(head.kind, colors.onSurfaceVariant, maxLines = 1)
        Spacer(Modifier.height(4.dp))
        head.title { Text(info.title, style = title, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = it.semantics { heading() }) }
        if (info.subtitle.isNotBlank()) Text(info.subtitle, style = type.titleMedium, color = if (info.onSubtitle != null) colors.onSurface else colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = if (info.onSubtitle != null) Modifier.paperClip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = info.onSubtitle).heightIn(min = 40.dp).padding(vertical = 8.dp) else Modifier.padding(top = 4.dp))
        if (facts && head.facts.isNotEmpty()) Text(head.facts.joinToString(" · "), style = type.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
        info.stars?.invoke(false)
        if (info.description.isNotBlank()) Text(info.description, style = type.bodyMedium, color = colors.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 520.dp).padding(top = 8.dp))
    }
}

@Composable
private fun Tools(head: DetailHead, mix: Boolean = true) {
    head.follow?.let { Box(Modifier.padding(end = 8.dp)) { it() } }
    if (mix) MixKey(head)
    head.tools()
}

@Composable
private fun MixKey(head: DetailHead) = CoverIcon(Icons.Rounded.GraphicEq, appString(R.string.text_mix_fd7391)) { if (head.enabled) head.onMix() }

@Composable
private fun ShuffleKey(head: DetailHead, shape: Shape, size: Dp, fill: Modifier = Modifier) {
    val on = head.playback.shuffleEnabled
    val label = appString(head.playback.shuffleLabel)
    Box(Modifier.size(size).then(fill).paperClip(shape).clickable(head.enabled, onClickLabel = label, role = Role.Button, onClick = head.playback.clickShuffle), Alignment.Center) {
        Icon(head.playback.shuffleIcon, label, tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
    }
}

// one slab in the cover's colour from the top of the screen, its play button the brightest thing on it
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpotlightHeader(head: DetailHead, wide: Boolean, topInset: Dp) {
    val side = pageSide(20.dp)
    val shape = if (isPaperTheme()) MaterialTheme.shapes.large else RoundedCornerShape(bottomStart = 32.dp, bottomEnd = 32.dp)
    val lights = isLightsTheme()
    val corner = if (lights) 20.dp else 24.dp
    val slab: @Composable (Modifier) -> Unit = { ground -> Column(ground.padding(top = topInset + 4.dp, start = side, end = side, bottom = 20.dp)) {
        HeadBar(head)
        if (lights) Spacer(Modifier.height(TallSky - 8.dp))
        val controls: @Composable () -> Unit = {
            FlowRow(Modifier.padding(top = 16.dp).alpha(if (head.enabled) 1f else 0.5f), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                // two groups, so a full row wraps the quieter actions together
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CollectionPlayButton(head.playback.playButtonOrigin, head.playback.clickPlay, Modifier.padding(end = 8.dp), enabled = head.enabled, showNowPlaying = head.playback.playlist)
                    ShuffleKey(head, CircleShape, 48.dp)
                    MixKey(head)
                }
                Row(verticalAlignment = Alignment.CenterVertically) { Tools(head, mix = false) }
            }
        }
        if (wide) Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            head.artwork(Modifier.size(260.dp), if (head.info.artist) 130.dp else corner)
            Column(Modifier.weight(1f).padding(start = 32.dp)) {
                HeadTexts(head, MaterialTheme.typography.displayMedium, facts = true)
                controls()
            }
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 20.dp), Alignment.Center) {
                val art = (maxWidth * 0.68f).coerceAtMost(300.dp)
                head.artwork(Modifier.size(art), if (head.info.artist) art / 2 else corner)
            }
            HeadTexts(head, MaterialTheme.typography.displaySmall, facts = true)
            controls()
        }
    } }
    // the slab becomes a piece of sky
    if (lights) LitTop(Modifier.padding(bottom = 8.dp), seed = head.seed) { slab(Modifier.fillMaxWidth()) }
    else slab(Modifier.fillMaxWidth().padding(bottom = 8.dp).paperFrame(shape, { background(head.tint) }, head.tint))
}

// a tinted deck with the cover in it, the counts in cells and square keys under them
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConsoleHeader(head: DetailHead, wide: Boolean, topInset: Dp) {
    val side = pageSide(16.dp)
    val art = if (wide) 216.dp else 128.dp
    val key = MaterialTheme.shapes.small
    val keys: @Composable (Modifier) -> Unit = { modifier ->
        Row(modifier.alpha(if (head.enabled) 1f else 0.5f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PlayKey(head, Modifier.weight(1f))
            ShuffleKey(head, key, 48.dp, Modifier.spotSurface(key, outlined = true))
            Box(Modifier.size(48.dp).spotSurface(key, outlined = true)) { MixKey(head) }
        }
    }
    val lights = isLightsTheme()
    Column {
    if (lights) LitTop(least = topInset + 126.dp, seed = head.seed) { Box(Modifier.padding(top = topInset + 6.dp, start = side, end = side)) { HeadBar(head) } }
    Column(Modifier.fillMaxWidth().padding(top = if (lights) 0.dp else topInset + 6.dp, start = side, end = side, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!lights) HeadBar(head)
        Row(Modifier.fillMaxWidth().leadPanel(head.tint).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            head.artwork(Modifier.size(art), if (head.info.artist) art / 2 else 12.dp)
            Column(Modifier.weight(1f).padding(start = if (wide) 24.dp else 14.dp)) {
                HeadTexts(head, if (wide) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineMedium, facts = false)
                if (wide) keys(Modifier.widthIn(max = 420.dp).padding(top = 16.dp))
            }
        }
        if (head.facts.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            head.facts.forEach { fact ->
                Box(Modifier.weight(1f).lookPanel().heightIn(min = 44.dp).padding(horizontal = 8.dp, vertical = 10.dp), Alignment.Center) {
                    Text(fact, style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (!wide) keys(Modifier.fillMaxWidth())
        FlowRow(itemVerticalAlignment = Alignment.CenterVertically) { Tools(head, mix = false) }
    }
    }
}

@Composable
private fun PlayKey(head: DetailHead, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val queue = LocalQueuePlayback.current
    val playback = head.playback
    val here = playback.playButtonOrigin != null && playback.playButtonOrigin == queue.origin
    val playing = here && queue.playing
    val ink = if (isPaperTheme()) PaperTokens.ink else colors.inverseOnSurface
    Row(
        modifier.height(48.dp).paperFrame(MaterialTheme.shapes.small, { background(colors.inverseSurface) }, PaperTokens.rose)
            .pressClickable(head.enabled, role = Role.Button, onClick = if (here && !playback.playlist) queue.toggle else playback.clickPlay),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayPauseIcon(playing, ink, Modifier.size(22.dp))
        Text(appString(if (playing) R.string.text_pause_781961 else R.string.text_play_5d12bd), style = MaterialTheme.typography.titleSmall, color = ink, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
    }
}

// the cover floats on the page with the play button on its corner: a stack for a playlist, a square for an album, a circle for a person
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DriftHeader(head: DetailHead, wide: Boolean, topInset: Dp) {
    val side = pageSide(24.dp)
    val type = MaterialTheme.typography
    val tools: @Composable () -> Unit = {
        FlowRow(Modifier.offset(x = (-12).dp).padding(top = 8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            ShuffleKey(head, CircleShape, 48.dp)
            Tools(head)
        }
    }
    val lights = isLightsTheme()
    // the cover floats in the sky, the words under it lie on the snow
    @Composable
    fun Sky(content: @Composable () -> Unit) = if (!lights) content() else LitTop(seed = head.seed) {
        Column(Modifier.padding(top = topInset + 4.dp)) {
            Box(Modifier.padding(horizontal = side)) { HeadBar(head) }
            Spacer(Modifier.height(TallSky - 16.dp))
            content()
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = if (lights) 0.dp else topInset + 4.dp, bottom = 8.dp)) {
        if (!lights) Box(Modifier.padding(horizontal = side)) { HeadBar(head) }
        if (wide) Sky { Row(Modifier.fillMaxWidth().padding(horizontal = side, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Floating(head, 248.dp)
            Column(Modifier.weight(1f).padding(start = 48.dp)) {
                HeadTexts(head, driftType(type.displayLarge, 1.15f), facts = true)
                tools()
            }
        } } else {
            Sky { BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 32.dp), Alignment.Center) { Floating(head, (maxWidth * 0.62f).coerceAtMost(300.dp)) } }
            Column(Modifier.fillMaxWidth().padding(horizontal = side)) {
                HeadTexts(head, driftType(type.displayLarge), facts = true)
                tools()
            }
        }
    }
}

@Composable
private fun Floating(head: DetailHead, size: Dp) {
    val shape = if (head.info.artist) CircleShape else MaterialTheme.shapes.extraLarge
    val card = head.tint
    Box(Modifier.size(size)) {
        if (head.stack) {
            Box(Modifier.offset(size * 0.1f, size * -0.02f).size(size * 0.92f).graphicsLayer { rotationZ = 9f }.paperFrame(shape, { background(card.copy(alpha = 0.55f)) }, card))
            Box(Modifier.offset(size * -0.02f, size * 0.02f).size(size * 0.94f).graphicsLayer { rotationZ = -6f }.paperFrame(shape, { background(card) }, card))
        }
        Box((if (isPaperTheme()) Modifier.paperFrame(shape, { this }, card) else Modifier.shadow(10.dp, shape)).size(size).background(MaterialTheme.colorScheme.background.copy(alpha = 1f), shape)) { head.artwork(Modifier.matchParentSize(), 0.dp) }
        val queue = LocalQueuePlayback.current
        val playback = head.playback
        val here = playback.playButtonOrigin != null && playback.playButtonOrigin == queue.origin
        val playing = here && queue.playing
        val colors = MaterialTheme.colorScheme
        val label = appString(if (playing) R.string.text_pause_781961 else R.string.text_play_5d12bd)
        Box(
            Modifier.align(Alignment.BottomEnd).offset(if (head.info.artist) 0.dp else 14.dp, if (head.info.artist) 4.dp else 20.dp).size(72.dp)
                .paperFrame(CircleShape, { shadow(8.dp, CircleShape).background(colors.inverseSurface) }, PaperTokens.rose).alpha(if (head.enabled) 1f else 0.5f)
                .pressClickable(head.enabled, role = Role.Button, onClick = if (here && !playback.playlist) queue.toggle else playback.clickPlay).semantics { contentDescription = label },
            Alignment.Center,
        ) { PlayPauseIcon(playing, if (isPaperTheme()) PaperTokens.ink else colors.inverseOnSurface, Modifier.size(34.dp)) }
    }
}
