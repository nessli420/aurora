package com.aurora.music.ui.correction

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.AutoEqRepository
import com.aurora.music.data.CorrectionShape
import com.aurora.music.data.EqImport
import com.aurora.music.data.EqProfile
import com.aurora.music.data.EqProvider
import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.HeadphoneCorrections
import com.aurora.music.data.SQUIG_INSTANCES
import com.aurora.music.data.SQUIG_TARGETS
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SoundEngine
import com.aurora.music.data.SoundState
import com.aurora.music.data.SquigEqRepository
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.data.routes.ProcessingRouteKind
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.WholeWords
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.screens.settings.AudioGap
import com.aurora.music.ui.screens.settings.AudioItemRow
import com.aurora.music.ui.screens.settings.AudioLine
import com.aurora.music.ui.screens.settings.RackDivider
import com.aurora.music.ui.screens.settings.RackFold
import com.aurora.music.ui.screens.settings.RackList
import com.aurora.music.ui.screens.settings.RackNote
import com.aurora.music.ui.screens.settings.RowScaffold
import com.aurora.music.ui.screens.settings.SettingsCell
import com.aurora.music.ui.screens.settings.SettingsDestinations
import com.aurora.music.ui.screens.settings.SettingsGroup
import com.aurora.music.ui.screens.settings.SettingsSectionTitle
import com.aurora.music.ui.screens.settings.SettingsSwitchRow
import com.aurora.music.ui.screens.settings.SettingsTopBar
import com.aurora.music.ui.screens.settings.SoundLine
import com.aurora.music.ui.screens.settings.audioLabel
import com.aurora.music.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

// all state of the page in one piece
internal class Phones(val all: HeadphoneCorrections, val route: ProcessingRoute, val loaded: String, val sound: SoundState, val rackOn: Boolean, points: Boolean) {
    val pinned get() = all.of(route)
    /** the profile in the equalizer is heard on top of the correction. */
    val both = pinned != null && all.enabled && points && loaded.isNotBlank() && !rackOn && sound.running && sound.engine == SoundEngine.OWN
    val known get() = route.correctionKey != null
    val others get() = all.devices.filter { it != pinned }
    /** why nothing can be kept for this output: nothing has played yet, or it can't be recognised again. */
    val unknown get() = when (route.kind) {
        ProcessingRouteKind.CAST -> R.string.headphones_cast
        ProcessingRouteKind.IDLE, ProcessingRouteKind.UNKNOWN, ProcessingRouteKind.MIX -> R.string.headphones_play_first
        else -> R.string.correction_no_output
    }
}

// a refusal in words of its own, the ones of the store are for the log
private class Refused(message: String) : Exception(message)

private typealias Change = (done: String?, block: suspend SettingsStore.() -> Result<Unit>) -> Unit

// [systemEffects]: the platform has its own; [untouched]: music skips our processing; [note]: cost here
@Composable
internal fun HeadphonesPage(store: SettingsStore, library: AutoEqRepository, squig: SquigEqRepository, waitingEq: String?, contentPadding: PaddingValues,
    onBack: () -> Unit,
    modifier: Modifier = Modifier, systemEffects: Boolean = false, untouched: Boolean = false, note: String? = null) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val state = rememberLazyListState()
    val finder = rememberSaveable(saver = HeadphoneFinder.Saved) { HeadphoneFinder() }
    val phones by remember(store, systemEffects) {
        combine(store.headphoneCorrections, store.processingRoutes.heard, store.activeEqProfile, store.soundState(systemEffects),
            store.processingSettings) { all, route, loaded, sound, set ->
            Phones(all, route, loaded, sound, set.rack.enabled, set.audio.dspParametric.any { it.isEnabled })
        }
    }.collectAsState(null)
    // nothing is asked before the choices of the person are known
    val choices by remember(store) { combine(store.squigBaseUrl, store.squigTarget) { site, target -> site to target } }.collectAsState(null)
    var again by remember { mutableIntStateOf(0) }
    var used by remember { mutableIntStateOf(0) }
    var working by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf<ProcessingRoute?>(null) }
    var toEqualizer by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var more by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(finder.typed, choices?.first, again) { choices?.let { (site) -> finder.search(library, squig, site) } }

    fun say(message: String, undo: (suspend () -> Unit)? = null) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val pressed = snackbar.showSnackbar(message, undo?.let { appString(R.string.text_undo_39fc72) },
                duration = if (undo == null) SnackbarDuration.Short else SnackbarDuration.Long)
            if (undo != null && pressed == SnackbarResult.ActionPerformed) runCatching { undo() }.onFailure { say(appString(R.string.correction_failed)) }
        }
    }
    // [done] comes with an undo, a change without words speaks for itself
    fun change(done: String?, block: suspend SettingsStore.() -> Result<Unit>) {
        if (working) return
        working = true
        scope.launch {
            try {
                val before = store.eqState()
                val output = phones?.route?.correctionKey
                // leaving the page in between would keep half of it
                withContext(NonCancellable) { store.block() }.onSuccess {
                    if (done != null) store.eqState().let { after -> say(done) { store.bringBack(before, after) } }
                }.onFailure {
                    val now = phones?.route
                    say((it as? Refused)?.message ?: if (now != null && now.correctionKey != output) appString(R.string.headphones_output_changed, now.label)
                        else appString(R.string.correction_failed))
                }
            } finally { working = false }
        }
    }
    fun use(profile: EqProfile, preset: EqImport, route: ProcessingRoute, equalizer: Boolean, target: String) {
        val eq = preset.eq
        change(if (equalizer) appString(R.string.text_applied_bands_db_preamp_cf3937, profile.name, eq.bands.size,
                String.format(Locale.getDefault(), "%.1f", eq.preampDb))
            else appString(R.string.correction_set, profile.name, route.label)) {
            (if (equalizer) applyLegacyEqProfile(profile.name, eq)
                else setHeadphoneCorrection(HeadphoneCorrection(profile.name, eq, profile.origin(target)), route.correctionKey))
                .onSuccess { finder.clear(); used++ }
        }
    }

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SettingsTopBar(SettingsDestinations.headphones.label, onBack)
            val now = phones ?: return@Column
            val (site, target) = choices ?: return@Column
            RackList(contentPadding, state) {
                part("why") { Why(now, untouched, waitingEq, systemEffects, ::change) }
                if (now.pinned != null) part("current") { Current(now, note, ::change) }
                else if (now.loaded.isNotBlank()) part("loaded") {
                    SettingsSectionTitle(appString(R.string.audio_in_use))
                    SettingsGroup { InEqualizer(now, systemEffects, ::change) }
                }
                if (now.both) part("both") {
                    AudioGap()
                    SettingsGroup {
                        RackNote(appString(R.string.headphones_both))
                        InEqualizer(now, systemEffects, ::change)
                    }
                }
                part("search") { SearchField(finder, first = now.pinned == null && now.loaded.isBlank()) }
                part("results") {
                    SearchResults(finder, now, toEqualizer && !now.rackOn, site, target, working, onRetry = { again++ }, onImport = { importing = now.route },
                        onUse = { profile, preset, route, equalizer -> use(profile, preset, route, equalizer, target) }) { profile ->
                        finder.load(profile, library, squig, site, target)
                    }
                }
                part("choices") {
                    AudioGap()
                    val picked = SQUIG_TARGETS.indexOfFirst { it.second == target }.coerceAtLeast(0)
                    val from = SQUIG_INSTANCES.indexOfFirst { it.second == site }.coerceAtLeast(0)
                    RackFold(appString(R.string.headphones_choices), SQUIG_TARGETS[picked].first + " · " + SQUIG_INSTANCES[from].first, choosing,
                        { choosing = !choosing }) {
                        RackNote(appString(R.string.headphones_choices_note))
                        Choices(appString(R.string.text_target_61ad50), SQUIG_TARGETS.map { it.first },
                            listOf(R.string.headphones_harman, R.string.headphones_diffuse), picked) {
                            scope.launch { store.setSquigTarget(SQUIG_TARGETS[it].second) }
                        }
                        Choices(appString(R.string.headphones_database), SQUIG_INSTANCES.map { it.first },
                            listOf(R.string.headphones_site_main, R.string.headphones_site_precog), from) {
                            scope.launch { store.setSquigBaseUrl(SQUIG_INSTANCES[it].second) }
                        }
                    }
                }
                if (now.others.isNotEmpty()) part("others") {
                    SettingsSectionTitle(appString(R.string.correction_others))
                    SettingsGroup {
                        now.others.forEachIndexed { index, device ->
                            if (index > 0) RackDivider(settingsSide())
                            OutputRow(device.deviceLabel, device.correction.name, appString(R.string.text_remove_e96390)) {
                                change(appString(R.string.headphones_removed)) { removeHeadphoneCorrection(device.deviceKey) }
                            }
                        }
                    }
                }
                part("more") {
                    AudioGap()
                    RackFold(appString(R.string.text_more_4bab2d), null, more, { more = !more }) {
                        More(store, now, toEqualizer, { toEqualizer = it }, systemEffects, ::change) { importing = now.route }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = contentPadding.calculateBottomPadding() + 8.dp)) {
            Snackbar(it, actionOnNewLine = LocalDensity.current.fontScale > 1.3f)
        }
    }

    LaunchedEffect(used) { if (used > 0) state.animateScrollToItem(0) }
    // the results need the room that the correction in use takes on a small screen
    var searched by remember { mutableStateOf(finder.asks) }
    LaunchedEffect(finder.asks, finder.answered) {
        if (!finder.asks) searched = false
        else if (finder.answered && !searched) {
            searched = true
            val field = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "search" } ?: return@LaunchedEffect
            if (state.layoutInfo.viewportEndOffset - field.offset - field.size < state.layoutInfo.viewportSize.height / 2) state.animateScrollToItem(field.index)
        }
    }
    // after a refusal the dialog names the output now in use, so a second press means that one
    importing?.let { route ->
        EqImportDialog(appString(R.string.correction_import), appString(R.string.correction_name), appString(R.string.correction_use),
            onDismiss = { importing = null }, onUse = { eq, name ->
            val before = store.eqState()
            store.setHeadphoneCorrection(HeadphoneCorrection(name, eq), route.correctionKey.orEmpty())
                .onSuccess { store.eqState().let { after -> say(appString(R.string.correction_set, name, route.label)) { store.bringBack(before, after) } } }
                .recoverCatching {
                    val now = store.processingRoutes.heard.first()
                    importing = now
                    throw Refused(if (now.correctionKey == route.correctionKey) appString(R.string.correction_failed)
                        else appString(R.string.headphones_output_changed, now.label))
                }
        }) { Text(appString(R.string.correction_output, route.label), style = MaterialTheme.typography.bodySmall) }
    }
}

private fun LazyListScope.part(key: String, content: @Composable ColumnScope.() -> Unit) = item(key) { Column(Modifier.fillMaxWidth(), content = content) }

// where a preset comes from, kept with the correction
internal fun EqProfile.origin(target: String): String = when (provider) {
    EqProvider.AUTOEQ -> listOf("AutoEQ", source)
    EqProvider.SPINORAMA -> listOf("Spinorama", source)
    EqProvider.SQUIG -> listOf(source, SQUIG_TARGETS.firstOrNull { it.second == target }?.first ?: target)
}.filter { it.isNotBlank() }.distinct().joinToString(" · ")

// why nothing is heard or can't be set, and only when it is so
@Composable
private fun Why(now: Phones, untouched: Boolean, waitingEq: String?, systemEffects: Boolean, change: Change) {
    val note = when {
        now.route.kind == ProcessingRouteKind.CAST && (now.route.bypassesProcessing || !now.known) -> R.string.headphones_cast
        now.route.bypassesProcessing || untouched -> R.string.correction_bypassed
        !now.known -> now.unknown
        else -> null
    }
    val off = now.sound.correctionWaits && now.pinned != null
    // only an eq that an output loads into the equalizer waits, a correction plays in front of the rack
    val waiting = waitingEq?.takeIf { now.rackOn }
    if (note == null && !off && waiting == null) return
    SettingsGroup {
        if (note != null) RackNote(appString(note))
        if (off) SoundLine(appString(R.string.headphones_sound_off),
            appString(R.string.sound_turn_on)) { change(null) { runCatching { setSoundOn(true, systemEffects) } } }
        if (waiting != null) SoundLine(appString(R.string.eq_waits_for_rack, waiting),
            appString(R.string.sound_use_simple)) { change(null) { runCatching { useSoundEngine(SoundEngine.OWN, systemEffects) } } }
    }
}

@Composable
private fun Current(now: Phones, note: String?, change: Change) {
    val pinned = now.pinned ?: return
    val correction = pinned.correction
    val on = now.all.enabled
    val shape by produceState<CorrectionShape?>(null, correction) { value = withContext(Dispatchers.Default) { CorrectionShape.of(correction.eq, correction.curve) } }
    SettingsSectionTitle(appString(R.string.audio_in_use))
    SettingsGroup {
        SettingsCell(12.dp) {
            WholeWords(correction.name, MaterialTheme.typography.titleMedium, Modifier.semantics { heading() })
            if (correction.source.isNotBlank()) AudioLine(correction.source)
            CorrectionPicture(shape, on, Modifier.padding(top = 12.dp, bottom = 4.dp))
            AudioLine(shape?.words().orEmpty())
        }
        RackDivider(settingsSide())
        SettingsSwitchRow(title = appString(R.string.correction_play), subtitle = listOfNotNull(appString(R.string.correction_note),
            note?.takeIf { on }).joinToString(" "), checked = on,
            onCheckedChange = { play -> change(null) { setHeadphoneCorrectionsEnabled(play) } })
        RackDivider(settingsSide())
        SoundLine(appString(R.string.headphones_used_on, now.route.label), appString(R.string.text_remove_e96390)) {
            change(appString(R.string.headphones_removed)) { removeHeadphoneCorrection(pinned.deviceKey) }
        }
    }
}

// a profile that was loaded into the equalizer, the older way
@Composable
private fun InEqualizer(now: Phones, systemEffects: Boolean, change: Change) {
    AudioItemRow(now.loaded, appString(R.string.headphones_in_equalizer)) {
        TextButton(onClick = {
            change(appString(R.string.headphones_removed)) { runCatching { setDspParametric(emptyList()); setDspPreamp(0f); setActiveEqProfile(""); Unit } }
        }, Modifier.pointerHoverIcon(PointerIcon.Hand)) { Text(appString(R.string.text_clear_719ea3)) }
    }
    if (now.rackOn) RackNote(appString(R.string.sound_headphones_rack))
    else if (!now.sound.running) SoundLine(appString(R.string.sound_eq_off),
        appString(R.string.sound_turn_on)) { change(null) { runCatching { useSoundEngine(SoundEngine.OWN, systemEffects) } } }
    if (now.known) {
        RackDivider(settingsSide())
        RowScaffold(null, appString(R.string.correction_from_equalizer), appString(R.string.correction_from_equalizer_note), {
            change(appString(R.string.correction_set, now.loaded, now.route.label)) { useActiveEqAsCorrection() }
        }) {}
    }
}

@Composable
private fun Choices(title: String, names: List<String>, about: List<Int>, selected: Int, onPick: (Int) -> Unit) {
    Text(title, Modifier.padding(start = settingsSide(), end = settingsSide(), top = 8.dp, bottom = 4.dp).semantics { heading() }, style = audioLabel())
    Column(Modifier.selectableGroup()) {
        names.forEachIndexed { i, name -> AudioItemRow(name, appString(about[i]), selected = i == selected, choice = true, onClick = { onPick(i) }) }
    }
}

@Composable
private fun More(store: SettingsStore, now: Phones, toEqualizer: Boolean, onToEqualizer: (Boolean) -> Unit, systemEffects: Boolean, change: Change,
    onImport: () -> Unit) {
    val autoSwitch by store.autoEqAutoSwitch.collectAsState(false)
    val bindings by store.eqBindings.collectAsState(emptyList())
    val prefs by store.audioPrefs.collectAsState(AudioPrefs())
    val observed by store.processingRoutes.observations.collectAsState()
    if (now.known) RowScaffold(null, appString(R.string.correction_import), appString(R.string.eq_import_formats), onImport) {}
    else RackNote(appString(now.unknown))
    if (!now.rackOn) {
        RackDivider(settingsSide())
        SettingsSwitchRow(title = appString(R.string.headphones_into_equalizer), subtitle = appString(R.string.correction_into_equalizer_note),
            checked = toEqualizer, onCheckedChange = onToEqualizer)
    }
    if (now.pinned != null && now.loaded.isNotBlank() && !now.both) {
        RackDivider(settingsSide())
        InEqualizer(now, systemEffects, change)
    }
    // the older way, an output that loads its own bands into the equalizer
    if (bindings.isEmpty() && !autoSwitch && (now.loaded.isBlank() || now.rackOn)) return
    RackDivider(settingsSide())
    SettingsSwitchRow(title = appString(R.string.text_auto_switch_per_output_66f8bf),
        subtitle = appString(R.string.text_apply_profiles_to_confirmed_playback_outputs_038123), checked = autoSwitch,
        onCheckedChange = { on -> change(null) { runCatching { setAutoEqAutoSwitch(on); Unit } } })
    bindings.forEach { binding ->
        RackDivider(settingsSide())
        OutputRow(binding.deviceLabel, binding.profileName,
            appString(R.string.text_unbind_e40303)) { change(null) { runCatching { removeEqBinding(binding.deviceKey); Unit } } }
    }
    val route = observed.route
    if (now.loaded.isNotBlank() && route.switchesDeviceEq && !route.bindsDeviceEq) RackNote(appString(R.string.text_direct_usb_bypasses_aurora_s_processing_switch_to_processed_mode_4a9301))
    else if (now.loaded.isNotBlank() && !now.rackOn && route.key != null) {
        RackDivider(settingsSide())
        RowScaffold(null, appString(R.string.text_bind_to_75e438, now.loaded, route.label), null,
            { change(null) { bindEqToCurrentOutput(now.loaded, prefs.dspPreampDb, prefs.dspParametric)
            .recoverCatching { throw Refused(appString(R.string.text_could_not_bind_this_output_15b372)) } } }) {}
    }
    if (bindings.isNotEmpty()) {
        RackDivider(settingsSide())
        RowScaffold(null, appString(R.string.correction_from_devices), appString(R.string.correction_from_devices_note),
            { change(null) { useEqBindingsAsCorrections() } }) {}
    }
}

@Composable
private fun OutputRow(output: String, name: String, action: String, onRemove: () -> Unit) = AudioItemRow(output, name) {
    IconButton(onRemove, Modifier.pointerHoverIcon(PointerIcon.Hand)) { Icon(Icons.Filled.Close, "$action: $output",
        tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}
