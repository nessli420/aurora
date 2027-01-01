package com.aurora.music.ui.diagnostics

import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.playback.compare.AbxResult
import com.aurora.music.playback.compare.ComparisonChoice
import com.aurora.music.playback.compare.ComparisonLevels
import com.aurora.music.playback.compare.ComparisonMethod
import com.aurora.music.playback.compare.ComparisonProblem
import com.aurora.music.playback.compare.ComparisonUiState
import java.util.Locale

internal fun ComparisonProblem.words(): String = appString(when (this) {
    ComparisonProblem.SHORT -> R.string.abx_problem_short
    ComparisonProblem.SOURCE_FORMAT -> R.string.abx_problem_format
    ComparisonProblem.SOURCE -> R.string.text_could_not_prepare_this_audio_selection_814b67
    ComparisonProblem.SILENT -> R.string.abx_problem_silent
    ComparisonProblem.LEVEL -> R.string.abx_problem_level
    ComparisonProblem.IMPULSE -> R.string.abx_problem_impulse
    ComparisonProblem.SETTINGS -> R.string.abx_problem_settings
    ComparisonProblem.SYSTEM_EFFECTS -> R.string.abx_problem_system
    ComparisonProblem.BYPASSED -> R.string.abx_problem_bypassed
    ComparisonProblem.SLOW -> R.string.text_preparing_the_comparison_timed_out_fe2312
    ComparisonProblem.SAME -> R.string.abx_problem_same
    ComparisonProblem.BUSY -> R.string.text_another_comparison_is_active_48df0f
    ComparisonProblem.CONNECTING -> R.string.text_the_player_is_still_connecting_e52aa9
    ComparisonProblem.OTHER_OUTPUT -> R.string.text_use_android_audio_output_for_comparison_9b13e7
    ComparisonProblem.UNCONFIRMED_OUTPUT -> R.string.text_wait_for_the_playback_output_to_be_confirmed_b517cb
    ComparisonProblem.OUTPUT -> R.string.abx_problem_output
    ComparisonProblem.OUTPUT_CHANGED -> R.string.text_the_selected_output_changed_the_comparison_stopped_602724
    ComparisonProblem.FOCUS -> R.string.abx_problem_focus
    ComparisonProblem.VOLUME_CHANGED -> R.string.text_volume_changed_the_comparison_stopped_09aa40
    ComparisonProblem.PLAYBACK_CHANGED -> R.string.text_playback_changed_the_comparison_stopped_2af425
    ComparisonProblem.CHANGED -> R.string.text_playback_output_or_volume_changed_prepare_the_comparison_again_f65441
})

internal fun ComparisonChoice.title(): String = when (this) {
    ComparisonChoice.Original -> appString(R.string.abx_original)
    ComparisonChoice.Now -> appString(R.string.abx_now)
    is ComparisonChoice.Saved -> preset.name
}

/** What a side leaves out or takes along. */
internal fun ComparisonChoice.note(): String = appString(when (this) {
    ComparisonChoice.Original -> R.string.abx_original_note
    ComparisonChoice.Now -> R.string.abx_now_note
    is ComparisonChoice.Saved -> R.string.abx_preset_note
})

internal fun ComparisonUiState.sides(): String = appString(R.string.abx_sides, a.title(), b.title())

internal fun ComparisonUiState.format(): String = appString(R.string.abx_format, kilohertz(rate.toDouble()), number(selectionFrames.toDouble() / rate, 1))

/** What the score says after [runs] tests, and what it doesn't. */
internal fun AbxResult.verdict(runs: Int): String {
    val chance = probability ?: return appString(R.string.text_answers_recorded_no_significance_result_5be219, answered)
    if (heard && runs > 1) return appString(R.string.abx_heard_repeated, runs, share(chanceIn(runs) ?: chance))
    return oneIn?.let { appString(R.string.abx_heard, number(it.toDouble(), 0)) } ?: appString(R.string.abx_miss, share(chance))
}

internal fun ComparisonLevels.text(): String {
    fun shown(value: Double) = String.format(Locale.ROOT, "%.2f", value)
    return appString(if (method == ComparisonMethod.RMS) R.string.comparison_levels_rms else R.string.comparison_levels_loudness,
        shown(levelA), shown(levelB), shown(residualDb))
}

/** The finished test for a file, with every trial. */
internal fun ComparisonUiState.report(): String = result?.let { result -> buildList {
    add("Aurora ABX")
    add(sides())
    add(appString(R.string.text_protocol_fixed_trials_independent_random_x_per_trial_8b5cae, result.planned))
    add(appString(R.string.text_answered_dc317a, result.answered))
    add(appString(R.string.text_correct_57cbf9, result.correct))
    add(appString(R.string.text_interrupted_403186, result.interrupted))
    result.probability?.let { add(appString(R.string.text_one_sided_chance_probability_56287c, it)); add(result.verdict(runs)) }
    if (runs > 0) add(appString(R.string.abx_runs, runs))
    add(appString(if (levels?.method == ComparisonMethod.RMS) R.string.comparison_match_rms else R.string.comparison_match_loudness))
    add(appString(R.string.text_output_hz_float_pcm_same_route_and_volume_e7768a, rate))
    add(appString(R.string.text_selection_frames_b3c1b7, selectionFrames))
    levels?.let { add(appString(R.string.text_linear_gains_a_b_0f2e4c, it.gainA, it.gainB)); add(it.text()) }
    result.trials.forEach { add(appString(R.string.text_trial_guess_x_e02d03, it.number, if (it.guessA) "A" else "B", if (it.xIsA) "A" else "B")) }
}.joinToString("\n", postfix = "\n") }.orEmpty()
