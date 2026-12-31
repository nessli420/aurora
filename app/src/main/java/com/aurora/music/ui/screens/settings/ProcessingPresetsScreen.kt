package com.aurora.music.ui.screens.settings

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Route
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.PlaybackPrefs
import com.aurora.music.data.PresetInUse
import com.aurora.music.data.ProcessingPreset
import com.aurora.music.data.ProcessingPresetLibrary
import com.aurora.music.data.ProcessingRack
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LoadingState
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.TextButton
import java.io.IOException
import java.util.zip.ZipException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class PresetNameMode { SAVE, RENAME, DUPLICATE }
private data class Sound(val presets: ProcessingPresetLibrary, val audio: AudioPrefs, val playback: PlaybackPrefs, val rack: ProcessingRack)
private data class PresetNameDialog(val mode: PresetNameMode, val preset: ProcessingPreset? = null)

@Composable
fun ProcessingPresetsScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpenSignalPath: () -> Unit,
) {
    val context = LocalContext.current
    val store = (context.applicationContext as AuroraApplication).container.settingsStore
    val library by store.processingPresetLibrary.collectAsStateWithLifecycle<ProcessingPresetLibrary?>(initialValue = null)
    val autoEqAutoSwitch by store.autoEqAutoSwitch.collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var busy by remember { mutableStateOf(false) }
    var busyMessage by remember { mutableStateOf(appString(R.string.text_updating_preset_aae445)) }
    var nameDialog by remember { mutableStateOf<PresetNameDialog?>(null) }
    var deleteTarget by remember { mutableStateOf<ProcessingPreset?>(null) }
    var lastAction by remember { mutableStateOf<String?>(null) }
    var actionFailed by remember { mutableStateOf(false) }
    var pendingExportId by rememberSaveable { mutableStateOf<String?>(null) }
    var showOutputBindings by rememberSaveable { mutableStateOf(false) }
    var lastUsed by remember { mutableStateOf<String?>(null) }
    val inUse by remember(store) {
        val impulses = combine(store.impulseLibrary.catch { emit(emptyList()) }, store.processingRackAssets.catch { emit(emptyList()) }) { saved, active -> saved + active }
        combine(store.processingPresetLibrary, store.audioPrefs, store.playbackPrefs, store.processingRack, impulses) { presets, audio, playback, rack, responses ->
            Sound(presets, audio, playback, rack) to responses
        }.conflate().map { (now, responses) -> PresetInUse.find(now.presets.presets, now.audio, now.playback, now.rack, responses).map { it.id } }.flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    if (showOutputBindings) {
        OutputPresetBindingsScreen(contentPadding) { showOutputBindings = false }
        return
    }

    fun perform(progressMessage: String = appString(R.string.text_updating_preset_aae445), operation: suspend () -> String) {
        if (busy) return
        busy = true
        busyMessage = progressMessage
        scope.launch {
            val message = try {
                operation().also { actionFailed = false }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ZipException) {
                actionFailed = true
                appString(R.string.text_this_file_is_not_a_valid_preset_archive_or_it_is_damaged_choose_a_fc090e)
            } catch (error: IOException) {
                actionFailed = true
                appString(R.string.text_could_not_read_or_write_the_preset_file_check_access_to_the_selec_56fd44)
            } catch (error: SecurityException) {
                actionFailed = true
                appString(R.string.text_access_to_the_selected_file_was_denied_choose_the_file_or_locatio_467687)
            } catch (error: Exception) {
                actionFailed = true
                error.message ?: appString(R.string.text_could_not_update_the_preset_please_try_again_12c9d8)
            } finally {
                busy = false
            }
            lastAction = message
            snackbar.showSnackbar(message)
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val presetId = pendingExportId
        pendingExportId = null
        if (uri != null && presetId != null) {
            perform(appString(R.string.text_exporting_preset_f23e43)) {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri, "wt")
                        ?: error(appString(R.string.text_could_not_open_the_selected_location_for_saving_d2bee1))
                    output.use { store.exportProcessingPreset(presetId, it).getOrThrow() }
                }
                appString(R.string.text_preset_exported_with_its_saved_settings_and_any_impulse_response_58728a)
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            perform(appString(R.string.text_importing_preset_21cb3f)) {
                val imported = withContext(Dispatchers.IO) {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error(appString(R.string.text_could_not_open_the_selected_preset_file_42fc48))
                    input.use { store.importProcessingPreset(it).getOrThrow() }
                }
                appString(R.string.audio_preset_imported, (imported.name))
            }
        }
    }
    val noPicker = { perform { error(appString(R.string.text_no_file_picker_is_available_enable_a_files_app_and_try_again_3fdf0a)) } }
    fun exportPreset(preset: ProcessingPreset) {
        pendingExportId = preset.id
        try { exportLauncher.launch(processingPresetFileName(preset.name)) }
        catch (_: ActivityNotFoundException) { pendingExportId = null; noPicker() }
    }
    fun importPreset() {
        try { importLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }
        catch (_: ActivityNotFoundException) { noPicker() }
    }

    val editable = library != null && library?.error == null && !busy && pendingExportId == null
    val presets = library?.presets.orEmpty()
    // equal presets are all heard, but only one of them can be the chosen one
    val current = lastUsed?.takeIf { it in inUse } ?: inUse.firstOrNull()
    val listState = rememberLazyListState()
    val title = appString(R.string.text_saved_processing_presets_f22d4b)
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            RackTopBar(title, inner = false, onBack) {
                RackMenu(appString(R.string.text_actions_for_cf6f1b, title)) { listOf(RackAction(appString(R.string.text_import_preset_a72e4d), editable) { importPreset() }) }
            }
            AudioBusy(busy && busyMessage != appString(R.string.text_updating_preset_aae445), busyMessage)
            RackList(contentPadding, listState) {
                if (presets.isNotEmpty()) item {
                    RackNote(appString(R.string.audio_presets_about))
                    Button(onClick = { nameDialog = PresetNameDialog(PresetNameMode.SAVE) }, enabled = editable,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 8.dp)) {
                        Icon(Icons.Filled.Add, null)
                        Text(appString(R.string.audio_save_sound), Modifier.padding(start = 8.dp))
                    }
                }
                if (autoEqAutoSwitch) item { RackNote(appString(R.string.text_manual_presets_pause_automatic_switching_76e93a)) }
                library?.error?.let { error -> item { SettingsGroup { AudioCard(appString(R.string.text_presets_unavailable_d18129), error = true) { AudioLine(error) } } } }
                lastAction?.takeIf { actionFailed }?.let { message ->
                    item { Text(message, Modifier.padding(horizontal = settingsSide(), vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                }
                if (library == null) item { LoadingState() }
                else if (library?.error == null && presets.isEmpty()) item {
                    EmptyState(Icons.Filled.Bookmark, appString(R.string.text_no_saved_presets_yet_a819ff), subtitle = appString(R.string.audio_presets_empty),
                        action = appString(R.string.audio_save_sound)) { if (editable) nameDialog = PresetNameDialog(PresetNameMode.SAVE) }
                }
                if (presets.isNotEmpty()) item {
                    SettingsGroup {
                        Column(Modifier.selectableGroup()) {
                            presets.forEachIndexed { index, preset ->
                                if (index > 0) RackDivider(settingsSide())
                                val selected = preset.id == current
                                AudioItemRow(preset.name, preset.contents(), selected, if (selected) appString(R.string.audio_in_use) else null, enabled = editable, choice = true, onClick = {
                                    lastUsed = preset.id
                                    perform {
                                        val applied = store.applyProcessingPreset(preset.id).getOrThrow()
                                        appString(R.string.text_applied_3d3cce, (applied.presetName)) + if (applied.restartRequired)
                                            appString(R.string.text_restart_aurora_to_activate_the_changed_output_or_engine_settings_b7046b)
                                        else ""
                                    }
                                }) {
                                    RackMenu(appString(R.string.text_actions_for_cf6f1b, preset.name)) { listOf(
                                        RackAction(appString(R.string.text_rename_d3f4cb), editable) { nameDialog = PresetNameDialog(PresetNameMode.RENAME, preset) },
                                        RackAction(appString(R.string.text_duplicate_972d57), editable) { nameDialog = PresetNameDialog(PresetNameMode.DUPLICATE, preset) },
                                        RackAction(appString(R.string.text_export_f3e4fa), editable) { exportPreset(preset) },
                                        RackAction(appString(R.string.text_delete_f6fdbe), editable, danger = true) { deleteTarget = preset },
                                    ) }
                                }
                            }
                        }
                    }
                }
                item { SettingsSectionTitle(appString(R.string.nav_section_more)) }
                item {
                    SettingsGroup {
                        SettingsNavRow(Icons.Filled.Devices, appString(R.string.text_output_presets_8523fd), appString(R.string.audio_output_presets_hint)) { if (!busy) showOutputBindings = true }
                        SettingsRowDivider()
                        SettingsDestinationRow(Icons.Filled.Route, SettingsDestinations.signalPath,
                            appString(R.string.text_inspect_the_active_processing_after_applying_a_preset_c9b6f4), onClick = onOpenSignalPath)
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = contentPadding.calculateBottomPadding()))
    }

    nameDialog?.let { dialog ->
        ProcessingPresetNameDialog(
            dialog = dialog,
            onDismiss = { nameDialog = null },
            onConfirm = { name ->
                nameDialog = null
                perform {
                    when (dialog.mode) {
                        PresetNameMode.SAVE -> store.saveProcessingPreset(name).getOrThrow().let { lastUsed = it.id; appString(R.string.text_saved_290e9d, it.name) }
                        PresetNameMode.RENAME -> {
                            store.renameProcessingPreset(requireNotNull(dialog.preset).id, name).getOrThrow()
                            appString(R.string.text_renamed_preset_to_5dc3bd, (name))
                        }
                        PresetNameMode.DUPLICATE -> appString(R.string.text_created_137992, (store.duplicateProcessingPreset(requireNotNull(dialog.preset).id, name).getOrThrow().name))
                    }
                }
            },
        )
    }
    deleteTarget?.let { preset ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { AudioDialogTitle(appString(R.string.text_delete_preset_f004e2)) },
            text = { Text(appString(R.string.text_delete_your_current_audio_settings_will_stay_as_they_are_243d73, (preset.name))) },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    perform {
                        store.deleteProcessingPreset(preset.id).getOrThrow()
                        appString(R.string.text_deleted_c338d3, (preset.name))
                    }
                }) { Text(appString(R.string.text_delete_f6fdbe), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text(appString(R.string.text_cancel_77dfd2)) } },
        )
    }
}

private fun ProcessingPreset.contents(): String = buildList {
    if (rack.enabled) add(appString(R.string.audio_rack_stages, rack.name, rack.nodes.size))
    else {
        add(appString(when (audio.dspMode) {
            DspMode.CUSTOM -> R.string.text_custom_dsp_df083c
            DspMode.SYSTEM -> R.string.text_system_effects_d5a44a
            else -> R.string.text_tone_shaping_off_37d5aa
        }))
        if (audio.dspConvEnabled) add(appString(R.string.text_convolution_206000, (audio.dspConvIrName.ifBlank { appString(R.string.text_saved_impulse_response_a5fc40) })))
    }
    when (audio.replayGain) { 1 -> add(appString(R.string.text_track_replaygain_ddc5fd)); 2 -> add(appString(R.string.text_album_replaygain_23ed6d)) }
    if (playback.defaultSpeed != 1f) add(appString(R.string.text_default_speed_3297b3, (playback.defaultSpeed)))
    if (playback.monoAudio) add(appString(R.string.text_mono_c5c553))
    if (playback.skipSilence) add(appString(R.string.text_skip_silence_3d4da2))
    if (playback.crossfadeSec > 0) add(appString(R.string.text_s_crossfade_0fa271, (playback.crossfadeSec)))
    if (playback.bitPerfectUsb) add(appString(R.string.text_direct_usb_requested_fe8923))
    else if (playback.preferHighRes) add(appString(R.string.text_android_output_hi_res_preferred_aaeb20))
    if (playback.independentOutput) add(appString(R.string.text_independent_output_on_other_apps_can_keep_playing_b84f60))
}.joinToString(" · ")

private fun processingPresetFileName(name: String): String {
    val base = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
        .trim().take(64).trimEnd('.', ' ').ifBlank { "aurora-preset" }
    return "$base.aurorapreset.zip"
}

@Composable
private fun ProcessingPresetNameDialog(dialog: PresetNameDialog, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember(dialog) {
        mutableStateOf(when (dialog.mode) {
            PresetNameMode.SAVE -> ""
            PresetNameMode.RENAME -> dialog.preset?.name.orEmpty()
            PresetNameMode.DUPLICATE -> appString(R.string.text_copy_37e469, (dialog.preset?.name.orEmpty().take(70)))
        })
    }
    val focus = remember { FocusRequester() }
    val title = when (dialog.mode) { PresetNameMode.SAVE -> appString(R.string.audio_save_sound); PresetNameMode.RENAME -> appString(R.string.text_rename_preset_52abbe); PresetNameMode.DUPLICATE -> appString(R.string.text_duplicate_preset_27bc59) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { AudioDialogTitle(title) },
        text = {
            LaunchedEffect(Unit) { focus.requestFocus() }
            OutlinedTextField(value = name, onValueChange = { name = it.take(80) }, label = { Text(appString(R.string.text_preset_name_eb39e1)) },
                singleLine = true, supportingText = { Text("${name.length}/80") }, modifier = Modifier.fillMaxWidth().focusRequester(focus))
        },
        confirmButton = { TextButton(onClick = { onConfirm(name.trim()) }, enabled = name.isNotBlank()) { Text(if (dialog.mode == PresetNameMode.DUPLICATE) appString(R.string.text_duplicate_972d57) else appString(R.string.text_save_efc007)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) } },
    )
}
