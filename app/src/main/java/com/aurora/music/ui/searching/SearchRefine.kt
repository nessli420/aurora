package com.aurora.music.ui.searching

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.ServerType
import com.aurora.music.localization.appString
import com.aurora.music.search.SearchFilters
import com.aurora.music.search.SearchNote
import com.aurora.music.search.SearchQuery
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.viewmodel.SearchUiState
import java.time.LocalDate

private val LENGTHS = listOf("< 3:00" to 0..179, "3:00–5:00" to 180..300, "5:00–10:00" to 300..600, "> 10:00" to 601..86_400)

private fun decades(): List<Pair<String, IntRange>> =
    (LocalDate.now().year / 10 * 10 downTo 1950 step 10).map { "$it–${it + 9}" to it..it + 9 } + ("< 1950" to 0..1949)

// a recent search can bring back a range that was typed and isn't on offer
private fun yearName(range: IntRange) = decades().firstOrNull { it.second == range }?.first ?: SearchQuery.yearText(range)
private fun lengthName(range: IntRange) = LENGTHS.firstOrNull { it.second == range }?.first ?: SearchQuery.lengthText(range)

private fun SearchNote.text(source: String): String = when (this) {
    SearchNote.ALBUM_YEARS_ONLY -> appString(R.string.search_note_album_years, source)
    SearchNote.LENGTH_AFTERWARDS -> appString(R.string.search_note_length, source)
    SearchNote.NO_LYRICS -> appString(R.string.search_note_no_lyrics, source)
    SearchNote.LYRICS_ITS_WAY -> appString(R.string.search_note_lyrics_its_way, source)
    SearchNote.NEEDS_WORDS -> appString(R.string.search_note_needs_words, source)
    SearchNote.YEAR_OR_LENGTH -> appString(R.string.search_note_year_or_length, source)
    SearchNote.LYRICS_GENIUS -> appString(R.string.search_note_lyrics_genius)
    SearchNote.LYRICS_SAVED -> appString(R.string.search_note_lyrics_saved)
}

// year, length and lyrics below the search field, with what the source can't do said plainly
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchRefine(state: SearchUiState, open: Boolean, onFilters: (SearchFilters) -> Unit, onToggleLongForm: () -> Unit, modifier: Modifier = Modifier) {
    val soundcloud = state.selectedSource == "soundcloud"
    val filters = state.filters
    val chips = open || filters.active
    if (!chips && !soundcloud && state.note == null) return
    Column(modifier) {
        if (chips || soundcloud) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (chips) {
                Pick(filters.years?.let(::yearName) ?: appString(R.string.text_year_879e32), decades(), filters.years != null) { onFilters(filters.copy(years = it)) }
                Pick(filters.seconds?.let(::lengthName) ?: appString(R.string.text_duration_137000), LENGTHS, filters.seconds != null) { onFilters(filters.copy(seconds = it)) }
                FilterChip(selected = filters.lyrics, onClick = { onFilters(filters.copy(lyrics = !filters.lyrics)) }, label = { Text(appString(R.string.text_lyrics_8670cb), maxLines = 1) })
            }
            if (soundcloud) FilterChip(selected = state.longForm, onClick = onToggleLongForm, label = { Text(appString(R.string.soundcloud_dj_sets_podcasts)) })
        }
        val source = when (state.catalogue) {
            ServerType.YOUTUBE_MUSIC -> "YouTube Music"
            ServerType.SPOTIFY -> "Spotify"
            ServerType.APPLE_MUSIC -> "Apple Music"
            ServerType.SOUNDCLOUD -> "SoundCloud"
            else -> ""
        }
        val line = state.note?.text(source) ?: if (open) appString(R.string.search_typed_hint) else null
        if (line != null) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp, bottom = 4.dp))
    }
}

@Composable
private fun Pick(label: String, options: List<Pair<String, IntRange>>, picked: Boolean, onPick: (IntRange?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(selected = picked, onClick = { open = true }, label = { Text(label, maxLines = 1) },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(18.dp)) })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(appString(R.string.text_any_322444)) }, onClick = { open = false; onPick(null) })
            options.forEach { (name, range) -> DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onPick(range) }) }
        }
    }
}

// an empty page names the filters that are on, since they are often the reason
@Composable
internal fun NothingFound(state: SearchUiState, onFilters: (SearchFilters) -> Unit, modifier: Modifier = Modifier) {
    val filters = state.filters
    val names = listOfNotNull(filters.years?.let(::yearName), filters.seconds?.let(::lengthName), if (filters.lyrics) appString(R.string.text_lyrics_8670cb) else null)
    val lines = listOfNotNull(state.query.takeIf { it.isNotBlank() }?.let { appString(R.string.text_nothing_matched_f74d36, it) },
        if (names.isEmpty()) null else appString(R.string.search_filters_on, names.joinToString(" · ")))
    EmptyState(Icons.Outlined.SearchOff, appString(R.string.text_no_results_b993b0), modifier, lines.joinToString("\n").ifEmpty { null },
        if (names.isEmpty()) null else appString(R.string.search_filters_clear)) { onFilters(SearchFilters()) }
}

// the line that was searched for, under its song
@Composable
fun LyricLineFound(line: String, modifier: Modifier = Modifier) = Text("“$line”", modifier, style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic,
    color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)

// opens the row above; it stays lit while a filter is on. a ring shows that more is coming where results are already up
@Composable
fun RefineToggle(on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, busy: Boolean = false) {
    val state = appString(if (on) R.string.text_on_e0049a else R.string.text_off_e3de5a)
    Box(modifier.size(40.dp).paperClip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { stateDescription = state }
        .pointerHoverIcon(PointerIcon.Hand), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Tune, appString(R.string.search_filters), Modifier.size(22.dp),
            tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        if (busy) CircularProgressIndicator(Modifier.size(34.dp), strokeWidth = 2.dp)
    }
}
