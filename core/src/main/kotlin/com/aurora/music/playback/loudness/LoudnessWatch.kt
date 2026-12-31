package com.aurora.music.playback.loudness

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update

/** Between a screen that shows the loudness and the player that measures it, which works for every sample as long as somebody looks. */
class LoudnessWatch {
    private val looking = MutableStateFlow(0)
    private val restarts = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val startsOver: SharedFlow<Unit> = restarts.asSharedFlow()

    /** Stays on for a moment, so a turned phone doesn't lose what was counted. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val watched: Flow<Boolean> = looking.map { it > 0 }.distinctUntilChanged()
        .transformLatest { if (!it) delay(LINGER_MS); emit(it) }.distinctUntilChanged()

    /** Measures until it is cancelled. */
    suspend fun look(): Nothing {
        looking.update { it + 1 }
        try { awaitCancellation() } finally { looking.update { it - 1 } }
    }

    fun startOver() { restarts.tryEmit(Unit) }

    companion object { const val LINGER_MS = 1_500L }
}
