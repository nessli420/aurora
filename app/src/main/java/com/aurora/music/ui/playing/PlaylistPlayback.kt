package com.aurora.music.ui.playing

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AllInclusive
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.ShuffleOn
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import com.aurora.music.R
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.foryou.MIX_KIND
import com.aurora.music.localization.appString
import com.aurora.music.model.Song

@Immutable
internal data class QueuePlayback(
    val origin: String? = null,
    val playing: Boolean = false,
    val mode: CollectionShuffle = CollectionShuffle.OFF,
    val smartAvailable: Boolean = true,
    val cyclePlayingShuffle: (String) -> Boolean = { false },
    val toggle: () -> Unit = {},
)

internal val LocalQueuePlayback = compositionLocalOf { QueuePlayback() }

internal val CollectionShuffle.labelRes: Int get() = when (this) {
    CollectionShuffle.OFF -> R.string.playlist_shuffle_off
    CollectionShuffle.SHUFFLE -> R.string.playlist_shuffle_on
    CollectionShuffle.SMART -> R.string.shuffle_autoplay
}

internal val CollectionShuffle.icon: ImageVector get() = when (this) {
    CollectionShuffle.OFF -> Icons.Filled.Shuffle
    CollectionShuffle.SHUFFLE -> Icons.Filled.ShuffleOn
    CollectionShuffle.SMART -> Icons.Filled.AllInclusive
}

internal class DetailPlayback(
    val playButtonOrigin: String?,
    val playlist: Boolean,
    val pauseAction: Boolean,
    val shuffleLabel: Int,
    val shuffleIcon: ImageVector,
    val shuffleEnabled: Boolean,
    val clickShuffle: () -> Unit,
    val clickPlay: () -> Unit,
    val clickSong: (List<Song>, Int) -> Unit,
)

@Composable
internal fun rememberDetailPlayback(
    kind: String,
    origin: String?,
    tracks: List<Song>,
    total: Int,
    onPlayAll: (List<Song>, Int) -> Unit,
    onShufflePlay: (List<Song>) -> Unit,
    onPlayPlaylist: (List<Song>, Int?, Int, CollectionShuffle) -> Unit,
): DetailPlayback {
    val playlist = kind == "playlist" || kind == "liked" || kind == "smart" || kind == MIX_KIND
    val queue = LocalQueuePlayback.current
    val here = origin != null && origin == queue.origin
    val playingHere = here && queue.playing
    val current = if (here) queue.mode else CollectionShuffle.OFF
    var pending by rememberSaveable(origin, queue.smartAvailable) { mutableStateOf<CollectionShuffle?>(null) }
    // While playing, follow the transport. Otherwise read the draft at tap time, even between frames.
    fun selection() = if (playingHere) current else pending ?: current
    val selected = selection()
    val useCurrentQueue = here && (!playlist || selected == current)
    LaunchedEffect(here, playingHere, current) {
        if (playingHere || here && pending == current) pending = null
    }

    fun start(songs: List<Song>, index: Int?) {
        if (playlist || songs.firstOrNull()?.spokenPart != null) {
            // A search or genre row should only queue the visible tracks. A full page can fetch the rest.
            onPlayPlaylist(songs, index, if (songs === tracks) total else songs.size, if (playlist) selection() else CollectionShuffle.OFF)
        } else onPlayAll(songs, index ?: 0)
    }

    return DetailPlayback(
        playButtonOrigin = origin.takeIf { useCurrentQueue },
        playlist = playlist,
        pauseAction = playlist && useCurrentQueue && queue.playing,
        shuffleLabel = if (playlist) selected.labelRes else R.string.text_shuffle_5b772b,
        shuffleIcon = if (playlist) selected.icon else Icons.Filled.Shuffle,
        shuffleEnabled = playlist && selected != CollectionShuffle.OFF,
        clickShuffle = {
            if (!playlist) onShufflePlay(tracks)
            else if (origin != null && queue.cyclePlayingShuffle(origin)) pending = null
            else pending = selection().next(queue.smartAvailable).takeUnless { it == current }
        },
        clickPlay = { if (playlist && here && selection() == current) queue.toggle() else start(tracks, null) },
        clickSong = { songs, index -> start(songs, index) },
    )
}

@Composable
internal fun DetailPlaybackMenuItems(playback: DetailPlayback, enabled: Boolean, dismiss: () -> Unit) {
    DropdownMenuItem(
        text = { Text(appString(if (playback.pauseAction) R.string.text_pause_781961 else R.string.text_play_5d12bd)) },
        leadingIcon = { Icon(if (playback.pauseAction) Icons.Filled.Pause else Icons.Filled.PlayArrow, null) },
        enabled = enabled,
        onClick = { dismiss(); playback.clickPlay() },
    )
    DropdownMenuItem(
        text = { Text(appString(playback.shuffleLabel)) },
        leadingIcon = { Icon(playback.shuffleIcon, null) },
        enabled = enabled,
        onClick = { dismiss(); playback.clickShuffle() },
    )
}
