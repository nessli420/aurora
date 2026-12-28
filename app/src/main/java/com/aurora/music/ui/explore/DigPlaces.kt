package com.aurora.music.ui.explore

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.util.accentArgbFor
import com.aurora.music.explore.DigModel
import com.aurora.music.explore.DigPlace
import com.aurora.music.explore.DigState
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.PlaylistPickerFrame
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperSquare

// every heart and playlist a liked song can go to, as many of them as you like
@Composable
internal fun PlacesSheet(state: DigState, model: DigModel, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val chosen = state.chosen.mapTo(HashSet()) { it.key }
    fun toggle(place: DigPlace) = model.choose(if (place.key in chosen) state.chosen.filterNot { it.key == place.key } else state.chosen + place)
    val add = {
        name.trim().takeIf { it.isNotEmpty() }?.let { model.choose(state.chosen + DigPlace(DigPlace.Kind.NEW, title = it)); name = "" }
        Unit
    }
    PlaylistPickerFrame(false, onDismiss) {
        Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(appString(R.string.dig_save_to), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = { add(); onDismiss() }) { Text(appString(R.string.text_done_e9b450)) }
        }
        val places = state.places
        // one that is still to be made is only among the chosen
        val news = state.chosen.filter { it.kind == DigPlace.Kind.NEW }
        val hearts = places.orEmpty().filter { it.kind == DigPlace.Kind.LIKED }
        val lists = places.orEmpty().filter { it.kind == DigPlace.Kind.PLAYLIST }.groupBy { it.source }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(hearts, key = { it.key }) { place -> PlaceRow(place, place.key in chosen, null) { toggle(place) } }
            item(key = "new") {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(name, { name = it }, Modifier.weight(1f), singleLine = true, label = { Text(appString(R.string.text_new_playlist_a5474a)) }, shape = paperSquare(RoundedCornerShape(14.dp)),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { add() }))
                    Spacer(Modifier.width(12.dp))
                    Button(onClick = add, enabled = name.isNotBlank()) { Text(appString(R.string.dig_add)) }
                }
            }
            items(news, key = { it.key }) { place -> PlaceRow(place, true, appString(R.string.dig_new_hint)) { toggle(place) } }
            lists.forEach { (source, all) ->
                item(key = "of $source") {
                    Text(all.first().label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp, start = 8.dp))
                }
                items(all, key = { it.key }) { place -> PlaceRow(place, place.key in chosen, null) { toggle(place) } }
            }
            if (places == null) items(4) { PlaceholderRow() }
        }
    }
}

@Composable
private fun PlaceRow(place: DigPlace, on: Boolean, hint: String?, onToggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().paperClip(RoundedCornerShape(14.dp)).toggleable(on, role = Role.Checkbox) { onToggle() }.pointerHoverIcon(PointerIcon.Hand)
        .heightIn(min = 60.dp).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (place.kind == DigPlace.Kind.PLAYLIST && place.art.isNotBlank()) Artwork(place.art, Color(accentArgbFor(place.id).toInt()), Modifier.size(44.dp), corner = 10.dp)
        else PlaceIcon(if (place.kind == DigPlace.Kind.LIKED) Icons.Filled.Favorite else Icons.AutoMirrored.Outlined.QueueMusic)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(placeName(place), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        Checkbox(on, null)
    }
}

@Composable
private fun PlaceIcon(icon: ImageVector) = Box(Modifier.size(44.dp).paperClip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
}
