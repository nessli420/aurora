package com.aurora.music.ui.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.SignalPath
import com.aurora.music.localization.appString
import com.aurora.music.ui.screens.settings.AudioSection
import com.aurora.music.ui.screens.settings.SettingsCell
import com.aurora.music.ui.screens.settings.SettingsGroup
import com.aurora.music.ui.theme.TextButton

// whether the decoded song reaches the output as it is, for what was compared
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProofCard(path: SignalPath, onStartOver: () -> Unit) = SettingsGroup {
    val words = path.proofWords()
    var open by rememberSaveable { mutableStateOf(false) }
    // the buttons bring their own room
    SettingsCell(4.dp) {
        Text(appString(R.string.proof_title), Modifier.padding(top = 12.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.Top) {
            val colors = MaterialTheme.colorScheme
            Icon(when (words.mood) {
                ProofMood.WAITING -> Icons.Filled.MusicNote
                ProofMood.SAME -> Icons.Filled.CheckCircle
                ProofMood.INTERRUPTED -> Icons.Filled.Warning
                ProofMood.CHANGED -> Icons.Filled.GraphicEq
                ProofMood.NONE -> Icons.Filled.Info
            }, null, Modifier.size(24.dp), tint = if (words.mood == ProofMood.WAITING || words.mood == ProofMood.NONE) colors.onSurfaceVariant else colors.primary)
            Column(Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(words.result, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Line(words.line)
                words.notes.forEach { Line(it) }
            }
        }
        AudioSection(open) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                words.details.forEach { Line(it) }
                Text(appString(R.string.proof_scope_title), Modifier.padding(top = if (words.details.isEmpty()) 0.dp else 8.dp), style = MaterialTheme.typography.labelLarge)
                Line(appString(R.string.proof_scope))
            }
        }
        FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp).offset(x = (-12).dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onStartOver, Modifier.heightIn(min = 48.dp), enabled = (path.proof?.comparedFrames ?: 0) > 0) { Text(appString(R.string.live_loudness_restart)) }
            TextButton({ open = !open }, Modifier.heightIn(min = 48.dp)) { Text(appString(if (open) R.string.text_hide_34d8b6 else R.string.text_details_dc3dec)) }
        }
    }
}

@Composable
private fun Line(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant)
