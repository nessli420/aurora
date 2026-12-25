package com.aurora.music.ui.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.diagnostics.DiagnosticArea
import com.aurora.music.diagnostics.DiagnosticCounts
import com.aurora.music.diagnostics.DiagnosticEnd
import com.aurora.music.diagnostics.DiagnosticLogs
import com.aurora.music.diagnostics.DiagnosticPhase
import com.aurora.music.diagnostics.DiagnosticRecorder
import com.aurora.music.diagnostics.DiagnosticState
import com.aurora.music.localization.appString
import com.aurora.music.ui.screens.settings.SettingsGroup
import com.aurora.music.ui.screens.settings.SettingsSectionTitle
import com.aurora.music.ui.screens.settings.SettingsSwitchRow
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.TextButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.NumberFormat

/** Runs a recording, stops it and keeps it or throws it away. It goes on while somebody is elsewhere in the app. */
@Composable
internal fun DiagnosticRunPage(recorder: DiagnosticRecorder, onSaved: () -> Unit) {
    val state by recorder.state.collectAsState()
    Column(Modifier.fillMaxWidth()) {
        when (state.phase) {
            DiagnosticPhase.IDLE -> Setup(recorder, state)
            DiagnosticPhase.RECORDING -> Running(recorder, state)
            DiagnosticPhase.STOPPED -> Stopped(recorder, state, onSaved)
        }
    }
}

/** What the settings say under the page's name while there is something to come back to. */
@Composable
internal fun diagnosticSummary(recorder: DiagnosticRecorder): String? {
    val state by recorder.state.collectAsState()
    return when (state.phase) {
        DiagnosticPhase.IDLE -> null
        DiagnosticPhase.RECORDING -> appString(R.string.diag_running)
        DiagnosticPhase.STOPPED -> appString(R.string.diag_unsaved)
    }
}

@Composable
private fun Setup(recorder: DiagnosticRecorder, state: DiagnosticState) {
    val scope = rememberCoroutineScope()
    var left by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var names by rememberSaveable { mutableStateOf(false) }
    val areas = DiagnosticArea.entries.filter { it.name !in left }.toSet()
    Note(appString(R.string.diag_intro), Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp))
    SettingsSectionTitle(appString(R.string.diag_what))
    SettingsGroup {
        DiagnosticArea.entries.forEach { area ->
            SettingsSwitchRow(title = appString(area.title), subtitle = appString(area.note), checked = area in areas,
                onCheckedChange = { on -> left = if (on) left - area.name else left + area.name })
        }
    }
    SettingsSectionTitle(appString(R.string.diag_privacy))
    SettingsGroup {
        SettingsSwitchRow(title = appString(R.string.diag_names), subtitle = appString(R.string.diag_names_note), checked = names, onCheckedChange = { names = it })
        Note(appString(R.string.diag_left_out), Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp))
    }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.failed) Problem(appString(R.string.diag_failed))
        Button(onClick = { scope.launch { recorder.start(areas, names) } }, enabled = areas.isNotEmpty()) { Text(appString(R.string.diag_start)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Running(recorder: DiagnosticRecorder, state: DiagnosticState) {
    val scope = rememberCoroutineScope()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.startedAt) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000 - (now - state.startedAt).mod(1_000L))
        }
    }
    SettingsSectionTitle(appString(R.string.diag_running))
    SettingsGroup {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Clock(now - state.startedAt)
            Counts(state.counts)
            Note(appString(R.string.diag_running_note))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { scope.launch { recorder.stop() } }) { Text(appString(R.string.diag_stop)) }
                TextButton(onClick = recorder::mark) { Text(appString(R.string.diag_mark)) }
            }
        }
    }
    Latest(state.counts)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Stopped(recorder: DiagnosticRecorder, state: DiagnosticState, onSaved: () -> Unit) {
    val scope = rememberCoroutineScope()
    SettingsSectionTitle(appString(R.string.diag_stopped))
    SettingsGroup {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Clock(state.stoppedAt - state.startedAt)
            Counts(state.counts)
            if (state.end == DiagnosticEnd.FULL) Note(appString(R.string.diag_ended_full))
            if (state.failed || state.end == DiagnosticEnd.STORAGE) Problem(appString(R.string.diag_failed))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { scope.launch { if (recorder.save() != null) onSaved() } }) { Text(appString(R.string.diag_save)) }
                TextButton(onClick = { scope.launch { recorder.discard() } }) { Text(appString(R.string.diag_discard)) }
            }
        }
    }
    Latest(state.counts)
}

@Composable
private fun Clock(ms: Long) {
    val seconds = (ms / 1000).coerceAtLeast(0)
    Text(if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60),
        style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"))
}

@Composable
private fun Counts(counts: DiagnosticCounts) = Text(eventsAndProblems(counts.events, counts.warnings + counts.errors), style = MaterialTheme.typography.bodyMedium)

@Composable
internal fun eventsAndProblems(events: Int, problems: Int): String {
    val number = NumberFormat.getIntegerInstance()
    return appString(R.string.diag_counts, number.format(events), number.format(problems))
}

@Composable
private fun Latest(counts: DiagnosticCounts) {
    if (counts.recent.isEmpty()) return
    SettingsSectionTitle(appString(R.string.diag_latest))
    SettingsGroup {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // the newest on top, so it stays in view
            counts.recent.takeLast(SHOWN).asReversed().forEach { LogLine(it.substringBefore('\n'), maxLines = 2) }
        }
    }
}

@Composable
internal fun LogLine(line: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    val colors = MaterialTheme.colorScheme
    Text(line, modifier, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        color = when {
            DiagnosticLogs.isError(line) -> colors.error
            DiagnosticLogs.isProblem(line) -> colors.primary
            else -> colors.onSurface
        })
}

@Composable
internal fun Note(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Problem(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)

private val DiagnosticArea.title get() = when (this) {
    DiagnosticArea.PLAYBACK -> R.string.diag_playback
    DiagnosticArea.AUDIO -> R.string.diag_audio
    DiagnosticArea.ACTIONS -> R.string.diag_actions
    DiagnosticArea.NETWORK -> R.string.diag_network
    DiagnosticArea.LIBRARY -> R.string.diag_library
    DiagnosticArea.APP -> R.string.diag_app
}

private val DiagnosticArea.note get() = when (this) {
    DiagnosticArea.PLAYBACK -> R.string.diag_playback_note
    DiagnosticArea.AUDIO -> R.string.diag_audio_note
    DiagnosticArea.ACTIONS -> R.string.diag_actions_note
    DiagnosticArea.NETWORK -> R.string.diag_network_note
    DiagnosticArea.LIBRARY -> R.string.diag_library_note
    DiagnosticArea.APP -> R.string.diag_app_note
}

private const val SHOWN = 12
