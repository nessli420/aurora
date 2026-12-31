package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.settingsSide
import com.aurora.music.localization.appString
import com.aurora.music.R
import androidx.compose.ui.text.style.TextAlign

import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material3.*
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.Button
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.data.ProcessingPreset
import com.aurora.music.data.ProcessingPresetLibrary
import com.aurora.music.data.routes.*
import com.aurora.music.data.rules.PresetRuleSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun OutputPresetBindingsScreen(contentPadding: PaddingValues, onBack: () -> Unit) {
    val container = com.aurora.music.desktop.ui.LocalDesktopContainer.current
    val store = container.settingsStore
    val observation by store.processingRoutes.observations.collectAsStateWithLifecycle()
    var loadError by remember { mutableStateOf<String?>(null) }
    val rulesFlow = remember(store) { store.processingRouteRules.catch { loadError = it.message ?: appString(R.string.text_output_rules_unavailable_e638bb) } }
    val rules by rulesFlow.collectAsStateWithLifecycle<ProcessingRouteRules?>(initialValue = null)
    val orderedFlow = remember(store) { store.presetRules.catch { loadError = it.message ?: appString(R.string.text_preset_rules_unavailable_2c7cba) } }
    val ordered by orderedFlow.collectAsStateWithLifecycle(initialValue = PresetRuleSet())
    val library by store.processingPresetLibrary.collectAsStateWithLifecycle<ProcessingPresetLibrary?>(initialValue = null)
    val status by container.autoEqController.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var bindingObservation by remember { mutableStateOf<RouteObservation?>(null) }
    var busy by remember { mutableStateOf(false) }
    val route = observation.route
    val key = route.key
    val ready = rules != null && loadError == null && !busy
    fun perform(action: suspend () -> Result<Unit>) {
        if (!ready) return
        busy = true
        scope.launch {
            try { action().getOrThrow() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { snackbar.showSnackbar(failure.message ?: appString(R.string.text_could_not_update_output_rules_c86d7e)) }
            finally { busy = false }
        }
    }
    BackHandler(onBack = onBack)
    val listState = rememberLazyListState()
    val presets = library?.presets.orEmpty()
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            RackTopBar(appString(R.string.text_output_presets_8523fd), inner = true, onBack)
            RackList(contentPadding, listState) {
                item { RackNote(appString(R.string.audio_output_about)) }
                loadError?.let { item { SettingsGroup { AudioCard(null) { AudioLine(it, error = true) } } } }
                rules?.let { set -> item {
                    SettingsGroup {
                        SettingsSwitchRow(title = appString(R.string.text_apply_output_presets_a03e14), checked = set.enabled,
                            onCheckedChange = { enabled -> perform { store.setRouteRulesEnabled(enabled) } })
                        if (key != null) {
                            RackDivider(settingsSide())
                            SettingsSwitchRow(title = appString(R.string.text_keep_current_sound_6e3bdc), subtitle = appString(R.string.text_keep_manual_settings_after_reconnecting_2f0892),
                                checked = ordered.manualHold || key in set.manual, onCheckedChange = { hold -> perform {
                                    store.holdCurrentRoute(hold).getOrThrow()
                                    if (!hold) store.setPresetRuleManualHold(false) else Result.success(Unit)
                                } })
                        }
                    }
                } }
                item { SettingsSectionTitle(appString(R.string.audio_current_output)) }
                item {
                    SettingsGroup {
                        AudioCard(audioOutputName(route)) {
                            AudioLine(if (route.kind == ProcessingRouteKind.IDLE) appString(R.string.audio_output_detect) else route.detail)
                            if (key != null) AudioLine(status.waitingEq?.let { appString(R.string.eq_waits_for_rack, it) } ?: status.message)
                        }
                        val choices = rules?.bindings.orEmpty().filter { it.routeKey == key }.map { it.headphones }.distinct()
                        if (key != null && route.kind == ProcessingRouteKind.ANDROID && choices.any { it.isNotEmpty() }) {
                            val named = (listOf("") + choices).distinct()
                            RackDivider(settingsSide())
                            RackChoiceRow(appString(R.string.text_connected_headphones_68a2f7), named.map { it.ifEmpty { appString(R.string.text_output_default_f4c103) } },
                                named.indexOf(rules?.headphones?.get(key).orEmpty())) { perform { store.chooseRouteHeadphones(key, named[it]) } }
                        }
                    }
                    if (key != null && route.kind == ProcessingRouteKind.ANDROID) {
                        if (library != null && presets.isEmpty()) RackNote(appString(R.string.text_save_a_processing_preset_first_6dd1cf))
                        else Button(onClick = { bindingObservation = observation }, enabled = ready && library?.error == null && presets.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 12.dp)) { Text(appString(R.string.audio_pick_for_output), textAlign = TextAlign.Center) }
                    }
                }
                val bindings = rules?.bindings.orEmpty()
                if (rules != null && bindings.isEmpty()) item { EmptyState(Icons.Filled.Devices, appString(R.string.audio_outputs_empty)) }
                if (bindings.isNotEmpty()) {
                    item { SettingsSectionTitle(appString(R.string.audio_outputs_with_preset)) }
                    item {
                        SettingsGroup {
                            bindings.forEachIndexed { index, binding ->
                                if (index > 0) RackDivider(settingsSide())
                                val name = listOf(binding.routeLabel, binding.headphones).filter { it.isNotEmpty() }.joinToString(" · ")
                                AudioItemRow(name, presets.firstOrNull { it.id == binding.presetId }?.name ?: appString(R.string.text_deleted_preset_4bf611)) {
                                    RackMenu(appString(R.string.text_actions_for_cf6f1b, name)) { listOf(RackAction(appString(R.string.text_remove_e96390), ready, danger = true) { perform { store.removeRouteBinding(binding) } }) }
                                }
                            }
                        }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = contentPadding.calculateBottomPadding() + 8.dp))
    }
    bindingObservation?.let { expected ->
        OutputBindingDialog(library?.presets.orEmpty(), rules?.headphones?.get(expected.route.key).orEmpty(), expected.route.label,
            onDismiss = { bindingObservation = null }, onBind = { preset, headphones ->
                bindingObservation = null
                perform { store.bindCurrentRoute(preset, headphones, expected) }
            })
    }
}

@Composable
private fun OutputBindingDialog(presets: List<ProcessingPreset>, initialHeadphones: String, output: String,
    onDismiss: () -> Unit, onBind: (String, String) -> Unit) {
    var selected by remember { mutableStateOf(presets.firstOrNull()?.id) }
    var headphones by remember { mutableStateOf(initialHeadphones) }
    AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = onDismiss, title = { AudioDialogTitle(appString(R.string.audio_preset_for, output)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AudioChoiceField(appString(R.string.text_preset_bca788), presets.map { it.name }, presets.indexOfFirst { it.id == selected }, appString(R.string.text_choose_preset_005541)) { selected = presets[it].id }
            OutlinedTextField(headphones, { headphones = it.take(80) }, label = { Text(appString(R.string.text_headphones_optional_995b8e)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
    }, confirmButton = { TextButton(enabled = selected != null, onClick = { selected?.let { onBind(it, headphones.trim()) } }) { Text(appString(R.string.text_save_efc007)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) } })
}
