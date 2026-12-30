package com.aurora.music.ui.copying

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.copying.CopyException
import com.aurora.music.data.copying.CopyDesk
import com.aurora.music.data.copying.CopyPart
import com.aurora.music.data.copying.CopyResult
import com.aurora.music.data.copying.CopyRun
import com.aurora.music.data.copying.CopyStep
import com.aurora.music.data.copying.DeviceCopies
import com.aurora.music.data.copying.DeviceTrust
import com.aurora.music.localization.appString
import com.aurora.music.playback.network.endpoint.CopyDirection
import com.aurora.music.playback.network.endpoint.DiscoveredRenderer
import com.aurora.music.playback.network.endpoint.EndpointTls
import com.aurora.music.playback.network.endpoint.PairedController
import com.aurora.music.playback.network.endpoint.PairedRenderer
import com.aurora.music.ui.screens.player.ConnectPairDialog
import com.aurora.music.ui.screens.settings.SegmentedRow
import com.aurora.music.ui.screens.settings.SettingsGroup
import com.aurora.music.ui.screens.settings.SettingsSectionTitle
import com.aurora.music.ui.screens.settings.SettingsSwitchRow
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat

/** The other devices, as the app itself keeps them for remote control. */
class CopyPeers(
    val paired: List<PairedRenderer>,
    val nearby: List<DiscoveredRenderer>,
    val searching: Boolean,
    val error: String?,
    val search: () -> Unit,
    /** The key of a device nobody paired with yet, to compare with what it shows itself. */
    val identify: suspend (DiscoveredRenderer) -> String?,
    val pair: (DiscoveredRenderer, String, String) -> Unit,
    // who may reach this device
    val controllers: List<PairedController> = emptyList(),
)

// what was asked for in the first place is on, the rest is there to choose
private val usual = setOf(CopyPart.PLAYLISTS, CopyPart.LIKES, CopyPart.HISTORY, CopyPart.DETAILS)

@Composable
internal fun CopyPage(copies: DeviceCopies, peers: CopyPeers, row: @Composable (ImageVector, String, String?, Boolean, () -> Unit) -> Unit) {
    val run by copies.runner.run.collectAsState()
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    var fetching by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf(usual.map { it.name }) }
    var counts by remember { mutableStateOf<Map<CopyPart, Int>>(emptyMap()) }
    LaunchedEffect(run == null) { if (run == null) counts = runCatching { copies.runner.counts() }.getOrDefault(emptyMap()) }
    LaunchedEffect(Unit) { peers.search() }
    val parts = CopyPart.entries.filter { it.name in picked && (fetching || (counts[it] ?: 0) > 0) }.toSet()
    val peer = peers.paired.firstOrNull { it.id == chosen } ?: peers.paired.singleOrNull()
    fun start(to: PairedRenderer, fetch: Boolean, what: Set<CopyPart>) = if (fetch) copies.runner.fetch(to, what) else copies.runner.send(to, what)
    fun again(to: PairedRenderer, before: CopyRun) {
        copies.runner.dismiss()
        before.only?.let { copies.runner.sync(to, it) } ?: start(to, before.direction == CopyDirection.FETCH, before.parts)
    }

    Column(Modifier.fillMaxWidth()) {
        val current = run
        if (current != null) {
            SettingsSectionTitle(appString(if (current.direction == CopyDirection.FETCH) R.string.copy_from else R.string.copy_to, current.device))
            SettingsGroup {
                RunBlock(current, copies, onAgain = peer?.let { { again(it, current) } })
            }
            return@Column
        }
        SettingsSectionTitle(appString(R.string.copy_device))
        SettingsGroup {
            PeerChoice(peers, peer, row) { chosen = it }
            TrustChoice(copies.trust, peers, peer)
        }
        SettingsSectionTitle(appString(R.string.copy_what))
        SettingsGroup {
            SegmentedRow(appString(R.string.copy_direction), listOf(appString(R.string.copy_send), appString(R.string.copy_fetch)), if (fetching) 1 else 0) { fetching = it == 1 }
            CopyPart.entries.forEach { part ->
                val note = listOfNotNull(counts[part]?.takeUnless { fetching }?.let(::number), part.note(fetching)).joinToString(" · ")
                SettingsSwitchRow(title = part.label, subtitle = note.ifBlank { null }, checked = part.name in picked,
                    onCheckedChange = { on -> picked = if (on) picked + part.name else picked - part.name })
            }
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Note(appString(R.string.copy_keeps))
                Note(appString(R.string.copy_left_out))
                Button(onClick = { peer?.let { start(it, fetching, parts) } }, enabled = peer != null && parts.isNotEmpty()) {
                    Text(appString(if (fetching) R.string.copy_start_fetch else R.string.copy_start_send))
                }
            }
        }
    }
}

@Composable
private fun TrustChoice(trust: DeviceTrust, peers: CopyPeers, peer: PairedRenderer?) {
    val run by trust.run.collectAsState()
    val changes by trust.changes.collectAsState()
    val allowed by produceState(emptyList<PairedController>(), changes, peers.controllers) { value = withContext(Dispatchers.IO) { trust.trusted() } }
    if (peer != null) {
        val asking = run?.takeIf { it.device == peer.id }
        SettingsSwitchRow(title = appString(R.string.copy_trust), subtitle = appString(R.string.copy_trust_note), checked = peer.trusted || asking?.waiting == true,
            onCheckedChange = { on -> if (on) { trust.dismiss(); trust.ask(peer) } else if (asking?.waiting == true) trust.cancel() else trust.end(peer) })
        if (asking?.waiting == true) Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Note(appString(R.string.copy_asking, peer.name))
            CopyBar(null)
        }
        asking?.error?.let {
            Text(copyProblemText(it, peer.name), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
    // what the switch above says nothing about: devices this one can't start a copy with itself
    allowed.filter { one -> peers.paired.none { it.trusted && it.id == one.device } }.forEach { one ->
        SettingsSwitchRow(title = one.name, subtitle = appString(R.string.copy_trust_other), checked = true, onCheckedChange = { trust.end(one.id) })
    }
}

@Composable
internal fun PeerChoice(peers: CopyPeers, selected: PairedRenderer?, row: @Composable (ImageVector, String, String?, Boolean, () -> Unit) -> Unit, onChoose: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf<String?>(null) }
    var pairing by remember { mutableStateOf<Pair<DiscoveredRenderer, String>?>(null) }
    val fresh = peers.nearby.filter { found -> peers.paired.none { it.id == found.id } }
    Column(Modifier.padding(vertical = 8.dp)) {
        peers.paired.forEach { peer -> row(Icons.Filled.Devices, peer.name, null, peer.id == selected?.id) { onChoose(peer.id) } }
        fresh.forEach { found ->
            row(Icons.Filled.Add, found.name, appString(R.string.connect_pair_title, found.name), false) {
                if (checking == null) {
                    checking = found.id
                    scope.launch { try { pairing = peers.identify(found)?.let { found to it } } finally { checking = null } }
                }
            }
        }
        if (peers.searching || checking != null) Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(appString(if (checking != null) R.string.connect_idle_connecting else R.string.text_searching_1a6a5b), style = MaterialTheme.typography.bodySmall)
        } else if (peers.paired.isEmpty() && fresh.isEmpty()) {
            Note(appString(R.string.connect_none_found), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
        peers.error?.let {
            Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        TextButton(onClick = peers.search, enabled = !peers.searching, modifier = Modifier.padding(start = 8.dp)) { Text(appString(R.string.text_search_bce064)) }
    }
    pairing?.let { (found, key) ->
        ConnectPairDialog(found.name, EndpointTls.shortKey(key), onPair = { code -> peers.pair(found, key, code); onChoose(found.id); pairing = null }, onDismiss = { pairing = null })
    }
}

@Composable
private fun RunBlock(run: CopyRun, copies: DeviceCopies, onAgain: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (run.step) {
            CopyStep.REVIEW -> {
                val preview = run.preview ?: CopyResult()
                Text(appString(R.string.copy_review), style = MaterialTheme.typography.titleSmall)
                CopyOutcome(preview, done = false)
            }
            CopyStep.DONE -> CopyOutcome(run.result ?: CopyResult(), done = true)
            CopyStep.FAILED -> Text(copyProblemText(run.error, run.device), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            CopyStep.CANCELLED -> Text(appString(R.string.copy_cancelled), style = MaterialTheme.typography.bodyMedium)
            else -> {
                Text(copyStepText(run), style = MaterialTheme.typography.bodyMedium)
                CopyBar(run.progress)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                run.step == CopyStep.REVIEW -> {
                    Button(onClick = copies.runner::confirm) { Text(appString(R.string.text_apply_cfea41)) }
                    TextButton(onClick = copies.runner::cancel) { Text(appString(R.string.text_cancel_77dfd2)) }
                }
                run.step.over -> {
                    if (run.step == CopyStep.FAILED && onAgain != null) Button(onClick = onAgain) { Text(appString(R.string.text_try_again_042c86)) }
                    TextButton(onClick = copies.runner::dismiss) { Text(appString(R.string.text_done_e9b450)) }
                }
                run.step != CopyStep.MERGING -> TextButton(onClick = copies.runner::cancel) { Text(appString(R.string.text_cancel_77dfd2)) }
            }
        }
    }
}

internal fun copyStepText(run: CopyRun): String = when (run.step) {
    CopyStep.PREPARING -> appString(R.string.copy_preparing)
    CopyStep.ASKING -> appString(R.string.copy_asking, run.device)
    CopyStep.CHECKING -> appString(R.string.copy_checking)
    CopyStep.MERGING -> appString(R.string.copy_merging)
    else -> appString(R.string.copy_moving)
}

@Composable
internal fun CopyBar(progress: Float?) {
    if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
}

/** What a copy changed, or would change, and what it couldn't find. */
@Composable
internal fun CopyOutcome(result: CopyResult, done: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (result.changesNothing) Text(appString(R.string.copy_nothing_new), style = MaterialTheme.typography.titleSmall)
        result.added.forEach { (part, added) ->
            val same = result.same[part] ?: 0
            if (added + same > 0) Column {
                Text(part.label, style = MaterialTheme.typography.titleSmall)
                Note(appString(if (done) R.string.copy_row_done else R.string.copy_row_preview, number(added), number(same)))
            }
        }
        if (result.grownSongs > 0) Note(appString(R.string.copy_grown, number(result.grownSongs)))
        if (result.cutSongs > 0) Note(appString(R.string.copy_cut, number(result.cutSongs)))
        if (result.renamed > 0) Note(appString(R.string.copy_renamed, number(result.renamed)))
        if (result.described > 0) Note(appString(R.string.copy_described, number(result.described)))
        if (result.covered > 0) Note(appString(R.string.copy_covered, number(result.covered)))
        if (result.renewedSmart > 0) Note(appString(R.string.copy_smart_renewed, number(result.renewedSmart)))
        if (result.playsWithoutFile > 0) Note(appString(R.string.copy_plays_without_file, number(result.playsWithoutFile)))
        if (result.playsLeftOut > 0) Note(appString(R.string.copy_plays_left_out, number(result.playsLeftOut)))
        if (result.presetsLeftOut > 0) Note(appString(R.string.copy_presets_left_out, number(result.presetsLeftOut)))
        if (result.detailsHidden) Note(appString(R.string.copy_details_off, CopyPart.DETAILS.label))
        if (result.unmatchedCount > 0) Unmatched(result)
    }
}

@Composable
private fun Unmatched(result: CopyResult) {
    var all by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(appString(R.string.copy_unmatched, number(result.unmatchedCount)), style = MaterialTheme.typography.titleSmall)
        Note(appString(R.string.copy_unmatched_note))
        val shown = if (all) result.unmatched else result.unmatched.take(FEW)
        shown.forEach { song ->
            Text(listOf(song.title.ifBlank { appString(R.string.copy_unknown_song) }, song.artist).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!all && result.unmatched.size > FEW) TextButton(onClick = { all = true }) { Text(appString(R.string.copy_show_all)) }
        else if (result.unmatchedCount > shown.size) Note(appString(R.string.copy_more, number(result.unmatchedCount - shown.size)))
    }
}

@Composable
internal fun Note(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

private const val FEW = 8

internal fun number(value: Int): String = NumberFormat.getIntegerInstance().format(value)

internal val CopyPart.label: String get() = appString(when (this) {
    CopyPart.PLAYLISTS -> R.string.text_playlists_77b69f
    CopyPart.LIKES -> R.string.copy_likes
    CopyPart.HISTORY -> R.string.text_listening_history_bd9991
    CopyPart.DETAILS -> R.string.insights_title
    CopyPart.HIDDEN -> R.string.copy_hidden
    CopyPart.MATCHES -> R.string.copy_matches
    CopyPart.PRESETS -> R.string.copy_presets
    CopyPart.PINS -> R.string.copy_pins
})

private fun CopyPart.note(fetching: Boolean): String? = when (this) {
    CopyPart.PLAYLISTS -> appString(if (fetching) R.string.copy_playlists_note_there else R.string.copy_playlists_note)
    CopyPart.LIKES -> appString(R.string.copy_likes_note)
    CopyPart.DETAILS -> appString(R.string.copy_details_note)
    CopyPart.PRESETS -> appString(R.string.copy_presets_note)
    else -> null
}

internal fun copyProblemText(code: String?, device: String): String = when (code) {
    "copy_unreachable" -> appString(R.string.copy_error_unreachable, device)
    "copy_not_paired" -> appString(R.string.connect_error_unpaired, device)
    CopyDesk.CONNECTION_LOST -> appString(R.string.copy_error_lost, device)
    "copy_too_old" -> appString(R.string.copy_error_old, device)
    CopyException.NEWER -> appString(R.string.copy_error_new)
    "copy_declined" -> appString(R.string.copy_error_declined, device)
    "copy_expired" -> appString(R.string.copy_error_expired, device)
    "copy_stopped_there" -> appString(R.string.copy_error_stopped, device)
    "copy_busy" -> appString(R.string.copy_error_busy, device)
    "copy_busy_here" -> appString(R.string.copy_error_busy_here)
    CopyException.STORAGE_FULL -> appString(R.string.copy_error_storage)
    "copy_storage_full_there" -> appString(R.string.copy_error_storage_there, device)
    CopyException.BAD_DATA -> appString(R.string.copy_error_data)
    CopyException.TOO_LARGE -> appString(R.string.copy_error_large)
    "copy_failed_there" -> appString(R.string.copy_error_failed_there, device)
    else -> appString(R.string.copy_error_failed)
}
