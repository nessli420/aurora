package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material.icons.outlined.Equalizer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.HeadphoneCorrections
import com.aurora.music.data.ParsedEq
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.ProcessingSettings
import com.aurora.music.data.RackNodeKind
import com.aurora.music.data.RackOrder
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SignalPath
import com.aurora.music.data.SoundEngine
import com.aurora.music.data.SoundState
import com.aurora.music.data.UsbOutputMode
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.localization.appString
import com.aurora.music.playback.DspBand
import com.aurora.music.playback.DspCoeffBuilder
import com.aurora.music.playback.DspParams
import com.aurora.music.playback.engine.ProductionSerialRack
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.correction.EqImportDialog
import com.aurora.music.ui.correction.RackEqExportDialog
import com.aurora.music.ui.correction.bringBack
import com.aurora.music.ui.correction.eqState
import com.aurora.music.ui.screens.player.reverbSummary
import com.aurora.music.ui.theme.TextButton
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// all of it at once, so the page never shows settings that don't belong together
private class SoundPage(val settings: ProcessingSettings, val reverb: ReverbPrefs, val sound: SoundState, val headphones: String, private val pinned: Pair<HeadphoneCorrections, ProcessingRoute>) {
    val corrections get() = pinned.first
    val route get() = pinned.second
    val corrected get() = corrections.on(route).playing != null
}

@Composable
fun EqualizerScreen(contentPadding: PaddingValues, onBack: () -> Unit, onOpen: (SettingsDestination) -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as AuroraApplication).container
    val signalPath = container.signalPath
    val store = container.settingsStore
    val page by remember(store) { combine(store.processingSettings, store.reverbPrefs, store.soundState(true), store.activeEqProfile,
        combine(store.headphoneCorrections, store.processingRoutes.heard, ::Pair), ::SoundPage) }.collectAsStateWithLifecycle(null)
    val status by container.autoEqController.status.collectAsStateWithLifecycle()
    val untouched by remember(container) { signalPath.map { it.active && it.untouched }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val failed = appString(R.string.text_could_not_switch_processing_mode_a22224)
    fun save(change: suspend SettingsStore.() -> Unit) { scope.launch { runCatching { store.change() }.onFailure { snackbar.showSnackbar(failed) } } }
    val draft = remember(store) { EqDraft(store) { store.startSound() } }
    LaunchedEffect(draft) { draft.run() }
    val graphic by draft.graphic.collectAsStateWithLifecycle()
    val points by draft.bands.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val last = rememberSaveable(saver = LastLevels) { mutableStateMapOf() }
    val saveEqText = rememberEqTextSaver { snackbar.showSnackbar(it) }
    var importing by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf<ProcessingRackNode?>(null) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SettingsTopBar(SettingsDestinations.equalizer.label, onBack)
            val now = page ?: return@Column
            val stored = now.settings.audio
            val audio = stored.copy(dspGraphicLayout = graphic?.first ?: stored.dspGraphicLayout, dspGraphicBands = graphic?.second ?: stored.dspGraphicBands, dspParametric = points ?: stored.dspParametric)
            val rack = now.settings.rack
            val sound = now.sound
            val racked = sound.engine == SoundEngine.RACK
            val system = sound.engine == SoundEngine.SYSTEM
            val note = now.settings.playback.let {
                if (it.bitPerfectUsb && it.usbOutputMode == UsbOutputMode.DIRECT) appString(R.string.sound_direct_usb) else if (it.androidBitPerfect) appString(R.string.sound_bit_perfect) else null
            }
            RackList(contentPadding, listState) {
                part("switch") {
                    SettingsGroup {
                        SoundSwitchRow(Icons.Outlined.Equalizer, appString(R.string.sound_effects), soundSummary(now, audio, note), sound.on) { on -> save { setSoundOn(on, true) } }
                        RackDivider(soundInset())
                        HeadphonesRow(audio, now, untouched, status.waitingEq, { onOpen(SettingsDestinations.headphones) }, { on -> save { setHeadphoneCorrectionsEnabled(on).getOrThrow() } }) { on ->
                            draft.bands.value = audio.dspParametric.map { it.copy(enabled = on) }
                        }
                    }
                }
                if (racked) part("rack") {
                    SettingsSectionTitle(rack.shownName())
                    RackBlock(rack, { onOpen(SettingsDestinations.processingRack) }, { save { useSoundEngine(SoundEngine.OWN, true) } }) { id, on -> save { setStageOn(id, on) } }
                } else if (system) part("system") {
                    SettingsSectionTitle(appString(R.string.text_system_equalizer_be209a))
                    SystemEqualizer(audio, container.audioEffects, store, { save { useSoundEngine(SoundEngine.OWN, true) } }, ::save)
                } else part("equalizer") {
                    SettingsSectionTitle(appString(R.string.text_equalizer_3b64a9))
                    SettingsGroup {
                        if (!sound.running) SoundLine(appString(R.string.sound_eq_off), appString(R.string.sound_turn_on)) { save { startSound() } }
                        EqEditor(audio.dspGraphicLayout, audio.dspGraphicBands, audio.dspParametric, DspCoeffBuilder.MAX_PARAMETRIC, 48_000,
                            curve = audio.dspEqCurve, onCurve = { save { setDspEqCurve(it) } },
                            onGraphic = { index, gains -> draft.graphic.value = index to gains }, onBands = { draft.bands.value = it },
                            preamp = {
                                RackDivider(settingsSide())
                                Preamp(audio, sound.running) { store.startSound(); store.setDspPreamp(it) }
                            },
                            limitHint = appString(R.string.eq_rack_hint), limitAction = appString(R.string.text_processing_rack_f7dff1) to { onOpen(SettingsDestinations.processingRack) },
                            tools = listOf(EqTool(Icons.Filled.FileDownload, appString(R.string.text_import_eq_text_337ca7)) { importing = true },
                                EqTool(Icons.Filled.SaveAlt, appString(R.string.text_export_parametric_eq_text_39190f)) { exporting = ProcessingRackNode("equalizer", RackNodeKind.EQ.label(), RackNodeKind.EQ, audio = audio) }))
                    }
                }
                part("effects") {
                    SettingsSectionTitle(appString(R.string.sound_effects_title))
                    Effects(audio, now, last, signalPath, onOpen, ::save)
                }
                part("tools") {
                    SettingsSectionTitle(appString(R.string.sound_more_tools))
                    SettingsGroup {
                        val tools = listOfNotNull(
                            Icons.Filled.Bookmark to SettingsDestinations.processingPresets, Icons.Filled.Route to SettingsDestinations.presetRules,
                            Icons.AutoMirrored.Filled.CompareArrows to SettingsDestinations.comparison, Icons.Filled.Checklist to SettingsDestinations.soundTest, Icons.AutoMirrored.Filled.ShowChart to SettingsDestinations.tuning,
                            Icons.Filled.GraphicEq to SettingsDestinations.impulses, (Icons.Filled.Tune to SettingsDestinations.processingRack).takeIf { !racked },
                            Icons.Filled.BarChart to SettingsDestinations.listening, Icons.Filled.Extension to SettingsDestinations.extensions)
                        tools.forEach { (icon, target) -> SoundRow(icon, target.label, target.description, onClick = { onOpen(target) }); RackDivider(soundInset()) }
                        val levels = listOf(R.string.text_off_e3de5a, R.string.text_track_b1c5a7, R.string.text_album_dfb4c9)[audio.replayGain.coerceIn(0, 2)]
                        SoundRow(Icons.AutoMirrored.Filled.VolumeUp, SettingsDestinations.loudness.label, "ReplayGain · ${appString(levels)}", onClick = { onOpen(SettingsDestinations.loudness) })
                        if (!system) {
                            RackDivider(soundInset())
                            SoundRow(Icons.Outlined.Equalizer, appString(R.string.text_system_equalizer_be209a), appString(R.string.text_android_system_effects_device_dependent_dafe2f), leads = false, onClick = { save { useSoundEngine(SoundEngine.SYSTEM, true) } })
                        }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = contentPadding.calculateBottomPadding() + 8.dp))
    }
    if (importing) EqImportDialog(appString(R.string.text_import_eq_text_337ca7), appString(R.string.text_name_709a23), appString(R.string.text_load_ddcb77), check = { eq, _ -> equalizerRefuses(eq) },
        onDismiss = { importing = false }, onUse = { eq, name -> runCatching {
            store.startSound()
            val before = store.eqState()
            store.applyLegacyEqProfile(name, eq).getOrThrow()
            val after = store.eqState()
            scope.launch {
                val done = appString(R.string.text_applied_bands_db_preamp_cf3937, name, eq.bands.size, "%.1f".format(eq.preampDb))
                if (snackbar.showSnackbar(done, appString(R.string.text_undo_39fc72), duration = SnackbarDuration.Long) != SnackbarResult.ActionPerformed) return@launch
                save { bringBack(before, after) }
            }
            Unit
        } }) { Text(appString(R.string.correction_into_equalizer_note), style = MaterialTheme.typography.bodySmall) }
    exporting?.let { node ->
        RackEqExportDialog(node, { exporting = null }, onSaveText = { text -> exporting = null; saveEqText(node.name, text) },
            onOpenPresets = { exporting = null; onOpen(SettingsDestinations.processingPresets) })
    }
}

// the simple equalizer has one set of points for both sides
private fun equalizerRefuses(eq: ParsedEq): String? = when {
    eq.left.isNotEmpty() || eq.right.isNotEmpty() -> appString(R.string.eq_import_sides)
    eq.bands.size > DspCoeffBuilder.MAX_PARAMETRIC -> appString(R.string.eq_points_limit, DspCoeffBuilder.MAX_PARAMETRIC) + " " + appString(R.string.eq_rack_hint)
    else -> null
}

private fun LazyListScope.part(key: String, content: @Composable ColumnScope.() -> Unit) = item(key) { Column(Modifier.fillMaxWidth(), content = content) }

// a slider that moves has to be heard, so the equalizer starts with it
private suspend fun SettingsStore.startSound() {
    val now = soundState(true).first()
    if (!now.running || now.engine != SoundEngine.OWN) useSoundEngine(SoundEngine.OWN, true)
}

private suspend fun SettingsStore.setStageOn(id: String, on: Boolean) {
    val rack = processingRack.first()
    setProcessingRack(rack.copy(nodes = rack.nodes.map { if (it.id == id) it.copy(bypass = !on) else it })).getOrThrow()
}

private fun soundSummary(page: SoundPage, audio: AudioPrefs, note: String?): String {
    if (!page.sound.on) return appString(R.string.sound_off_note)
    val names = buildList {
        val racked = page.sound.running && page.sound.engine == SoundEngine.RACK
        if (page.corrected) add(appString(R.string.text_headphones_453cce))
        if (racked) add(page.settings.rack.shownName()) else if (page.sound.running) addAll(if (page.sound.engine == SoundEngine.SYSTEM) systemNames(audio) else soundNames(audio, page.headphones.takeUnless { page.corrected }.orEmpty()))
        if (page.reverb.enabled) add(appString(R.string.reverb_title))
        if (!racked && audio.dspConvEnabled && audio.dspConvIrPath.isNotBlank()) add(appString(R.string.rack_impulse))
        if (!racked && page.settings.playback.monoAudio) add(appString(R.string.text_mono_c5c553))
    }
    if (names.isEmpty()) return appString(R.string.sound_on_empty)
    return listOfNotNull(names.joinToString(" · "), note).joinToString("\n")
}

@Composable
private fun HeadphonesRow(audio: AudioPrefs, page: SoundPage, untouched: Boolean, waiting: String?, onOpen: () -> Unit, onCorrection: (Boolean) -> Unit, onPoints: (Boolean) -> Unit) {
    val name = page.headphones
    val racked = page.sound.engine == SoundEngine.RACK
    val pinned = page.corrections.of(page.route)?.correction
    // the older way, a profile loaded into the equalizer
    val set = name.isNotBlank() && audio.dspParametric.isNotEmpty()
    val summary = when {
        pinned != null -> pinned.name + if (page.route.bypassesProcessing || untouched) "\n" + appString(R.string.correction_bypassed) else ""
        racked && waiting != null -> appString(R.string.eq_waits_for_rack, waiting)
        racked && set -> name + "\n" + appString(R.string.sound_headphones_rack)
        set -> name
        else -> appString(R.string.sound_headphones_hint)
    }
    val on = if (pinned != null) page.corrections.enabled else (page.sound.running && page.sound.engine == SoundEngine.OWN && audio.dspParametric.any { it.isEnabled }).takeIf { set && !racked }
    SoundRow(Icons.Filled.Headphones, appString(R.string.text_headphones_453cce), summary, on, if (pinned != null) onCorrection else onPoints, onClick = onOpen)
}

@Composable
private fun RackBlock(rack: ProcessingRack, onEdit: () -> Unit, onSimple: () -> Unit, onStage: (String, Boolean) -> Unit) = SettingsGroup {
    val heard = remember(rack.nodes, rack.output) { RackOrder.heard(rack) }
    rack.nodes.forEachIndexed { index, node ->
        SoundRow(null, node.shownName(), node.stageSummary(rack, index, node.id in heard), !node.bypass, { onStage(node.id, it) })
        RackDivider(soundInset(false))
    }
    SoundRow(Icons.Filled.Tune, appString(R.string.sound_edit_rack), null, onClick = onEdit)
    RackDivider(soundInset())
    SoundRow(Icons.Outlined.Equalizer, appString(R.string.sound_use_simple), null, leads = false, onClick = onSimple)
}

@Composable
private fun Preamp(audio: AudioPrefs, running: Boolean, write: suspend (Float) -> Unit) {
    val scope = rememberCoroutineScope()
    val peak = remember(audio.dspGraphicBands, audio.dspParametric, audio.dspGraphicLayout, audio.dspEqCurve) {
        val layout = DspCoeffBuilder.graphicLayout(audio.dspGraphicLayout, audio.dspGraphicBands)
        DspCoeffBuilder.eqPeakDb(DspParams(graphic = FloatArray(layout.freqs.size) { audio.dspGraphicBands.getOrElse(it) { 0f } }, graphicFreqs = layout.freqs, graphicQ = layout.q,
            parametric = audio.dspParametric.filter { it.isEnabled }.map { DspBand.from(it) }, curve = audio.dspEqCurve))
    }
    val auto = (floor(-peak * 10) / 10).coerceIn(-12f, 0f)
    val right = abs(auto - audio.dspPreampDb) < 0.05f
    val name = appString(R.string.sound_preamp_auto)
    fun fix() { scope.launch { write(auto) } }
    SoundSlider(appString(R.string.text_preamp_fa89ca), audio.dspPreampDb, -12f..12f, ::rackDb, 0.5f, 0.1f, beside = {
        TextButton(onClick = ::fix, Modifier.semantics { contentDescription = name }, enabled = !right) { Text(appString(R.string.text_auto_c614ba)) }
    }, write = write)
    // the limiter holds back what would clip
    val over = peak + audio.dspPreampDb
    SettingsReveal(running && over > 0.1f && !audio.dspLimiterEnabled) {
        val text = appString(R.string.sound_can_clip, rackNumber(over.toDouble(), appString(R.string.text_db_e44622)))
        if (right) RackNote(text) else SoundLine(text, appString(R.string.sound_fix), error = true, ::fix)
    }
    Spacer(Modifier.height(8.dp))
}

// what an effect was set to before it went off
private val LastLevels = mapSaver<SnapshotStateMap<String, Float>>({ it.toMap() }, { saved -> mutableStateMapOf<String, Float>().apply { saved.forEach { (effect, value) -> put(effect, value as Float) } } })

private enum class Effect { CROSSFEED, WIDTH, WARMTH, COMPRESSOR, LIMITER, IMPULSE, CHANNELS, BASS, VIRTUALIZER, LOUDNESS }

@Composable
private fun Effects(audio: AudioPrefs, page: SoundPage, last: SnapshotStateMap<String, Float>, signalPath: StateFlow<SignalPath>, onOpen: (SettingsDestination) -> Unit,
    save: (suspend SettingsStore.() -> Unit) -> Unit) = SettingsGroup {
    var open by rememberSaveable { mutableStateOf<Effect?>(null) }
    val store = (LocalContext.current.applicationContext as AuroraApplication).container.settingsStore
    val racked = page.sound.engine == SoundEngine.RACK
    val system = page.sound.engine == SoundEngine.SYSTEM
    val running = page.sound.running && !racked
    val reverb = page.reverb

    @Composable
    fun row(effect: Effect, icon: ImageVector, title: String, about: String, on: Boolean?, summary: String, onCheck: (Boolean) -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
        RackDivider(soundInset())
        SoundRow(icon, title, if (on == false) about else summary, on, onCheck, open == effect) { open = effect.takeIf { open != effect } }
        AudioSection(open == effect, Modifier.fillMaxWidth().padding(bottom = 8.dp)) { if (on != false) RackNote(about); content() }
    }

    // off is the value that changes nothing, and on brings the last one of this visit back
    @Composable
    fun level(effect: Effect, icon: ImageVector, title: String, about: String, slider: String, value: Float, range: ClosedFloatingPointRange<Float>, none: Float, start: Float,
        shown: (Float) -> String, step: Float, grid: Float, scale: Float, more: @Composable () -> Unit = {}, set: suspend SettingsStore.(Float) -> Unit) {
        val on = running && value != none
        row(effect, icon, title, about, on, shown(value * scale), { wanted ->
            if (!wanted) last[effect.name] = value
            save { if (wanted && !system) startSound(); set(if (!wanted) none else if (value == none) last[effect.name] ?: start else value) }
        }) { SoundSlider(slider, value, range, shown, step, grid, scale) { if (!system) store.startSound(); store.set(it) }; more() }
    }

    SoundRow(Icons.Filled.Waves, appString(R.string.reverb_title), if (reverb.enabled) reverbSummary(reverb) else appString(R.string.reverb_summary), reverb.enabled,
        { on -> save { setReverb(reverbPrefs.first().copy(enabled = on)) } }) { onOpen(SettingsDestinations.reverb) }
    if (racked) return@SettingsGroup
    if (system) {
        level(Effect.BASS, Icons.Filled.Speaker, appString(R.string.text_bass_boost_c946c9), appString(R.string.sound_bass_about), appString(R.string.text_amount_43dc85),
            audio.bassBoost.toFloat(), 0f..1000f, 0f, 300f, ::percentText, 5f, 1f, 0.1f) { setBassBoost(it.roundToInt()); runSystem() }
        level(Effect.VIRTUALIZER, Icons.Filled.SurroundSound, appString(R.string.sound_virtualizer), appString(R.string.sound_virtualizer_about), appString(R.string.text_amount_43dc85),
            audio.virtualizer.toFloat(), 0f..1000f, 0f, 300f, ::percentText, 5f, 1f, 0.1f) { setVirtualizer(it.roundToInt()); runSystem() }
        level(Effect.LOUDNESS, Icons.AutoMirrored.Filled.VolumeUp, appString(R.string.text_loudness_59e6cf), appString(R.string.sound_loudness_about), appString(R.string.text_amount_43dc85),
            audio.loudnessGain.toFloat(), 0f..2000f, 0f, 300f, ::rackDb, 0.5f, 0.1f, 0.01f) { setLoudness(it.roundToInt()); runSystem() }
    } else {
        level(Effect.CROSSFEED, Icons.Filled.Hearing, appString(R.string.text_crossfeed_e6b7b4), appString(R.string.rack_about_crossfeed), appString(R.string.text_amount_43dc85),
            audio.dspCrossfeed, 0f..1f, 0f, 0.3f, ::percentText, 5f, 1f, 100f,
            more = { CrossfeedModelPicker(audio.dspCrossfeedModel) { model -> save { setDspCrossfeedModel(model) } } }) { setDspCrossfeed(it) }
        level(Effect.WIDTH, Icons.Filled.SurroundSound, appString(R.string.text_stereo_width_336051), appString(R.string.sound_width_about), appString(R.string.text_stereo_width_336051),
            audio.dspWidth, 0f..2f, 1f, 1.2f, { rackNumber(it.toDouble(), "×") }, 0.1f, 0.1f, 1f) { setDspWidth(it) }
        level(Effect.WARMTH, Icons.Filled.Whatshot, appString(R.string.sound_warmth), appString(R.string.rack_about_saturation), appString(R.string.text_amount_43dc85),
            audio.dspSaturation, 0f..1f, 0f, 0.2f, ::percentText, 5f, 1f, 100f) { setDspSaturation(it) }
        row(Effect.COMPRESSOR, Icons.Filled.Compress, appString(R.string.text_compressor_b23f61), appString(R.string.rack_about_compressor), running && audio.dspCompEnabled,
            appString(R.string.sound_compressor_value, rackDb(audio.dspCompThreshDb), rackNumber(audio.dspCompRatio.toDouble(), ":1")),
            { on -> save { if (on) startSound(); setDspCompEnabled(on) } }) {
            SoundSlider(appString(R.string.text_threshold_c51f7b), audio.dspCompThreshDb, -40f..0f, ::rackDb, 1f, 0.1f) { store.setDspCompThresh(it) }
            SoundSlider(appString(R.string.text_ratio_794f65), audio.dspCompRatio, 1f..10f, { rackNumber(it.toDouble(), ":1") }, 0.5f, 0.1f) { store.setDspCompRatio(it) }
        }
        row(Effect.LIMITER, Icons.Filled.VerticalAlignTop, appString(R.string.text_limiter_20fee6), appString(R.string.text_keeps_every_peak_under_the_ceiling_also_between_samples_47c859), running && audio.dspLimiterEnabled,
            appString(R.string.text_ceiling_ef2e49, rackDb(audio.dspLimiterCeilingDb)), { on -> save { if (on) startSound(); setDspLimiterEnabled(on) } }) {
            SoundSlider(appString(R.string.text_ceiling_e29db9), audio.dspLimiterCeilingDb, -6f..0f, ::rackDb, 0.1f) { store.setDspCeiling(it) }
            if (running && audio.dspLimiterEnabled) LimiterMeter(signalPath)
        }
    }
    val impulse = audio.dspConvIrPath.isNotBlank()
    row(Effect.IMPULSE, Icons.Filled.GraphicEq, appString(R.string.rack_impulse), appString(R.string.rack_about_convolution), audio.dspConvEnabled.takeIf { impulse },
        audio.dspConvIrName.ifBlank { appString(R.string.text_no_impulse_response_selected_a643d4) }, { on -> save { setDspConvEnabled(on) } }) {
        if (impulse) SoundSlider(appString(R.string.text_makeup_gain_bced0d), audio.dspConvMakeupDb, -12f..12f, ::rackDb, 0.5f, 0.1f) { store.setDspConvMakeup(it) }
        FlowRow(Modifier.padding(horizontal = buttonSide())) {
            TextButton(onClick = { onOpen(SettingsDestinations.impulses) }) { Text(appString(R.string.sound_impulse_choose)) }
            if (impulse) TextButton(onClick = { save { setDspConvEnabled(false); setDspConvIr("", "") } }) { Text(appString(R.string.sound_impulse_remove)) }
        }
    }
    if (!system) row(Effect.CHANNELS, Icons.Filled.SwapHoriz, appString(R.string.sound_balance), appString(R.string.sound_balance_about), null,
        if (audio.channelsAdjusted()) channelSummary(audio) else appString(R.string.sound_balance_even)) {
        fun ms(v: Float) = appString(R.string.reverb_value_ms, "%.1f".format(v))
        SoundSlider(appString(R.string.text_balance_90eef6), audio.dspBalance, -1f..1f, { balanceLabel(it / 100) }, 5f, 1f, 100f) { store.startSound(); store.setDspBalance(it) }
        SoundSlider(appString(R.string.text_left_delay_c54844), audio.dspDelayLeftMs, 0f..20f, ::ms, 0.1f) { store.startSound(); store.setDspDelayLeft(it) }
        SoundSlider(appString(R.string.text_right_delay_ca7838), audio.dspDelayRightMs, 0f..20f, ::ms, 0.1f) { store.startSound(); store.setDspDelayRight(it) }
        SoundSlider(appString(R.string.text_left_trim_9ad513), audio.dspTrimLeftDb, -12f..0f, ::rackDb, 0.5f, 0.1f) { store.startSound(); store.setDspTrimLeft(it) }
        SoundSlider(appString(R.string.text_right_trim_cadffb), audio.dspTrimRightDb, -12f..0f, ::rackDb, 0.5f, 0.1f) { store.startSound(); store.setDspTrimRight(it) }
        if (audio.channelsAdjusted()) TextButton(onClick = { save { setDspBalance(0f); setDspDelayLeft(0f); setDspDelayRight(0f); setDspTrimLeft(0f); setDspTrimRight(0f) } },
            Modifier.padding(horizontal = buttonSide())) { Text(appString(R.string.eq_reset)) }
    }
    RackDivider(soundInset())
    SoundSwitchRow(Icons.Filled.CallMerge, appString(R.string.text_mono_c5c553), appString(R.string.sound_mono_about), page.settings.playback.monoAudio) { on -> save { setMono(on) } }
}

private fun channelSummary(audio: AudioPrefs): String = buildList {
    if (audio.dspBalance != 0f) add(balanceLabel(audio.dspBalance))
    if (audio.dspDelayLeftMs > 0f || audio.dspDelayRightMs > 0f) add(appString(R.string.text_delay_l_ms_r_ms_82e61b, "%.1f".format(audio.dspDelayLeftMs), "%.1f".format(audio.dspDelayRightMs)))
    if (audio.dspTrimLeftDb != 0f || audio.dspTrimRightDb != 0f) add(appString(R.string.text_trim_l_r_d8c438, rackDb(audio.dspTrimLeftDb), rackDb(audio.dspTrimRightDb)))
}.joinToString(" · ")

// reads the path itself, so the screen around it doesn't redraw with every reading
@Composable
private fun LimiterMeter(signalPath: StateFlow<SignalPath>) {
    val path by signalPath.collectAsStateWithLifecycle()
    DynamicGainMeter(path.liveMeter(ProductionSerialRack.STANDARD_LIMITER)?.changeDb, appString(R.string.text_gain_reduction_692931))
}
