package com.aurora.music.data

sealed interface LyricsTranslation {
    data class Ready(val lines: List<String?>) : LyricsTranslation
    data class Pending(val language: String, val needsWifi: Boolean) : LyricsTranslation
}
