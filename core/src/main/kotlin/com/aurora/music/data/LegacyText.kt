package com.aurora.music.data

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

/** Text without a mark that isn't utf-8, read in the code page windows uses for the language aurora is in. */
internal fun legacyText(bytes: ByteArray, locale: Locale = Locale.getDefault()): String {
    val page = when (locale.language) {
        "ru", "uk", "be", "bg", "sr", "mk" -> "windows-1251"
        "pl", "cs", "sk", "hu", "ro", "hr", "sl", "sq" -> "windows-1250"
        "tr", "az" -> "windows-1254"
        "ar", "fa", "ur" -> "windows-1256"
        "el" -> "windows-1253"
        "iw", "he" -> "windows-1255"
        "ja" -> "windows-31j"
        "ko" -> "x-windows-949"
        "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) "Big5" else "GB18030"
        else -> null
    }
    return page?.let { strictly(bytes, it) } ?: String(bytes, runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1))
}

private fun strictly(bytes: ByteArray, page: String): String? = try {
    Charset.forName(page).newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
} catch (_: CharacterCodingException) {
    null
} catch (_: IllegalArgumentException) {
    null
}
