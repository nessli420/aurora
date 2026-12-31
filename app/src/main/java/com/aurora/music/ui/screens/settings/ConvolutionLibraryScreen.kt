package com.aurora.music.ui.screens.settings

import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.RackNodeKind
import com.aurora.music.data.ir.*
import com.aurora.music.localization.appString
import com.aurora.music.playback.engine.SamplePrecision
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LoadingState
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.TextButton
import java.util.Locale
import kotlin.math.log10
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ConvolutionLibraryScreen(contentPadding: PaddingValues, onBack: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as AuroraApplication).container
    val store = container.settingsStore
    val path by container.signalPath.collectAsStateWithLifecycle()
    val playbackRate = path.decoder.format?.rateHz?.takeIf { path.active && it in 8_000..768_000 }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var loadError by remember { mutableStateOf<String?>(null) }
    val libraryFlow = remember(store) {
        store.impulseLibrary.onEach { loadError = null }.catch {
            loadError = it.message ?: appString(R.string.text_could_not_load_the_ir_library_f5856d)
            emit(emptyList())
        }
    }
    val entries by libraryFlow.collectAsStateWithLifecycle<List<ImpulseLibraryEntry>?>(initialValue = null)
    val audio by store.audioPrefs.collectAsStateWithLifecycle<AudioPrefs?>(initialValue = null)
    val rack by store.processingRack.collectAsStateWithLifecycle<ProcessingRack?>(initialValue = null)
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var workingText by remember { mutableStateOf("") }
    var rename by remember { mutableStateOf<ImpulseLibraryEntry?>(null) }
    var delete by remember { mutableStateOf<ImpulseLibraryEntry?>(null) }
    var prepare by remember { mutableStateOf<ImpulseLibraryEntry?>(null) }
    var pendingExportId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingExportPrepared by rememberSaveable { mutableStateOf(false) }
    val ready = entries != null && loadError == null && !busy
    val current = entries?.firstOrNull { it.id == selectedId }
    val selectedPath = audio?.dspConvIrPath.orEmpty()
    val racked = rack?.enabled == true && audio?.dspMode == DspMode.CUSTOM
    val convolutionEnabled = if (racked) {
        rack!!.nodes.any { it.kind == RackNodeKind.CONVOLUTION && !it.bypass && it.wet > 0f }
    } else audio?.dspConvEnabled == true

    fun notify(message: String) { scope.launch { snackbar.showSnackbar(message) } }
    fun perform(label: String, block: suspend () -> Unit) {
        if (busy || loadError != null) return
        busy = true
        workingText = label
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { notify(failure.message ?: appString(R.string.text_could_not_update_the_ir_library_b7593b)) }
            finally { busy = false }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform(appString(R.string.text_importing_wav_5811f7)) {
            val imported = withContext(Dispatchers.IO) {
                val name = runCatching {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Impulse.wav"
                val input = context.contentResolver.openInputStream(uri) ?: error(appString(R.string.text_could_not_open_the_wav_file_ad86f4))
                input.use { store.importImpulse(it, name).getOrThrow() }
            }
            selectedId = imported.id
            notify(appString(R.string.text_ir_imported_08d0ed))
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
        val id = pendingExportId
        val prepared = pendingExportPrepared
        pendingExportId = null
        if (uri != null && id != null) perform(appString(R.string.text_exporting_wav_501d1a)) {
            withContext(Dispatchers.IO) {
                val output = context.contentResolver.openOutputStream(uri, "wt") ?: error(appString(R.string.text_could_not_open_the_destination_ff7025))
                output.use { store.exportImpulse(id, prepared, it).getOrThrow() }
            }
            notify(appString(R.string.text_wav_exported_78ffe9))
        }
    }
    fun exportWav(entry: ImpulseLibraryEntry, prepared: Boolean) {
        if (!ready) return
        pendingExportId = entry.id
        pendingExportPrepared = prepared
        val name = entry.name.filter { it.isLetterOrDigit() || it in " -_" }.trim().take(60).ifBlank { appString(R.string.text_impulse_9ca8ac) }
        runCatching { exporter.launch("$name${if (prepared) " variant" else ""}.wav") }
            .onFailure { pendingExportId = null; notify(appString(R.string.text_no_document_picker_is_available_a8fedf)) }
    }
    fun importWav() {
        runCatching { importer.launch(arrayOf("audio/*", "application/octet-stream")) }.onFailure { notify(appString(R.string.text_no_file_picker_is_available_fb12a4)) }
    }
    fun back() { if (!busy) { if (selectedId != null) selectedId = null else onBack() } }
    BackHandler(onBack = ::back)

    val listState = rememberLazyListState()
    val saved = entries
    val unsaved = selectedPath.isNotBlank() && saved?.none { it.sourcePath == selectedPath || it.prepared?.path == selectedPath } == true
    fun actions(entry: ImpulseLibraryEntry) = listOf(
        RackAction(appString(R.string.text_rename_d3f4cb), ready) { rename = entry },
        RackAction(appString(R.string.text_delete_f6fdbe), ready, danger = true) { delete = entry },
    )
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            RackTopBar(current?.name ?: appString(R.string.text_impulse_responses_b2ac6e), inner = selectedId != null, ::back) {
                if (current != null) RackMenu(appString(R.string.text_actions_for_cf6f1b, current.name)) { actions(current) }
            }
            AudioBusy(busy, workingText)
            if (selectedId == null) RackList(contentPadding, listState) {
                loadError?.let { item { LibraryError(it) } }
                if (!saved.isNullOrEmpty()) item {
                    RackNote(appString(R.string.audio_ir_about))
                    Button(onClick = ::importWav, enabled = ready, modifier = Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 8.dp)) {
                        Icon(Icons.Filled.Add, null)
                        Text(appString(R.string.text_import_wav_962ac2), Modifier.padding(start = 8.dp))
                    }
                }
                if (saved == null) item { LoadingState() }
                else if (saved.isEmpty() && loadError == null) item {
                    EmptyState(Icons.Filled.GraphicEq, appString(R.string.text_no_saved_impulse_responses_5d3fa1), subtitle = appString(R.string.audio_ir_about),
                        action = appString(R.string.text_import_wav_962ac2)) { if (ready) importWav() }
                }
                if (saved != null && (unsaved || saved.isNotEmpty())) item {
                    SettingsGroup {
                        if (unsaved) AudioItemRow(audio?.dspConvIrName.orEmpty().ifBlank { appString(R.string.text_selected_ir_6a167c) }, appString(R.string.audio_ir_not_saved), selected = true) {
                            TextButton(enabled = ready, onClick = { perform(appString(R.string.text_saving_selected_ir_1e5b57)) { selectedId = store.importCurrentImpulse().getOrThrow().id } }) {
                                Text(appString(R.string.audio_ir_keep))
                            }
                        }
                        saved.forEachIndexed { index, entry ->
                            if (unsaved || index > 0) RackDivider(settingsSide())
                            val mark = when (selectedPath) {
                                entry.sourcePath -> appString(R.string.text_original_selected_634e39)
                                entry.prepared?.path -> appString(R.string.text_variant_selected_b06527)
                                else -> null
                            }
                            AudioItemRow(entry.name, entry.sourceMetadata.summary(), mark != null, mark, enabled = ready, onClick = { selectedId = entry.id }) {
                                RackMenu(appString(R.string.text_actions_for_cf6f1b, entry.name)) { actions(entry) }
                            }
                        }
                    }
                }
            } else RackPage(contentPadding) {
                loadError?.let { LibraryError(it) }
                if (current != null) {
                    ImpulseDetails(current, ready, selectedPath, playbackRate, convolutionEnabled.takeIf { !racked && audio != null && rack != null },
                        onPlay = { on -> scope.launch { store.setDspConvEnabled(on) } },
                        onSelect = { prepared -> perform(appString(R.string.text_selecting_ir_cac365)) {
                            store.selectImpulse(current.id, prepared).getOrThrow()
                            notify(appString(R.string.text_ir_selected_9c0796))
                        } }, onExport = { exportWav(current, it) }, onPrepare = { prepare = current })
                    if (!convolutionEnabled && racked) RackNote(appString(R.string.text_enable_convolution_in_equalizer_or_processing_rack_a19cc2))
                } else if (entries != null && loadError == null) RackNote(appString(R.string.text_this_ir_is_no_longer_in_the_library_7118f3))
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = contentPadding.calculateBottomPadding() + 8.dp))
    }
    rename?.let { entry -> ImpulseNameDialog(entry.name, onDismiss = { rename = null }) { name ->
        rename = null
        perform(appString(R.string.text_renaming_ir_4c7642)) { store.renameImpulse(entry.id, name).getOrThrow() }
    } }
    delete?.let { entry -> AlertDialog(onDismissRequest = { if (!busy) delete = null }, title = { AudioDialogTitle(appString(R.string.text_delete_137cdc, (entry.name))) },
        text = { Text(appString(R.string.text_removes_this_library_entry_selected_irs_and_saved_presets_stay_un_0fb84e)) },
        confirmButton = { TextButton(enabled = ready, onClick = { perform(appString(R.string.text_deleting_ir_794fb8)) {
            store.deleteImpulse(entry.id).getOrThrow()
            delete = null
            if (selectedId == entry.id) selectedId = null
        } }) { Text(appString(R.string.text_delete_f6fdbe), color = if (ready) MaterialTheme.colorScheme.error else Color.Unspecified) } }, dismissButton = { TextButton(enabled = !busy, onClick = { delete = null }) { Text(appString(R.string.text_cancel_77dfd2)) } }) }
    prepare?.let { entry -> ImpulsePreparationDialog(entry, onDismiss = { prepare = null }, onSave = { options ->
        store.prepareImpulse(entry.id, options).getOrThrow()
        prepare = null
        notify(appString(R.string.text_variant_saved_f3c476))
    }) }
}

@Composable
private fun LibraryError(message: String) = SettingsGroup {
    AudioCard(appString(R.string.text_ir_library_unavailable_ba529f), error = true) {
        AudioLine(message)
        AudioLine(appString(R.string.text_changes_are_disabled_restore_a_backup_to_recover_the_library_8962a5))
    }
}

@Composable
private fun ImpulseDetails(entry: ImpulseLibraryEntry, enabled: Boolean, selectedPath: String, playbackRate: Int?, playing: Boolean?, onPlay: (Boolean) -> Unit,
    onSelect: (Boolean) -> Unit, onExport: (Boolean) -> Unit, onPrepare: () -> Unit) {
    var prepared by rememberSaveable(entry.id) { mutableStateOf(false) }
    val showingPrepared = prepared && entry.prepared != null
    val assetPath = if (showingPrepared) entry.prepared!!.path else entry.sourcePath
    val metadata = if (showingPrepared) entry.prepared!!.metadata else entry.sourceMetadata
    val targetRate = playbackRate ?: metadata.sampleRate
    val estimate = remember(metadata, targetRate) { ImpulseLibraryFiles.estimate(metadata, targetRate) }
    var showSize by rememberSaveable(entry.id) { mutableStateOf(false) }
    var preview by remember(entry, showingPrepared) { mutableStateOf<ImpulsePreview?>(null) }
    var previewError by remember(entry, showingPrepared) { mutableStateOf<String?>(null) }
    LaunchedEffect(entry, showingPrepared) {
        val result = withContext(Dispatchers.IO) { ImpulseLibraryFiles.preview(entry, showingPrepared) }
        result.onSuccess { preview = it }.onFailure { previewError = it.message ?: appString(R.string.text_could_not_read_the_waveform_f99d0d) }
    }
    if (entry.prepared != null) SegmentedChoice(listOf(appString(R.string.text_original_c0a806), appString(R.string.text_variant_cc91b1)), if (showingPrepared) 1 else 0,
        Modifier.padding(horizontal = settingsSide(), vertical = 8.dp)) { prepared = it == 1 }
    SettingsGroup {
        AudioCard(metadata.summary()) {
            AudioLine(appString(R.string.text_frames_ms_753397, (metadata.frames), (impulseNumber(metadata.frames * 1000.0 / metadata.sampleRate))))
            val format = when (metadata.precision) {
                SamplePrecision.FLOAT_32 -> appString(R.string.text_32_bit_float_a68053)
                SamplePrecision.FLOAT_64 -> appString(R.string.text_64_bit_float_eaae87)
                else -> appString(R.string.text_bit_pcm_692bdd, (metadata.validBits))
            }
            AudioLine(appString(R.string.text_peak_6a5678, (format), (metadata.peak.peakLabel())))
            AudioLine(appString(R.string.text_source_e9f395, (entry.sourceName)))
            if (showingPrepared) {
                val options = entry.prepared!!.preparation
                AudioLine(buildList {
                    add(appString(R.string.text_frames_fef602, (options.startFrame), (options.endFrameExclusive)))
                    if (options.normalization != ImpulseNormalization.NONE) add(options.normalization.label())
                    if (options.minimumPhase) add(appString(R.string.text_minimum_phase_500a84))
                    if (options.delayFrames > 0) add(appString(R.string.text_ms_delay_3db8d0, (impulseNumber(options.delayFrames * 1000.0 / metadata.sampleRate))))
                }.joinToString(" · "))
            }
            when {
                preview != null -> ImpulseWaveform(preview!!)
                previewError != null -> AudioLine(previewError!!, error = true)
                else -> LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (!estimate.supported) AudioLine(appString(R.string.text_too_long_at_khz_trim_first_79c65a, (impulseNumber(targetRate / 1000.0))), error = true)
        }
    }
    val chosen = selectedPath == assetPath
    Button(onClick = { onSelect(showingPrepared) }, enabled = enabled && !chosen && preview != null && estimate.supported,
        modifier = Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 12.dp)) {
        Text(if (chosen) appString(R.string.audio_in_use) else appString(R.string.audio_ir_use))
    }
    // a chosen response is silent until it is switched on
    if (chosen && playing != null) {
        SettingsGroup { SoundSwitchRow(Icons.Filled.GraphicEq, appString(R.string.rack_impulse), appString(R.string.rack_about_convolution), playing, onPlay) }
        AudioGap()
    }
    SettingsGroup {
        RowScaffold(Icons.Filled.ContentCut, appString(R.string.text_prepare_impulse_828a45), appString(R.string.audio_ir_prepare_hint), { if (enabled) onPrepare() }) {}
        SettingsRowDivider()
        RowScaffold(Icons.Filled.SaveAlt, appString(R.string.text_export_wav_f98f7d), null, { if (enabled) onExport(showingPrepared) }) {}
    }
    AudioGap()
    RackFold(appString(R.string.text_playback_size_aeb4ca), null, showSize, { showSize = !showSize }) {
        AudioCard(null) {
            AudioLine(appString(R.string.text_khz_32b265, (impulseNumber(targetRate / 1000.0)), (if (playbackRate == null) appString(R.string.text_source_rate_cf5128) else appString(R.string.text_current_playback_27f5a5))))
            AudioLine(appString(R.string.text_taps_estimated_memory_mib_88d38b, (estimate.targetFrames), (impulseNumber((estimate.decodedBytes + estimate.partitionBytes) / 1048576.0))))
            if (estimate.resamplingDelayFrames > 0) AudioLine(appString(R.string.text_src_delay_ms_165eac, (impulseNumber(estimate.resamplingDelayFrames * 1000.0 / targetRate))))
        }
    }
}

@Composable
private fun ImpulseNameDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onDismiss, title = { AudioDialogTitle(appString(R.string.text_rename_ir_350160)) }, text = {
        OutlinedTextField(name, { name = it.take(80) }, label = { Text(appString(R.string.text_name_709a23)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }, confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim()) }) { Text(appString(R.string.text_save_efc007)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) } })
}

internal fun ImpulseMetadata.summary(): String = appString(R.string.text_khz_368e33, (when (channels) { 1 -> appString(R.string.text_mono_c5c553); 4 -> appString(R.string.text_true_stereo_ll_lr_rl_rr_f8b7db); else -> appString(R.string.text_stereo_f4f390) }), (impulseNumber(sampleRate / 1000.0)))
internal fun impulseNumber(value: Double): String = String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')
internal fun Double.peakLabel(): String = if (this == 0.0) "−∞ dBFS" else "${impulseNumber(20.0 * log10(this)).replace('-', '−')} dBFS"
