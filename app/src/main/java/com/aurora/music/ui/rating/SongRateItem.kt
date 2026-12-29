package com.aurora.music.ui.rating

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.aurora.music.R
import com.aurora.music.data.localFileOf
import com.aurora.music.data.withFileId
import com.aurora.music.localization.appString
import com.aurora.music.model.Song

// the row in a song's menu, grey until the song's own file has said which recording it is
@Composable
fun SongRateItem(song: Song, close: () -> Unit) {
    if (LocalRate.current == null || !song.canBeRated()) return
    var told by remember(song) { mutableStateOf(song.takeIf { it.mbid.isNotEmpty() || localFileOf(it) == null }) }
    LaunchedEffect(song) { if (told == null) told = song.withFileId() }
    val known = told
    if (known != null) RateMenuItem(known, close)
    else DropdownMenuItem({ Text(appString(R.string.rate_menu_rate)) }, onClick = {}, leadingIcon = { Icon(Icons.Filled.Star, null) }, enabled = false)
}
