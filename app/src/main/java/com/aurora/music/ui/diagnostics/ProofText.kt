package com.aurora.music.ui.diagnostics

import com.aurora.music.R
import com.aurora.music.data.Preservation
import com.aurora.music.data.SignalPath
import com.aurora.music.localization.appString
import com.aurora.music.playback.proof.ProofReason
import com.aurora.music.playback.proof.ProofReport
import com.aurora.music.playback.proof.ProofState
import com.aurora.music.ui.components.formatTime
import java.text.NumberFormat
import java.util.Locale

internal enum class ProofMood { WAITING, SAME, INTERRUPTED, CHANGED, NONE }

// what the card says; the details are folded away
internal class ProofWords(val mood: ProofMood, val result: String, val line: String, val notes: List<String> = emptyList(), val details: List<String> = emptyList())

internal fun SignalPath.proofWords(): ProofWords {
    val playing = measurements?.playing == true
    // the check has not begun
    val report = proof ?: return ProofWords(ProofMood.WAITING, waiting(playing), compared(0, 0))
    val amount = compared(report.comparedFrames, report.rate)
    return when (report.state) {
        ProofState.WAITING -> ProofWords(ProofMood.WAITING, waiting(playing && !report.silent), amount, details = report.details())
        ProofState.SAME -> ProofWords(ProofMood.SAME, appString(R.string.proof_same), amount, sameNotes(report), report.details())
        ProofState.INTERRUPTED -> ProofWords(ProofMood.INTERRUPTED, appString(R.string.proof_interrupted), amount, sameNotes(report), report.details())
        ProofState.DIFFERENT -> ProofWords(ProofMood.CHANGED, appString(R.string.proof_different), amount, differentNotes(report), report.details())
        ProofState.UNAVAILABLE ->
            if (report.reason == ProofReason.NOTHING_PLAYING) ProofWords(ProofMood.WAITING, appString(R.string.proof_quiet), appString(R.string.proof_no_song))
            else ProofWords(ProofMood.NONE, appString(R.string.proof_unavailable), appString(report.reason.words()))
    }
}

private fun waiting(comparing: Boolean) = appString(if (comparing) R.string.proof_comparing else R.string.proof_quiet)

// more than a second without a result was silent too
private val ProofReport.silent get() = comparedFrames > 0 && (bitsUsed == 0 || comparedFrames >= rate)

private fun SignalPath.sameNotes(report: ProofReport) = listOfNotNull(
    report.fileBits?.takeIf { !report.allBits }?.let { appString(R.string.proof_file_bits, whole(it)) },
    if (preservation == Preservation.MODIFIED) appString(R.string.proof_still_same) else null,
)

private fun SignalPath.differentNotes(report: ProofReport) = buildList {
    if (report.rounded) add(appString(R.string.proof_rounded))
    // rounding alone stays below one step of the output
    if (!report.rounded || report.largest >= 1L shl (32 - report.bits))
        add(appString(if (preservation == Preservation.MODIFIED && !bitPerfect) R.string.proof_normal else R.string.proof_unexplained))
    add(appString(R.string.proof_again, appString(R.string.live_loudness_restart)))
}

private fun ProofReason?.words(): Int = when (this) {
    ProofReason.SHARED -> R.string.proof_no_shared
    ProofReason.RATE -> R.string.proof_no_rate
    ProofReason.SPEED -> R.string.proof_no_speed
    ProofReason.SURROUND, ProofReason.DSD, ProofReason.MIX -> R.string.proof_no_format
    ProofReason.FRACTIONS -> R.string.proof_no_fractions
    ProofReason.BUFFER_TOO_LONG -> R.string.proof_no_buffer
    ProofReason.NOTHING_PLAYING, ProofReason.ANDROID, ProofReason.NO_OUTPUT, ProofReason.PROCESSED_USB, ProofReason.CAST, null -> R.string.proof_no_output
}

// the music needs more bits than the output has
private val ProofReport.rounded get() = bits in 1..<bitsUsed

private fun ProofReport.details(): List<String> = buildList {
    if (bits > 0 && bitsUsed > 0) add(appString(R.string.proof_bits, whole(bits), whole(bitsUsed)))
    if (differentSamples > 0) add(appString(R.string.proof_changed, whole(differentSamples), part(differentSamples, comparedSamples)))
    first?.let { add(appString(R.string.proof_first, time(it.after, rate))) }
    if (interruptions > 0) add(appString(R.string.proof_gaps, whole(interruptions)))
    if (leftOutFrames > 0) add(appString(R.string.proof_left_out, length(leftOutFrames, rate)))
    if (unseenFrames > 0) add(appString(R.string.proof_unseen, length(unseenFrames, rate)))
}

private fun compared(frames: Long, rate: Int) = appString(R.string.proof_compared, time(frames, rate))
private fun whole(value: Number): String = NumberFormat.getIntegerInstance(Locale.getDefault()).format(value)
private fun time(frames: Long, rate: Int) = formatTime(if (rate > 0) (frames / rate).toInt() else 0)

// fades are shorter than a second
private fun length(frames: Long, rate: Int): String {
    val seconds = if (rate > 0) frames.toDouble() / rate else 0.0
    return if (seconds >= 60) formatTime(seconds.toInt()) else appString(R.string.reverb_value_seconds, number(seconds.coerceAtLeast(.01), 2))
}

// never rounded to none or to all
private fun part(some: Long, all: Long): String {
    val value = if (all > 0) some.toDouble() / all else 0.0
    return "\u2068" + (if (value < .001) "<" else "") + share(if (value < 1) value.coerceAtMost(.99) else value) + "\u2069"
}
