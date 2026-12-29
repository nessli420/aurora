package com.aurora.music.ui.rating

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.aurora.music.data.FileIds
import com.aurora.music.model.Song

// the row in a song's menu, which also tells the lookup what file the song has
@Composable
fun SongRateItem(song: Song, close: () -> Unit) {
    remember(song) { FileIds.offer(song) }
    RateMenuItem(song, close)
}
