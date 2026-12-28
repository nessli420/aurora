package com.aurora.music.ui.screens.radio

import com.aurora.music.ui.theme.FilterChip
import com.aurora.music.ui.components.CoverIcon
import com.aurora.music.ui.components.LookTopBar
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.pageSide
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.R

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.aurora.music.ui.theme.OutlinedTextField
import androidx.compose.material3.Text
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aurora.music.data.RadioStation
import com.aurora.music.data.radioGenreLabels
import com.aurora.music.data.toSong
import com.aurora.music.model.Song
import com.aurora.music.ui.components.Artwork
import com.aurora.music.util.accentFor
import com.aurora.music.viewmodel.RadioViewModel
import androidx.compose.animation.animateColorAsState
import androidx.compose.material.icons.filled.CloudOff
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LoadingState
import com.aurora.music.ui.theme.Motion

@Composable
fun RadioScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onPlay: (Song) -> Unit,
) {
    val vm: RadioViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val favorites by vm.favorites.collectAsStateWithLifecycle()
    val serverStations by vm.serverStations.collectAsStateWithLifecycle()
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // from the view model, which still has the search when the page comes back from the back stack
    var searchOpen by remember { mutableStateOf(state.query.isNotBlank()) }
    var query by remember { mutableStateOf(state.query) }
    var showAdd by remember { mutableStateOf(false) }

    val playStation: (RadioStation) -> Unit = { st -> onPlay(st.toSong()); vm.registerPlay(st) }
    val favoriteUuids = favorites.mapTo(HashSet()) { it.uuid }
    val listed = if (state.browsing) state.popular else state.results
    val matchingStations = if (state.activeTag.isBlank()) serverStations.filter { it.displayName.contains(state.query, ignoreCase = true) } else emptyList()

    Column(Modifier.fillMaxSize().padding(top = if (isClassicLook()) topInset else 0.dp)) {
        if (!isClassicLook()) LookTopBar(appString(R.string.text_radio_b11bf1), onBack) {
            CoverIcon(Icons.Filled.Add, appString(R.string.text_add_custom_stream_638147)) { showAdd = true }
            CoverIcon(if (searchOpen) Icons.Filled.Close else Icons.Filled.Search,
                if (searchOpen) appString(R.string.text_close_search_0906f9) else appString(R.string.text_search_stations_3b38bf)) {
                searchOpen = !searchOpen
                if (!searchOpen) { query = ""; vm.clearSearch() }
            }
        }
        else Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36),
                modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable(onClick = onBack).padding(8.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(appString(R.string.text_radio_b11bf1), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Icon(
                Icons.Filled.Add, appString(R.string.text_add_custom_stream_638147),
                modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable { showAdd = true }.padding(8.dp),
            )
            Icon(
                if (searchOpen) Icons.Filled.Close else Icons.Filled.Search,
                if (searchOpen) appString(R.string.text_close_search_0906f9) else appString(R.string.text_search_stations_3b38bf),
                modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable {
                    searchOpen = !searchOpen
                    if (!searchOpen) { query = ""; vm.clearSearch() }
                }.padding(8.dp),
            )
        }

        AnimatedVisibility(visible = searchOpen) {
            TextField(
                value = query,
                onValueChange = { query = it; vm.search(it) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = pageSide(12.dp), vertical = 4.dp),
                placeholder = { Text(appString(R.string.text_search_radio_stations_be278b)) },
                leadingIcon = { Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.primary) },
                singleLine = true,
                shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(14.dp)),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        }

        val bottom = contentPadding.calculateBottomPadding() + 24.dp
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = bottom)) {
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = pageSide(12.dp), vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(radioGenreLabels.size) { i ->
                        val tag = radioGenreLabels[i]
                        val selected = state.activeTag == tag
                        val chipInk by animateColorAsState(if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "tagInk")
                        val chipFill by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh, Motion.state(), label = "tagFill")
                        if (!isClassicLook()) FilterChip(selected, { if (selected) vm.clearSearch() else vm.byTag(tag) }, { Text(tag) })
                        else Text(
                            tag,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = chipInk,
                            modifier = Modifier.paperClip(RoundedCornerShape(50))
                                .background(chipFill)
                                .clickable { if (selected) vm.clearSearch() else vm.byTag(tag) }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            if (matchingStations.isNotEmpty()) {
                item { SectionLabel(appString(R.string.server_radio_stations)) }
                items(matchingStations.size, key = { matchingStations[it].uuid }) { i ->
                    val st = matchingStations[i]
                    StationRow(st, isFavorite = st.uuid in favoriteUuids, onPlay = { playStation(st) }, onToggleFavorite = { vm.toggleFavorite(st) })
                }
            }

            if (favorites.isNotEmpty()) {
                item { SectionLabel(appString(R.string.text_your_stations_d1f54b)) }
                items(favorites.size) { i ->
                    val st = favorites[i]
                    StationRow(st, isFavorite = true, onPlay = { playStation(st) }, onToggleFavorite = { vm.toggleFavorite(st) })
                }
            }

            item {
                SectionLabel(
                    when {
                        state.query.isNotBlank() -> appString(R.string.text_results_612e12)
                        state.activeTag.isNotBlank() -> state.activeTag
                        else -> appString(R.string.text_popular_worldwide_b0f24f)
                    }
                )
            }

            if (state.loading) {
                item { LoadingState() }
            } else if (listed.isEmpty()) {
                item {
                    if (state.failed) EmptyState(Icons.Filled.CloudOff, appString(R.string.text_couldn_t_reach_the_radio_directory_c0321f),
                        action = appString(R.string.text_try_again_042c86), onAction = vm::retry)
                    else EmptyState(Icons.Filled.Radio, appString(R.string.text_no_stations_found_173164))
                }
            } else {
                items(listed.size) { i ->
                    val st = listed[i]
                    StationRow(st, isFavorite = favoriteUuids.contains(st.uuid), onPlay = { playStation(st) }, onToggleFavorite = { vm.toggleFavorite(st) })
                }
            }
        }
    }

    if (showAdd) {
        AddStreamDialog(
            onAdd = { name, url -> vm.addCustom(name, url).also { added -> if (added) showAdd = false } },
            onDismiss = { showAdd = false },
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.fillMaxWidth().padding(start = pageSide(20.dp), end = 12.dp, top = 12.dp, bottom = 6.dp),
    )
}

@Composable
private fun StationRow(
    station: RadioStation,
    isFavorite: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
            .paperClip(RoundedCornerShape(16.dp)).clickable(onClick = onPlay).padding(horizontal = pageSide(16.dp) - 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Artwork(station.faviconUrl.orEmpty(), accentFor("radio:${station.uuid}"), Modifier.size(48.dp), corner = 10.dp)
            if (station.faviconUrl.isNullOrBlank()) {
                Icon(Icons.Filled.Radio, null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(station.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = buildList {
                if (station.genre.isNotBlank()) add(station.genre)
                station.codec?.takeIf { it.isNotBlank() }?.let { add(it.uppercase()) }
                station.bitrate?.takeIf { it > 0 }?.let { add("${it}k") }
            }.joinToString(" • ")
            if (meta.isNotBlank()) Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(
            if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
            if (isFavorite) appString(R.string.text_unfavorite_de9bba) else appString(R.string.text_favorite_6b90b6),
            tint = if (isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable(onClick = onToggleFavorite).padding(8.dp),
        )
        Icon(
            Icons.Filled.PlayArrow, appString(R.string.text_play_5d12bd),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable(onClick = onPlay).padding(8.dp),
        )
    }
}

@Composable
private fun AddStreamDialog(onAdd: (String, String) -> Boolean, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var refused by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(appString(R.string.text_add_radio_stream_48fecc), fontWeight = FontWeight.Bold) },
        text = {
            Column {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(appString(R.string.text_name_optional_9c9f03)) }, singleLine = true)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(value = url, onValueChange = { url = it; refused = false }, label = { Text(appString(R.string.text_stream_url_e25c5b)) }, singleLine = true, placeholder = { Text("https://…") },
                    isError = refused, supportingText = if (refused) ({ Text(appString(R.string.radio_address_invalid)) }) else null)
            }
        },
        confirmButton = { TextButton(onClick = { refused = !onAdd(name, url) }, enabled = url.isNotBlank()) { Text(appString(R.string.text_add_61cc55)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) } },
    )
}
