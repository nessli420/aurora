package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.theme.isBareLook
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.pageSide
import com.aurora.music.localization.appPlural
import com.aurora.music.ui.theme.paperClip

import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.aurora.music.ui.theme.Slider
import androidx.compose.material3.SliderDefaults
import com.aurora.music.ui.theme.Switch
import androidx.compose.material3.Text
import com.aurora.music.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.ui.theme.Motion
import com.aurora.music.AuroraApplication
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.PlaybackPrefs
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.DspMode
import com.aurora.music.data.HeadphoneCorrections
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.ui.correction.CorrectionPanel
import com.aurora.music.data.ParamBand
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SignalPath
import com.aurora.music.playback.engine.ProductionSerialRack
import com.aurora.music.playback.DspBand
import com.aurora.music.playback.DspCoeffBuilder
import com.aurora.music.playback.DspParams
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

@Composable
fun EqualizerScreen(contentPadding: PaddingValues, onBack: () -> Unit, onOpenLoudness: () -> Unit,
    onOpenProcessingPresets: () -> Unit, onOpenProcessingRack: () -> Unit, onOpenImpulses: () -> Unit, onOpenReverb: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as AuroraApplication).container
    val store = container.settingsStore
    val fx = container.audioEffects
    val prefs by store.audioPrefs.collectAsStateWithLifecycle(initialValue = AudioPrefs())
    val playbackPrefs by store.playbackPrefs.collectAsStateWithLifecycle(initialValue = PlaybackPrefs())
    val rack by store.processingRack.collectAsStateWithLifecycle(initialValue = ProcessingRack())
    val status by container.autoEqController.status.collectAsStateWithLifecycle()
    val reverb by store.reverbPrefs.collectAsStateWithLifecycle(initialValue = com.aurora.music.data.ReverbPrefs())
    val scope = rememberCoroutineScope()
    val draft = remember { EqDraft(store) }
    LaunchedEffect(draft) { draft.run() }
    val draftGraphic by draft.graphic.collectAsStateWithLifecycle()
    val draftBands by draft.bands.collectAsStateWithLifecycle()

    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val activeEq by store.activeEqProfile.collectAsStateWithLifecycle(initialValue = "")
    val corrections by store.headphoneCorrections.collectAsStateWithLifecycle(initialValue = HeadphoneCorrections())
    val heard by store.processingRoutes.heard.collectAsStateWithLifecycle(initialValue = ProcessingRoute())
    fun toast(message: String) = android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()

    Column(Modifier.fillMaxWidth()) {
        SettingsTopBar(appString(R.string.text_equalizer_effects_e6ad57), onBack)
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {

            item { SettingsSectionTitle(appString(R.string.text_tone_engine_79c7e5)) }
            item {
                if (rack.enabled) SettingsGroup {
                    SettingsDestinationRow(Icons.Filled.Tune, SettingsDestinations.processingRack,
                        appString(R.string.text_active_4a0251, (rack.name)), onClick = onOpenProcessingRack)
                    Text(appString(R.string.text_edit_the_active_rack_to_change_your_sound_792bcb),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = settingsSide(), vertical = 8.dp))
                    status.waitingEq?.let { Text(appString(R.string.eq_waits_for_rack, it),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = settingsSide(), vertical = 8.dp)) }
                    TextButton(onClick = { scope.launch {
                        store.setProcessingRack(rack.copy(enabled = false)).onFailure {
                            android.widget.Toast.makeText(context, appString(R.string.text_could_not_switch_processing_mode_a22224), android.widget.Toast.LENGTH_SHORT).show()
                        }
                    } },
                        modifier = Modifier.padding(start = 12.dp, bottom = 8.dp)) { Text(appString(R.string.text_use_standard_settings_4e6ed9)) }
                } else ToneEngineCard(prefs.dspMode) { i -> scope.launch { store.setDspMode(i) } }
            }
            item {
                SettingsGroup {
                    if (!rack.enabled) {
                        SettingsDestinationRow(Icons.Filled.Tune, SettingsDestinations.processingRack,
                            appString(R.string.text_arrange_effects_with_64_bands_per_equalizer_071bbb), onClick = onOpenProcessingRack)
                        SettingsRowDivider()
                    }
                    SettingsDestinationRow(Icons.Filled.Tune, SettingsDestinations.processingPresets,
                        appString(R.string.text_your_complete_processing_settings_ready_to_recall_a6fd9f), onClick = onOpenProcessingPresets)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.Waves, SettingsDestinations.reverb,
                        if (reverb.concertPrefs.enabled && reverb.enabled) "${com.aurora.music.ui.screens.player.concertVenueName(reverb.concertPrefs.venue)} · ${com.aurora.music.ui.screens.player.concertSoundName(reverb.concertPrefs.sound)} · ${java.text.NumberFormat.getPercentInstance().format(reverb.concertPrefs.amount)}"
                        else if (reverb.enabled) "${com.aurora.music.ui.screens.player.reverbPresetName(reverb.preset)} · ${java.text.NumberFormat.getPercentInstance().format(reverb.mix)}"
                        else appString(R.string.text_off_e3de5a), onClick = onOpenReverb)
                }
            }

            item { SettingsSectionTitle(appString(R.string.text_correction_7f2640)) }
            collapsible("autoeq", appString(R.string.correction_title), Icons.Filled.Headset,
                corrections.of(heard)?.correction?.name ?: activeEq.ifBlank { appString(R.string.text_headphones_earbuds_speakers_675d43) }, expanded) {
                CorrectionPanel(store, container.autoEq, container.squigEq, rack.enabled, appString(R.string.correction_without), ::toast)
            }
            if (!rack.enabled) {
                collapsible("conv", appString(R.string.text_convolution_ir_d15d63), Icons.Filled.GraphicEq, if (prefs.dspConvEnabled && prefs.dspConvIrName.isNotBlank()) prefs.dspConvIrName else appString(R.string.text_off_e3de5a), expanded) {
                    ConvolutionPanel(prefs, store, scope, onOpenImpulses)
                }

                when (prefs.dspMode) {
                    DspMode.SYSTEM -> { item { SettingsSectionTitle(appString(R.string.text_system_equalizer_be209a)) }; systemEqSection(prefs, fx, store, scope, expanded) }
                    DspMode.CUSTOM -> { item { SettingsSectionTitle(appString(R.string.text_custom_dsp_df083c)) }; customDspSection(prefs.copy(dspGraphicLayout = draftGraphic?.first ?: prefs.dspGraphicLayout,
                        dspGraphicBands = draftGraphic?.second ?: prefs.dspGraphicBands, dspParametric = draftBands ?: prefs.dspParametric),
                        store, scope, expanded, draft, container.signalPath, onOpenProcessingRack) }
                    else -> item {
                        Text(
                            appString(R.string.text_tone_shaping_is_bypassed_choose_system_or_custom_above_to_enable_1cdd7c),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = settingsSide(), vertical = 8.dp),
                        )
                    }
                }

                item { SettingsSectionTitle(appString(R.string.text_channels_18e03e)) }
                item {
                    SettingsGroup {
                        SettingsSwitchRow(Icons.Filled.Headset, appString(R.string.text_mono_audio_b977b4), appString(R.string.text_combine_left_and_right_channels_where_the_active_path_supports_pr_3682b6), playbackPrefs.monoAudio) { value ->
                            scope.launch { store.setMono(value) }
                        }
                    }
                }
            }
            item { SettingsSectionTitle(appString(R.string.text_related_settings_661f04)) }
            item {
                SettingsGroup {
                    val mode = listOf(appString(R.string.text_off_e3de5a), appString(R.string.text_track_b1c5a7), appString(R.string.text_album_dfb4c9))[prefs.replayGain.coerceIn(0, 2)]
                    SettingsDestinationRow(Icons.Filled.VolumeUp, SettingsDestinations.loudness, "ReplayGain · $mode", onClick = onOpenLoudness)
                }
            }
        }
    }
}

@Composable
private fun CollapsibleSection(
    title: String, icon: ImageVector, summary: String?, open: Boolean, onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.padding(vertical = if (isBareLook()) 0.dp else 5.dp)) { SettingsGroup {
        Row(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = if (isBareLook()) pageSide(16.dp) else 16.dp, vertical = if (isBareLook()) 10.dp else 16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!isClassicLook()) Icon(icon, null, tint = if (isBareLook()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            else Box(
                Modifier.size(38.dp).paperClip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp)) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                if (!summary.isNullOrBlank()) Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AudioSection(open, Modifier.padding(bottom = 10.dp), content = content)
    } }
}

// optional sections open and close the same way on every audio screen
@Composable
internal fun AudioSection(visible: Boolean, modifier: Modifier = Modifier, spacing: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit) {
    AnimatedVisibility(visible, enter = expandVertically(Motion.enter()) + fadeIn(Motion.enter()),
        exit = shrinkVertically(Motion.exit()) + fadeOut(Motion.exit())) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing), content = content)
    }
}

private fun LazyListScope.collapsible(
    key: String, title: String, icon: ImageVector, summary: String?,
    expanded: SnapshotStateMap<String, Boolean>, defaultOpen: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) = item(key = key) {
    val open = expanded[key] ?: defaultOpen
    CollapsibleSection(title, icon, summary, open, { expanded[key] = !open }, content)
}

@Composable
private fun ToneEngineCard(mode: Int, onSelect: (Int) -> Unit) {
    SettingsGroup { Column(Modifier.padding(12.dp)) {
        EngineDropdown(mode, onSelect)
        Text(
            when (mode) {
                DspMode.SYSTEM -> appString(R.string.text_android_system_effects_device_dependent_dafe2f)
                DspMode.CUSTOM -> appString(R.string.text_aurora_software_dsp_works_on_any_device_overrides_bit_perfect_out_c3a42d)
                else -> appString(R.string.text_all_tone_shaping_bypassed_a7e684)
            },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = if (isClassicLook()) 8.dp else settingsSide() - 12.dp, vertical = 4.dp),
        )
    } }
}

@Composable
private fun HeadroomRow(peak: Float, preamp: Float, onAuto: () -> Unit) {
    val over = peak + preamp                 // positive means the curve can clip
    val clip = over > 0.1f
    val color = if (clip) Color(0xFFFF6B6B) else MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(appString(R.string.text_headroom_39deaf), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Text(
                when {
                    peak <= 0.1f -> appString(R.string.text_eq_curve_stays_below_0_db_no_preamp_needed_701882)
                    clip -> appString(R.string.text_eq_peak_1f_db_clipping_by_1f_db_7e0752).format(peak, over)
                    else -> appString(R.string.text_eq_peak_1f_db_1f_db_headroom_1db199).format(peak, -over)
                },
                style = MaterialTheme.typography.bodySmall, color = color,
            )
        }
        Box(
            Modifier.paperClip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary)
                .clickable(onClick = onAuto).padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) { Text(appString(R.string.text_auto_c614ba), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimary) }
    }
}

@Composable
private fun ConvolutionPanel(prefs: AudioPrefs, store: SettingsStore, scope: CoroutineScope, onOpenImpulses: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(appString(R.string.text_enable_convolution_558c8c), style = MaterialTheme.typography.bodyLarge)
                Text(
                    prefs.dspConvIrName.ifBlank { appString(R.string.text_no_impulse_response_selected_a643d4) },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(checked = prefs.dspConvEnabled, onCheckedChange = { v -> scope.launch { store.setDspConvEnabled(v) } })
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier.weight(1f).paperClip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable(onClick = onOpenImpulses).padding(vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) { Text(appString(R.string.text_impulse_library_ff955d), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) }
            if (prefs.dspConvIrName.isNotBlank()) {
                Box(
                    Modifier.paperClip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable { scope.launch { store.setDspConvIr("", ""); store.setDspConvEnabled(false) } }.padding(horizontal = 16.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(appString(R.string.text_remove_e96390), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error) }
            }
        }
        DbSliderRow(appString(R.string.text_make_up_gain_5dc858), prefs.dspConvMakeupDb, -12f..12f) { v -> store.setDspConvMakeup(v) }
    }
}

private fun LazyListScope.systemEqSection(
    prefs: AudioPrefs,
    fx: com.aurora.music.data.AudioEffectsController,
    store: SettingsStore,
    scope: CoroutineScope,
    expanded: SnapshotStateMap<String, Boolean>,
) {
    val bandCount = fx.bandCount
    item {
        SettingsGroup {
            SettingsSwitchRow(Icons.Filled.GraphicEq, appString(R.string.text_equalizer_3b64a9), if (fx.available) appString(R.string.text_band_graphic_eq_036641, (bandCount)) else appString(R.string.text_not_supported_on_this_device_a07536), prefs.eqEnabled) { v ->
                scope.launch { store.setEqEnabled(v) }
            }
        }
    }

    if (fx.presetNames.isNotEmpty()) {
        val presetSummary = if (prefs.eqPreset >= 0) fx.presetNames.getOrElse(prefs.eqPreset) { appString(R.string.text_custom_081ae3) } else appString(R.string.text_custom_081ae3)
        collapsible("s_presets", appString(R.string.text_presets_e709e7), Icons.Filled.AutoFixHigh, presetSummary, expanded) {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { PresetChip(appString(R.string.text_custom_081ae3), selected = prefs.eqPreset < 0) { scope.launch { store.setEqPreset(-1) } } }
                items(fx.presetNames.size) { i ->
                    PresetChip(fx.presetNames[i], selected = prefs.eqPreset == i) {
                        scope.launch {
                            store.setEqPreset(i)
                            store.setEqBands(fx.presetBandLevels(i))
                            if (!prefs.eqEnabled) store.setEqEnabled(true)
                        }
                    }
                }
            }
        }
    }

    val bands = (0 until bandCount).map { prefs.eqBands.getOrElse(it) { 0 } }
    collapsible("s_bands", appString(R.string.text_bands_2bc0aa), Icons.Filled.Tune, appString(R.string.text_band_56a2c1, (bandCount)), expanded, defaultOpen = true) {
        bands.forEachIndexed { i, mb ->
            BandSlider(
                freqHz = fx.bandFreqsHz.getOrElse(i) { 0 }, valueMb = mb, minMb = fx.minBandMb, maxMb = fx.maxBandMb,
                onChange = { v ->
                    val updated = bands.toMutableList().also { it[i] = v }
                    store.setEqBands(updated); store.setEqPreset(-1); if (!prefs.eqEnabled) store.setEqEnabled(true)
                },
            )
        }
    }

    val enh = if (prefs.bassBoost > 0 || prefs.virtualizer > 0 || prefs.loudnessGain > 0) appString(R.string.text_on_e0049a) else appString(R.string.text_off_e3de5a)
    collapsible("s_enh", appString(R.string.text_enhancers_465e88), Icons.Filled.Whatshot, enh, expanded) {
        EnhancerSlider(appString(R.string.text_bass_boost_c946c9), prefs.bassBoost, 0..1000) { v -> store.setBassBoost(v) }
        EnhancerSlider(appString(R.string.text_virtualizer_headphone_widening_fc230c), prefs.virtualizer, 0..1000) { v -> store.setVirtualizer(v) }
        EnhancerSlider(appString(R.string.text_loudness_59e6cf), prefs.loudnessGain, 0..2000, unit = " mB") { v -> store.setLoudness(v) }
    }
}

// slider drags land in a conflated draft so datastore writes never overlap or drop edits
private class EqDraft(private val store: SettingsStore) {
    val graphic = MutableStateFlow<Pair<Int, List<Float>>?>(null)
    val bands = MutableStateFlow<List<ParamBand>?>(null)

    private suspend fun writeGraphic(g: Pair<Int, List<Float>>) { store.setDspGraphic(g.first, g.second); graphic.compareAndSet(g, null) }
    private suspend fun writeBands(b: List<ParamBand>) { store.setDspParametric(b); bands.compareAndSet(b, null) }

    suspend fun run() {
        try {
            coroutineScope {
                launch { graphic.collect { g -> if (g != null) { writeGraphic(g); delay(LIVE_WRITE_MS) } } }
                launch { bands.collect { b -> if (b != null) { writeBands(b); delay(LIVE_WRITE_MS) } } }
            }
        } finally {
            withContext(NonCancellable) {
                graphic.value?.let { writeGraphic(it) }
                bands.value?.let { writeBands(it) }
            }
        }
    }
}

// reads the path itself, so the screen around it doesn't redraw with every reading
@Composable
private fun LimiterMeter(signalPath: StateFlow<SignalPath>) {
    val path by signalPath.collectAsStateWithLifecycle()
    DynamicGainMeter(path.liveMeter(ProductionSerialRack.STANDARD_LIMITER)?.changeDb, appString(R.string.text_gain_reduction_692931))
}

private fun LazyListScope.customDspSection(
    prefs: AudioPrefs,
    store: SettingsStore,
    scope: CoroutineScope,
    expanded: SnapshotStateMap<String, Boolean>,
    draft: EqDraft,
    signalPath: StateFlow<SignalPath>,
    onOpenRack: () -> Unit,
) {
    val layout = DspCoeffBuilder.graphicLayout(prefs.dspGraphicLayout, prefs.dspGraphicBands)
    val graphic = layout.freqs.indices.map { prefs.dspGraphicBands.getOrElse(it) { 0f } }

    collapsible("c_eq", appString(R.string.text_equalizer_3b64a9), Icons.Filled.Tune,
        "${layout.name} · ${appPlural(R.plurals.band_count, prefs.dspParametric.size)}", expanded, defaultOpen = true) {
        EqEditor(prefs.dspGraphicLayout, prefs.dspGraphicBands, prefs.dspParametric, DspCoeffBuilder.MAX_PARAMETRIC, 48_000,
            curve = prefs.dspEqCurve, onCurve = { scope.launch { store.setDspEqCurve(it) } },
            onGraphic = { index, gains -> draft.graphic.value = index to gains },
            onBands = { draft.bands.value = it },
            limitHint = appString(R.string.eq_rack_hint),
            limitAction = appString(R.string.text_processing_rack_f7dff1) to onOpenRack)
    }

    collapsible("c_gain", appString(R.string.text_gain_headroom_5903cd), Icons.Filled.VolumeUp, appString(R.string.text_pre_amp_db_84974b, ("%+.0f".format(prefs.dspPreampDb))), expanded) {
        DbSliderRow(appString(R.string.text_pre_amp_7b79c8), prefs.dspPreampDb, -12f..12f) { v -> store.setDspPreamp(v) }
        val peak = androidx.compose.runtime.remember(prefs.dspGraphicBands, prefs.dspParametric, prefs.dspGraphicLayout, prefs.dspEqCurve) {
            DspCoeffBuilder.eqPeakDb(DspParams(graphic = graphic.toFloatArray(), graphicFreqs = layout.freqs, graphicQ = layout.q, parametric = prefs.dspParametric.map { DspBand.from(it) }, curve = prefs.dspEqCurve))
        }
        HeadroomRow(peak = peak, preamp = prefs.dspPreampDb) { scope.launch { store.setDspPreamp((-peak).coerceIn(-12f, 0f)) } }
        FloatSliderRow(appString(R.string.text_balance_90eef6), prefs.dspBalance, -1f..1f, valueText = { balanceLabel(it) }) { v -> store.setDspBalance(v) }
    }

    val spatial = buildList { if (prefs.dspWidth != 1f) add(appString(R.string.text_width_2f_276839).format(prefs.dspWidth)); if (prefs.dspCrossfeed > 0f) add(appString(R.string.text_crossfeed_8f1996, ((prefs.dspCrossfeed * 100).roundToInt()))) }.joinToString(" · ").ifBlank { appString(R.string.text_off_e3de5a) }
    collapsible("c_spatial", appString(R.string.text_spatial_729ac1), Icons.Filled.SurroundSound, spatial, expanded) {
        FloatSliderRow(appString(R.string.text_stereo_width_336051), prefs.dspWidth, 0f..2f, valueText = { "%.2f×".format(it) }) { v -> store.setDspWidth(v) }
        FloatSliderRow(appString(R.string.text_crossfeed_e6b7b4), prefs.dspCrossfeed, 0f..1f, valueText = { if (it <= 0f) appString(R.string.text_off_e3de5a) else "${(it * 100).roundToInt()}%" }) { v -> store.setDspCrossfeed(v) }
        CrossfeedModelPicker(prefs.dspCrossfeedModel) { model -> scope.launch { store.setDspCrossfeedModel(model) } }
    }

    collapsible("c_harm", appString(R.string.text_harmonics_17ba48), Icons.Filled.Whatshot, if (prefs.dspSaturation > 0f) appString(R.string.text_tube_419868, ((prefs.dspSaturation * 100).roundToInt())) else appString(R.string.text_off_e3de5a), expanded) {
        FloatSliderRow(appString(R.string.text_tube_saturation_8c63f8), prefs.dspSaturation, 0f..1f, valueText = { if (it <= 0f) appString(R.string.text_off_e3de5a) else "${(it * 100).roundToInt()}%" }) { v -> store.setDspSaturation(v) }
    }

    val aligned = prefs.dspDelayLeftMs > 0f || prefs.dspDelayRightMs > 0f || prefs.dspTrimLeftDb != 0f || prefs.dspTrimRightDb != 0f
    collapsible("c_align", appString(R.string.text_channel_alignment_7c33be), Icons.Filled.SwapHoriz, if (aligned) appString(R.string.text_adjusted_7bba98) else appString(R.string.text_off_e3de5a), expanded) {
        FloatSliderRow(appString(R.string.text_left_delay_c54844), prefs.dspDelayLeftMs, 0f..20f, valueText = { appString(R.string.text_1f_ms_57bb04).format(it) }) { v -> store.setDspDelayLeft(v) }
        FloatSliderRow(appString(R.string.text_right_delay_ca7838), prefs.dspDelayRightMs, 0f..20f, valueText = { appString(R.string.text_1f_ms_57bb04).format(it) }) { v -> store.setDspDelayRight(v) }
        DbSliderRow(appString(R.string.text_left_trim_9ad513), prefs.dspTrimLeftDb, -12f..0f) { v -> store.setDspTrimLeft(v) }
        DbSliderRow(appString(R.string.text_right_trim_cadffb), prefs.dspTrimRightDb, -12f..0f) { v -> store.setDspTrimRight(v) }
    }

    val dyn = buildList { if (prefs.dspLimiterEnabled) add(appString(R.string.text_limiter_20fee6)); if (prefs.dspCompEnabled) add(appString(R.string.text_compressor_b23f61)) }.joinToString(" · ").ifBlank { appString(R.string.text_off_e3de5a) }
    collapsible("c_dyn", appString(R.string.text_dynamics_7d5536), Icons.Filled.Compress, dyn, expanded) {
        SettingsSwitchRow(Icons.Filled.GraphicEq, appString(R.string.text_limiter_20fee6), appString(R.string.text_keeps_every_peak_under_the_ceiling_also_between_samples_47c859), prefs.dspLimiterEnabled) { v -> scope.launch { store.setDspLimiterEnabled(v) } }
        AudioSection(prefs.dspLimiterEnabled) {
            LimiterMeter(signalPath)
            FloatSliderRow(appString(R.string.text_ceiling_e29db9), prefs.dspLimiterCeilingDb, -6f..0f, valueText = { appString(R.string.text_1f_db_02557a).format(it) }) { v -> store.setDspCeiling(v) }
        }
        SettingsSwitchRow(Icons.Filled.GraphicEq, appString(R.string.text_compressor_b23f61), appString(R.string.text_even_out_loud_quiet_passages_5f8fe4), prefs.dspCompEnabled) { v -> scope.launch { store.setDspCompEnabled(v) } }
        AudioSection(prefs.dspCompEnabled) {
            FloatSliderRow(appString(R.string.text_threshold_c51f7b), prefs.dspCompThreshDb, -40f..0f, valueText = { appString(R.string.text_0f_db_fd1f4d).format(it) }) { v -> store.setDspCompThresh(v) }
            FloatSliderRow(appString(R.string.text_ratio_794f65), prefs.dspCompRatio, 1f..10f, valueText = { "%.1f:1".format(it) }) { v -> store.setDspCompRatio(v) }
        }
    }
}

@Composable
private fun EngineDropdown(selected: Int, onSelect: (Int) -> Unit) {
    val labels = listOf(appString(R.string.text_system_effects_d5a44a), appString(R.string.text_custom_dsp_df083c), appString(R.string.text_off_e3de5a))
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = if (isClassicLook()) 20.dp else settingsSide() - 12.dp, vertical = 10.dp)) {
        Text(appString(R.string.text_engine_c1f65d), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(10.dp))
        Box {
            Row(
                Modifier.fillMaxWidth().paperClip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable { expanded = true }.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(labels.getOrElse(selected) { labels[0] }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Filled.ArrowDropDown, appString(R.string.text_choose_engine_dee9e6), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                labels.forEachIndexed { i, label ->
                    DropdownMenuItem(
                        text = { Text(label, fontWeight = if (i == selected) FontWeight.Bold else FontWeight.Normal) },
                        onClick = { onSelect(i); expanded = false },
                        trailingIcon = if (i == selected) {
                            { Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary) }
                        } else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val fill by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh, Motion.state(), label = "chipFill")
    val ink by animateColorAsState(if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "chipInk")
    Box(
        Modifier.paperClip(RoundedCornerShape(50))
            .background(fill)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = ink, maxLines = 1)
    }
}

@Composable
private fun BandSlider(freqHz: Int, valueMb: Int, minMb: Int, maxMb: Int, onChange: suspend (Int) -> Unit) {
    val live = rememberLiveValue(valueMb, onChange)
    val shown = live.local ?: valueMb
    Column(Modifier.padding(horizontal = settingsSide(), vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(freqLabel(freqHz), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, modifier = Modifier.width(72.dp))
            Slider(
                value = shown.toFloat(),
                onValueChange = { live.set(it.roundToInt()) },
                valueRange = minMb.toFloat()..maxMb.toFloat(),
                colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary, activeTrackColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.weight(1f),
            )
            Text("%+.1f".format(shown / 100f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(52.dp))
        }
    }
}

@Composable
private fun DbSliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: suspend (Float) -> Unit) {
    val live = rememberLiveValue(value, onChange)
    val shown = live.local ?: value
    Column(Modifier.padding(horizontal = settingsSide(), vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, modifier = Modifier.width(72.dp),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Slider(
                value = shown,
                onValueChange = { live.set(it) },
                valueRange = range,
                colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary, activeTrackColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.weight(1f),
            )
            Text("%+.1f".format(shown), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(52.dp))
        }
    }
}

@Composable
private fun FloatSliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, valueText: (Float) -> String, onChange: suspend (Float) -> Unit) {
    val live = rememberLiveValue(value, onChange)
    val shown = live.local ?: value
    Column(Modifier.padding(horizontal = settingsSide(), vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Text(valueText(shown), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = shown,
            onValueChange = { live.set(it) },
            valueRange = range,
            colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary, activeTrackColor = MaterialTheme.colorScheme.primary),
        )
    }
}

@Composable
private fun EnhancerSlider(title: String, value: Int, range: IntRange, unit: String = "", onChange: suspend (Int) -> Unit) {
    val live = rememberLiveValue(value, onChange)
    val shown = live.local ?: value
    Column(Modifier.padding(horizontal = settingsSide(), vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            val pct = if (unit.isBlank()) "${(shown * 100 / (range.last.coerceAtLeast(1)))}%" else "$shown$unit"
            Text(pct, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = shown.toFloat(),
            onValueChange = { live.set(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary, activeTrackColor = MaterialTheme.colorScheme.primary),
        )
    }
}

private fun balanceLabel(b: Float): String = when {
    b < -0.01f -> appString(R.string.text_l_08eea2, ((-b * 100).roundToInt()))
    b > 0.01f -> appString(R.string.text_r_6b99ea, ((b * 100).roundToInt()))
    else -> appString(R.string.text_center_a23911)
}

private fun freqLabel(hz: Int): String = when {
    hz <= 0 -> "—"
    hz >= 1000 -> if (hz % 1000 == 0) appString(R.string.text_khz_dd177d, (hz / 1000)) else appString(R.string.text_1f_khz_92ed69).format(hz / 1000f)
    else -> appString(R.string.text_hz_648ee5, (hz))
}
