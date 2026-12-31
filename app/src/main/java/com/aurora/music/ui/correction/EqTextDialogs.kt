package com.aurora.music.ui.correction

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.EqImport
import com.aurora.music.data.FilterType
import com.aurora.music.data.ParamBand
import com.aurora.music.data.ParsedEq
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackEqTextCodec
import com.aurora.music.localization.appString
import com.aurora.music.ui.screens.settings.AudioDialogTitle
import com.aurora.music.ui.screens.settings.eqDb
import com.aurora.music.ui.screens.settings.eqFrequency
import com.aurora.music.ui.screens.settings.eqNumber
import com.aurora.music.ui.screens.settings.rememberEqFileReader
import com.aurora.music.ui.screens.settings.shownName
import com.aurora.music.ui.theme.OutlinedButton
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.solidColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

internal class EqFile(val text: String, val name: String?)

@Composable
internal fun RackEqImportDialog(rack: ProcessingRack, onDismiss: () -> Unit, onAppend: suspend (ParsedEq, String) -> Result<Unit>) =
    EqImportDialog(appString(R.string.text_import_parametric_eq_658f13), appString(R.string.text_name_for_new_stages_1e46f9), appString(R.string.text_append_stages_b1532d),
        check = { eq, name -> RackEqTextCodec.appendToRack(rack, eq, name).exceptionOrNull()?.message }, onDismiss = onDismiss, onUse = onAppend) { eq ->
        Text(if (eq.preampDb == 0f) appString(R.string.text_adds_one_equalizer_stage_at_the_end_of_the_rack_fdf7b1) else
            appString(R.string.text_adds_gain_equalizer_at_the_end_of_the_rack_5266e9, eqDb(eq.preampDb.toDouble())), style = MaterialTheme.typography.bodySmall)
        Text(if (rack.enabled) appString(R.string.text_this_rack_is_active_appended_stages_will_affect_playback_92bdc8) else
            appString(R.string.rack_off_here), style = MaterialTheme.typography.bodySmall)
    }

/** Shows what a file gives and what it does not before anything is used. */
@Composable
internal fun EqImportDialog(title: String, nameLabel: String, action: String, check: (ParsedEq, String) -> String? = { _, _ -> null },
    onDismiss: () -> Unit, onUse: suspend (ParsedEq, String) -> Result<Unit>, notes: @Composable (ParsedEq) -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val readFile = rememberEqFileReader()
    var text by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(appString(R.string.text_imported_eq_1d62f7)) }
    var found by remember { mutableStateOf<EqImport?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun work(failure: Int, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { block() } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { error = e.message ?: appString(failure) }
            finally { busy = false }
        }
    }
    suspend fun preview(source: String) {
        found = withContext(Dispatchers.Default) { RackEqTextCodec.read(source) }.getOrThrow()
    }

    val shown = found
    val refused = shown?.takeUnless { it.eq.isFlat }?.let { check(it.eq, name) }
    AlertDialog(containerColor = solidColors().surfaceContainerHigh, onDismissRequest = { if (!busy) onDismiss() }, title = { AudioDialogTitle(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (shown == null) {
                Text(appString(R.string.eq_import_formats), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    work(R.string.text_could_not_read_the_selected_file_ec63f7) {
                        val file = readFile()
                        if (file != null) {
                            text = file.text
                            file.name?.substringBeforeLast('.')?.trim()?.takeIf { it.isNotBlank() }?.let { name = it.take(80) }
                            preview(file.text)
                        }
                    }
                }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(appString(R.string.text_open_eq_text_file_33f801)) }
                OutlinedTextField(text, { candidate ->
                    val fits = candidate.toByteArray(Charsets.UTF_8).size <= RackEqTextCodec.MAX_TEXT_BYTES
                    if (fits) text = candidate
                    error = if (fits) null else appString(R.string.text_eq_text_must_be_256_kib_or_smaller_7631fb)
                }, label = { Text(appString(R.string.text_eq_text_7e59d7)) }, modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 6, enabled = !busy,
                    placeholder = { Text("Preamp: -3 dB\nFilter 1: ON PK Fc 1000 Hz Gain 2 dB Q 1") })
            } else TextButton(onClick = { found = null; error = null }, enabled = !busy) { Text(appString(R.string.text_edit_source_text_f113e8)) }
            OutlinedTextField(name, { name = it.take(80) }, label = { Text(nameLabel) }, singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (shown != null) {
                Text(appString(R.string.text_import_preview_fabb5c), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                ImportPreview(shown)
                if (!shown.eq.isFlat) notes(shown.eq)
            }
            if (!busy) (error ?: refused)?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }, confirmButton = {
        val ready = if (shown == null) text.isNotBlank() else !shown.eq.isFlat && name.isNotBlank() && refused == null
        TextButton(enabled = !busy && ready, onClick = {
            if (shown == null) work(R.string.text_could_not_read_this_eq_text_b560e5) { preview(text) }
            else work(R.string.eq_import_failed) { onUse(shown.eq, name).getOrThrow(); onDismiss() }
        }) { Text(if (shown == null) appString(R.string.text_preview_f1fbb2) else action) }
    }, dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(appString(R.string.text_cancel_77dfd2)) } })
}

@Composable
private fun ImportPreview(found: EqImport) {
    val eq = found.eq
    Text(if (eq.isFlat) appString(R.string.eq_import_empty) else eq.summary(), style = MaterialTheme.typography.bodyMedium)
    found.graphicErrorDb?.let { Text(appString(R.string.eq_import_graphic, String.format(Locale.getDefault(), "%.1f", it)), style = MaterialTheme.typography.bodySmall) }
    if (found.approximated > 0) Text(appString(R.string.eq_import_close, found.approximated.toString()), style = MaterialTheme.typography.bodySmall)
    if (eq.filterCount > 0) Column(Modifier.heightIn(max = 150.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        listOf("" to eq.bands, " · L" to eq.left, " · R" to eq.right).flatMap { (side, bands) -> bands.map { it.text() + side } }
            .forEachIndexed { index, line -> Text("${index + 1}. $line", style = MaterialTheme.typography.bodySmall) }
    }
    if (found.skipped.isNotEmpty()) {
        Text(appString(R.string.eq_import_skipped, found.skipped.size.toString()), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.tertiary)
        Column(Modifier.heightIn(max = 150.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            found.skipped.take(SHOWN_LINES).forEach { skipped ->
                Text((if (skipped.line > 0) "${skipped.line}. " else "") + skipped.text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(skipped.reason.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun ParamBand.text(): String = if (filterType == FilterType.CUSTOM_BIQUAD) filterType.label else listOfNotNull(filterType.label,
    eqFrequency(freqHz.toDouble()), eqDb(gainDb.toDouble()).takeIf { filterType.hasGain }, "Q ${eqNumber(q.toDouble())}",
    appString(R.string.text_off_e3de5a).takeUnless { isEnabled }).joinToString(" · ")

@Composable
internal fun RackEqExportDialog(node: ProcessingRackNode, onDismiss: () -> Unit, onSaveText: (String) -> Unit, onOpenPresets: () -> Unit) {
    val eq = remember(node) { runCatching { RackEqTextCodec.exported(node) } }
    val encoded = remember(node) { eq.mapCatching { RackEqTextCodec.encode(it) } }
    AlertDialog(containerColor = solidColors().surfaceContainerHigh, onDismissRequest = onDismiss, title = { AudioDialogTitle(appString(R.string.text_export_parametric_eq_text_39190f)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(node.shownName(), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            eq.getOrNull()?.let { Text(it.summary(), style = MaterialTheme.typography.bodyMedium) }
            Text(appString(R.string.eq_export_note), style = MaterialTheme.typography.bodySmall)
            if (node.audio.dspParametric.any { it.type >= FilterType.TILT.code }) Text(appString(R.string.text_exports_aurora_eq_json_for_these_filter_types_368863), style = MaterialTheme.typography.bodySmall)
            encoded.exceptionOrNull()?.let { Text(it.message ?: appString(R.string.text_these_filters_cannot_be_represented_in_the_eq_text_format_025451),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = onOpenPresets) { Text(appString(R.string.text_open_full_processing_presets_8abd2a)) }
        }
    }, confirmButton = {
        // the dialog's own row lays buttons over each other once one of them needs two lines
        FlowRow(horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) }
            TextButton(onClick = { onSaveText(encoded.getOrThrow()) }, enabled = encoded.isSuccess) { Text(appString(R.string.text_save_text_file_5aabc3)) }
        }
    })
}

private const val SHOWN_LINES = 200
