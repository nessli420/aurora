package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.SideOrUnder
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.localization.appString
import com.aurora.music.R
import androidx.compose.ui.text.style.TextAlign

import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.Button
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.data.listening.*
import com.aurora.music.data.routes.OutputDeviceCategory
import com.aurora.music.data.routes.ProcessingRouteKind
import com.aurora.music.data.routes.RouteObservation
import com.aurora.music.util.parseDecimal
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun ListeningLevelsScreen(contentPadding: PaddingValues, onBack: () -> Unit) {
    val container = com.aurora.music.desktop.ui.LocalDesktopContainer.current
    val store = container.listeningLevels
    val state by store.state.collectAsStateWithLifecycle()
    val estimate by store.estimate.collectAsStateWithLifecycle()
    val volumeStep by store.volumeStep.collectAsStateWithLifecycle()
    val volumeMaximum by store.volumeMaximum.collectAsStateWithLifecycle()
    val route by container.settingsStore.processingRoutes.observations.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var busy by remember { mutableStateOf(false) }
    var editing by rememberSaveable(stateSaver = calibrationEditSaver) { mutableStateOf<CalibrationEdit?>(null) }
    var confirming by remember { mutableStateOf<Pair<ListeningProfile, RouteObservation>?>(null) }
    var clearHistory by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<ListeningProfile?>(null) }
    val bindable = route.route.key != null && route.route.kind == ProcessingRouteKind.ANDROID &&
        route.route.category in setOf(OutputDeviceCategory.HEADPHONES, OutputDeviceCategory.USB, OutputDeviceCategory.BLUETOOTH)
    fun perform(action: suspend () -> Result<Unit>) {
        if (busy) return
        busy = true
        scope.launch {
            try { action().getOrThrow() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { snackbar.showSnackbar(failure.message ?: appString(R.string.text_could_not_save_listening_settings_22937b)) }
            finally { busy = false }
        }
    }
    val listState = rememberLazyListState()
    BackHandler(onBack = onBack)
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            RackTopBar(appString(R.string.text_listening_levels_c1db13), inner = false, onBack) {
                if (state.history.isNotEmpty()) RackMenu(appString(R.string.text_actions_for_cf6f1b, appString(R.string.text_listening_levels_c1db13))) {
                    listOf(RackAction(appString(R.string.text_clear_history_53b515), !busy, danger = true) { clearHistory = true })
                }
            }
            RackList(contentPadding, listState) {
                item { RackNote(appString(R.string.audio_levels_about) + " " + appString(R.string.text_electrical_estimate_from_headphone_sensitivity_not_an_acoustic_me_1f4d0c)) }
                state.error?.let { item { Text(it, Modifier.padding(horizontal = settingsSide(), vertical = 8.dp), color = MaterialTheme.colorScheme.error) } }
                item {
                    SettingsGroup {
                        when (val measured = estimate) {
                            is ListeningEstimate.Unavailable -> AudioCard(null) { AudioLine(measured.reason) }
                            is ListeningEstimate.Available -> {
                                AudioCard(appString(R.string.text_estimated_sound_level_3d1a1a)) {
                                    Text(measured.maximumDb?.let { "${levelText(it)} dB SPL" } ?: appString(R.string.text_silent_aa9330),
                                        style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
                                    AudioLine(appString(R.string.text_l_r_db_31102b, (levelText(measured.leftDb)), (levelText(measured.rightDb)), (levelText(measured.uncertaintyDb))))
                                    AudioLine(measured.profileName)
                                }
                                SettingsRowDivider()
                                RowScaffold(null, appString(R.string.text_hardware_settings_changed_442104), appString(R.string.audio_levels_changed_hint), store::invalidateConfirmation) {}
                            }
                        }
                    }
                }
                item { SettingsSectionTitle(appString(R.string.audio_calibrations)) }
                item {
                    SettingsGroup {
                        AudioCard(audioOutputName(route.route)) {
                            AudioLine(appString(R.string.levels_desktop_volume))
                            if (!bindable) AudioLine(appString(R.string.text_play_through_an_identifiable_headphone_output_to_bind_a_calibrati_2c66fd))
                        }
                        state.profiles.forEach { profile ->
                            RackDivider(settingsSide())
                            val here = bindable && profile.routeKey == route.route.key
                            val used = (estimate as? ListeningEstimate.Available)?.profileId == profile.id
                            AudioItemRow(profile.name, listOf(profile.routeLabel.ifBlank { appString(R.string.text_output_not_bound_dbaf18) },
                                appString(R.string.text_db_136a33, (profile.gainSetting), (levelText(profile.uncertaintyDb))), profile.provenance).filter { it.isNotBlank() }.joinToString("\n"),
                                used, if (used) appString(R.string.audio_in_use) else null, onClick = if (here && !busy) ({ confirming = profile to route }) else null) {
                                RackMenu(appString(R.string.text_actions_for_cf6f1b, profile.name)) { listOf(
                                    RackAction(appString(R.string.text_use_1d4d43), !busy && here) { confirming = profile to route },
                                    RackAction(appString(R.string.audio_levels_edit), !busy && bindable) { editing = CalibrationEdit(profile.id, route.route.key.orEmpty(), route.route.label) },
                                    RackAction(appString(R.string.text_remove_e96390), !busy, danger = true) { removing = profile },
                                ) }
                            }
                        }
                    }
                    Button(onClick = { editing = CalibrationEdit(null, route.route.key.orEmpty(), route.route.label) }, enabled = bindable && !busy,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 12.dp)) { Text(appString(R.string.text_add_calibration_d9508f), textAlign = TextAlign.Center) }
                }
                item { SettingsSectionTitle(appString(R.string.text_local_history_8d1ed5)) }
                item {
                    SettingsGroup {
                        SettingsSwitchRow(title = appString(R.string.text_save_level_samples_c79a47), subtitle = appString(R.string.text_every_30_seconds_up_to_2_880_samples_stored_locally_39373d),
                            checked = state.historyEnabled, onCheckedChange = { enabled -> perform { store.setHistoryEnabled(enabled) } })
                    }
                }
                items(state.history.take(60)) { entry ->
                    SideOrUnder(Modifier.padding(horizontal = settingsSide(), vertical = 6.dp), text = {
                        Column {
                            Text(entry.profileName, style = MaterialTheme.typography.bodyMedium)
                            AudioLine(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(entry.timestampMillis)))
                        }
                    }) {
                        Text(appString(R.string.text_db_8bb555, (levelText(listOfNotNull(entry.leftDb, entry.rightDb).maxOrNull())), (levelText(entry.uncertaintyDb))),
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (state.history.size > 60) item { RackNote(appString(R.string.text_showing_the_latest_60_samples_596144)) }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = contentPadding.calculateBottomPadding() + 8.dp))
    }
    editing?.let { edit ->
        CalibrationEditor(state.profiles.firstOrNull { it.id == edit.profileId }, edit, volumeMaximum, onDismiss = { editing = null },
            onSave = { store.saveProfile(it, edit.routeKey) })
    }
    confirming?.let { (profile, expected) ->
        AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = { confirming = null }, title = { AudioDialogTitle(appString(R.string.text_confirm_hardware_d8779b)) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(appString(R.string.text_headphones_ecc393, (profile.name)))
                Text(appString(R.string.text_gain_db_cad396, (profile.gainSetting), (levelText(profile.gainDb))))
                Text(appString(R.string.text_hardware_attenuation_db_f75679, (levelText(profile.hardwareAttenuationDb))))
                Text(appString(R.string.text_confirm_again_after_reconnecting_or_changing_hardware_settings_cac3c5), style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = { TextButton(onClick = {
            confirming = null
            perform { store.confirm(profile.id, expected) }
        }) { Text(appString(R.string.text_use_1d4d43)) } }, dismissButton = { TextButton(onClick = { confirming = null }) { Text(appString(R.string.text_cancel_77dfd2)) } })
    }
    removing?.let { profile ->
        AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = { removing = null },
            title = { AudioDialogTitle(appString(R.string.selection_remove_title, profile.name)) }, text = { Text(appString(R.string.audio_levels_remove_note)) },
            confirmButton = { TextButton(onClick = { removing = null; perform { store.removeProfile(profile.id) } }) { Text(appString(R.string.text_remove_e96390), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(appString(R.string.text_cancel_77dfd2)) } })
    }
    if (clearHistory) AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = { clearHistory = false }, title = { AudioDialogTitle(appString(R.string.text_clear_listening_history_5076df)) },
        confirmButton = { TextButton(onClick = { clearHistory = false; perform { store.clearHistory() } }) { Text(appString(R.string.text_clear_719ea3), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { clearHistory = false }) { Text(appString(R.string.text_cancel_77dfd2)) } })
}

private data class CalibrationEdit(val profileId: String?, val routeKey: String, val routeLabel: String)

private val calibrationEditSaver = listSaver<CalibrationEdit?, String?>(
    save = { edit -> if (edit == null) emptyList() else listOf(edit.profileId, edit.routeKey, edit.routeLabel) },
    restore = { (profileId, routeKey, routeLabel) -> CalibrationEdit(profileId, routeKey.orEmpty(), routeLabel.orEmpty()) },
)

@Composable
private fun CalibrationEditor(profile: ListeningProfile?, edit: CalibrationEdit, currentVolumeMaximum: Int?, onDismiss: () -> Unit,
    onSave: suspend (ListeningProfile) -> Result<Unit>) {
    val openedMaximum by rememberSaveable { mutableStateOf(currentVolumeMaximum) }
    val volumeMaximum = openedMaximum ?: currentVolumeMaximum
    var name by rememberSaveable { mutableStateOf(profile?.name.orEmpty()) }
    var sensitivity by rememberSaveable { mutableStateOf(profile?.sensitivityDb?.toString().orEmpty()) }
    var unit by rememberSaveable { mutableIntStateOf((profile?.sensitivityUnit ?: SensitivityUnit.DB_PER_VOLT).ordinal) }
    var impedance by rememberSaveable { mutableStateOf(profile?.impedanceOhms?.toString().orEmpty()) }
    var voltage by rememberSaveable { mutableStateOf(profile?.fullScaleVrms?.toString().orEmpty()) }
    var gainName by rememberSaveable { mutableStateOf(profile?.gainSetting.orEmpty()) }
    var gain by rememberSaveable { mutableStateOf(profile?.gainDb?.toString().orEmpty()) }
    var hardware by rememberSaveable { mutableStateOf(profile?.hardwareAttenuationDb?.toString().orEmpty()) }
    var curve by rememberSaveable { mutableStateOf(profile?.takeIf { it.volumeMaximum == volumeMaximum }?.volumeCurve
        ?.joinToString("\n") { "${it.index}=${it.attenuationDb}" }.orEmpty()) }
    var provenance by rememberSaveable { mutableStateOf(profile?.provenance.orEmpty()) }
    var uncertainty by rememberSaveable { mutableStateOf(profile?.uncertaintyDb?.toString().orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun save(entered: ListeningProfile) {
        saving = true; error = null
        scope.launch {
            try { onSave(entered).onSuccess { onDismiss() }.onFailure { error = it.message ?: appString(R.string.text_could_not_save_listening_settings_22937b) } }
            finally { saving = false }
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = com.aurora.music.ui.theme.solidColors().surface) {
            Column(Modifier.fillMaxSize()) {
                RackTopBar(appString(R.string.text_headphone_calibration_6fc5b1), inner = true, onDismiss)
                RackPage(PaddingValues()) { Column(Modifier.padding(horizontal = settingsSide(), vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(edit.routeLabel, style = MaterialTheme.typography.titleMedium)
                    CalibrationTitle(R.string.text_headphones_453cce)
                    CalibrationField(name, { name = it.take(80) }, appString(R.string.text_headphone_name_3e45cb))
                    CalibrationField(sensitivity, { sensitivity = it }, appString(R.string.text_sensitivity_031cfc), numeric = true)
                    AudioChoiceField(appString(R.string.text_sensitivity_unit_e9d12c), SensitivityUnit.entries.map { it.label }, unit) { unit = it }
                    CalibrationField(impedance, { impedance = it }, appString(R.string.text_impedance_ohms_3727d3), numeric = true)
                    AudioLine(appString(R.string.text_sensitivity_is_usually_specified_at_1_khz_fit_frequency_response_d5a30d))
                    CalibrationTitle(R.string.audio_levels_amplifier)
                    CalibrationField(voltage, { voltage = it }, appString(R.string.text_dac_output_v_rms_full_scale_sine_28c8da), numeric = true)
                    CalibrationField(gainName, { gainName = it.take(80) }, appString(R.string.text_dac_gain_setting_4940ab))
                    CalibrationField(gain, { gain = it }, appString(R.string.text_additional_gain_db_b50044),
                        helper = appString(R.string.text_use_0_if_the_dac_voltage_already_includes_this_gain_8fe45f))
                    CalibrationTitle(R.string.player_volume)
                    CalibrationField(hardware, { hardware = it }, appString(R.string.text_hardware_attenuation_db_a52110),
                        helper = appString(R.string.text_measured_attenuation_after_the_dac_gain_use_0_for_a_verified_fixe_5ff94a))
                    CalibrationField(curve, { curve = it.take(6000) }, appString(R.string.levels_desktop_hardware_points), singleLine = false,
                        helper = appString(R.string.levels_desktop_hardware_help))
                    CalibrationTitle(R.string.audio_levels_origin)
                    CalibrationField(provenance, { provenance = it.take(600) }, appString(R.string.text_calibration_source_50c2e0), singleLine = false,
                        helper = appString(R.string.text_record_the_sensitivity_source_and_voltage_measurements_including_71bc84))
                    CalibrationField(uncertainty, { uncertainty = it }, appString(R.string.text_estimated_uncertainty_db_99228f), numeric = true)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(enabled = !saving, onClick = {
                            runCatching {
                                fun number(value: String, label: String) = parseDecimal(value) ?: error(appString(R.string.text_enter_3ffccb, (label)))
                                ListeningMath.validate(ListeningProfile(edit.profileId ?: UUID.randomUUID().toString(), name,
                                    edit.routeKey, edit.routeLabel, number(sensitivity, appString(R.string.text_sensitivity_031cfc)), SensitivityUnit.entries[unit],
                                    number(impedance, appString(R.string.text_impedance_ohms_3727d3)), number(voltage, appString(R.string.text_dac_voltage_e5b76c)), gainName, number(gain, appString(R.string.text_additional_gain_db_b50044)),
                                    number(hardware, appString(R.string.text_hardware_attenuation_bd288e)), ListeningMath.parseVolumeCurve(curve), provenance,
                                    number(uncertainty, appString(R.string.text_estimated_uncertainty_db_99228f)), requireNotNull(volumeMaximum) { appString(R.string.levels_desktop_exclusive_needed) }))
                            }.onSuccess(::save).onFailure { error = it.message ?: appString(R.string.text_check_the_calibration_values_c16359) }
                        }, modifier = Modifier.fillMaxWidth()) { Text(appString(R.string.text_save_calibration_a1068b)) }
                    Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                } }
            }
        }
    }
}

@Composable
private fun CalibrationTitle(id: Int) = Text(appString(id), Modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun CalibrationField(value: String, onChange: (String) -> Unit, label: String, numeric: Boolean = false,
    singleLine: Boolean = true, helper: String? = null) {
    OutlinedTextField(value, onChange, label = { Text(label) }, modifier = Modifier.fillMaxWidth().padding(top = labelRoom()), singleLine = singleLine,
        minLines = if (singleLine) 1 else 3, keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text),
        supportingText = helper?.let { { Text(it) } })
}

private fun levelText(level: Double?): String = level?.let { String.format(Locale.ROOT, "%.1f", it).replace('-', '\u2212') } ?: appString(R.string.text_silent_aa9330)
