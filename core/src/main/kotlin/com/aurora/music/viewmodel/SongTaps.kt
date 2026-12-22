package com.aurora.music.viewmodel

import com.aurora.music.util.tryLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// taps that load songs first and then play, queue or export them
class SongTaps(private val scope: CoroutineScope, private val starts: () -> Long = { 0 }, private val failed: (Throwable) -> Unit) {
    private var playing: Job? = null

    // whatever is started last wins over a play that is still loading: another one of these, or music that played at once, which [starts] counts
    fun <T> play(songs: suspend () -> T, start: (T) -> Unit) {
        playing?.cancel()
        val before = starts()
        playing = load {
            val ready = songs()
            if (starts() == before) start(ready)
        }
    }

    fun load(block: suspend () -> Unit): Job = scope.launch { tryLoad(block).onFailure(failed) }
}
