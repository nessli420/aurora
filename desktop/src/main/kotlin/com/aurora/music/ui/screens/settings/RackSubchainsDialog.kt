package com.aurora.music.ui.screens.settings

import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.*
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.data.*

@Composable
internal fun RackSubchainsDialog(rack: ProcessingRack, chains: List<RackSubchain>, onDismiss: () -> Unit,
    onSave: (RackSubchain) -> Unit, onDelete: (String) -> Unit, onAppend: (RackSubchain) -> Unit) {
    var saving by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(rack.nodes.map { it.id }.toSet()) }
    var removed by remember { mutableStateOf<RackSubchain?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = onDismiss, title = { AudioDialogTitle(if (saving) appString(R.string.text_save_subchain_d43195) else appString(R.string.text_saved_subchains_46c948)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (saving) {
                OutlinedTextField(name, { name = it.take(80) }, label = { Text(appString(R.string.text_name_709a23)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                rack.nodes.forEach { node ->
                    Row(Modifier.fillMaxWidth().toggleable(node.id in selected, role = Role.Checkbox) { checked -> selected = if (checked) selected + node.id else selected - node.id }
                        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(node.id in selected, null)
                        Text(node.shownName(), Modifier.padding(start = 12.dp))
                    }
                }
                Text(appString(R.string.rack_chain_note), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
            } else {
                Text(appString(when { rack.output != null -> R.string.rack_chain_output; chains.isEmpty() -> R.string.rack_chains_empty; else -> R.string.rack_chains_hint }),
                    Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall)
                chains.forEach { chain ->
                    val fits = rack.output == null && rack.nodes.size + chain.rack.nodes.size <= ProcessingRackCodec.MAX_NODES
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).then(if (fits) Modifier.pointerHoverIcon(PointerIcon.Hand).clickable { onAppend(chain) } else Modifier.alpha(0.5f))
                            .heightIn(min = 56.dp).padding(vertical = 6.dp), verticalArrangement = Arrangement.Center) {
                            Text(chain.name, style = MaterialTheme.typography.titleSmall)
                            Text(chain.rack.nodes.joinToString(" · ") { it.shownName() }, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = { removed = chain; onDelete(chain.id) }, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
                            Icon(Icons.Filled.DeleteOutline, appString(R.string.text_delete_48c860, chain.name))
                        }
                    }
                }
                removed?.let { chain ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(appString(R.string.rack_deleted, chain.name), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { onSave(chain); removed = null }) { Text(appString(R.string.text_undo_39fc72)) }
                    }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }
        }
    }, confirmButton = {
        TextButton(enabled = if (saving) name.isNotBlank() && selected.isNotEmpty() else rack.nodes.isNotEmpty() && chains.size < RackSubchainCodec.MAX_CHAINS,
            onClick = {
                if (!saving) saving = true else runCatching { RackSubchainCodec.capture(rack, selected, name) }
                    .onSuccess { onSave(it); removed = null; saving = false; name = ""; error = null }
                    .onFailure { error = it.message }
            }) { Text(if (saving) appString(R.string.text_save_efc007) else appString(R.string.text_save_stages_a0f22f)) }
    }, dismissButton = { TextButton(onClick = { if (saving) saving = false else onDismiss() }) { Text(if (saving) appString(R.string.text_cancel_77dfd2) else appString(R.string.text_close_bbfa77)) } })
}
