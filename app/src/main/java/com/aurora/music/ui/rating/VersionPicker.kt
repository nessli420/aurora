package com.aurora.music.ui.rating

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PageLayout
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingSubject
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.SongRatings
import com.aurora.music.data.named
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.formatTime
import com.aurora.music.ui.explore.bigText
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.look
import kotlin.math.abs

// as many seconds apart still count as the same length
private const val SAME = 2

// what [VersionPicker] was given without a name to look for
private const val VERSIONS = ""

// the versions musicbrainz lists; without [options] it asks for them again or looks for the name, which can be changed while [typing], and keeps the answers in [lists]
@Composable
internal fun VersionPicker(
    ratings: SongRatings, subject: RatingSubject, artworkUrl: String, options: List<RatingTarget>?, chosen: RatingTarget?, typing: Boolean, lists: MutableMap<Pair<RatingKind, String>, List<RatingTarget>>,
    onBack: (() -> Unit)?, onSearch: () -> Unit, onNone: () -> Unit, kinds: @Composable () -> Unit, onPick: (RatingTarget) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(subject.named().run { listOf(title, artist) }.filter { it.isNotBlank() }.joinToString(" ")) }
    fun named() = lists[subject.kind to name.trim()]
    var found by remember { mutableStateOf(options ?: if (typing) named() else lists[subject.kind to VERSIONS]?.ifEmpty { named() }) }
    var failed by remember { mutableStateOf(false) }
    var searches by remember { mutableIntStateOf(if (found == null && !(typing && name.isBlank())) 1 else 0) }
    LaunchedEffect(searches) {
        if (searches == 0) return@LaunchedEffect
        val wanted = name.trim()
        found = null
        failed = false
        val versions = if (typing) emptyList() else lists[subject.kind to VERSIONS] ?: ratings.versions(subject)?.also { lists[subject.kind to VERSIONS] = it }
        found = versions?.ifEmpty { named() ?: ratings.search(subject.kind, wanted)?.also { lists[subject.kind to wanted] = it } }
        failed = found == null
    }
    val search = { if (name.isNotBlank()) searches++ }

    SheetHead(appString(if (typing) R.string.rating_search else R.string.rating_which), if (options != null && options.size > 1) appString(R.string.rating_which_hint, subject.title) else joined(subject.title, subject.artist), if (onBack == null) 16.dp else 0.dp, spoken = options != null) {
        if (onBack == null) Artwork(artworkUrl, MaterialTheme.colorScheme.primary, Modifier.size(64.dp), corner = 10.dp)
        else IconButton(onBack, Modifier.offset(x = (-12).dp).size(48.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36)) }
    }
    kinds()
    if (typing) OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().padding(top = 16.dp), singleLine = true, label = { Text(appString(R.string.rating_search_label)) },
        shape = MaterialTheme.shapes.medium, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }),
        trailingIcon = { IconButton(search) { Icon(Icons.Filled.Search, appString(R.string.text_search_bce064)) } })
    // the one it has now is always among them
    val shown = found?.let { all -> if (typing || chosen == null || all.any { it.mbid == chosen.mbid }) all else listOf(chosen) + all }
    // nothing to look for yet
    if (shown == null && searches == 0) return
    if (failed) return Unreachable { searches++ }
    if (shown != null && shown.isEmpty()) Text(appString(R.string.rating_search_none), Modifier.fillMaxWidth().padding(vertical = 28.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    else Column(Modifier.padding(top = if (typing) 8.dp else 20.dp).selectableGroup().then(if (options != null) Modifier else Modifier.semantics {
        liveRegion = LiveRegionMode.Polite
        contentDescription = appString(if (shown == null) R.string.text_searching_1a6a5b else R.string.text_results_612e12)
    })) {
        if (!typing) Rule()
        if (shown == null) repeat(4) { Column(Modifier.heightIn(min = 68.dp).padding(vertical = 12.dp), Arrangement.spacedBy(2.dp)) {
            Line(null, MaterialTheme.typography.bodyLarge, MaterialTheme.colorScheme.onSurface, 176.dp)
            Line(null, MaterialTheme.typography.bodyMedium, MaterialTheme.colorScheme.onSurface, 96.dp)
        }; Rule() }
        else shown.forEach { VersionRow(it, subject, it.mbid == chosen?.mbid, typing) { onPick(it) }; Rule() }
    }
    if (!typing) SheetActions(appString(R.string.rating_search) to onSearch, appString(R.string.rating_none_of_these) to onNone)
}

// spotlight has no lines between its rows
@Composable
private fun Rule() { if (look() != PageLayout.SPOTLIGHT) Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))) }

@Composable
private fun VersionRow(target: RatingTarget, subject: RatingSubject, chosen: Boolean, typing: Boolean, onPick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val same = target.lengthSec > 0 && subject.durationSec > 0 && abs(target.lengthSec - subject.durationSec) <= SAME
    // the names only where they aren't the ones asked for; a search by name finds all kinds, so there every row has them
    val named = !typing && target.title.equals(subject.title, true) && target.artist.equals(subject.artist, true)
    val made = joined(if (target.kind == RatingKind.SONG) target.album else target.title, target.year.takeIf { it > 0 }?.toString())
    val first = if (target.kind == RatingKind.ALBUM || named && made.isNotEmpty()) made else target.title
    val lines = if (bigText()) 3 else 1
    Row(Modifier.bleed().clip(MaterialTheme.shapes.small).selectable(chosen, role = Role.RadioButton, onClick = onPick).pointerHoverIcon(PointerIcon.Hand)
        .heightIn(min = 68.dp).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 14.dp), Arrangement.spacedBy(2.dp)) {
            Text(first, style = type.bodyLarge, maxLines = lines, overflow = TextOverflow.Ellipsis)
            val about = joined(target.artist.takeUnless { named }, made.takeUnless { it == first }, target.version())
            val alike = if (same) appString(R.string.rating_same_length) else ""
            if (about.isNotEmpty() || same) Text(if (about.isEmpty()) alike.replaceFirstChar { it.uppercase() } else joined(about, alike),
                style = type.bodyMedium, color = colors.onSurfaceVariant, maxLines = lines + 1, overflow = TextOverflow.Ellipsis)
        }
        if (chosen) Icon(Icons.Filled.Check, null, Modifier.padding(end = 8.dp).size(20.dp), tint = colors.primary)
        if (target.lengthSec > 0) Text(formatTime(target.lengthSec), style = type.bodyMedium.copy(fontFeatureSettings = "tnum"), fontWeight = if (same) FontWeight.SemiBold else null, color = if (same) colors.onSurface else colors.onSurfaceVariant)
    }
}

private val Kinds = mapOf("live" to R.string.rating_version_live, "remix" to R.string.rating_version_remix, "demo" to R.string.rating_version_demo, "ep" to R.string.rating_version_ep, "dj-mix" to R.string.rating_version_mix,
    "single" to R.string.text_single_dd1186, "compilation" to R.string.text_compilation_aad755, "soundtrack" to R.string.text_soundtrack_5ea1bb, "video" to R.string.text_video_bc17c1)

// musicbrainz only says what sets a version apart, in english, as a list of kinds or in somebody's own words
private fun RatingTarget.version(): String? {
    if (note.isBlank()) return if (kind == RatingKind.ALBUM) appString(R.string.text_album_dfb4c9) else null
    val kinds = note.split(',').map { Kinds[it.trim().lowercase()] ?: return note.trim().replaceFirstChar { first -> first.uppercase() } }
    return kinds.joinToString(", ") { appString(it) }
}
