package com.aurora.music.ui.screens.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import com.aurora.music.ui.components.NameField
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.paperClip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.aurora.music.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.desktop.connect.LocalConnect
import com.aurora.music.desktop.connect.problem
import com.aurora.music.localization.appString
import com.aurora.music.playback.network.endpoint.ConnectCommand
import com.aurora.music.playback.network.endpoint.DiscoveredRenderer
import com.aurora.music.playback.network.endpoint.EndpointTls
import com.aurora.music.ui.theme.themedCorner
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectDevicesSection(onDismiss: () -> Unit) {
    val connect = LocalConnect.current ?: return
    val state by connect.state.collectAsState()
    val active by connect.active.collectAsState()
    val remote = active as? com.aurora.music.desktop.connect.RemotePlayerController
    val status = remote?.session?.status?.collectAsState()?.value
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf<String?>(null) }
    var pairing by remember { mutableStateOf<Pair<DiscoveredRenderer, String>?>(null) }
    LaunchedEffect(Unit) { connect.scan() }
    val unpaired = state.discovered.filter { found -> found.connect && state.paired.none { it.id == found.id } }
    val colors = MaterialTheme.colorScheme
    Text(appString(R.string.connect_section), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp))
    DeviceRow(Icons.Filled.Computer, appString(R.string.connect_this_device), null, state.controlling == null) { connect.control(null); onDismiss() }
    state.paired.forEach { peer ->
        val selected = state.controlling?.id == peer.id
        DeviceRow(Icons.Filled.Devices, peer.name, if (selected) status?.current?.title else null, selected) { connect.control(peer); onDismiss() }
    }
    unpaired.forEach { found ->
        val detail = if (checking == found.id) appString(R.string.connect_idle_connecting) else appString(R.string.connect_pair_title, found.name)
        DeviceRow(Icons.Filled.Add, found.name, detail, false) {
            if (checking == null) {
                checking = found.id
                scope.launch { try { pairing = connect.identify(found)?.let { found to it } } finally { checking = null } }
            }
        }
    }
    if (state.scanning && unpaired.isEmpty() && state.paired.isEmpty()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(appString(R.string.text_searching_1a6a5b), style = MaterialTheme.typography.bodySmall)
        }
    } else if (unpaired.isEmpty() && state.paired.isEmpty()) {
        Text(appString(R.string.connect_none_found), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    val problem = remote?.session?.error?.collectAsState()?.value?.let { remote.session.problem() } ?: state.error
    // the last message stays up while the line folds away
    val lastProblem = remember { arrayOf("") }
    problem?.let { lastProblem[0] = it }
    AnimatedVisibility(problem != null, enter = fadeIn(Motion.enter()) + expandVertically(Motion.enter()), exit = fadeOut(Motion.exit()) + shrinkVertically(Motion.exit())) {
        Text(problem ?: lastProblem[0], Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = colors.error)
    }
    if (status != null && status.presets.isNotEmpty()) {
        Text(appString(R.string.connect_preset), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 6.dp))
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            status.presets.forEach { preset ->
                Box(Modifier.paperClip(RoundedCornerShape(50)).background(colors.surfaceContainerHigh)
                    .clickable { connect.command(ConnectCommand.Preset(preset.id)) }.pointerHoverIcon(PointerIcon.Hand)
                    .padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(preset.name, style = MaterialTheme.typography.labelLarge, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    if (remote != null) Text(appString(R.string.connect_sources_note), Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = colors.outlineVariant.copy(alpha = 0.5f))
    pairing?.let { (found, fingerprint) ->
        ConnectPairDialog(found.name, EndpointTls.shortKey(fingerprint),
            onPair = { code -> connect.pairDiscovered(found, fingerprint, code); pairing = null }, onDismiss = { pairing = null })
    }
}

// the one row of every output list: connect peers and audio devices
@Composable
internal fun DeviceRow(icon: ImageVector, label: String, detail: String?, selected: Boolean, vertical: Dp = 12.dp, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val plate by animateColorAsState(if (selected) colors.primary else colors.surfaceContainerHigh, Motion.state(), label = "rowPlate")
    val glyph by animateColorAsState(if (selected) colors.onPrimary else colors.onSurface, Motion.state(), label = "rowGlyph")
    val ink by animateColorAsState(if (selected) colors.primary else colors.onSurface, Motion.state(), label = "rowInk")
    Row(
        Modifier.fillMaxWidth().paperClip(RoundedCornerShape(themedCorner(14.dp))).clickable(role = Role.RadioButton, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 16.dp, vertical = vertical),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).paperClip(CircleShape).background(plate), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = glyph, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        AnimatedVisibility(selected, enter = fadeIn(Motion.enter()), exit = fadeOut(Motion.exit())) { Icon(Icons.Filled.Check, null, tint = colors.primary) }
    }
}

@Composable
fun ConnectPairDialog(name: String, key: String, onPair: (String) -> Unit, onDismiss: () -> Unit) {
    var code by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(appString(R.string.connect_pair_title, name), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(appString(R.string.connect_device_key, key), style = MaterialTheme.typography.titleMedium)
                Text(appString(R.string.connect_device_key_help), style = MaterialTheme.typography.bodySmall)
                Text(appString(R.string.connect_enter_code, name), style = MaterialTheme.typography.bodyMedium)
                NameField(code, { code = it.filter(Char::isDigit).take(6) }, appString(R.string.text_pairing_code_309e30), onDone = { if (code.length == 6) onPair(code) })
            }
        },
        confirmButton = { TextButton(onClick = { onPair(code) }, enabled = code.length == 6) { Text(appString(R.string.text_pair_2537f8)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_dismiss_70afe9)) } },
    )
}
