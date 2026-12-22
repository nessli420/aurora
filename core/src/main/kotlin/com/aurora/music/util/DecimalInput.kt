package com.aurora.music.util

// a typed number: keyboards follow the phone's language, so the decimal mark may be a comma and the digits any script's
fun parseDecimal(text: String): Double? = buildString {
    for (char in text.trim()) append(when {
        char == ',' || char == '٫' -> '.'
        char == '−' -> '-'
        Character.digit(char, 10) >= 0 -> '0' + Character.digit(char, 10)
        else -> char
    })
}.toDoubleOrNull()?.takeIf { it.isFinite() }
