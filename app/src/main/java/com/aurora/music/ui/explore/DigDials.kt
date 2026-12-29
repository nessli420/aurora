package com.aurora.music.ui.explore

import com.aurora.music.ui.theme.block
import com.aurora.music.ui.theme.FilterChip
import com.aurora.music.ui.theme.isClassicLook
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.explore.DigDial
import com.aurora.music.explore.DigDials
import com.aurora.music.explore.DigList
import com.aurora.music.explore.DigModel
import com.aurora.music.explore.DigPlace
import com.aurora.music.explore.DigScale
import com.aurora.music.explore.DigState
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.model.accent
import com.aurora.music.ui.artwork.LikedSongsArtwork
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.util.accentArgbFor
import kotlin.math.roundToInt

private val DialsWidth = 640.dp

// the song it starts from, what to look for around it, and where the finds go
@Composable
internal fun DigSetup(state: DigState, model: DigModel, margin: Dp, contentPadding: PaddingValues, onPlaces: () -> Unit) {
    if (state.seed == null && state.list == null) return
    val colors = MaterialTheme.colorScheme
    val another = appString(if (state.list == null) R.string.dig_another_song else R.string.dig_pick_song)
    Column(Modifier.fillMaxSize().padding(contentPadding), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = margin).wrapContentWidth().widthIn(max = DialsWidth).fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DigArt(state, Modifier.size(72.dp), 12.dp)
                Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                    Text(state.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(setupLine(state), style = MaterialTheme.typography.bodyMedium, color = if (state.unread) colors.error else colors.onSurfaceVariant, maxLines = if (bigText()) 2 else 1, overflow = TextOverflow.Ellipsis)
                }
                if (!bigText()) TextButton(onClick = model::pick) { Text(another) }
            }
            if (bigText()) TextButton(onClick = model::pick, contentPadding = PaddingValues(0.dp)) { Text(another) }
            if (!state.unread) Row(Modifier.padding(top = 16.dp, bottom = 4.dp).heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                if (state.measuring) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(14.dp), strokeWidth = 2.dp) else SeedMark(Modifier.padding(end = 8.dp))
                Text(marksLine(state), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Presets(state, model)
            Dials(state, model, Modifier.padding(top = 8.dp))
            if (bigText()) PlacesRow(state, onPlaces, Modifier.padding(top = 16.dp))
        }
        if (!bigText()) PlacesRow(state, onPlaces, Modifier.padding(horizontal = margin).padding(top = 8.dp).widthIn(max = DialsWidth))
        Button(onClick = if (state.unread) model::retry else model::dig, enabled = state.ready || state.unread, modifier = Modifier.padding(horizontal = margin, vertical = 8.dp).widthIn(max = DialsWidth).fillMaxWidth().heightIn(min = 52.dp)) { Text(appString(if (state.unread) R.string.text_try_again_042c86 else R.string.dig_start)) }
    }
}

@Composable
private fun setupLine(state: DigState): String = when {
    state.list == null -> state.seed?.artist.orEmpty()
    state.unread -> appString(if (state.list?.isPlaylist == true) R.string.dig_unread else R.string.dig_unread_songs)
    !state.ready -> appString(if (state.list?.isPlaylist == true) R.string.dig_reading else R.string.dig_reading_songs)
    else -> appPlural(R.plurals.track_count, state.listSize)
}

@Composable
private fun marksLine(state: DigState): String = appString(when {
    state.list == null -> if (state.measuring) R.string.dig_measuring else R.string.dig_marks
    state.measuring -> R.string.dig_measuring_list
    else -> if (state.list?.isPlaylist == true) R.string.dig_marks_list else R.string.dig_marks_songs
})

@Composable
internal fun DigArt(state: DigState, modifier: Modifier, corner: Dp) {
    val list = state.list
    if (list != null) ListArt(list, modifier, corner) else state.seed?.let { Artwork(it.artworkUrl, it.accent, modifier, corner = corner) }
}

@Composable
internal fun ListArt(list: DigList, modifier: Modifier, corner: Dp) {
    if (list.kind == "liked") LikedSongsArtwork(modifier, corner) else Artwork(list.art, Color(accentArgbFor(list.id).toInt()), modifier, corner = corner)
}

@Composable
private fun Presets(state: DigState, model: DigModel) {
    val seed = state.seedTraits
    val gems = DigDials(70, 20)
    val same = DigDials(95, null, seed[DigDial.ENERGY], seed[DigDial.VOCALS], seed[DigDial.TEMPO])
    val far = DigDials(20, 35)
    ChipFlow(Modifier.padding(vertical = 8.dp)) {
        listOf(gems to R.string.dig_preset_gems, same.takeIf { it.asksSound } to R.string.dig_preset_same, far to R.string.dig_preset_far).forEach { (dials, label) ->
            val on = dials == state.dials
            val colors = MaterialTheme.colorScheme
            val pick = { dials?.let { d -> DigDial.entries.forEach { model.set(it, d[it]) } }; Unit }
            if (!isClassicLook()) FilterChip(on, pick, { Text(appString(label)) }, enabled = dials != null, action = true)
            else Box(Modifier.paperClip(CircleShape).background(if (on) colors.primary else colors.surfaceContainerHigh)
                .clickable(enabled = dials != null, role = Role.Button, onClick = pick)
                .pointerHoverIcon(PointerIcon.Hand).heightIn(min = 48.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                Text(appString(label), style = MaterialTheme.typography.labelLarge, color = if (on) colors.onPrimary else colors.onSurface, modifier = Modifier.alpha(if (dials == null) 0.4f else 1f))
            }
        }
    }
}

@Composable
internal fun Dials(state: DigState, model: DigModel, modifier: Modifier = Modifier) = Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    DigDial.entries.forEach { dial -> DialRow(dial, state.dials[dial], state.seedTraits[dial]) { model.set(dial, it) } }
    if (state.deaf) Text(appString(R.string.dig_deaf), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun dialName(dial: DigDial): String = appString(when (dial) {
    DigDial.SIMILARITY -> R.string.dig_similarity
    DigDial.POPULARITY -> R.string.dig_popularity
    DigDial.ENERGY -> R.string.dig_energy
    DigDial.VOCALS -> R.string.dig_vocals
    DigDial.TEMPO -> R.string.dig_tempo
})

@Composable
private fun dialEnds(dial: DigDial): Pair<String, String> = when (dial) {
    DigDial.SIMILARITY -> R.string.dig_similarity_low to R.string.dig_similarity_high
    DigDial.POPULARITY -> R.string.dig_popularity_low to R.string.dig_popularity_high
    DigDial.ENERGY -> R.string.dig_energy_low to R.string.dig_energy_high
    DigDial.VOCALS -> R.string.dig_vocals_low to R.string.dig_vocals_high
    DigDial.TEMPO -> R.string.dig_tempo_low to R.string.dig_tempo_high
}.let { (low, high) -> appString(low) to appString(high) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DialRow(dial: DigDial, value: Int?, seed: Int?, onValue: (Int?) -> Unit) {
    val colors = MaterialTheme.colorScheme
    // what is under the finger, before it is let go
    var held by remember(dial) { mutableStateOf<Float?>(null) }
    val at = held?.roundToInt() ?: value
    val name = dialName(dial)
    val (low, high) = dialEnds(dial)
    val said = when {
        at == null -> appString(R.string.dig_any)
        dial == DigDial.TEMPO -> appString(R.string.dig_bpm, DigScale.bpm(at))
        else -> "$at"
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (value != null && dial != DigDial.SIMILARITY) TextButton(onClick = { held = null; onValue(null) }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text(appString(R.string.dig_any)) }
            Text(said, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = if (at == null) colors.onSurfaceVariant else colors.primary, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 40.dp))
        }
        val classic = isClassicLook()
        val done = { held?.let { onValue(it.roundToInt()) }; held = null }
        val bar = Modifier.fillMaxWidth().alpha(if (at == null) 0.4f else 1f).semantics { contentDescription = name; stateDescription = said }.drawBehind {
                if (seed == null) return@drawBehind
                val inset = (if (classic) 10.dp else 13.dp).toPx()
                val along = (seed - 1) / 99f
                val x = inset + (size.width - inset * 2) * if (rtl) 1 - along else along
                drawCircle(colors.tertiary, 3.dp.toPx(), Offset(x, size.height / 2 + 14.dp.toPx()))
            }
        val shown = at?.toFloat() ?: seed?.toFloat() ?: 50f
        if (!classic) com.aurora.music.ui.theme.Slider(shown, { held = it }, bar, valueRange = 1f..100f, onValueChangeFinished = done)
        // its dot at the end would pass for a mark
        else Slider(shown, { held = it }, bar, valueRange = 1f..100f, onValueChangeFinished = done, track = { SliderDefaults.Track(it, drawStopIndicator = null) })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(low, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(high, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun SeedMark(modifier: Modifier = Modifier) = Box(modifier.size(6.dp).paperClip(CircleShape).background(MaterialTheme.colorScheme.tertiary))

@Composable
internal fun placeName(place: DigPlace): String = if (place.kind == DigPlace.Kind.LIKED) appString(R.string.dig_liked_on, place.label) else place.title

@Composable
internal fun PlacesRow(state: DigState, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val names = state.chosen.map { placeName(it) }
    Row(modifier.fillMaxWidth().block(RoundedCornerShape(12.dp), colors.surfaceContainerHigh, edge = 0.dp, horizontal = 16.dp, vertical = 12.dp,
        press = Modifier.clickable(role = Role.Button, onClick = onOpen).pointerHoverIcon(PointerIcon.Hand).heightIn(min = 64.dp)), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.FavoriteBorder, null, tint = colors.primary, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(appString(R.string.dig_save_to), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Text(if (names.isEmpty()) appString(R.string.dig_save_nowhere) else names.joinToString(), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}
