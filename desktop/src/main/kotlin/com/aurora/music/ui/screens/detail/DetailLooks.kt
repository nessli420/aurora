package com.aurora.music.ui.screens.detail

import com.aurora.music.ui.components.playKeyColors
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.ui.components.HoverTooltip
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.aurora.music.R
import com.aurora.music.data.PageLayout
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.BackKey
import com.aurora.music.ui.components.Eyebrow
import com.aurora.music.ui.components.PlayPauseIcon
import com.aurora.music.ui.playing.DetailPlayback
import com.aurora.music.ui.playing.LocalQueuePlayback
import com.aurora.music.ui.playing.PlayingBars
import com.aurora.music.ui.screens.home.spotSurface
import com.aurora.music.ui.theme.PaperTokens
import com.aurora.music.ui.theme.isPaperTheme
import com.aurora.music.ui.theme.leadPanel
import com.aurora.music.ui.theme.look
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperFrame
import com.aurora.music.ui.theme.pressClickable

// everything a header of the layouts other than classic shows and does
internal class DetailHead(
    val kind: String,
    val title: String,
    // the artist of an album, else what the source says about it
    val by: String,
    val onBy: (() -> Unit)?,
    val description: String,
    val facts: List<String>,
    val artist: Boolean,
    val tint: Color,
    val enabled: Boolean,
    val playback: DetailPlayback,
    val onBack: () -> Unit,
    val artwork: @Composable (Modifier, Dp) -> Unit,
    // the cards behind a playlist's cover, for the layout that shows them
    val stack: (@Composable (Dp) -> Unit)?,
    val corner: @Composable () -> Unit,
    val titled: @Composable (@Composable (Modifier) -> Unit) -> Unit,
    val tools: @Composable () -> Unit,
    val stars: (@Composable (centered: Boolean) -> Unit)? = null,
)

@Composable
internal fun DetailLookHeader(head: DetailHead, wide: Boolean, pageHeight: Dp, gutter: Dp) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    // a low or narrow window gives the cover less, so the songs still start on the first screen
    val room = minOf((pageHeight - 560.dp) / 240.dp, (maxWidth - 560.dp) / 480.dp).coerceIn(0f, 1f)
    val roomy = room > 0.6f
    when (look()) {
        PageLayout.SPOTLIGHT -> SpotlightHeader(head, wide, lerp(152.dp, 248.dp, room), roomy, gutter)
        PageLayout.CONSOLE -> ConsoleHeader(head, wide, lerp(136.dp, 208.dp, room), roomy, gutter)
        PageLayout.DRIFT -> DriftHeader(head, wide, lerp(160.dp, 264.dp, room), roomy, gutter)
        else -> CoverHeader(head, wide, lerp(168.dp, 280.dp, room), roomy, gutter)
    }
}

@Composable
private fun HeadBar(head: DetailHead) = Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
    BackKey(head.onBack)
    Spacer(Modifier.weight(1f))
    head.corner()
}

@Composable
private fun HeadTexts(head: DetailHead, title: TextStyle, facts: Boolean = true, modifier: Modifier = Modifier) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val cover = look() == PageLayout.COVER
    // the slab takes the colour of the cover, which can be a bright one
    val quiet = if (look() == PageLayout.SPOTLIGHT || look() == PageLayout.CONSOLE) colors.onSurface.copy(alpha = 0.85f) else colors.onSurfaceVariant
    Column(modifier) {
        if (!cover) {
            Eyebrow(head.kind, quiet, maxLines = 1)
            Spacer(Modifier.height(4.dp))
        }
        head.titled { Text(head.title, style = title, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = it.semantics { heading() }) }
        if (head.by.isNotBlank()) {
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val focused by interaction.collectIsFocusedAsState()
            Text(head.by, style = if (cover) type.titleLarge.copy(fontWeight = FontWeight.Normal) else type.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (head.onBy == null) quiet else colors.onSurface,
                textDecoration = if ((hovered || focused) && head.onBy != null) TextDecoration.Underline else null,
                modifier = Modifier.padding(top = 4.dp).then(if (head.onBy != null) Modifier.clickable(interaction, null, role = Role.Button, onClick = head.onBy).pointerHoverIcon(PointerIcon.Hand) else Modifier))
        }
        val line = if (cover) listOf(head.kind) + head.facts else head.facts
        if (facts && line.isNotEmpty()) Text(line.joinToString(" · "), style = type.bodyMedium, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        head.stars?.invoke(false)
        if (head.description.isNotBlank()) Text(head.description, style = type.bodyMedium, color = quiet, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 560.dp).padding(top = 8.dp))
    }
}

// a playlist that plays keeps its button on play, as pausing it would lose the chosen order
@Composable
private fun PlayKey(head: DetailHead, shape: Shape, modifier: Modifier, iconSize: Dp = 22.dp, label: Boolean = true) {
    val (key, onKey) = playKeyColors()
    val queue = LocalQueuePlayback.current
    val playback = head.playback
    val here = playback.playButtonOrigin != null && playback.playButtonOrigin == queue.origin
    val playing = here && queue.playing
    val listed = playing && playback.playlist
    val ink = if (isPaperTheme()) PaperTokens.ink else onKey
    val text = appString(if (listed) R.string.tablet_now_playing else if (playing) R.string.text_pause_781961 else R.string.text_play_5d12bd)
    Row(
        modifier.alpha(if (head.enabled) 1f else 0.4f).paperFrame(shape, { background(key, shape) }, PaperTokens.rose).paperClip(shape)
            .pressClickable(head.enabled, onClickLabel = if (listed) appString(R.string.text_pause_781961) else null, role = Role.Button, onClick = if (here && !playback.playlist) queue.toggle else playback.clickPlay)
            .pointerHoverIcon(PointerIcon.Hand).then(if (label) Modifier.padding(horizontal = 16.dp) else Modifier.semantics { contentDescription = text }),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (listed) PlayingBars(ink, Modifier.size(iconSize)) else PlayPauseIcon(playing, ink, Modifier.size(iconSize))
        if (label) Text(text, style = MaterialTheme.typography.titleSmall, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShuffleKey(head: DetailHead, shape: Shape, modifier: Modifier, words: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val label = appString(head.playback.shuffleLabel)
    val ink = if (head.playback.shuffleEnabled) colors.primary else colors.onSurface
    TooltipArea(tooltip = { HoverTooltip(label) }, delayMillis = 400) { Row(
        modifier.alpha(if (head.enabled) 1f else 0.4f).paperClip(shape).clickable(head.enabled, role = Role.Button, onClick = head.playback.clickShuffle).pointerHoverIcon(PointerIcon.Hand)
            .then(if (words) Modifier.padding(horizontal = 16.dp).semantics { contentDescription = label } else Modifier),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(head.playback.shuffleIcon, if (words) null else label, tint = ink, modifier = Modifier.size(22.dp))
        if (words) Text(appString(R.string.text_shuffle_5b772b), style = MaterialTheme.typography.titleSmall, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
    } }
}

// the cover beside the words, or above them where a pane is too narrow for both
@Composable
private fun Lead(wide: Boolean, gap: Dp, art: @Composable () -> Unit, words: @Composable () -> Unit) {
    if (wide) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        art()
        Box(Modifier.weight(1f).padding(start = gap)) { words() }
    } else Column(Modifier.fillMaxWidth()) {
        art()
        Box(Modifier.fillMaxWidth().padding(top = 20.dp)) { words() }
    }
}

// one slab in the cover's colour, its play button the brightest thing on it
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpotlightHeader(head: DetailHead, wide: Boolean, art: Dp, roomy: Boolean, gutter: Dp) {
    val type = MaterialTheme.typography
    val shape = if (isPaperTheme()) MaterialTheme.shapes.large else RoundedCornerShape(32.dp)
    Column(Modifier.fillMaxWidth().padding(start = gutter / 2, end = gutter / 2, top = 8.dp, bottom = 8.dp).paperFrame(shape, { background(head.tint, shape) }, head.tint)
        .padding(start = gutter / 2, end = gutter / 2, top = 8.dp, bottom = 24.dp)) {
        HeadBar(head)
        Spacer(Modifier.height(8.dp))
        Lead(wide, 32.dp, { head.artwork(Modifier.size(art), if (head.artist) art / 2 else 24.dp) }) {
            Column {
                HeadTexts(head, if (roomy) type.displayLarge.copy(fontSize = type.displayLarge.fontSize * 1.2f, lineHeight = type.displayLarge.lineHeight * 1.2f) else type.displaySmall)
                FlowRow(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    PlayKey(head, CircleShape, Modifier.padding(end = 8.dp).height(52.dp).widthIn(min = 128.dp))
                    ShuffleKey(head, CircleShape, Modifier.size(48.dp))
                    head.tools()
                }
            }
        }
    }
}

// a tinted deck with the cover in it, the counts in cells and square keys beside them
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConsoleHeader(head: DetailHead, wide: Boolean, art: Dp, roomy: Boolean, gutter: Dp) {
    val type = MaterialTheme.typography
    val key = MaterialTheme.shapes.small
    Column(Modifier.fillMaxWidth().padding(start = gutter, end = gutter, top = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HeadBar(head)
        Box(Modifier.fillMaxWidth().leadPanel(head.tint).padding(16.dp)) {
            Lead(wide, 24.dp, { head.artwork(Modifier.size(art), if (head.artist) art / 2 else 12.dp) }) {
                Column {
                    HeadTexts(head, if (roomy) type.displayMedium else type.headlineLarge, facts = false)
                    Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlayKey(head, key, Modifier.height(44.dp).widthIn(min = 144.dp))
                        ShuffleKey(head, key, Modifier.size(44.dp).spotSurface(key, outlined = true))
                    }
                }
            }
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            head.facts.forEach { fact ->
                Box(Modifier.spotSurface(key, outlined = true).heightIn(min = 44.dp).widthIn(min = 112.dp).padding(horizontal = 16.dp), Alignment.Center) {
                    Text(fact, style = type.labelMedium.copy(fontFeatureSettings = "tnum"), maxLines = 1)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) { head.tools() }
        }
    }
}

// the cover floats on the page with the play button on its corner: a stack for a playlist, a square for an album, a circle for a person
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DriftHeader(head: DetailHead, wide: Boolean, art: Dp, roomy: Boolean, gutter: Dp) {
    val type = MaterialTheme.typography
    Column(Modifier.fillMaxWidth().padding(start = gutter, end = gutter, top = 8.dp, bottom = 12.dp)) {
        HeadBar(head)
        Spacer(Modifier.height(16.dp + curtainRoom(roomy)))
        Lead(wide, if (roomy) 56.dp else 36.dp, { Floating(head, art) }) {
            Column {
                HeadTexts(head, type.displayLarge.run { if (roomy) copy(fontSize = fontSize * 1.5f, lineHeight = lineHeight * 1.4f) else this })
                FlowRow(Modifier.offset(x = (-12).dp).padding(top = 12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    ShuffleKey(head, CircleShape, Modifier.size(48.dp))
                    head.tools()
                }
            }
        }
        Spacer(Modifier.height(if (wide) 20.dp else 8.dp))
    }
}

// under the northern lights the words begin below the hem of the curtain
@Composable
private fun curtainRoom(roomy: Boolean): Dp = if (!isLightsTheme()) 0.dp else if (roomy) 76.dp else 44.dp

@Composable
private fun Floating(head: DetailHead, size: Dp) {
    val shape = if (head.artist) CircleShape else MaterialTheme.shapes.extraLarge
    val side = if (size > 200.dp) 72.dp else 56.dp
    Box(Modifier.size(size)) {
        if (head.stack != null) head.stack.invoke(size / 1.12f)
        else Box((if (isPaperTheme()) Modifier.paperFrame(shape, { this }, head.tint) else Modifier.shadow(12.dp, shape)).size(size).paperClip(shape).background(MaterialTheme.colorScheme.background)) {
            head.artwork(Modifier.matchParentSize(), 0.dp)
        }
        PlayKey(head, CircleShape, Modifier.align(Alignment.BottomEnd).offset(if (head.artist) 0.dp else 12.dp, if (head.artist) 0.dp else 16.dp)
            .then(if (isPaperTheme()) Modifier else Modifier.shadow(8.dp, CircleShape)).size(side), iconSize = side * 0.46f, label = false)
    }
}

// a large cover beside the words, over a wash of its colour that is gone before the songs begin
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CoverHeader(head: DetailHead, wide: Boolean, art: Dp, roomy: Boolean, gutter: Dp) {
    val type = MaterialTheme.typography
    val wash = head.tint
    Column(Modifier.fillMaxWidth().then(if (isPaperTheme() || isLightsTheme()) Modifier else Modifier.drawBehind {
        drawRect(Brush.verticalGradient(0f to wash.copy(alpha = 0f), 0.18f to wash.copy(alpha = 0.7f), 1f to wash.copy(alpha = 0f)))
    }).padding(start = gutter, end = gutter, top = 8.dp, bottom = 16.dp)) {
        HeadBar(head)
        Spacer(Modifier.height(8.dp + curtainRoom(roomy)))
        val shape = if (head.artist) CircleShape else RoundedCornerShape(12.dp)
        Lead(wide, if (roomy) 40.dp else 28.dp, {
            Box((if (isPaperTheme()) Modifier else Modifier.shadow(16.dp, shape)).size(art)) { head.artwork(Modifier.matchParentSize(), if (head.artist) art / 2 else 12.dp) }
        }) {
            Column {
                HeadTexts(head, if (roomy) type.displayLarge else type.displaySmall)
                FlowRow(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlayKey(head, CircleShape, Modifier.height(44.dp).widthIn(min = 136.dp))
                    ShuffleKey(head, CircleShape, Modifier.height(44.dp).widthIn(min = 136.dp).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f), if (isPaperTheme()) MaterialTheme.shapes.small else CircleShape), words = true)
                }
                FlowRow(Modifier.offset(x = (-12).dp).padding(top = 8.dp), itemVerticalAlignment = Alignment.CenterVertically) { head.tools() }
            }
        }
    }
}
