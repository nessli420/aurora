package com.aurora.music.ui.explore

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.explore.DigAnswer
import com.aurora.music.explore.DigList
import com.aurora.music.explore.DigModel
import com.aurora.music.explore.DigPlace
import com.aurora.music.explore.DigSaved
import com.aurora.music.explore.DigStage
import com.aurora.music.explore.DigState
import com.aurora.music.explore.ExploreEngine
import com.aurora.music.foryou.MIX_KIND
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.PlaylistPickerFrame
import com.aurora.music.ui.theme.FilledTonalButton
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.isCoverLook
import com.aurora.music.ui.theme.panel
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperSquare

// starts digging from a song; null where there is nothing to dig in
val LocalDig = compositionLocalOf<((Song) -> Unit)?> { null }

// and from a playlist, an album or an artist
val LocalDigList = compositionLocalOf<((DigList) -> Unit)?> { null }

@Composable
internal fun digList(kind: String, id: String, title: String, art: String, tracks: List<Song> = emptyList()): DigList? {
    // podcasts and books are albums too, but have no song to start from
    val spoken = remember(kind, tracks) { kind == "album" && tracks.isNotEmpty() && tracks.none(ExploreEngine::isSong) }
    return if (!spoken && kind in setOf("playlist", "liked", "smart", MIX_KIND, "album", "artist")) DigList(kind, id, title, art, appString(R.string.dig_playlist_name, title)) else null
}

@Composable
internal fun digLabel(list: DigList): String = appString(when (list.kind) {
    "album" -> R.string.dig_from_album
    "artist" -> R.string.dig_from_artist
    else -> R.string.dig_from_playlist
})

private val SideFrom = 760.dp
private val SideWidth = 340.dp

private enum class Open { DIALS, KEPT, PLACES }

@Composable
fun digSubtitle(state: DigState): String? = state.title.takeIf { state.stage == DigStage.DECK }?.let { appString(R.string.dig_from, it) }

@Composable
fun DigPage(model: DigModel, host: ExploreHost, margin: Dp, contentPadding: PaddingValues, modifier: Modifier = Modifier) {
    val state by model.state.collectAsState()
    var open by rememberSaveable { mutableStateOf<Open?>(null) }
    when (state.stage) {
        DigStage.PICK -> Box(modifier) { DigPick(state, model, margin, contentPadding) }
        DigStage.DIALS -> Box(modifier) { DigSetup(state, model, margin, contentPadding) { open = Open.PLACES } }
        DigStage.DECK -> BoxWithConstraints(modifier.fillMaxSize().padding(contentPadding).padding(horizontal = margin)) {
            val wide = maxWidth >= SideFrom
            Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Course(state, Modifier.weight(1f)) { if (!wide) open = Open.KEPT }
                        if (!wide) IconTarget(Icons.Filled.Tune, appString(R.string.dig_dials), { open = Open.DIALS })
                    }
                    DigDeck(state, model, host, Modifier.weight(1f).fillMaxWidth())
                }
                if (wide) Column(Modifier.width(SideWidth).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.fillMaxWidth().panel(paperSquare(RoundedCornerShape(20.dp))).padding(horizontal = if (isCoverLook()) 0.dp else 16.dp, vertical = 16.dp)) { Dials(state, model) }
                    PlacesRow(state, { open = Open.PLACES })
                    Column(Modifier.fillMaxWidth().panel(paperSquare(RoundedCornerShape(20.dp))).padding(horizontal = if (isCoverLook()) 0.dp else 16.dp, vertical = 16.dp)) { Kept(state, host) }
                }
            }
        }
    }
    when (open) {
        null -> Unit
        Open.PLACES -> PlacesSheet(state, model) { open = null }
        Open.DIALS -> PlaylistPickerFrame(false, { open = null }) {
            Text(appString(R.string.dig_dials), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 12.dp))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                Dials(state, model)
                PlacesRow(state, { open = Open.PLACES }, Modifier.padding(top = 16.dp))
            }
        }
        Open.KEPT -> PlaylistPickerFrame(false, { open = null }) { Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) { Kept(state, host) } }
    }
}

// the way walked so far: it goes on with what was liked, and turns away from what was not
@Composable
private fun Course(state: DigState, modifier: Modifier, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    LaunchedEffect(state.answers.size, scroll.maxValue) { scroll.animateScrollTo(scroll.maxValue) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val kept = state.kept.size
    val said = appString(R.string.dig_course, kept, state.answers.size - kept)
    Row(modifier.paperClip(RoundedCornerShape(12.dp)).horizontalScroll(scroll).clickable(onClick = onOpen).pointerHoverIcon(PointerIcon.Hand).clearAndSetSemantics { contentDescription = said; onClick { onOpen(); true } }
        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        DigArt(state, Modifier.size(36.dp), 8.dp)
        state.answers.forEach { answer ->
            Box(Modifier.size(if (answer.liked) 14.dp else 20.dp, 36.dp).drawBehind {
                val y = size.height / 2
                drawLine(colors.primary, Offset(0f, y), Offset(size.width, y), 2.dp.toPx())
                if (!answer.liked) {
                    val r = 2.5.dp.toPx()
                    val from = Offset(size.width * if (rtl) 0.7f else 0.3f, y)
                    val to = Offset(size.width * if (rtl) 0.3f else 0.7f, y + 11.dp.toPx())
                    drawLine(colors.onSurfaceVariant, from, to, 1.5.dp.toPx())
                    drawCircle(colors.onSurfaceVariant, r, to)
                }
            })
            if (answer.liked) Artwork(answer.card.song.artworkUrl, answer.card.song.accent, Modifier.size(28.dp), corner = 6.dp)
        }
        Box(Modifier.size(26.dp, 36.dp).drawBehind {
            val y = size.height / 2
            val r = 4.dp.toPx()
            val end = if (rtl) r * 1.5f else size.width - r * 1.5f
            drawLine(colors.primary, Offset(if (rtl) size.width else 0f, y), Offset(if (rtl) end + r else end - r, y), 2.dp.toPx())
            drawCircle(colors.primary, r, Offset(end, y), style = Stroke(2.dp.toPx()))
        })
    }
}

@Composable
private fun Kept(state: DigState, host: ExploreHost) {
    val songs = state.kept
    val name = appString(R.string.dig_playlist_name, state.title)
    Text(appString(R.string.dig_kept), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    if (songs.isEmpty()) {
        Text(appString(R.string.dig_kept_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        return
    }
    ChipFlow(Modifier.padding(top = 8.dp)) {
        FilledTonalButton(onClick = { host.previews.staying = false; host.previews.stop(); host.play(songs, 0) }) { Text(appString(R.string.text_play_all_ebb2ff)) }
        TextButton(onClick = { host.savePlaylist(name, songs) }) { Text(appString(R.string.explore_trail_save)) }
    }
    Spacer(Modifier.height(8.dp))
    state.answers.filter { it.liked }.asReversed().forEach { KeptRow(it, state, host) }
}

@Composable
private fun KeptRow(answer: DigAnswer, state: DigState, host: ExploreHost) {
    val song = answer.card.song
    val colors = MaterialTheme.colorScheme
    val names = (state.places.orEmpty() + state.chosen).associateBy { it.key }.mapValues { placeName(it.value) }
    fun named(what: DigSaved) = answer.saved.filterValues { it == what }.keys.mapNotNull { names[it] }.takeIf { it.isNotEmpty() }?.joinToString()
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(song.artworkUrl, song.accent, Modifier.size(44.dp), corner = 8.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(song.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.artist, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            @Composable fun line(text: String, bad: Boolean = false) = Text(text, style = MaterialTheme.typography.bodySmall, color = if (bad) colors.error else colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            named(DigSaved.SAVING)?.let { line(appString(R.string.dig_saving)) }
            named(DigSaved.SAVED)?.let { line(appString(R.string.dig_saved, it)) }
            named(DigSaved.NOT_THERE)?.let { line(appString(R.string.dig_not_there, it), bad = true) }
            named(DigSaved.FAILED)?.let { line(appString(R.string.dig_save_failed, it), bad = true) }
        }
        SongOptions(host, song, null)
    }
}
