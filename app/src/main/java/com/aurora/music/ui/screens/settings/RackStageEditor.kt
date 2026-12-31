package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.*
import com.aurora.music.data.ir.ImpulseLibraryEntry
import com.aurora.music.localization.appString
import com.aurora.music.playback.DspCoeffBuilder
import com.aurora.music.playback.engine.RackNodeMeter
import kotlin.math.roundToInt

// the sections of the all-in-one stage
private enum class StagePart(val label: Int) {
    EQ(R.string.text_equalizer_3b64a9), GAIN(R.string.text_gain_96dd91), STEREO(R.string.text_stereo_f4f390), CROSSFEED(R.string.text_crossfeed_e6b7b4),
    SATURATION(R.string.text_saturation_20a32b), DYNAMICS(R.string.text_dynamics_7d5536), DELAY(R.string.text_delay_b4c200)
}

@Composable
internal fun RackStageEditor(
    rack: ProcessingRack, node: ProcessingRackNode, globalAudio: AudioPrefs, padding: PaddingValues, onBack: () -> Unit,
    onEdit: ((ProcessingRackNode) -> ProcessingRackNode) -> Unit, onPickImpulse: () -> Unit, onRouting: () -> Unit, menu: () -> List<RackAction>,
    decoderRate: Int?, impulseLibrary: List<ImpulseLibraryEntry>, nodeMeter: RackNodeMeter?, onSplitEq: (() -> Unit)?,
) {
    val audio = node.audio
    val legacy = node.kind == RackNodeKind.LEGACY_DSP
    var part by rememberSaveable(node.id) { mutableIntStateOf(0) }
    var showResponse by rememberSaveable(node.id) { mutableStateOf(false) }
    var showRouting by rememberSaveable(node.id) { mutableStateOf(false) }
    fun changeAudio(transform: (AudioPrefs) -> AudioPrefs) = onEdit { it.copy(audio = transform(it.audio)) }
    fun shows(kind: RackNodeKind, section: StagePart) = node.kind == kind || legacy && part == section.ordinal
    val index = rack.nodes.indexOfFirst { it.id == node.id }
    Column(Modifier.fillMaxSize()) {
        RackTopBar(node.shownName(), inner = true, onBack) { RackMenu(appString(R.string.text_actions_for_cf6f1b, node.shownName()), actions = menu) }
        RackPage(padding) {
            val kind = node.kind.label()
            val about = if (!rack.enabled) appString(R.string.rack_off_here) else (if (node.shownName() == kind) "" else "$kind · ") + node.kind.about()
            SettingsGroup { SettingsSwitchRow(title = appString(R.string.rack_use_stage), subtitle = about, checked = !node.bypass) { on -> onEdit { it.copy(bypass = !on) } } }
            Gap()
            if (legacy) {
                SettingsGroup {
                    RackChoiceRow(appString(R.string.rack_part), StagePart.entries.map { appString(it.label) }, part) { part = it }
                }
                Gap()
            }
            RackAdvancedControls(node, onEdit, nodeMeter, decoderRate)
            if (shows(RackNodeKind.EQ, StagePart.EQ)) {
                val bands = rack.parametricBandCount()
                val limit = if (legacy) DspCoeffBuilder.MAX_PARAMETRIC else ProcessingRackCodec.MAX_PARAMETRIC_BANDS
                SettingsGroup {
                    EqEditor(audio.dspGraphicLayout, audio.dspGraphicBands, audio.dspParametric,
                        maxBands = minOf(limit, audio.dspParametric.size + ProcessingRackCodec.MAX_TOTAL_PARAMETRIC_BANDS - bands),
                        sampleRate = decoderRate ?: 48_000,
                        curve = audio.dspEqCurve, onCurve = { picked -> changeAudio { it.copy(dspEqCurve = picked) } },
                        onGraphic = { layout, gains -> changeAudio { it.copy(dspGraphicLayout = layout, dspGraphicBands = gains) } },
                        onBands = { changed -> changeAudio { it.copy(dspParametric = changed) } },
                        preamp = {},
                        footer = appString(R.string.text_bands_256_across_rack_39ea04, audio.dspParametric.size, limit, bands),
                        limitAction = onSplitEq?.let { appString(R.string.eq_move_to_stage) to it },
                        phase = node.eqPhase ?: RackEqPhase.MINIMUM,
                        onPhase = if (legacy) null else ({ picked -> onEdit { it.copy(eqPhase = picked.takeIf { it != RackEqPhase.MINIMUM }) } }),
                        // left out, the compose compiler calls a method that is not there
                        tools = emptyList())
                }
            }
            if (shows(RackNodeKind.GAIN, StagePart.GAIN)) SettingsGroup {
                RackDbSlider(appString(if (legacy) R.string.text_preamp_fa89ca else R.string.text_gain_96dd91), audio.dspPreampDb, -12f..12f) { value -> changeAudio { it.copy(dspPreampDb = value) } }
            }
            if (shows(RackNodeKind.STEREO, StagePart.STEREO)) SettingsGroup {
                SettingsSliderRow(appString(R.string.text_stereo_width_336051), "%.2f×".format(audio.dspWidth), audio.dspWidth.coerceIn(0f, 2f), 0f..2f) { value -> changeAudio { it.copy(dspWidth = value) } }
                RackNote(appString(R.string.text_0_combines_the_channels_to_mono_1_keeps_the_stereo_width_unchange_18be43))
                SettingsSliderRow(appString(R.string.text_balance_90eef6), balanceLabel(audio.dspBalance), audio.dspBalance.coerceIn(-1f, 1f), -1f..1f) { value -> changeAudio { it.copy(dspBalance = value) } }
                RackDbSlider(appString(R.string.text_left_trim_9ad513), audio.dspTrimLeftDb, -12f..0f) { value -> changeAudio { it.copy(dspTrimLeftDb = value) } }
                RackDbSlider(appString(R.string.text_right_trim_cadffb), audio.dspTrimRightDb, -12f..0f) { value -> changeAudio { it.copy(dspTrimRightDb = value) } }
            }
            if (shows(RackNodeKind.SATURATION, StagePart.SATURATION)) SettingsGroup {
                RackPercentSlider(appString(R.string.text_tube_saturation_8c63f8), audio.dspSaturation) { value -> changeAudio { it.copy(dspSaturation = value) } }
                if (!legacy) {
                    val steps = listOf(1, 2, 4, 8)
                    SegmentedRow(appString(R.string.text_oversampling_75358a), listOf(appString(R.string.text_off_e3de5a), "2×", "4×", "8×"), steps.indexOf(node.oversampling ?: 1)) { step -> onEdit { it.copy(oversampling = steps[step]) } }
                }
            }
            if (shows(RackNodeKind.CROSSFEED, StagePart.CROSSFEED)) SettingsGroup {
                RackPercentSlider(appString(R.string.text_crossfeed_e6b7b4), audio.dspCrossfeed) { value -> changeAudio { it.copy(dspCrossfeed = value) } }
                CrossfeedModelPicker(audio.dspCrossfeedModel) { model -> changeAudio { it.copy(dspCrossfeedModel = model) } }
            }
            if (shows(RackNodeKind.COMPRESSOR, StagePart.DYNAMICS)) SettingsGroup {
                if (legacy) SettingsSwitchRow(title = appString(R.string.text_compressor_b23f61), checked = audio.dspCompEnabled) { on -> changeAudio { it.copy(dspCompEnabled = on) } }
                RackDbSlider(appString(R.string.text_threshold_c51f7b), audio.dspCompThreshDb, -40f..0f) { value -> changeAudio { it.copy(dspCompThreshDb = value) } }
                SettingsSliderRow(appString(R.string.text_ratio_794f65), rackNumber(audio.dspCompRatio.toDouble(), ":1"), audio.dspCompRatio.coerceIn(1f, 10f), 1f..10f) { value -> changeAudio { it.copy(dspCompRatio = value) } }
            }
            if (legacy && part == StagePart.DYNAMICS.ordinal) Gap()
            if (shows(RackNodeKind.LIMITER, StagePart.DYNAMICS)) SettingsGroup {
                if (legacy) SettingsSwitchRow(title = appString(R.string.text_limiter_20fee6), checked = audio.dspLimiterEnabled) { on -> changeAudio { it.copy(dspLimiterEnabled = on) } }
                RackDbSlider(appString(R.string.text_limiter_ceiling_b7d8bd), audio.dspLimiterCeilingDb, -6f..0f) { value -> changeAudio { it.copy(dspLimiterCeilingDb = value) } }
                if (!legacy || audio.dspLimiterEnabled) DynamicGainMeter(nodeMeter?.changeDb, appString(R.string.text_gain_reduction_692931))
                RackNote(appString(R.string.text_place_a_limiter_last_to_protect_the_final_output_b017dd))
            }
            if (shows(RackNodeKind.DELAY, StagePart.DELAY)) SettingsGroup {
                SettingsSliderRow(appString(R.string.text_left_delay_c54844), appString(R.string.text_1f_ms_57bb04).format(audio.dspDelayLeftMs), audio.dspDelayLeftMs.coerceIn(0f, 20f), 0f..20f) { value -> changeAudio { it.copy(dspDelayLeftMs = value) } }
                SettingsSliderRow(appString(R.string.text_right_delay_ca7838), appString(R.string.text_1f_ms_57bb04).format(audio.dspDelayRightMs), audio.dspDelayRightMs.coerceIn(0f, 20f), 0f..20f) { value -> changeAudio { it.copy(dspDelayRightMs = value) } }
            }
            if (node.kind == RackNodeKind.CONVOLUTION) SettingsGroup {
                RackImpulsePicker(node, impulseLibrary, globalAudio.dspConvIrName, onEdit)
                if (node.impulseId == null && globalAudio.dspConvIrPath.isBlank()) RackNote(appString(R.string.rack_no_impulse))
                SettingsNavRow(Icons.Filled.FolderOpen, appString(R.string.text_impulse_library_ff955d), SettingsDestinations.impulses.description, onClick = onPickImpulse)
                RackDbSlider(appString(R.string.text_makeup_gain_bced0d), audio.dspConvMakeupDb, -12f..12f) { value -> changeAudio { it.copy(dspConvMakeupDb = value) } }
                RackNote(appString(R.string.text_measured_headphone_spatial_filters_use_true_stereo_wav_impulses_f68789))
            }
            if (node.kind == RackNodeKind.EQ) {
                Gap()
                RackFold(appString(R.string.text_calculated_response_a4a732), appString(R.string.text_magnitude_phase_and_group_delay_for_this_stage_b32404), showResponse, { showResponse = !showResponse }) {
                    RackEqResponse(node, decoderRate, rack.enabled)
                }
            }
            Gap()
            val routes = node.inputs?.let(rack::sourceNames) ?: appString(if (index <= 0) R.string.rack_original else R.string.rack_above)
            val summary = listOfNotNull("${appString(R.string.text_mix_fd7391)} ${(node.wet * 100).roundToInt()}%".takeIf { node.kind != RackNodeKind.SPACE },
                node.eqChannel.label().takeIf { node.eqChannel != RackEqChannel.BOTH }, routes).joinToString(" · ")
            RackFold(appString(R.string.rack_routing), summary, showRouting, { showRouting = !showRouting }) {
                if (node.kind != RackNodeKind.SPACE) RackMixSlider(node, onEdit)
                if (node.kind == RackNodeKind.EQ) SegmentedRow(appString(R.string.text_channels_18e03e), RackEqChannel.entries.map { it.label() }, node.eqChannel.ordinal) { picked -> onEdit { it.copy(eqChannel = RackEqChannel.entries[picked]) } }
                SettingsNavRow(Icons.Filled.AccountTree, appString(R.string.rack_sound_from), routes, onClick = onRouting)
            }
        }
    }
}

@Composable
private fun Gap() = Spacer(Modifier.height(10.dp))

@Composable
internal fun RackMixSlider(node: ProcessingRackNode, onEdit: ((ProcessingRackNode) -> ProcessingRackNode) -> Unit) {
    RackPercentSlider(appString(R.string.text_mix_fd7391), node.wet) { wet -> onEdit { it.copy(wet = wet) } }
    RackNote(appString(R.string.rack_mix_note))
}

@Composable
private fun RackPercentSlider(label: String, value: Float, onChange: (Float) -> Unit) =
    SettingsSliderRow(label, "${(value * 100).roundToInt()}%", value.coerceIn(0f, 1f), 0f..1f, onValueChange = onChange)

@Composable
private fun RackDbSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) =
    SettingsSliderRow(label, rackDb(value), value.coerceIn(range), range, onValueChange = onChange)

internal fun ProcessingRack.parametricBandCount(): Int = nodes.filter { it.kind == RackNodeKind.EQ || it.kind == RackNodeKind.LEGACY_DSP }.sumOf { it.audio.dspParametric.size }
