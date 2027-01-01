package com.aurora.music.ui.diagnostics

import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.playback.engine.PcmEncoding
import com.aurora.music.playback.engine.SamplePrecision
import com.aurora.music.playback.measure.AudioMeasure
import com.aurora.music.playback.measure.LeftOut
import com.aurora.music.playback.measure.Measured
import com.aurora.music.playback.measure.SoundChange
import com.aurora.music.playback.measure.SoundGain
import com.aurora.music.playback.measure.SoundResponse
import com.aurora.music.playback.measure.SoundTestResult
import com.aurora.music.playback.measure.SoundTestSetup
import com.aurora.music.playback.measure.orNull
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln

internal enum class SoundTestMood { GOOD, PLAIN, BAD }
/** One sentence that the numbers back. */
internal class SoundTestVerdict(val mood: SoundTestMood, val text: String, val details: List<String> = emptyList())
/** A measured value, or the reason why there is none, which can count for more than one number. */
internal class SoundTestRow(val labels: List<String>, val value: String?, val reason: String? = null) {
    constructor(label: String, value: String?, reason: String? = null) : this(listOf(label), value, reason)
}

internal fun number(value: Double, digits: Int) = NumberFormat.getNumberInstance(Locale.getDefault()).apply {
    minimumFractionDigits = 0; maximumFractionDigits = digits; isGroupingUsed = false
}.format(value)
// nothing is shown as minus zero
private fun decibels(value: Double) = String.format(Locale.getDefault(), appString(R.string.text_1f_db_02557a), if (abs(value) < .05) 0.0 else value)
internal fun kilohertz(hz: Double) = appString(R.string.text_khz_dd177d, number(hz / 1000, 2))
internal fun share(value: Double) = NumberFormat.getPercentInstance(Locale.getDefault()).apply { maximumFractionDigits = if (value < .1) 1 else 0 }
    .format(if (value <= 0) 0.0 else value.coerceAtLeast(.001))

internal fun LeftOut.words(): String = appString(when (this) {
    LeftOut.SYSTEM_EFFECTS -> R.string.sound_test_why_system
    LeftOut.FOLLOWS_LEVEL -> R.string.sound_test_why_level
    LeftOut.ADDS_SOUND -> R.string.sound_test_why_adds
    LeftOut.MOVES -> R.string.sound_test_why_moves
    LeftOut.RINGS -> R.string.sound_test_why_rings
    LeftOut.FOLLOWS_VOLUME -> R.string.sound_test_why_volume
    LeftOut.MIXES_SIDES -> R.string.sound_test_why_mixes
    LeftOut.REPLAY_GAIN -> R.string.sound_test_why_replaygain
    LeftOut.SAME_RATE -> R.string.sound_test_why_same_rate
    LeftOut.SILENT -> R.string.sound_test_why_silent
    LeftOut.NO_TIME -> R.string.sound_test_why_time
})

private fun SoundChange.words(): String = appString(when (this) {
    SoundChange.RATE -> R.string.sound_test_change_rate
    SoundChange.EFFECTS -> R.string.sound_test_change_effects
    SoundChange.VOLUME -> R.string.sound_test_change_volume
    SoundChange.DEPTH -> R.string.sound_test_change_depth
})

internal fun SoundTestSetup.formats(): String {
    fun format(rate: Int, bits: String?) = listOfNotNull(kilohertz(rate.toDouble()), bits).joinToString(", ")
    fun bits(count: Int) = appString(R.string.text_bit_fd7850, number(count.toDouble(), 0))
    val whole = sourcePrecision != SamplePrecision.FLOAT_32 && sourcePrecision != SamplePrecision.FLOAT_64
    return appString(R.string.sound_test_formats, format(sourceRate, if (whole) bits(sourcePrecision.significandBits) else null),
        format(outputRate, if (encoding == PcmEncoding.FLOAT_32_LE) appString(R.string.sound_test_float) else bits(encoding.integerBits)))
}

/** What to know about the tested format. */
internal fun SoundTestSetup.remark(): String? = when {
    bypassed -> appString(R.string.sound_test_bypassed)
    unknown -> appString(R.string.sound_test_unknown)
    assumed -> appString(R.string.sound_test_assumed)
    else -> null
}

internal fun SoundTestResult.verdicts(): List<SoundTestVerdict> = buildList {
    exact.orNull?.let {
        add(if (it.same) SoundTestVerdict(SoundTestMood.GOOD, appString(R.string.sound_test_exact_yes))
            else SoundTestVerdict(SoundTestMood.PLAIN, appString(R.string.sound_test_exact_no), it.changes.map { change -> change.words() }))
    }
    response.orNull?.let {
        // rounded up, so the claim always holds
        val off = ceil(maxOf(abs(it.lowestDb), abs(it.highestDb)) * 10 - 1e-6) / 10
        add(if (off <= 1) SoundTestVerdict(SoundTestMood.GOOD, appString(R.string.sound_test_flat, decibels(off.coerceAtLeast(.1))))
            else SoundTestVerdict(SoundTestMood.PLAIN, appString(R.string.sound_test_shaped, decibels(it.lowestDb), decibels(it.highestDb))))
    }
    peak.orNull?.let {
        add(when {
            it.over -> SoundTestVerdict(SoundTestMood.BAD, appString(R.string.sound_test_peak_over, decibels(it.db.coerceAtLeast(.1))))
            it.overAtFull -> SoundTestVerdict(SoundTestMood.PLAIN, appString(R.string.sound_test_peak_full, decibels(it.fullDb!!.coerceAtLeast(.1))))
            it.fullDb == null -> SoundTestVerdict(SoundTestMood.GOOD, appString(R.string.sound_test_peak_now))
            else -> SoundTestVerdict(SoundTestMood.GOOD, appString(R.string.sound_test_peak_fits))
        })
    }
    loudTone.orNull?.let {
        val distortion = it.distortionDb
        // with a tone at 100 dB, what is 110 dB below it is under the threshold of hearing at every frequency
        val verdict = when {
            distortion == null -> SoundTestVerdict(SoundTestMood.GOOD, appString(R.string.sound_test_tone_none))
            distortion <= -110 -> SoundTestVerdict(SoundTestMood.GOOD, appString(R.string.sound_test_tone_far, decibels(distortion)))
            distortion <= -70 -> SoundTestVerdict(SoundTestMood.GOOD, appString(R.string.sound_test_tone_low, decibels(distortion)))
            else -> SoundTestVerdict(SoundTestMood.BAD, appString(R.string.sound_test_tone_heard, decibels(distortion)))
        }
        // floats keep a tone above full scale, but what comes after them clips it
        if (it.levelDb <= 0 || verdict.mood != SoundTestMood.GOOD) add(verdict)
    }
    noise.orNull?.let {
        add(when {
            it.silent -> SoundTestVerdict(SoundTestMood.GOOD, appString(R.string.sound_test_noise_none))
            it.heardDb <= -110 -> SoundTestVerdict(SoundTestMood.GOOD, appString(R.string.sound_test_noise_low, decibels(it.rmsDb)))
            else -> SoundTestVerdict(SoundTestMood.PLAIN, appString(R.string.sound_test_noise_heard, decibels(it.rmsDb)))
        })
    }
    add(if (load < .7) SoundTestVerdict(SoundTestMood.GOOD, appString(R.string.sound_test_fast, share(load)))
        else SoundTestVerdict(SoundTestMood.BAD, appString(R.string.sound_test_slow, share(load))))
}

internal fun SoundTestResult.rows(): List<SoundTestRow> = buildList {
    fun <T> row(label: String, number: Measured<T>, words: (T) -> String) = add(when (number) {
        is Measured.Value -> SoundTestRow(label, words(number.value))
        is Measured.Missing -> SoundTestRow(label, null, number.why.words())
    })
    fun floor(db: Double) = if (db <= AudioMeasure.FLOOR_DB) appString(R.string.text_none_6eef66) else decibels(db)
    // what was measured stands in the sentences or the curve
    (exact as? Measured.Missing)?.let { add(SoundTestRow(appString(R.string.sound_test_exact), null, it.why.words())) }
    (response as? Measured.Missing)?.let { add(SoundTestRow(appString(R.string.text_response_6e617e), null, it.why.words())) }
    row(appString(R.string.sound_test_gain), gain) { it.words(::floor) }
    row(appString(R.string.sound_test_tone, decibels(-1.0)), loudTone) { floor(it.residueDb) }
    row(appString(R.string.sound_test_tone, decibels(-20.0)), quietTone) { floor(it.residueDb) }
    row(appString(R.string.sound_test_noise), noise) { floor(it.rmsDb) }
    noise.orNull?.takeIf { !it.silent }?.let { add(SoundTestRow(appString(R.string.sound_test_noise_ear), floor(it.heardDb))) }
    row(appString(R.string.sound_test_peak), peak) { floor(it.db) }
    val lower = kilohertz(minOf(setup.sourceRate, setup.outputRate) / 2.0)
    row(when {
        setup.sourceRate == setup.outputRate -> appString(R.string.sound_test_rate)
        setup.sourceRate > setup.outputRate -> appString(R.string.sound_test_rate_down, lower)
        else -> appString(R.string.sound_test_rate_up, lower)
    }, rate) { floor(it.leftDb) }
    add(SoundTestRow(appString(R.string.text_delay_b4c200), String.format(Locale.getDefault(), appString(R.string.text_1f_ms_57bb04), delayMs)))
    add(SoundTestRow(appString(R.string.sound_test_time), appString(R.string.sound_test_time_value, share(load))))
}.fold(emptyList()) { rows, row ->
    val last = rows.lastOrNull()
    if (row.reason != null && row.reason == last?.reason) rows.dropLast(1) + SoundTestRow(last.labels + row.labels, null, row.reason) else rows + row
}

private fun SoundGain.words(value: (Double) -> String) =
    if (abs(leftDb - rightDb) < .05) value(leftDb) else appString(R.string.sound_test_sides, value(leftDb), value(rightDb))

/** The curves to draw, one when both sides sound the same. */
internal fun SoundResponse.curves(): List<Pair<String, DoubleArray>> = buildList {
    fun calm(curve: DoubleArray) = DoubleArray(curve.size) { if (abs(curve[it]) < .005) 0.0 else curve[it] }
    if (alike) add(appString(R.string.text_both_1f4698) to calm(left!!)) else {
        left?.let { add(appString(R.string.text_left_8ae1c3) to calm(it)) }
        right?.let { add(appString(R.string.text_right_954daa) to calm(it)) }
    }
}

private val COPIED_AT = doubleArrayOf(20.0, 50.0, 100.0, 200.0, 500.0, 1_000.0, 2_000.0, 5_000.0, 10_000.0, 15_000.0, 20_000.0)

/** All of it as plain text, in the language of the app. */
internal fun SoundTestResult.asText(): String = buildString {
    appendLine("Aurora · ${appString(R.string.sound_test_title)}")
    appendLine(setup.formats())
    setup.remark()?.let(::appendLine)
    appendLine()
    verdicts().forEach { verdict -> appendLine("- ${verdict.text}"); verdict.details.forEach { appendLine("  - $it") } }
    response.orNull?.let { heard ->
        appendLine()
        appendLine("${appString(R.string.text_response_6e617e)} (${appString(R.string.sound_test_against)})")
        heard.curves().forEach { (label, curve) ->
            val points = COPIED_AT.filter { it <= heard.frequencies.last() * 1.001 }.map { at ->
                val nearest = heard.frequencies.indices.minBy { abs(ln(heard.frequencies[it] / at)) }
                (if (at < 1000) appString(R.string.text_hz_648ee5, number(at, 0)) else kilohertz(at)) + " " + decibels(curve[nearest])
            }
            appendLine("$label: ${points.joinToString(" · ")}")
        }
    }
    appendLine()
    rows().forEach { appendLine("${it.labels.joinToString(" · ")}: ${it.value ?: it.reason}") }
    appendLine()
    append(appString(R.string.sound_test_scope))
}
