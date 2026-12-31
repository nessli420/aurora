package com.aurora.music.data

import com.aurora.music.playback.engine.EqResponseCalculator

// gain in db from 20 hz to 20 khz in log steps, without the preamp; [right] only when the sides differ
class CorrectionShape(val left: DoubleArray, val right: DoubleArray? = null) {
    private val all = left + (right ?: DoubleArray(0))
    val boostDb: Double = all.maxOrNull()?.coerceAtLeast(0.0) ?: 0.0
    val cutDb: Double = all.minOrNull()?.coerceAtMost(0.0) ?: 0.0

    companion object {
        fun of(eq: ParsedEq, curve: EqCurve = EqCurve.COMPATIBLE, points: Int = 160): CorrectionShape {
            fun side(bands: List<ParamBand>) = EqResponseCalculator.calculateNode(ProcessingRackNode("shape", "", RackNodeKind.EQ,
                audio = AudioPrefs(dspGraphicBands = emptyList(), dspParametric = bands, dspEqCurve = curve)), 48_000, points).magnitudeDb
            return CorrectionShape(side(eq.bands + eq.left), if (eq.left.isEmpty() && eq.right.isEmpty()) null else side(eq.bands + eq.right))
        }
    }
}
