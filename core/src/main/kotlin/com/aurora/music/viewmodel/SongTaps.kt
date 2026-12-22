package com.aurora.music.viewmodel

import com.aurora.music.util.tryLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// taps that load songs first and then play, queue or export them
class SongTaps(private val scope: CoroutineScope, private val failed: (Throwable) -> Unit) {
    private var playing: Job? = null

    // the newest play wins over one that is still loading
    fun play(block: suspend () -> Unit) {
        playing?.cancel()
        playing = load(block)
    }

    fun load(block: suspend () -> Unit): Job = scope.launch { tryLoad(block).onFailure(failed) }
}
