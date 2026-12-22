package com.aurora.music.util

import java.math.RoundingMode
import java.text.DecimalFormat

/** 1.0, 1.25 or 0.9 with the decimal mark of the listener's language. The speed moves in steps of 0.05. */
fun speedText(speed: Float): String = DecimalFormat("0.0#").apply { roundingMode = RoundingMode.HALF_UP }.format(speed)
