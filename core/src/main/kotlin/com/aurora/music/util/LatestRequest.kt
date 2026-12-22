package com.aurora.music.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Only the newest request answers. The one before is cancelled and dropped, even when its work swallows the cancellation. */
class LatestRequest(private val scope: CoroutineScope) {
    private var job: Job? = null

    fun <T> run(work: suspend () -> T, done: (T) -> Unit) {
        job?.cancel()
        job = scope.launch {
            val answer = work()
            ensureActive()
            done(answer)
        }
    }
}
