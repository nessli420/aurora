package com.aurora.music.ui.screens.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.data.ProcessingPresetLibrary
import com.aurora.music.localization.appString
import com.aurora.music.playback.compare.ComparisonLevels
import com.aurora.music.playback.compare.ComparisonMethod
import com.aurora.music.playback.compare.ComparisonSelection
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.launchOrTell
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.OutlinedButton
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.viewmodel.ComparisonViewModel
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ComparisonScreen(contentPadding: PaddingValues, onBack: () -> Unit,
    onOpenPresets: () -> Unit, currentSource: String = "", currentTitle: String = "",
    model: ComparisonViewModel = viewModel()) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val store = (context.applicationContext as AuroraApplication).container.settingsStore
    val loaded by store.processingPresetLibrary.collectAsStateWithLifecycle<ProcessingPresetLibrary?>(null)
    val library = loaded ?: ProcessingPresetLibrary()
    val state by model.state.collectAsStateWithLifecycle()
    var aId by rememberSaveable { mutableStateOf("") }
    var bId by rememberSaveable { mutableStateOf("") }
    var source by rememberSaveable { mutableStateOf(currentSource) }
    var sourceLabel by rememberSaveable { mutableStateOf(currentTitle) }
    var start by rememberSaveable { mutableStateOf("0") }
    var blind by rememberSaveable { mutableStateOf(false) }
    var exported by remember { mutableStateOf<Boolean?>(null) }
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            source = uri.toString()
            sourceLabel = appString(R.string.text_selected_audio_file_fd51b5)
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) state.result?.let { result ->
            scope.launch {
                exported = runCatching {
                    withContext(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { out ->
                            out.appendLine("Aurora ABX")
                            out.appendLine(appString(R.string.text_protocol_fixed_trials_independent_random_x_per_trial_8b5cae, (result.planned)))
                            out.appendLine(appString(R.string.text_answered_dc317a, (result.answered)))
                            out.appendLine(appString(R.string.text_correct_57cbf9, (result.correct)))
                            out.appendLine(appString(R.string.text_interrupted_403186, (result.interrupted)))
                            result.probability?.let { out.appendLine(appString(R.string.text_one_sided_chance_probability_56287c, (it))) }
                            out.appendLine(appString(if (state.levels?.method == ComparisonMethod.RMS) R.string.comparison_match_rms else R.string.comparison_match_loudness))
                            out.appendLine(appString(R.string.text_output_hz_float_pcm_same_route_and_volume_e7768a, (state.rate)))
                            out.appendLine(appString(R.string.text_selection_frames_b3c1b7, (state.selectionFrames)))
                            state.levels?.let { levels ->
                                out.appendLine(appString(R.string.text_linear_gains_a_b_0f2e4c, (levels.gainA), (levels.gainB)))
                                out.appendLine(levels.text())
                            }
                            result.trials.forEach { trial ->
                                out.appendLine(appString(R.string.text_trial_guess_x_e02d03, (trial.number), (if (trial.guessA) "A" else "B"), (if (trial.xIsA) "A" else "B")))
                            }
                        }
                    }
                }.isSuccess
            }
        }
    }
    DisposableEffect(owner, model) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) model.stop()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); model.stop() }
    }
    LaunchedEffect(loaded?.presets) {
        // until they are read, the presets chosen before a visit to another page aren't known to be gone
        val presets = loaded?.presets ?: return@LaunchedEffect
        if (presets.none { it.id == aId }) aId = presets.firstOrNull()?.id.orEmpty()
        if (presets.none { it.id == bId }) bId = presets.getOrNull(1)?.id ?: aId
    }
    val setup = !state.active && !state.preparing
    val listState = rememberLazyListState()
    fun begin() {
        val a = library.presets.first { it.id == aId }; val b = library.presets.first { it.id == bId }
        model.start(Uri.parse(source), start.toIntOrNull() ?: 0, a, b, blind)
    }
    Column(Modifier.fillMaxSize()) {
        RackTopBar(appString(R.string.text_compare_presets_b7d8ea), inner = false, onBack = { model.stop(); onBack() })
        RackList(contentPadding, listState) {
            if (setup && loaded != null && library.error == null && library.presets.isEmpty()) item {
                EmptyState(Icons.Filled.Compare, appString(R.string.text_save_a_preset_first_0d40db), subtitle = appString(R.string.audio_compare_about),
                    action = appString(R.string.text_saved_processing_presets_f22d4b), onAction = onOpenPresets)
            }
            if (setup && library.presets.isNotEmpty()) {
                item { RackNote(appString(R.string.audio_compare_about)) }
                item {
                    SettingsGroup {
                        val names = library.presets.map { it.name }
                        RackChoiceRow(appString(R.string.audio_compare_preset, "A"), names, library.presets.indexOfFirst { it.id == aId }) { aId = library.presets[it].id }
                        RackDivider(settingsSide())
                        RackChoiceRow(appString(R.string.audio_compare_preset, "B"), names, library.presets.indexOfFirst { it.id == bId }) { bId = library.presets[it].id }
                    }
                }
                item { SettingsSectionTitle(appString(R.string.text_song_bd1189)) }
                item {
                    SettingsGroup {
                        RowScaffold(Icons.Filled.MusicNote, sourceLabel.ifBlank { appString(R.string.audio_compare_no_song) }, appString(R.string.text_choose_audio_ea6db7), { pick.launchOrTell(context, arrayOf("audio/*")) }) {}
                        if (currentSource.isNotBlank() && source != currentSource) {
                            SettingsRowDivider()
                            RowScaffold(Icons.Filled.PlayArrow, appString(R.string.text_use_current_track_5c31d5), currentTitle, { source = currentSource; sourceLabel = currentTitle }) {}
                        }
                        SettingsCell(10.dp) {
                            OutlinedTextField(value = start, onValueChange = { start = it.filter(Char::isDigit).take(5) },
                                label = { Text(appString(R.string.text_start_at_seconds_d4e717)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                item {
                    AudioGap()
                    SettingsGroup {
                        SettingsSwitchRow(title = appString(R.string.text_blind_abx_16_trials_eab67b), subtitle = appString(R.string.audio_compare_blind_hint), checked = blind, onCheckedChange = { blind = it })
                    }
                    Button(::begin, Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 12.dp), enabled = source.isNotBlank() && aId.isNotBlank() && bId.isNotBlank()) {
                        Text(if (blind) appString(R.string.text_start_abx_d3d188) else appString(R.string.text_start_a_b_6348cf))
                    }
                    RackNote(appString(R.string.comparison_selection_hint))
                }
            }
            if (state.preparing) item {
                Column(Modifier.padding(horizontal = settingsSide(), vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(appString(R.string.text_preparing_both_presets_04bd1f), style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick = { model.stop() }) { Text(appString(R.string.text_cancel_77dfd2)) }
                }
            }
            if (state.active) item {
                Column(Modifier.padding(horizontal = settingsSide(), vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (state.blind) Text(appString(R.string.text_trial_of_1d28cf, (state.answered + 1), (state.planned)), style = MaterialTheme.typography.titleLarge)
                    AudioLine(appString(if (state.blind) R.string.audio_compare_blind_steps else R.string.audio_compare_steps))
                    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        (if (state.blind) ComparisonSelection.entries else listOf(ComparisonSelection.A, ComparisonSelection.B)).forEach { selection ->
                            val picked = state.selection == selection
                            val fill by animateColorAsState(if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), Motion.state(), label = "abFill")
                            val ink by animateColorAsState(if (picked) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary, Motion.state(), label = "abInk")
                            Button(onClick = { model.select(selection) }, modifier = Modifier.weight(1f).heightIn(min = 56.dp).semantics { selected = picked },
                                colors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = ink)) { Text(selection.name, style = MaterialTheme.typography.titleMedium) }
                        }
                    }
                    if (state.blind) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { model.guess(true) }, Modifier.weight(1f)) { Text(appString(R.string.text_x_is_a_4e9e48)) }
                        OutlinedButton(onClick = { model.guess(false) }, Modifier.weight(1f)) { Text(appString(R.string.text_x_is_b_76d9a9)) }
                    } else state.levels?.let { AudioLine(it.text()) }
                    TextButton(onClick = { model.stop() }) { Text(appString(R.string.text_stop_9e2534)) }
                }
            }
            state.result?.let { result -> item {
                SettingsGroup {
                    AudioCard(if (result.interrupted) appString(R.string.text_test_interrupted_ae8398) else appString(R.string.text_correct_out_of_763a9d, (result.correct), (result.planned))) {
                        result.probability?.let { AudioLine(String.format(Locale.ROOT, appString(R.string.text_chance_probability_4f_3166a5), it)) }
                        if (result.interrupted) AudioLine(appString(R.string.text_answers_recorded_no_significance_result_5be219, (result.answered)))
                    }
                    RackDivider(settingsSide())
                    RowScaffold(null, appString(R.string.text_export_result_efc657), if (exported == true) appString(R.string.text_result_exported_771e11) else null, { export.launchOrTell(context, "aurora-abx.txt") }) {}
                }
            } }
            val failure = state.error ?: library.error ?: if (exported == false) appString(R.string.text_could_not_export_the_result_151bea) else null
            if (failure != null) item { Text(failure, Modifier.padding(horizontal = settingsSide(), vertical = 8.dp), color = MaterialTheme.colorScheme.error) }
        }
    }
}

private fun ComparisonLevels.text(): String {
    fun shown(value: Double) = String.format(Locale.ROOT, "%.2f", value)
    return appString(if (method == ComparisonMethod.RMS) R.string.comparison_levels_rms else R.string.comparison_levels_loudness,
        shown(levelA), shown(levelB), shown(residualDb))
}
