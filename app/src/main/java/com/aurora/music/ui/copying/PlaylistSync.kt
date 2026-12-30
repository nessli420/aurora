package com.aurora.music.ui.copying

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.copying.CopyStep
import com.aurora.music.data.copying.DeviceCopies
import com.aurora.music.data.copying.OnePlaylist
import com.aurora.music.localization.appString
import com.aurora.music.playback.network.endpoint.PairedRenderer
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.solidColors

// the sync button of a playlist, wherever it is; the dialog sits at the app's root
class PlaylistSync(internal val copies: DeviceCopies) {
    internal var asked by mutableStateOf<OnePlaylist?>(null)
    fun open(playlist: OnePlaylist) { asked = playlist }
}

val LocalPlaylistSync = staticCompositionLocalOf<PlaylistSync?> { null }

// null for anything but a playlist or smart playlist of aurora itself
@Composable
internal fun rememberSyncable(kind: String, id: String): OnePlaylist? {
    val sync = LocalPlaylistSync.current?.takeIf { kind == "playlist" || kind == "smart" }
    // starts empty for every id, so a page that opens in place of another never has its button
    val found = remember(sync, id) { mutableStateOf<OnePlaylist?>(null) }
    LaunchedEffect(found) { found.value = sync?.let { runCatching { it.copies.runner.playlist(id) }.getOrNull() } }
    return found.value
}

@Composable
internal fun PlaylistSyncHost(sync: PlaylistSync, peers: @Composable () -> CopyPeers, message: (String) -> Unit,
                              row: @Composable (ImageVector, String, String?, Boolean, () -> Unit) -> Unit) {
    val runner = sync.copies.runner
    val running by runner.run.collectAsState()
    val playlist = sync.asked ?: running?.only ?: return
    val devices = peers()
    val run = running?.takeIf { it.only?.id == playlist.id }
    val busy = run == null && running?.step?.over == false
    var chosen by remember(playlist) { mutableStateOf<PairedRenderer?>(null) }
    // a device that moved to another address is saved again by the search
    val peer = devices.paired.firstOrNull { it.id == chosen?.id }
    val close = { runner.cancel(); runner.dismiss(); sync.asked = null }
    fun start(with: PairedRenderer) { chosen = with; runner.sync(with, playlist) }

    LaunchedEffect(playlist) {
        if (running != null) return@LaunchedEffect
        devices.paired.singleOrNull()?.let(::start) ?: devices.search()
    }
    LaunchedEffect(run?.error) { if (run?.error == "copy_unreachable") devices.search() }
    LaunchedEffect(run?.step) {
        if (run?.step != CopyStep.DONE) return@LaunchedEffect
        message(appString(R.string.copy_synced, playlist.title, run.device))
        close()
    }
    if (run?.step == CopyStep.DONE) return

    val colors = solidColors()
    AlertDialog(
        // a tap beside it doesn't stop what is running
        onDismissRequest = { if (run == null || run.step.over) close() },
        containerColor = colors.surfaceContainerHigh,
        titleContentColor = colors.onSurface,
        textContentColor = colors.onSurface,
        title = { Text(appString(R.string.copy_sync)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(playlist.title, style = MaterialTheme.typography.titleSmall)
                when {
                    busy -> Text(appString(R.string.copy_error_busy_here), style = MaterialTheme.typography.bodyMedium)
                    run == null -> PeerChoice(devices, null, row) { id -> devices.paired.firstOrNull { it.id == id }?.let(::start) }
                    run.step.over -> Text(if (run.error == null) appString(R.string.copy_cancelled) else copyProblemText(run.error, run.device),
                        style = MaterialTheme.typography.bodyMedium, color = colors.error)
                    else -> {
                        Text(copyStepText(run), style = MaterialTheme.typography.bodyMedium)
                        CopyBar(run.progress)
                        if (run.step == CopyStep.ASKING) Note(appString(R.string.copy_trust_hint, appString(R.string.copy_trust), appString(R.string.copy_title)))
                    }
                }
            }
        },
        confirmButton = {
            if (run?.step?.over == true && peer != null) TextButton(onClick = { start(peer) }) { Text(appString(R.string.text_try_again_042c86)) }
        },
        dismissButton = {
            if (run?.step != CopyStep.MERGING) TextButton(onClick = close) { Text(appString(R.string.text_cancel_77dfd2)) }
        },
    )
}
