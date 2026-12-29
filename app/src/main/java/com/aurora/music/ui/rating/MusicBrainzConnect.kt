package com.aurora.music.ui.rating

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.aurora.music.data.MusicBrainzLogin
import com.aurora.music.data.MusicBrainzSignIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// signs in without its page, which a narrower window or a turned tablet takes away
class MusicBrainzConnect(val login: MusicBrainzLogin, private val scope: CoroutineScope, private val onSignedIn: () -> Unit = {}) {
    class Attempt(val id: String, val secret: String) {
        internal var job: Job? = null
        var waiting by mutableStateOf(true)
            internal set
        // what the browser was sent to
        var page by mutableStateOf<String?>(null)
            internal set
        var outcome by mutableStateOf<MusicBrainzSignIn?>(null)
            internal set
    }

    var last by mutableStateOf<Attempt?>(null)
        private set

    fun start(id: String, secret: String, open: (String) -> Unit) {
        cancel()
        val attempt = Attempt(id, secret)
        last = attempt
        attempt.job = scope.launch {
            attempt.outcome = login.signIn(id, secret) { attempt.page = it; open(it) }
            if (attempt.outcome == MusicBrainzSignIn.DONE) onSignedIn()
            attempt.waiting = false
        }
    }

    fun cancel() {
        last?.apply { job?.cancel(); waiting = false }
    }
}
