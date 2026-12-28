package com.aurora.music.desktop.mac

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.aurora.music.R
import com.aurora.music.data.PlayEvent
import com.aurora.music.desktop.player.PlayerController
import com.aurora.music.desktop.player.PlayerUiState
import com.aurora.music.desktop.player.settledState
import com.aurora.music.localization.appString
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import java.awt.CheckboxMenuItem
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.Taskbar

/** What a right-click on the dock icon offers above macOS's own items: the player's buttons and the last songs heard. */
@Composable
fun MacDockMenu(player: PlayerController, history: Flow<List<PlayEvent>>, onPlay: (PlayEvent) -> Unit) {
    LaunchedEffect(player) {
        val menu = PopupMenu()
        Taskbar.getTaskbar().takeIf { it.isSupported(Taskbar.Feature.MENU) }?.menu = menu
        combine(player.settledState, history) { state, plays -> DockEntries.of(state, plays) }.distinctUntilChanged()
            .collect { fillDockMenu(menu, it, player, onPlay) }
    }
}

internal data class DockEntries(
    val playing: String?, val skips: Boolean, val liked: Boolean, val shuffle: Boolean, val recent: List<PlayEvent>,
) {
    companion object {
        private const val RECENT = 5

        fun of(state: PlayerUiState, history: List<PlayEvent>) = DockEntries(
            playing = if (state.hasTrack) label(state.current.title, state.current.artist) else null,
            skips = !state.isMix, liked = state.isCurrentLiked, shuffle = state.shuffle,
            // newest first; plays imported from another service may be of songs that can't be played here
            recent = history.asSequence().filter { it.origin == null && it.title.isNotBlank() && it.songId != state.current.id }
                .distinctBy { it.songId }.take(RECENT).toList(),
        )

        fun label(title: String, artist: String) = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" · ").let {
            if (it.length > 60) it.take(59) + "…" else it
        }
    }
}

internal fun fillDockMenu(menu: PopupMenu, entries: DockEntries, player: PlayerController, onPlay: (PlayEvent) -> Unit) {
    fun add(label: String, enabled: Boolean = true, onClick: () -> Unit) =
        menu.add(MenuItem(label).apply { isEnabled = enabled; addActionListener { onClick() } })
    menu.removeAll()
    if (entries.playing != null) {
        add(entries.playing, enabled = false) {}
        add(appString(R.string.text_play_pause_14a1d0), onClick = player::togglePlay)
        add(appString(R.string.text_next_bc9819), entries.skips, player::next)
        add(appString(R.string.text_previous_50f942), entries.skips, player::previous)
        add(appString(if (entries.liked) R.string.text_unlike_e4fc40 else R.string.text_like_c7e02c), onClick = player::toggleLikeCurrent)
        menu.add(CheckboxMenuItem(appString(R.string.text_shuffle_5b772b), entries.shuffle).apply {
            isEnabled = entries.skips
            addItemListener { player.toggleShuffle() }
        })
    }
    if (entries.playing != null && entries.recent.isNotEmpty()) menu.addSeparator()
    entries.recent.forEach { play -> add(DockEntries.label(play.title, play.artist)) { onPlay(play) } }
}
