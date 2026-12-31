package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.WholeWords
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.*
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.lookLabelStyle
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.theme.isClassicLook
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

private const val KIND_LIMIT = 4

private val KIND_GROUPS = listOf(
    R.string.text_tone_376990 to listOf(RackNodeKind.EQ, RackNodeKind.DYNAMIC_EQ, RackNodeKind.TONE, RackNodeKind.SATURATION),
    R.string.text_dynamics_7d5536 to listOf(RackNodeKind.COMPRESSOR, RackNodeKind.MULTIBAND, RackNodeKind.DYNAMICS, RackNodeKind.LIMITER),
    R.string.reverb_section_space to listOf(RackNodeKind.STEREO, RackNodeKind.CROSSFEED, RackNodeKind.SPACE, RackNodeKind.CONVOLUTION, RackNodeKind.MODULATION),
    R.string.rack_group_level to listOf(RackNodeKind.GAIN, RackNodeKind.LOUDNESS, RackNodeKind.UTILITY, RackNodeKind.DELAY, RackNodeKind.ALIGNMENT_DELAY, RackNodeKind.LEGACY_DSP),
)

// an added stage is heard at once, with the start values of the effects page
internal fun newRackStage(kind: RackNodeKind, rack: ProcessingRack) = ProcessingRackNode(UUID.randomUUID().toString(), kind.ownName(), kind,
    wet = if (kind == RackNodeKind.SPACE) .25f else 1f, oversampling = RackStages.oversamplingFor(kind, rack),
    audio = AudioPrefs(dspLimiterEnabled = false, dspLimiterCeilingDb = -1f, dspEqCurve = EqCurve.MATCHED, dspCrossfeedModel = CrossfeedModel.NATURAL,
        dspCrossfeed = if (kind == RackNodeKind.CROSSFEED) .3f else 0f, dspSaturation = if (kind == RackNodeKind.SATURATION) .2f else 0f),
    loudness = if (kind == RackNodeKind.LOUDNESS) RackLoudness(referenceVolume = .25) else null, tone = if (kind == RackNodeKind.TONE) RackTone() else null)

// a limiter at the end stays at the end
internal fun ProcessingRack.with(node: ProcessingRackNode) = RackStages.append(this, listOf(node), beforeLimiter = node.kind != RackNodeKind.LIMITER)

internal fun ProcessingRack.accepts(change: (ProcessingRack) -> ProcessingRack) = runCatching { ProcessingRackCodec.validate(change(this)) }.isSuccess

// a page inside the rack: every kind of stage by what it is for
@Composable
internal fun RackStagePicker(rack: ProcessingRack, padding: PaddingValues, onBack: () -> Unit, onPick: (RackNodeKind) -> Unit) {
    val open = remember(rack) { RackNodeKind.entries.filter { kind -> rack.accepts { it.with(newRackStage(kind, it)) } }.toSet() }
    Column(Modifier.fillMaxSize()) {
        RackTopBar(appString(R.string.text_add_stage_931c98), inner = true, onBack)
        RackPage(padding) {
            KIND_GROUPS.forEach { (title, kinds) ->
                SettingsSectionTitle(appString(title))
                SettingsGroup {
                    kinds.forEachIndexed { index, kind ->
                        if (index > 0) RackDivider(settingsSide())
                        val full = kind in listOf(RackNodeKind.CONVOLUTION, RackNodeKind.SPACE) && rack.nodes.count { it.kind == kind } >= KIND_LIMIT
                        KindRow(kind.label(), kind.about(), when { kind in open -> null; full -> appString(R.string.rack_kind_full, KIND_LIMIT); else -> appString(R.string.rack_kind_no_room) }) { onPick(kind) }
                    }
                }
            }
        }
    }
}

@Composable
private fun KindRow(title: String, about: String, closed: String?, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().then(if (closed == null) Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(onClick = onClick) else Modifier.semantics(mergeDescendants = true) { disabled() })
        .heightIn(min = 56.dp).padding(horizontal = settingsSide(), vertical = 12.dp)) {
        Column(Modifier.alpha(if (closed == null) 1f else 0.5f)) {
            WholeWords(title, style = if (isClassicLook()) MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium) else lookLabelStyle())
            Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (closed != null) Text(closed, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
    }
}

internal fun RackNodeKind.label(): String = appString(when (this) {
    RackNodeKind.LEGACY_DSP -> R.string.rack_all_in_one; RackNodeKind.GAIN -> R.string.text_gain_96dd91; RackNodeKind.EQ -> R.string.text_equalizer_3b64a9
    RackNodeKind.SATURATION -> R.string.text_saturation_20a32b; RackNodeKind.STEREO -> R.string.text_stereo_trim_63a03b; RackNodeKind.CROSSFEED -> R.string.text_crossfeed_e6b7b4
    RackNodeKind.COMPRESSOR -> R.string.text_compressor_b23f61; RackNodeKind.LIMITER -> R.string.text_limiter_20fee6; RackNodeKind.DELAY -> R.string.text_channel_delay_209025
    RackNodeKind.CONVOLUTION -> R.string.text_convolution_1c746e; RackNodeKind.UTILITY -> R.string.text_channel_utility_8a147b
    RackNodeKind.DYNAMIC_EQ -> R.string.text_dynamic_equalizer_6f01b5; RackNodeKind.MULTIBAND -> R.string.text_multiband_compressor_07d886
    RackNodeKind.LOUDNESS -> R.string.text_adaptive_loudness_dbbc9d; RackNodeKind.ALIGNMENT_DELAY -> R.string.text_alignment_delay_56ff3c
    RackNodeKind.DYNAMICS -> R.string.text_gate_expander_de_esser_27c036; RackNodeKind.TONE -> R.string.rack_tone_color
    RackNodeKind.SPACE -> R.string.text_delay_reverb_8c8bb6; RackNodeKind.MODULATION -> R.string.text_modulation_f3c1a2
})

internal fun RackNodeKind.about(): String = appString(when (this) {
    RackNodeKind.EQ -> R.string.rack_about_eq; RackNodeKind.DYNAMIC_EQ -> R.string.rack_about_dynamic_eq; RackNodeKind.TONE -> R.string.rack_about_tone
    RackNodeKind.SATURATION -> R.string.rack_about_saturation; RackNodeKind.COMPRESSOR -> R.string.rack_about_compressor; RackNodeKind.MULTIBAND -> R.string.rack_about_multiband
    RackNodeKind.DYNAMICS -> R.string.rack_about_dynamics; RackNodeKind.LIMITER -> R.string.rack_about_limiter; RackNodeKind.STEREO -> R.string.rack_about_stereo
    RackNodeKind.CROSSFEED -> R.string.rack_about_crossfeed; RackNodeKind.SPACE -> R.string.rack_about_space; RackNodeKind.CONVOLUTION -> R.string.rack_about_convolution
    RackNodeKind.MODULATION -> R.string.rack_about_modulation; RackNodeKind.GAIN -> R.string.rack_about_gain; RackNodeKind.LOUDNESS -> R.string.rack_about_loudness
    RackNodeKind.UTILITY -> R.string.rack_about_utility; RackNodeKind.DELAY -> R.string.rack_about_delay; RackNodeKind.ALIGNMENT_DELAY -> R.string.rack_about_alignment
    RackNodeKind.LEGACY_DSP -> R.string.rack_about_all_in_one
})

// the core names its own stages and racks in english, people read them in their language
private val CORE_NAMES = setOf("Legacy DSP", "Convolution", "Limiter", "Input Gain", "Equalizer", "Saturation", "Stereo And Trim", "Crossfeed", "Compressor", "Channel Delay", "Final Limiter")
// a new stage is saved under this name, so it follows the language too
private fun RackNodeKind.ownName() = when (this) {
    RackNodeKind.LEGACY_DSP -> "All in one"; RackNodeKind.STEREO -> "Stereo & trim"; RackNodeKind.DELAY -> "Channel delay"; RackNodeKind.UTILITY -> "Channel utility"
    RackNodeKind.DYNAMIC_EQ -> "Dynamic equalizer"; RackNodeKind.MULTIBAND -> "Multiband compressor"; RackNodeKind.LOUDNESS -> "Adaptive loudness"
    RackNodeKind.ALIGNMENT_DELAY -> "Alignment delay"; RackNodeKind.DYNAMICS -> "Gate, expander & de-esser"; RackNodeKind.TONE -> "Tone color"
    RackNodeKind.SPACE -> "Delay & reverb"; RackNodeKind.EQ -> "Equalizer"; else -> name.lowercase().replaceFirstChar { it.uppercase() }
}
internal fun ProcessingRackNode.shownName() = if (name in CORE_NAMES || name == kind.ownName()) kind.label() else name
internal fun ProcessingRack.isNamed() = name != "Legacy Chain" && name != "Ordered Processing"
internal fun ProcessingRack.shownName() = if (isNamed()) name else appString(R.string.text_processing_rack_f7dff1)

internal fun RackDynamicsMode.label() = appString(when (this) {
    RackDynamicsMode.EXPANDER -> R.string.text_expander_c3d792; RackDynamicsMode.GATE -> R.string.text_gate_5701b5; RackDynamicsMode.DEESSER -> R.string.text_de_esser_1fe14b
})
internal fun RackToneMode.label() = appString(when (this) {
    RackToneMode.EXCITER -> R.string.text_exciter_298dd8; RackToneMode.TAPE -> R.string.text_tape_c51c55; RackToneMode.TUBE -> R.string.text_tube_8315d0; RackToneMode.BASS -> R.string.text_bass_99cb7d
})
internal fun RackSpaceMode.label() = appString(when (this) {
    RackSpaceMode.DELAY -> R.string.text_stereo_delay_d3073c; RackSpaceMode.PING_PONG -> R.string.text_ping_pong_delay_3982a4; RackSpaceMode.REVERB -> R.string.text_reverb_052ba8
})
internal fun RackModulationMode.label() = appString(when (this) {
    RackModulationMode.CHORUS -> R.string.text_chorus_6973e1; RackModulationMode.FLANGER -> R.string.text_flanger_dc4066; RackModulationMode.PHASER -> R.string.text_phaser_1a55bd
    RackModulationMode.TREMOLO -> R.string.text_tremolo_cd439d; RackModulationMode.VIBRATO -> R.string.text_vibrato_e4de40
})
internal fun RackEqChannel.label() = appString(when (this) {
    RackEqChannel.BOTH -> R.string.text_both_1f4698; RackEqChannel.LEFT -> R.string.text_left_8ae1c3; RackEqChannel.RIGHT -> R.string.text_right_954daa
})
internal fun balanceLabel(value: Float) = if (value == 0f) appString(R.string.text_center_a23911)
    else "${appString(if (value < 0f) R.string.text_left_8ae1c3 else R.string.text_right_954daa)} ${(abs(value) * 100).roundToInt()}%"

// a source as people know it: the music itself or a stage
internal fun ProcessingRack.sourceName(id: String) = nodes.firstOrNull { it.id == id }?.shownName() ?: appString(R.string.rack_original)
internal fun ProcessingRack.sourceNames(inputs: List<RackInput>) = inputs.joinToString(", ") { sourceName(it.source) }

internal fun ProcessingRackNode.stageSummary(rack: ProcessingRack, index: Int, heard: Boolean): String {
    val mixed = if (wet < 1f) " · ${appString(R.string.text_mix_fd7391)} ${(wet * 100).roundToInt()}%" else ""
    val route = when { !heard -> "\n" + appString(R.string.rack_not_heard); inputs != null && index > 0 -> "\n" + appString(R.string.rack_takes, rack.sourceNames(inputs.orEmpty())); else -> "" }
    return summary() + mixed + route
}

private fun ProcessingRackNode.summary(): String = when (kind) {
    RackNodeKind.LEGACY_DSP -> appString(R.string.rack_about_all_in_one)
    RackNodeKind.GAIN -> rackDb(audio.dspPreampDb)
    RackNodeKind.EQ -> buildList {
        val points = audio.dspParametric.count { it.isEnabled }
        if (audio.dspGraphicBands.any { it != 0f }) add(appString(R.string.eq_slider_count))
        if (points > 0) add("${appString(R.string.eq_points)}: $points")
        if (isEmpty()) add(appString(R.string.eq_curve_flat))
        eqPhase?.takeIf { it != RackEqPhase.MINIMUM }?.let { add("${appString(R.string.text_phase_f6371a)}: ${it.label()}") }
        if (eqChannel != RackEqChannel.BOTH) add(eqChannel.label())
    }.joinToString(" · ")
    RackNodeKind.SATURATION -> "${(audio.dspSaturation * 100).roundToInt()}%"
    RackNodeKind.STEREO -> buildList {
        add(appString(R.string.text_2f_width_52a8cc).format(audio.dspWidth))
        if (audio.dspBalance != 0f) add(balanceLabel(audio.dspBalance))
    }.joinToString(" · ")
    RackNodeKind.CROSSFEED -> "${(audio.dspCrossfeed * 100).roundToInt()}% · ${audio.dspCrossfeedModel.label()}"
    RackNodeKind.COMPRESSOR -> "%.1f:1 · %s".format(audio.dspCompRatio, rackDb(audio.dspCompThreshDb))
    RackNodeKind.LIMITER -> appString(R.string.text_ceiling_ef2e49, rackDb(audio.dspLimiterCeilingDb))
    RackNodeKind.DELAY -> appString(R.string.text_l_1f_r_1f_ms_00e48f).format(audio.dspDelayLeftMs, audio.dspDelayRightMs)
    RackNodeKind.CONVOLUTION -> appString(R.string.text_makeup_ae8f55, rackDb(audio.dspConvMakeupDb))
    RackNodeKind.UTILITY -> appString(R.string.text_matrix_polarity_and_mono_bass_f23368)
    RackNodeKind.DYNAMIC_EQ -> (dynamic ?: RackDynamicEq()).let { rackNumber(it.frequencyHz, appString(R.string.text_hz_97aaf5)) + " · ±" + rackNumber(it.dynamics.rangeDb, appString(R.string.text_db_e44622)) }
    RackNodeKind.MULTIBAND -> (multiband ?: RackMultiband()).let { rackNumber(it.lowHz, appString(R.string.text_hz_97aaf5)) + " · " + rackNumber(it.highHz, appString(R.string.text_hz_97aaf5)) }
    RackNodeKind.LOUDNESS -> rackNumber((loudness ?: RackLoudness.STORED).strength * 100, "%")
    RackNodeKind.ALIGNMENT_DELAY -> rackNumber((utility ?: RackUtility()).delayMs, "ms")
    RackNodeKind.DYNAMICS -> (dynamics ?: RackDynamicsEffect()).mode.label()
    RackNodeKind.TONE -> (tone ?: RackTone.STORED).mode.label()
    RackNodeKind.SPACE -> (space ?: RackSpace()).mode.label()
    RackNodeKind.MODULATION -> (modulation ?: RackModulation()).mode.label()
}
