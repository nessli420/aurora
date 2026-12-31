package com.aurora.music.ui.correction

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.AutoEqRepository
import com.aurora.music.data.EqImport
import com.aurora.music.data.EqProfile
import com.aurora.music.data.EqProvider
import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.HeadphoneCorrections
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SquigEqRepository
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.screens.settings.SegmentedChoice
import com.aurora.music.ui.screens.settings.SettingsSwitchRow
import com.aurora.music.ui.theme.OutlinedButton
import com.aurora.music.ui.theme.TextButton
import kotlinx.coroutines.launch
import java.util.Locale

/** The correction of the output in use, where to find one, and the equalizer settings that outputs bring along. [limits] says where none plays. */
@Composable
internal fun CorrectionPanel(store: SettingsStore, library: AutoEqRepository, squig: SquigEqRepository, rackOn: Boolean, limits: String, message: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val all by store.headphoneCorrections.collectAsState(HeadphoneCorrections())
    val route by store.processingRoutes.heard.collectAsState(ProcessingRoute())
    val loaded by store.activeEqProfile.collectAsState("")
    var importing by remember { mutableStateOf<ProcessingRoute?>(null) }
    var intoEqualizer by rememberSaveable { mutableStateOf(false) }
    val pinned = all.of(route)
    val known = route.correctionKey != null
    val output = route.label
    // taken with the label, a download can outlast the output it was picked for
    val key = route.correctionKey.orEmpty()
    fun change(done: String?, block: suspend () -> Result<Unit>) {
        scope.launch { block().onSuccess { done?.let(message) }.onFailure { message(it.message ?: appString(R.string.correction_failed)) } }
    }

    Column(Modifier.fillMaxWidth()) {
        PanelText(if (known) appString(R.string.correction_output, output) else appString(R.string.correction_no_output))
        if (pinned != null) {
            val from = listOf(pinned.correction.name, pinned.correction.source).filter { it.isNotBlank() }.joinToString(" · ")
            SettingsSwitchRow(title = appString(R.string.correction_play), subtitle = from, checked = all.enabled,
                onCheckedChange = { on -> change(null) { store.setHeadphoneCorrectionsEnabled(on) } })
            PanelText(pinned.correction.eq.summary())
            if (route.bypassesProcessing) PanelText(appString(R.string.correction_bypassed), MaterialTheme.colorScheme.error)
            TextButton(onClick = { change(null) { store.removeHeadphoneCorrection(pinned.deviceKey) } }, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(appString(R.string.text_remove_e96390))
            }
        } else if (known) PanelText(appString(R.string.correction_none))
        PanelText(appString(R.string.correction_note) + " " + limits)
        if (known && loaded.isNotBlank()) Offer(appString(R.string.correction_from_equalizer, loaded), appString(R.string.correction_from_equalizer_note)) {
            change(appString(R.string.correction_set, loaded, output)) { store.useActiveEqAsCorrection() }
        }

        val equalizer = intoEqualizer && !rackOn
        Column(Modifier.padding(horizontal = settingsSide(), vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!rackOn) {
                Text(appString(R.string.correction_into), style = MaterialTheme.typography.titleSmall)
                SegmentedChoice(listOf(appString(R.string.correction_title), appString(R.string.text_equalizer_3b64a9)), if (equalizer) 1 else 0) { intoEqualizer = it == 1 }
                Text(appString(if (equalizer) R.string.correction_into_equalizer_note else R.string.correction_subtitle),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            EqLibrary(store, library, squig) { profile, preset -> use(store, profile, preset, equalizer, output, key, message) }
            OutlinedButton(onClick = { importing = route }, enabled = known, modifier = Modifier.fillMaxWidth()) { Text(appString(R.string.correction_import)) }
        }

        val others = all.devices.filter { it != pinned }
        if (others.isNotEmpty()) PanelText(appString(R.string.correction_others))
        others.forEach { device ->
            OutputRow(device.deviceLabel, device.correction.name, appString(R.string.text_remove_e96390)) { change(null) { store.removeHeadphoneCorrection(device.deviceKey) } }
        }
        DeviceEqs(store, loaded, rackOn, message) { change(null) { store.useEqBindingsAsCorrections() } }
    }

    // after a refusal the dialog names the output now in use, so a second press means that one
    importing?.let { target -> EqImportDialog(appString(R.string.correction_import), appString(R.string.correction_name), appString(R.string.correction_use),
        onDismiss = { importing = null }, onUse = { eq, name ->
            store.setHeadphoneCorrection(HeadphoneCorrection(name, eq), target.correctionKey.orEmpty()).onFailure { importing = route }
        }) { Text(appString(R.string.correction_output, target.label), style = MaterialTheme.typography.bodySmall) } }
}

private suspend fun use(store: SettingsStore, profile: EqProfile, preset: EqImport, equalizer: Boolean, output: String, key: String, message: (String) -> Unit): Boolean {
    val eq = preset.eq
    val provider = when (profile.provider) { EqProvider.AUTOEQ -> "AutoEQ"; EqProvider.SPINORAMA -> "Spinorama"; EqProvider.SQUIG -> "squig.link" }
    val source = listOf(provider, profile.source).filter { it.isNotBlank() }.distinct().joinToString(" · ")
    val result = if (equalizer) store.applyLegacyEqProfile(profile.name, eq) else store.setHeadphoneCorrection(HeadphoneCorrection(profile.name, eq, source), key)
    val done = if (equalizer) appString(R.string.text_applied_bands_db_preamp_cf3937, profile.name, eq.bands.size, String.format(Locale.getDefault(), "%.1f", eq.preampDb))
        else appString(R.string.correction_set, profile.name, output)
    val missing = if (preset.skipped.isEmpty()) "" else " " + appString(R.string.eq_import_skipped, preset.skipped.size.toString())
    result.onSuccess { message(done + missing) }.onFailure { message(it.message ?: appString(R.string.correction_failed)) }
    return result.isSuccess
}

/** The older way: an output that loads its own bands into the equalizer. */
@Composable
private fun DeviceEqs(store: SettingsStore, loaded: String, rackOn: Boolean, message: (String) -> Unit, onConvert: () -> Unit) {
    val scope = rememberCoroutineScope()
    val autoSwitch by store.autoEqAutoSwitch.collectAsState(false)
    val bindings by store.eqBindings.collectAsState(emptyList())
    val prefs by store.audioPrefs.collectAsState(AudioPrefs())
    val observed by store.processingRoutes.observations.collectAsState()
    val route = observed.route
    if (rackOn && bindings.isEmpty()) return
    SettingsSwitchRow(title = appString(R.string.text_auto_switch_per_output_66f8bf), subtitle = appString(R.string.text_apply_profiles_to_confirmed_playback_outputs_038123), checked = autoSwitch,
        onCheckedChange = { on -> scope.launch { store.setAutoEqAutoSwitch(on) } })
    if (loaded.isNotBlank() && !rackOn) Row(Modifier.fillMaxWidth().padding(horizontal = settingsSide()), verticalAlignment = Alignment.CenterVertically) {
        Text(appString(R.string.text_applied_60aafc, loaded), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        TextButton(onClick = { scope.launch { store.setDspParametric(emptyList()); store.setDspPreamp(0f); store.setActiveEqProfile("") } }) { Text(appString(R.string.text_clear_719ea3)) }
    }
    if (loaded.isNotBlank() && route.switchesDeviceEq && !route.bindsDeviceEq) PanelText(appString(R.string.text_direct_usb_bypasses_aurora_s_processing_switch_to_processed_mode_4a9301))
    else if (loaded.isNotBlank() && !rackOn && route.key != null) OutlinedButton(onClick = {
        scope.launch {
            store.bindEqToCurrentOutput(loaded, prefs.dspPreampDb, prefs.dspParametric)
                .onFailure { message(it.message ?: appString(R.string.text_could_not_bind_this_output_15b372)) }
        }
    }, modifier = Modifier.fillMaxWidth().padding(horizontal = settingsSide())) {
        Text(appString(R.string.text_bind_to_75e438, loaded, route.label), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    bindings.forEach { binding ->
        OutputRow(binding.deviceLabel, binding.profileName, appString(R.string.text_unbind_e40303)) { scope.launch { store.removeEqBinding(binding.deviceKey) } }
    }
    if (bindings.isNotEmpty()) Offer(appString(R.string.correction_from_devices), appString(R.string.correction_from_devices_note), onConvert)
}

@Composable
private fun OutputRow(output: String, name: String, action: String, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = settingsSide(), end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(output, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, action, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun Offer(action: String, note: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(action, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PanelText(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, Modifier.padding(horizontal = settingsSide(), vertical = 4.dp), color = color, style = MaterialTheme.typography.bodySmall)
