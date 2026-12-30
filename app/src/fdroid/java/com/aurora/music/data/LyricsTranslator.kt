package com.aurora.music.data

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

// translation needs google's closed library, so lyrics stay as they are here
class LyricsTranslator(context: Context, canDownload: () -> Boolean) {
    fun translate(lines: List<String>, target: String): Flow<LyricsTranslation> = emptyFlow()

    suspend fun packs(): List<String> = emptyList()

    fun packBytes(): Long = 0

    suspend fun deletePack(language: String): Boolean = false
}
