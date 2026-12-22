package com.aurora.music.viewmodel

import com.aurora.music.util.tryLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Counts what the listener starts. Music that has to load first takes its number when it is asked for, and plays only while that is the last one. */
class Starts {
    private var last = 0L
    fun next(): Long = ++last
    fun isLast(start: Long): Boolean = start == last
}

// taps that load songs first and then play, queue or export them
class SongTaps(private val scope: CoroutineScope, private val starts: () -> Starts = { Starts() }, private val failed: (Throwable) -> Unit) {
    private var playing: Job? = null

    // whatever is started last wins over a play that is still loading: another one of these, or music that played at once
    fun <T> play(songs: suspend () -> T, start: (T) -> Unit) {
        playing?.cancel()
        val counter = starts()
        val mine = counter.next()
        playing = load {
            val ready = songs()
            if (counter.isLast(mine)) start(ready)
        }
    }

    fun load(block: suspend () -> Unit): Job = scope.launch { tryLoad(block).onFailure(failed) }
}
