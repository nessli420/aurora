package com.aurora.music.ui.screens.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import com.aurora.music.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.playback.network.problem
import com.aurora.music.playback.network.endpoint.ConnectCommand
import com.aurora.music.playback.network.endpoint.ConnectStatus
import com.aurora.music.playback.network.endpoint.DiscoveredRenderer
import com.aurora.music.playback.network.endpoint.EndpointTls
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConnectDevicesSection(onDismiss: () -> Unit) {
    val manager = (LocalContext.current.applicationContext as AuroraApplication).container.networkOutput
    val state by manager.state.collectAsStateWithLifecycle()
    val session by manager.session.collectAsStateWithLifecycle()
    val remote by remember(session) { session?.status ?: MutableStateFlow<ConnectStatus?>(null) }.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf<String?>(null) }
    var pairing by remember { mutableStateOf<Pair<DiscoveredRenderer, String>?>(null) }
    LaunchedEffect(Unit) { manager.scan() }
    val own = state.receiverAddress?.fingerprint?.take(32)
    val unpaired = state.discovered.filter { found -> found.connect && found.id != own && state.paired.none { it.id == found.id } }
    Text(appString(R.string.connect_section), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp))
    ConnectRow(Icons.Filled.PhoneAndroid, appString(R.string.connect_this_device), null, state.controlling == null) {
        manager.control(null); onDismiss()
    }
    state.paired.forEach { peer ->
        val selected = state.controlling?.id == peer.id
        ConnectRow(Icons.Filled.Devices, peer.name, if (selected) remote?.current?.title else null, selected) {
            manager.control(peer); onDismiss()
        }
    }
    unpaired.forEach { found ->
        val detail = if (checking == found.id) appString(R.string.connect_idle_connecting) else appString(R.string.connect_pair_title, found.name)
        ConnectRow(Icons.Filled.Add, found.name, detail, false) {
            if (checking == null) {
                checking = found.id
                scope.launch { try { pairing = manager.identify(found)?.let { found to it } } finally { checking = null } }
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
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val problem = session?.error?.collectAsStateWithLifecycle()?.value?.let { session?.problem() } ?: state.error
    // the last message stays up while the line folds away
    val lastProblem = remember { arrayOf("") }
    problem?.let { lastProblem[0] = it }
    AnimatedVisibility(problem != null, enter = fadeIn(Motion.enter()) + expandVertically(Motion.enter()), exit = fadeOut(Motion.exit()) + shrinkVertically(Motion.exit())) {
        Text(problem ?: lastProblem[0], Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    val current = remote
    if (state.controlling != null && current != null) {
        if (current.outputs.size > 1) ConnectChoices(appString(R.string.connect_output), current.outputs.map { it.id to it.name }, current.output) {
            manager.command(ConnectCommand.Output(it))
        }
        if (current.presets.isNotEmpty()) ConnectChoices(appString(R.string.connect_preset), current.presets.map { it.id to it.name }, null) {
            manager.command(ConnectCommand.Preset(it))
        }
        Text(appString(R.string.connect_sources_note), Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    pairing?.let { (found, fingerprint) ->
        ConnectPairDialog(found.name, EndpointTls.shortKey(fingerprint),
            onPair = { code -> manager.pairDiscovered(found, fingerprint, code); pairing = null }, onDismiss = { pairing = null })
    }
}

// the one row of every output list: connect peers, cast routes and audio devices
@Composable
internal fun ConnectRow(icon: ImageVector, label: String, subtitle: String?, selected: Boolean, onClick: () -> Unit) {
    val plate by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh, Motion.state(), label = "rowPlate")
    val glyph by animateColorAsState(if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "rowGlyph")
    val ink by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "rowInk")
    Row(
        Modifier.fillMaxWidth().paperClip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).paperClip(CircleShape).background(plate), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = glyph, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            subtitle?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (selected) Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectChoices(title: String, options: List<Pair<String, String>>, selected: String?, onSelect: (String) -> Unit) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 6.dp))
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (id, name) ->
            val on = id == selected
            val fill by animateColorAsState(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh, Motion.state(), label = "choiceFill")
            val ink by animateColorAsState(if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "choiceInk")
            Box(Modifier.paperClip(RoundedCornerShape(50)).background(fill)
                .clickable { onSelect(id) }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(name, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun ConnectPairDialog(name: String, key: String, onPair: (String) -> Unit, onDismiss: () -> Unit) {
    var code by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(appString(R.string.connect_pair_title, name), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(appString(R.string.connect_device_key, key), style = MaterialTheme.typography.titleMedium)
                Text(appString(R.string.connect_device_key_help), style = MaterialTheme.typography.bodySmall)
                Text(appString(R.string.connect_enter_code, name), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text(appString(R.string.text_pairing_code_309e30)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onPair(code) }, enabled = code.length == 6) { Text(appString(R.string.text_pair_2537f8)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_dismiss_70afe9)) } },
    )
}
