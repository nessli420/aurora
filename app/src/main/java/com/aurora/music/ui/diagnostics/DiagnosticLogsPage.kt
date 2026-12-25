package com.aurora.music.ui.diagnostics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.diagnostics.DiagnosticDesk
import com.aurora.music.diagnostics.DiagnosticLog
import com.aurora.music.diagnostics.DiagnosticLogs
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.ui.screens.settings.SegmentedChoice
import com.aurora.music.ui.screens.settings.SettingsGroup
import com.aurora.music.ui.screens.settings.SettingsRowDivider
import com.aurora.music.ui.screens.settings.SettingsSectionTitle
import com.aurora.music.ui.screens.settings.storageSize
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.solidColors
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Aurora's own log and the saved recordings. A tap opens one, the button beside it saves it to a file. */
@Composable
internal fun DiagnosticLogsPage(desk: DiagnosticDesk, onOpen: (DiagnosticLog) -> Unit, onSaveFile: (DiagnosticLog) -> Unit) {
    val state by desk.recorder.state.collectAsState()
    val logs by produceState<List<DiagnosticLog>?>(null, state.phase) { value = desk.logs.list() }
    val all = logs ?: return
    Column(Modifier.fillMaxWidth()) {
        all.firstOrNull { !it.recorded }?.let { own ->
            SettingsSectionTitle(appString(R.string.diag_app_log))
            SettingsGroup { LogRow(own, onOpen, onSaveFile) }
        }
        SettingsSectionTitle(appString(R.string.diag_recorded))
        SettingsGroup {
            val recorded = all.filter { it.recorded }
            if (recorded.isEmpty()) Note(appString(R.string.diag_none), Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
            recorded.forEachIndexed { index, log ->
                if (index > 0) SettingsRowDivider()
                LogRow(log, onOpen, onSaveFile)
            }
        }
        Note(appString(R.string.diag_left_out), Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
    }
}

@Composable
private fun LogRow(log: DiagnosticLog, onOpen: (DiagnosticLog) -> Unit, onSaveFile: (DiagnosticLog) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onOpen(log) }.padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(log.title(), style = MaterialTheme.typography.titleSmall)
            Note(eventsAndProblems(log.events, log.problems) + " · " + storageSize(log.bytes))
            if (log.interrupted) Note(appString(R.string.diag_interrupted))
        }
        IconButton(onClick = { onSaveFile(log) }) { Icon(Icons.Filled.Download, appString(R.string.diag_save_file), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
internal fun DiagnosticLog.title(): String = if (!recorded) appString(R.string.diag_app_log_name) else
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(AppStrings.locale).format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))

/** One opened log with its lines, read once. */
internal class OpenLog(val log: DiagnosticLog, private val lines: List<String>) {
    private val onlyProblems by lazy { DiagnosticLogs.problems(lines) }
    var problems by mutableStateOf(false)
    val shown by derivedStateOf { if (problems) onlyProblems else lines }
}

/** Null until it is read. [gone] is for a log that is no longer there. */
@Composable
internal fun openLog(desk: DiagnosticDesk, name: String, gone: () -> Unit): OpenLog? {
    var open by remember(name) { mutableStateOf<OpenLog?>(null) }
    LaunchedEffect(name) {
        val log = desk.logs.list().firstOrNull { it.name == name }
        if (log == null) gone() else open = OpenLog(log, desk.logs.read(log))
    }
    return open
}

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.logLines(open: OpenLog, desk: DiagnosticDesk, onSaveFile: (DiagnosticLog) -> Unit, onShare: ((DiagnosticLog) -> Unit)?, gone: () -> Unit) {
    item {
        val scope = rememberCoroutineScope()
        var asking by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Note(eventsAndProblems(open.log.events, open.log.problems) + " · " + storageSize(open.log.bytes))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onSaveFile(open.log) }) { Text(appString(R.string.diag_save_file)) }
                if (onShare != null) TextButton(onClick = { onShare(open.log) }) { Text(appString(R.string.diag_share)) }
                TextButton(onClick = { asking = true }) { Text(appString(R.string.diag_delete)) }
            }
            SegmentedChoice(listOf(appString(R.string.diag_everything), appString(R.string.diag_problems)), if (open.problems) 1 else 0) { open.problems = it == 1 }
            if (open.shown.isEmpty()) Note(appString(R.string.diag_no_problems))
        }
        if (asking) {
            val colors = solidColors()
            AlertDialog(onDismissRequest = { asking = false }, containerColor = colors.surfaceContainerHigh, titleContentColor = colors.onSurface, textContentColor = colors.onSurface,
                title = { Text(appString(R.string.diag_delete_ask)) }, text = { Text(open.log.title()) },
                confirmButton = { TextButton(onClick = { asking = false; scope.launch { desk.logs.delete(open.log); gone() } }) { Text(appString(R.string.diag_delete)) } },
                dismissButton = { TextButton(onClick = { asking = false }) { Text(appString(R.string.text_cancel_77dfd2)) } })
        }
    }
    items(open.shown) { line -> LogLine(line.ifEmpty { " " }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp)) }
}
