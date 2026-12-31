package com.aurora.music.ui.explore

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.explore.DigList
import com.aurora.music.explore.ExploreEngine
import com.aurora.music.localization.appString
import com.aurora.music.model.Song

// a page's one button for both ways on from it; [button] draws it the way the page does
@Composable
internal fun ExploreButton(list: DigList, modifier: Modifier = Modifier, button: @Composable (label: String, open: () -> Unit) -> Unit) {
    if (LocalRelatedList.current == null && LocalDigList.current == null) return
    var open by remember(list.kind, list.id) { mutableStateOf(false) }
    Box(modifier) {
        button(appString(R.string.discovery_explore)) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) { ExploreItems(list, hints = true) { open = false } }
    }
}

// the player's, where the page is one song; [onExplore] shows what goes with it the way that player does
@Composable
internal fun ExploreButton(song: Song, onExplore: () -> Unit, modifier: Modifier = Modifier, button: @Composable (label: String, open: () -> Unit) -> Unit) {
    var open by remember(song.id) { mutableStateOf(false) }
    val dig = LocalDig.current?.takeIf { ExploreEngine.isSong(song) }
    Box(modifier) {
        button(appString(R.string.discovery_explore)) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            ExploreItem(hints = true) { open = false; onExplore() }
            if (dig != null) DigItem(hints = true) { open = false; dig(song) }
        }
    }
}

// everything like it at once, or song by song
@Composable
internal fun ExploreItems(list: DigList, enabled: Boolean = true, hints: Boolean = false, onDismiss: () -> Unit) {
    LocalRelatedList.current?.let { related -> ExploreItem(enabled, hints) { onDismiss(); related(list) } }
    LocalDigList.current?.let { dig -> DigItem(enabled, hints) { onDismiss(); dig(list) } }
}

@Composable
private fun ExploreItem(enabled: Boolean = true, hints: Boolean, onPick: () -> Unit) = Choice(R.string.discovery_explore, R.string.discovery_explore_hint, Icons.Filled.Hub, enabled, hints, onPick)

@Composable
private fun DigItem(enabled: Boolean = true, hints: Boolean, onPick: () -> Unit) = Choice(R.string.dig_title, R.string.dig_list_hint, Icons.Filled.Explore, enabled, hints, onPick)

@Composable
private fun Choice(label: Int, hint: Int, icon: ImageVector, enabled: Boolean, hints: Boolean, onPick: () -> Unit) = DropdownMenuItem(
    text = {
        Column(Modifier.padding(vertical = if (hints) 6.dp else 0.dp)) {
            Text(appString(label))
            if (hints) Text(appString(hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    },
    leadingIcon = { Icon(icon, null) }, enabled = enabled, onClick = onPick,
)
