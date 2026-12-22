package com.aurora.music.ui.searching

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import com.aurora.music.model.Song
import com.aurora.music.search.SongListSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The songs of an open list that match what is typed into its search field, in the order of the list. */
@Composable
internal fun rememberSongsFound(songs: List<Song>, typed: String): List<Song> {
    // a list of thousands takes a moment to read, once and away from the screen
    val search = remember(songs) { lazy { SongListSearch(songs) } }
    val found by produceState(songs, search, typed) {
        value = if (typed.isBlank()) songs else withContext(Dispatchers.Default) { search.value.find(typed).map(songs::get) }
    }
    return if (typed.isBlank()) songs else found
}
