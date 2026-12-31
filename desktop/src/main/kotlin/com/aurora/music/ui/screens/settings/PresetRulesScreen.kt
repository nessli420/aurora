package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.settingsSide
import com.aurora.music.localization.appString

import com.aurora.music.R
import com.aurora.music.localization.localizedLabel

import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Rule
import androidx.compose.material3.*
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.Switch
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.Button
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.data.ProcessingPreset
import com.aurora.music.data.ProcessingPresetLibrary
import com.aurora.music.data.routes.ProcessingRouteRules
import com.aurora.music.data.rules.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.util.UUID
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun PresetRulesScreen(contentPadding: PaddingValues, onBack: () -> Unit, onOpenPresets: () -> Unit = {}) {
    val container = com.aurora.music.desktop.ui.LocalDesktopContainer.current
    val store = container.settingsStore
    var loadError by remember { mutableStateOf<String?>(null) }
    val ruleFlow = remember(store) { store.presetRules.catch { loadError = it.message ?: appString(R.string.text_rules_unavailable_4feedc) } }
    val ruleSet by ruleFlow.collectAsStateWithLifecycle<PresetRuleSet?>(initialValue = null)
    val outputFlow = remember(store) { store.processingRouteRules.catch { loadError = it.message ?: appString(R.string.text_output_rules_unavailable_e638bb) } }
    val outputRules by outputFlow.collectAsStateWithLifecycle(initialValue = ProcessingRouteRules())
    val route by store.processingRoutes.observations.collectAsStateWithLifecycle()
    val context by store.presetRuleContext.observations.collectAsStateWithLifecycle()
    val library by store.processingPresetLibrary.collectAsStateWithLifecycle(initialValue = ProcessingPresetLibrary())
    val preview by container.autoEqController.rulePreview.collectAsStateWithLifecycle()
    val status by container.autoEqController.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var editor by remember { mutableStateOf<PresetRule?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<PresetRule?>(null) }
    var delete by remember { mutableStateOf<PresetRule?>(null) }
    var busy by remember { mutableStateOf(false) }
    val ready = ruleSet != null && loadError == null && !busy && !context.frozen
    val input = PresetRuleInput(context, route, ruleSet ?: PresetRuleSet(), outputRules)
    fun perform(action: suspend () -> Result<Unit>) {
        if (!ready) return
        busy = true
        scope.launch {
            try { action().getOrThrow() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { snackbar.showSnackbar(failure.message ?: appString(R.string.text_could_not_update_preset_rules_c56bf9)) }
            finally { busy = false }
        }
    }
    BackHandler(onBack = onBack)
    val listState = rememberLazyListState()
    val canAdd = ready && library.error == null && library.presets.isNotEmpty() && (ruleSet?.rules?.size ?: 0) < PresetRuleCodec.MAX_RULES
    fun add() { editor = null; showEditor = true }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            RackTopBar(appString(R.string.text_preset_rules_c9d4d1), inner = false, onBack)
            RackList(contentPadding, listState) {
                item { RackNote(appString(R.string.audio_rules_about)) }
                loadError?.let { message -> item { SettingsGroup { AudioCard(null) { AudioLine(message, error = true) } } } }
                library.error?.let { message -> item { SettingsGroup { AudioCard(null) { AudioLine(message, error = true) } } } }
                ruleSet?.let { rules -> item {
                    SettingsGroup {
                        SettingsSwitchRow(title = appString(R.string.text_apply_preset_rules_16028a), checked = rules.enabled,
                            onCheckedChange = { enabled -> perform { store.setPresetRulesEnabled(enabled) } })
                        RackDivider(settingsSide())
                        SettingsSwitchRow(title = appString(R.string.text_keep_current_sound_6e3bdc), checked = rules.manualHold || route.route.key in outputRules.manual,
                            onCheckedChange = { hold -> perform { store.setPresetRuleManualHold(hold) } })
                    }
                } }
                val rules = ruleSet?.rules.orEmpty()
                if (ruleSet != null && loadError == null && rules.isEmpty()) item {
                    if (library.presets.isEmpty()) EmptyState(Icons.Filled.Rule, appString(R.string.audio_rules_empty), subtitle = appString(R.string.text_save_a_processing_preset_first_6dd1cf),
                        action = appString(R.string.text_saved_processing_presets_f22d4b), onAction = onOpenPresets)
                    else EmptyState(Icons.Filled.Rule, appString(R.string.audio_rules_empty), action = appString(R.string.text_add_rule_11cc2b)) { if (canAdd) add() }
                }
                if (rules.isNotEmpty()) {
                    item {
                        AudioGap()
                        SettingsGroup {
                            AudioCard(preview.winner?.let { appString(R.string.text_first_match_3faa83, (it.name)) } ?: appString(R.string.text_no_matching_rule_6426f8)) {
                                AudioLine(preview.pausedReason ?: status.message)
                            }
                        }
                    }
                    item {
                        Button(::add, Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 12.dp), enabled = canAdd) {
                            Icon(Icons.Filled.Add, null)
                            Text(appString(R.string.text_add_rule_11cc2b), Modifier.padding(start = 8.dp))
                        }
                        if (library.presets.isEmpty()) RackNote(appString(R.string.text_save_a_processing_preset_first_6dd1cf))
                    }
                    item {
                        SettingsGroup {
                            rules.forEachIndexed { index, rule ->
                                if (index > 0) RackDivider(settingsSide())
                                val matched = preview.results.firstOrNull { it.rule.id == rule.id }?.matched == true
                                val state = if (!rule.enabled) appString(R.string.text_off_e3de5a) else if (matched) appString(R.string.text_matches_ee2dbd) else appString(R.string.text_no_match_3518df)
                                AudioItemRow(rule.name, (library.presets.firstOrNull { it.id == rule.presetId }?.name ?: appString(R.string.text_deleted_preset_4bf611)) +
                                    "\n" + appString(R.string.text_priority_0168ee, (rule.priority), state), enabled = ready, onClick = { editor = rule; showEditor = true }) {
                                    Switch(rule.enabled, { enabled -> perform { store.savePresetRule(rule.copy(enabled = enabled)) } }, Modifier.semantics { contentDescription = rule.name }, enabled = ready)
                                    RackMenu(appString(R.string.text_actions_for_cf6f1b, rule.name)) { listOf(
                                        RackAction(appString(R.string.text_edit_530164), ready) { editor = rule; showEditor = true },
                                        RackAction(appString(R.string.text_explain_55cbfd)) { details = rule },
                                        RackAction(appString(R.string.nav_move_up), ready && index > 0) { perform { store.movePresetRule(rule.id, -1) } },
                                        RackAction(appString(R.string.nav_move_down), ready && index < rules.lastIndex) { perform { store.movePresetRule(rule.id, 1) } },
                                        RackAction(appString(R.string.text_delete_f6fdbe), ready, danger = true) { delete = rule },
                                    ) }
                                }
                            }
                        }
                    }
                    item { RackNote(appString(R.string.text_higher_priority_wins_ties_use_list_order_previous_sound_returns_w_6bd32e)) }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = contentPadding.calculateBottomPadding() + 8.dp))
    }
    delete?.let { rule -> AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = { delete = null },
        title = { AudioDialogTitle(appString(R.string.text_delete_137cdc, rule.name)) }, text = { Text(appString(R.string.audio_rule_delete_note)) },
        confirmButton = { TextButton(enabled = ready, onClick = { delete = null; perform { store.removePresetRule(rule.id) } }) { Text(appString(R.string.text_delete_f6fdbe), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { delete = null }) { Text(appString(R.string.text_cancel_77dfd2)) } }) }
    details?.let { selected ->
        val evaluation = PresetRuleEngine.preview(input.copy(rules = input.rules.copy(rules = listOf(selected)))).results.singleOrNull()
        AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = { details = null }, title = { AudioDialogTitle(selected.name) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (selected.match == RuleMatch.ALL) appString(R.string.text_all_conditions_must_match_2a5764) else appString(R.string.text_any_condition_may_match_5c1b6f))
                evaluation?.conditions?.forEach { condition ->
                    Text("${condition.condition.field.localizedLabel}: ${condition.state.label()}\n${condition.explanation}", style = MaterialTheme.typography.bodyMedium)
                }
                if (evaluation?.matched == true && preview.winner?.id != selected.id) Text(appString(R.string.text_a_higher_ranked_rule_takes_precedence_ae1995))
                preview.pausedReason?.let { Text(it) }
            }
        }, confirmButton = { TextButton(onClick = { details = null }) { Text(appString(R.string.text_done_e9b450)) } })
    }
    if (showEditor) PresetRuleEditor(editor, library.presets, input, ready, onDismiss = { showEditor = false },
        onSave = { rule -> showEditor = false; perform { store.savePresetRule(rule) } })
}

@Composable
private fun PresetRuleEditor(initial: PresetRule?, presets: List<ProcessingPreset>, input: PresetRuleInput,
    ready: Boolean, onDismiss: () -> Unit, onSave: (PresetRule) -> Unit) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var selectedPreset by remember { mutableStateOf(initial?.presetId ?: presets.firstOrNull()?.id.orEmpty()) }
    var priority by remember { mutableStateOf((initial?.priority ?: 0).toString()) }
    var match by remember { mutableStateOf(initial?.match ?: RuleMatch.ALL) }
    var conditions by remember { mutableStateOf(initial?.conditions.orEmpty()) }
    var conditionEditor by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val preview = if (conditions.isEmpty()) null else PresetRuleEngine.preview(input.copy(rules = PresetRuleSet(enabled = true,
        rules = listOf(PresetRule(initial?.id ?: "00000000-0000-0000-0000-000000000001", name, selectedPreset,
            priority = priority.toIntOrNull() ?: 0, match = match, conditions = conditions))))).results.singleOrNull()
    AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = onDismiss, title = { AudioDialogTitle(if (initial == null) appString(R.string.text_add_preset_rule_ce17da) else appString(R.string.text_edit_preset_rule_21254a)) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(name, { name = it.take(80) }, label = { Text(appString(R.string.text_name_709a23)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            RuleChoice(appString(R.string.text_preset_bca788), selectedPreset, presets.map { it.id to it.name }) { selectedPreset = it }
            OutlinedTextField(priority, { priority = it.take(6) }, label = { Text(appString(R.string.rule_priority)) }, singleLine = true,
                supportingText = { Text(appString(R.string.audio_type_range, "−1000", "1000")) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            RuleChoice(appString(R.string.text_match_033520), match.name, listOf(RuleMatch.ALL.name to appString(R.string.text_all_conditions_771ea0), RuleMatch.ANY.name to appString(R.string.text_any_condition_424666))) { match = RuleMatch.valueOf(it) }
            conditions.forEachIndexed { index, condition ->
                val label = "${condition.field.localizedLabel}: ${conditionSummary(condition)}"
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { conditionEditor = index }
                        .heightIn(min = 48.dp).wrapContentHeight().padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                    IconButton(onClick = { conditions = conditions.filterIndexed { i, _ -> i != index } }) { Icon(Icons.Filled.Close, appString(R.string.text_remove_4d28b5, label)) }
                }
            }
            TextButton(onClick = { conditionEditor = conditions.size }, Modifier.offset(x = (-12).dp), enabled = conditions.size < PresetRuleCodec.MAX_CONDITIONS) { Text(appString(R.string.text_add_condition_42fe69)) }
            preview?.let { Text(if (it.matched) appString(R.string.text_matches_current_playback_124000) else appString(R.string.text_does_not_match_current_playback_fb4dfe), style = MaterialTheme.typography.bodySmall) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }, confirmButton = { TextButton(enabled = ready, onClick = {
        runCatching {
            val parsedPriority = priority.toIntOrNull() ?: error(appString(R.string.text_enter_a_whole_number_priority_dde963))
            val rule = PresetRule(initial?.id ?: UUID.randomUUID().toString(), name.trim(), selectedPreset,
                initial?.enabled ?: true, parsedPriority, match, conditions)
            PresetRuleCodec.validate(PresetRuleSet(rules = listOf(rule)))
            onSave(rule)
        }.onFailure { error = it.message ?: appString(R.string.text_invalid_rule_c35c4d) }
    }) { Text(appString(R.string.text_save_efc007)) } }, dismissButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) } })
    conditionEditor?.let { index ->
        key(index) { RuleConditionEditor(conditions.getOrNull(index), input, onDismiss = { conditionEditor = null }, onSave = { condition ->
            conditions = conditions.toMutableList().apply { if (index < size) set(index, condition) else add(condition) }
            conditionEditor = null
        }) }
    }
}

@Composable
private fun RuleConditionEditor(initial: PresetRuleCondition?, input: PresetRuleInput, onDismiss: () -> Unit,
    onSave: (PresetRuleCondition) -> Unit) {
    var field by remember { mutableStateOf(initial?.field ?: RuleField.GENRE) }
    var value by remember { mutableStateOf(initial?.values?.joinToString(" | ").orEmpty()) }
    var minimum by remember { mutableStateOf(initial?.minRateHz?.toString().orEmpty()) }
    var maximum by remember { mutableStateOf(initial?.maxRateHz?.toString().orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    val current = currentCondition(field, input)
    fun useCurrent() {
        current?.let { condition -> value = condition.values.joinToString(" | ")
            minimum = condition.minRateHz?.toString().orEmpty(); maximum = condition.maxRateHz?.toString().orEmpty() }
    }
    AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = onDismiss, title = { AudioDialogTitle(appString(R.string.text_rule_condition_c6d62b)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RuleChoice(appString(R.string.text_condition_2f4979), field.name, RuleField.entries.map { it.name to it.localizedLabel }) {
                field = RuleField.valueOf(it); value = ""; minimum = ""; maximum = ""; error = null
            }
            when (field) {
                RuleField.SOURCE -> RuleChoice(appString(R.string.text_source_6da13a), value, RuleSource.entries.map { it.name to it.localizedLabel }) { value = it }
                RuleField.CONTEXT -> RuleChoice(appString(R.string.text_context_cc11b3), value, RulePlaybackMode.entries.map { it.name to it.localizedLabel }) { value = it }
                RuleField.SAMPLE_RATE -> {
                    OutlinedTextField(minimum, { minimum = it.take(8) }, label = { Text(appString(R.string.text_minimum_hz_c8ccab)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(maximum, { maximum = it.take(8) }, label = { Text(appString(R.string.text_maximum_hz_77f953)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                }
                RuleField.ROUTE -> Text(if (value.isEmpty()) appString(R.string.text_choose_the_current_confirmed_output_ad4813) else appString(R.string.text_confirmed_output_selected_bfe814))
                else -> OutlinedTextField(value, { value = it.take(2048) }, label = {
                    Text(if (field == RuleField.HEADPHONES) appString(R.string.text_headphones_empty_for_output_default_cff188) else appString(R.string.text_values_separated_by_8db2e6))
                }, minLines = 1, maxLines = 3, modifier = Modifier.fillMaxWidth())
            }
            TextButton(enabled = current != null, onClick = ::useCurrent) { Text(appString(R.string.text_use_current_701bc0)) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }, confirmButton = { TextButton(onClick = {
        runCatching {
            fun number(text: String): Int? = text.takeIf { it.isNotBlank() }?.let { it.toIntOrNull() ?: error(appString(R.string.text_enter_a_whole_number_sample_rate_badff4)) }
            val condition = if (field == RuleField.SAMPLE_RATE) PresetRuleCondition(field, minRateHz = number(minimum), maxRateHz = number(maximum))
                else PresetRuleCondition(field, value.split('|').map { it.trim() }.distinct())
            PresetRuleCodec.validate(PresetRuleSet(rules = listOf(PresetRule(UUID.randomUUID().toString(), appString(R.string.text_condition_2f4979), UUID.randomUUID().toString(), conditions = listOf(condition)))))
            onSave(condition)
        }.onFailure { error = it.message ?: appString(R.string.text_invalid_condition_f757ae) }
    }) { Text(appString(R.string.text_add_61cc55)) } }, dismissButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) } })
}

@Composable
private fun RuleChoice(label: String, selected: String, options: List<Pair<String, String>>, onSelect: (String) -> Unit) =
    AudioChoiceField(label, options.map { it.second }, options.indexOfFirst { it.first == selected }, appString(R.string.value_choose)) { onSelect(options[it].first) }

private fun RuleConditionState.label() = when (this) {
    RuleConditionState.MATCH -> appString(R.string.text_matches_ee2dbd)
    RuleConditionState.NO_MATCH -> appString(R.string.text_no_match_3518df)
    RuleConditionState.UNKNOWN -> appString(R.string.text_unknown_bc7819)
}

private fun conditionSummary(condition: PresetRuleCondition): String = when (condition.field) {
    RuleField.SAMPLE_RATE -> appString(R.string.text_hz_40e093, (condition.minRateHz ?: appString(R.string.text_any_322444)), (condition.maxRateHz ?: appString(R.string.text_any_322444)))
    RuleField.ROUTE -> appString(R.string.text_confirmed_output_52a6b9)
    RuleField.HEADPHONES -> condition.values.joinToString(" / ") { it.ifEmpty { appString(R.string.text_output_default_f4c103) } }
    RuleField.SOURCE -> condition.values.joinToString { RuleSource.valueOf(it).localizedLabel }
    RuleField.CONTEXT -> condition.values.joinToString { RulePlaybackMode.valueOf(it).localizedLabel }
    else -> condition.values.joinToString(" / ")
}

private fun currentCondition(field: RuleField, input: PresetRuleInput): PresetRuleCondition? {
    val context = input.observation.playback
    val values = when (field) {
        RuleField.ROUTE -> input.route.route.key?.let(::listOf)
        RuleField.HEADPHONES -> input.route.route.key?.let { listOf(input.outputRules.headphones[it].orEmpty()) }
        RuleField.SOURCE -> context.source?.name?.let(::listOf)
        RuleField.PROVIDER -> context.providerId?.let(::listOf)
        RuleField.ALBUM_ID -> context.albumId?.let(::listOf)
        RuleField.ALBUM_NAME -> context.albumName?.let(::listOf)
        RuleField.GENRE -> context.genres?.toList()?.takeIf { it.isNotEmpty() }
        RuleField.PLAYLIST_ID -> context.playlistId?.let(::listOf)
        RuleField.PLAYLIST_NAME -> context.playlistName?.let(::listOf)
        RuleField.CODEC -> context.codec?.let(::listOf)
        RuleField.CONTAINER -> context.container?.let(::listOf)
        RuleField.CONTEXT -> when {
            context.cast == true -> listOf(RulePlaybackMode.CAST.name)
            context.androidAuto == true -> listOf(RulePlaybackMode.ANDROID_AUTO.name)
            context.cast == false && context.androidAuto == false -> listOf(RulePlaybackMode.LOCAL.name)
            else -> null
        }
        RuleField.SAMPLE_RATE -> return context.sampleRateHz?.takeIf { it > 0 }?.let { PresetRuleCondition(field, minRateHz = it, maxRateHz = it) }
    }
    return values?.let { PresetRuleCondition(field, it) }
}
