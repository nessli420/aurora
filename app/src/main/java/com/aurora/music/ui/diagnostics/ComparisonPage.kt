package com.aurora.music.ui.diagnostics

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.ProcessingPresetLibrary
import com.aurora.music.localization.appString
import com.aurora.music.playback.compare.AbxTrial
import com.aurora.music.playback.compare.ComparisonChoice
import com.aurora.music.playback.compare.ComparisonSelection
import com.aurora.music.playback.compare.ComparisonUiState
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.screens.settings.AudioCard
import com.aurora.music.ui.screens.settings.AudioGap
import com.aurora.music.ui.screens.settings.AudioLine
import com.aurora.music.ui.screens.settings.RackChoiceRow
import com.aurora.music.ui.screens.settings.RackDivider
import com.aurora.music.ui.screens.settings.RackList
import com.aurora.music.ui.screens.settings.RackNote
import com.aurora.music.ui.screens.settings.RackTopBar
import com.aurora.music.ui.screens.settings.RowScaffold
import com.aurora.music.ui.screens.settings.SettingsCell
import com.aurora.music.ui.screens.settings.SettingsGroup
import com.aurora.music.ui.screens.settings.SettingsRowDivider
import com.aurora.music.ui.screens.settings.SettingsSectionTitle
import com.aurora.music.ui.screens.settings.SettingsSwitchRow
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.OutlinedButton
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.TextButton

internal class ComparisonActions(val pickSong: () -> Unit, val useCurrent: () -> Unit, val start: (ComparisonChoice, ComparisonChoice, seconds: Int, blind: Boolean) -> Unit,
    val stop: () -> Unit, val select: (ComparisonSelection) -> Unit, val guess: (Boolean) -> Unit, val export: () -> Unit, val openPresets: () -> Unit, val back: () -> Unit)

/** The page in both apps. [song] is empty until one is chosen, [current] is the song that plays if another one is chosen. What is chosen outlives a visit to another page. [converts] when the sides are played at the rate of the output. */
@Composable
internal fun ComparisonContent(padding: PaddingValues, state: ComparisonUiState, loaded: ProcessingPresetLibrary?, song: String, current: String?,
    exported: Boolean?, converts: Boolean, actions: ComparisonActions) {
    var aId by rememberSaveable { mutableStateOf(ORIGINAL) }
    var bId by rememberSaveable { mutableStateOf(NOW) }
    var start by rememberSaveable { mutableStateOf("0") }
    var blind by rememberSaveable { mutableStateOf(false) }
    val presets = loaded?.presets.orEmpty()
    LaunchedEffect(loaded?.presets) {
        // until they are read, the presets chosen before a visit to another page aren't known to be gone
        val known = loaded?.presets?.map { it.id } ?: return@LaunchedEffect
        if (aId !in known && aId !in BUILT_IN) aId = if (bId == ORIGINAL) NOW else ORIGINAL
        if (bId !in known && bId !in BUILT_IN) bId = if (aId == NOW) ORIGINAL else NOW
    }
    val ids = BUILT_IN + presets.map { it.id }
    fun choice(id: String): ComparisonChoice? = when (id) {
        ORIGINAL -> ComparisonChoice.Original
        NOW -> ComparisonChoice.Now
        else -> presets.firstOrNull { it.id == id }?.let { ComparisonChoice.Saved(it) }
    }
    val a = choice(aId); val b = choice(bId)
    val list = rememberLazyListState()
    LaunchedEffect(state.preparing, state.active, state.result, state.problem) { list.scrollToItem(0) }
    Column(Modifier.fillMaxSize()) {
        RackTopBar(appString(R.string.abx_title), inner = false, onBack = actions.back)
        RackList(padding, list) {
            (state.problem?.words() ?: loaded?.error ?: if (exported == false) appString(R.string.text_could_not_export_the_result_151bea) else null)?.let { failure ->
                item { Text(failure, Modifier.padding(horizontal = settingsSide(), vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
            }
            if (state.result != null) item { Result(state, exported == true, actions.export) }
            if (state.preparing) item { Preparing(state, actions.stop) }
            if (state.active) item { Listening(state, actions) }
            if (state.preparing || state.active) return@RackList
            item { RackNote(appString(R.string.abx_about)) }
            item {
                SettingsGroup {
                    val names = listOf(appString(R.string.abx_original), appString(R.string.abx_now)) + presets.map { it.name }
                    // the same on both sides is no comparison, so they change places
                    RackChoiceRow(appString(R.string.abx_side, "A"), names, ids.indexOf(aId)) { val id = ids[it]; if (id == bId) bId = aId; aId = id }
                    RackDivider(settingsSide())
                    RackChoiceRow(appString(R.string.abx_side, "B"), names, ids.indexOf(bId)) { val id = ids[it]; if (id == aId) aId = bId; bId = id }
                    if (loaded != null && presets.isEmpty()) {
                        RackDivider(settingsSide())
                        RowScaffold(null, appString(R.string.text_saved_processing_presets_f22d4b), appString(R.string.abx_save_hint), actions.openPresets) {}
                    }
                }
                RackNote(listOfNotNull(a, b).map { it.note() }.distinct().joinToString(" "))
            }
            item { SettingsSectionTitle(appString(R.string.text_song_bd1189)) }
            item {
                SettingsGroup {
                    RowScaffold(Icons.Filled.MusicNote, song.ifBlank { appString(R.string.audio_compare_no_song) }, appString(R.string.text_choose_audio_ea6db7), actions.pickSong) {}
                    if (current != null) {
                        SettingsRowDivider()
                        RowScaffold(Icons.Filled.PlayArrow, appString(R.string.text_use_current_track_5c31d5), current, actions.useCurrent) {}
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
                if (blind) RackNote(appString(R.string.abx_pass_mark, AbxTrial.passMark(AbxTrial.TRIALS), AbxTrial.TRIALS))
                Button({ if (a != null && b != null) actions.start(a, b, start.toIntOrNull() ?: 0, blind) },
                    Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 12.dp), enabled = song.isNotBlank() && a != null && b != null) {
                    Text(if (blind) appString(R.string.text_start_abx_d3d188) else appString(R.string.text_start_a_b_6348cf))
                }
                RackNote(listOfNotNull(R.string.abx_limits, R.string.abx_converter_out.takeIf { !converts }, R.string.abx_float).map { appString(it) }.joinToString(" "))
            }
        }
    }
}

@Composable
private fun Preparing(state: ComparisonUiState, onStop: () -> Unit) {
    Column(Modifier.padding(horizontal = settingsSide(), vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(appString(R.string.abx_preparing), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
        AudioLine(state.sides())
        LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
        TextButton(onClick = onStop) { Text(appString(R.string.text_cancel_77dfd2)) }
    }
}

@Composable
private fun Listening(state: ComparisonUiState, actions: ComparisonActions) {
    Column(Modifier.padding(horizontal = settingsSide(), vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (state.blind) Text(appString(R.string.text_trial_of_1d28cf, state.answered + 1, state.planned), style = MaterialTheme.typography.titleLarge)
        Text(state.sides(), style = MaterialTheme.typography.bodyLarge)
        AudioLine(appString(if (state.blind) R.string.audio_compare_blind_steps else R.string.audio_compare_steps))
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            (if (state.blind) ComparisonSelection.entries else listOf(ComparisonSelection.A, ComparisonSelection.B)).forEach { selection ->
                val picked = state.selection == selection
                val fill by animateColorAsState(if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), Motion.state(), label = "abFill")
                val ink by animateColorAsState(if (picked) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary, Motion.state(), label = "abInk")
                Button(onClick = { actions.select(selection) }, modifier = Modifier.weight(1f).heightIn(min = 56.dp).semantics { selected = picked },
                    colors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = ink)) { Text(selection.name, style = MaterialTheme.typography.titleMedium) }
            }
        }
        if (state.blind) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { actions.guess(true) }, Modifier.weight(1f)) { Text(appString(R.string.text_x_is_a_4e9e48)) }
            OutlinedButton(onClick = { actions.guess(false) }, Modifier.weight(1f)) { Text(appString(R.string.text_x_is_b_76d9a9)) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (state.same) AudioLine(appString(R.string.abx_same))
            if (state.bypassed) AudioLine(appString(R.string.abx_bypassed_note))
            state.levels?.let { AudioLine(it.text()) }
            AudioLine(state.format())
        }
        TextButton(onClick = actions.stop) { Text(appString(R.string.text_stop_9e2534)) }
    }
}

@Composable
private fun Result(state: ComparisonUiState, exported: Boolean, onExport: () -> Unit) {
    val result = state.result ?: return
    AudioGap()
    SettingsGroup {
        AudioCard(if (result.interrupted) appString(R.string.text_test_interrupted_ae8398) else appString(R.string.text_correct_out_of_763a9d, result.correct, result.planned)) {
            AudioLine(result.verdict(state.runs))
            if (state.runs > 1) AudioLine(appString(R.string.abx_repeated, state.runs))
            AudioLine(state.sides())
            AudioLine(state.format())
        }
        RackDivider(settingsSide())
        RowScaffold(null, appString(R.string.text_export_result_efc657), if (exported) appString(R.string.text_result_exported_771e11) else null, onExport) {}
    }
}

private const val ORIGINAL = "original"
private const val NOW = "now"
private val BUILT_IN = listOf(ORIGINAL, NOW)
