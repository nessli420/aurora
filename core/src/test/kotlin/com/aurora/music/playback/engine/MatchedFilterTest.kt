package com.aurora.music.playback.engine

import com.aurora.music.data.EqCurve
import com.aurora.music.data.FilterType
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class MatchedFilterTest {
    // the filter as it is on paper, written out here so the test does not lean on the code it checks
    private fun analog(type: FilterType, f: Double, gain: Double, q: Double, at: Double): Double {
        val a = 10.0.pow(gain / 40); val x = at / f; val r = sqrt(a) / q * x
        fun size(real: Double, imaginary: Double) = hypot(real, imaginary)
        val below = size(1 - x * x, x / q)
        return 20 * log10(max(1e-6, when (type) {
            FilterType.PEAK -> size(1 - x * x, x * a / q) / size(1 - x * x, x / (a * q))
            FilterType.LOW_SHELF -> a * size(a - x * x, r) / size(1 - a * x * x, r)
            FilterType.HIGH_SHELF -> a * size(1 - a * x * x, r) / size(a - x * x, r)
            FilterType.LOW_PASS -> 1 / below
            FilterType.HIGH_PASS -> x * x / below
            FilterType.BAND_PASS -> x / q / below
            else -> abs(1 - x * x) / below
        }))
    }

    private fun heard(c: BiquadCoefficients, w: Double): Double {
        val top = hypot(c.b0 + c.b1 * cos(w) + c.b2 * cos(2 * w), c.b1 * sin(w) + c.b2 * sin(2 * w))
        return 20 * log10(max(1e-6, top / hypot(1 + c.a1 * cos(w) + c.a2 * cos(2 * w), c.a1 * sin(w) + c.a2 * sin(2 * w))))
    }

    private fun worst(type: FilterType, f: Double, gain: Double, q: Double, rate: Int, curve: EqCurve): Double {
        val c = PrecisionDspCoeffBuilder.band(type.code, f, gain, q, rate, curve)
        return (0..600).maxOf { val at = 20 * 1000.0.pow(it / 600.0); abs(max(heard(c, 2 * PI * at / rate), -40.0) - max(analog(type, f, gain, q, at), -40.0)) }
    }

    @Test fun normalBandsKeepTheirAnalogShapeUpTo20Khz() {
        for (rate in listOf(44_100, 48_000)) for (f in listOf(1_000.0, 5_000.0, 10_000.0, 16_000.0, 18_000.0, 20_000.0)) {
            for (gain in listOf(-12.0, -6.0, 3.0, 12.0)) {
                for (q in listOf(.5, .707, 1.41, 4.32)) assertEquals("bell $f $gain $q at $rate", 0.0, worst(FilterType.PEAK, f, gain, q, rate, EqCurve.MATCHED), .45)
                for (type in listOf(FilterType.LOW_SHELF, FilterType.HIGH_SHELF)) for (q in listOf(.5, .707, 1.0))
                    assertEquals("$type $f $gain $q at $rate", 0.0, worst(type, f, gain, q, rate, EqCurve.MATCHED), .45)
            }
            for (type in listOf(FilterType.LOW_PASS, FilterType.HIGH_PASS)) assertEquals("$type $f at $rate", 0.0, worst(type, f, 0.0, .707, rate, EqCurve.MATCHED), .45)
        }
        // the older curve is what stored settings keep
        assertTrue(worst(FilterType.PEAK, 16_000.0, 6.0, 1.0, 44_100, EqCurve.COMPATIBLE) > 3)
    }

    @Test fun aCutIsTheExactMirrorOfItsBoost() {
        for (f in listOf(3_000.0, 16_000.0)) {
            val up = PrecisionDspCoeffBuilder.band(0, f, 9.0, 1.0, 44_100, EqCurve.MATCHED); val down = PrecisionDspCoeffBuilder.band(0, f, -9.0, 1.0, 44_100, EqCurve.MATCHED)
            for (i in 1..50) assertEquals(0.0, heard(up, PI * i / 51) + heard(down, PI * i / 51), 1e-6)
        }
    }

    @Test fun extremeSettingsStayStableAndNeverPeakFarAboveTheirAnalogCurve() {
        for (rate in listOf(8_000, 44_100, 192_000, 768_000)) for (type in 0..6) for (step in 0..10)
            for (gain in if (type < 3) listOf(-60.0, -24.0, .1, 24.0, 40.0) else listOf(0.0)) for (q in listOf(.1, .707, 30.0, 1_000.0)) {
                val f = 10 * (rate * .49999 / 10).pow(step / 10.0)
                val c = PrecisionDspCoeffBuilder.band(type, f, gain, q, rate, EqCurve.MATCHED)
                val label = "$type $f $gain $q at $rate"
                assertTrue(label, listOf(c.b0, c.b1, c.b2, c.a1, c.a2).all { it.isFinite() })
                assertTrue(label, abs(c.a2) < 1 && abs(c.a1) < 1 + c.a2)
                // near the top, where such a design can run away
                val kind = FilterType.fromLegacy(type)
                val x = listOf(1.0, 10.0.pow(gain / 80), 10.0.pow(-gain / 80))
                val most = (0..200).map { f * exp((it - 100) / (25 * max(q, .5))) }.plus(x.map { it * f }).maxOf { analog(kind, f, gain, q, it) }
                assertTrue(label, (0..100).maxOf { heard(c, PI * (.85 + .15 * it / 100)) } < max(0.0, most) + 2)
            }
    }
}
