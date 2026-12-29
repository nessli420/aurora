package com.aurora.music.ui.rating

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.aurora.music.data.MusicBrainzLogin
import com.aurora.music.data.MusicBrainzSignIn
import com.aurora.music.data.settings.IntegrationSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

// signs in without its page, which a narrower window or a turned tablet takes away
class MusicBrainzConnect(val login: MusicBrainzLogin, private val scope: CoroutineScope, private val settings: IntegrationSettings, private val onSignedIn: () -> Unit = {}) {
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

    init {
        // aurora was closed before the last one ended
        scope.launch { settings.musicBrainzTry.first()?.let { (id, secret) -> if (last == null) last = Attempt(id, secret).apply { waiting = false; outcome = MusicBrainzSignIn.TIMED_OUT } } }
    }

    fun start(id: String, secret: String, open: (String) -> Unit) {
        cancel()
        val attempt = Attempt(id, secret)
        last = attempt
        attempt.job = scope.launch {
            try {
                remember(id to secret)
                attempt.outcome = login.signIn(id, secret) { attempt.page = it; open(it) }
                if (attempt.outcome == MusicBrainzSignIn.DONE) onSignedIn()
                attempt.waiting = false
            } finally {
                if (last === attempt) withContext(NonCancellable) { remember(null) }
            }
        }
    }

    // windows can hold on to the settings file for a moment, and the sign-in goes on without it
    private suspend fun remember(keys: Pair<String, String>?) {
        repeat(3) { try { settings.setMusicBrainzTry(keys); return } catch (_: IOException) { delay(100) } }
    }

    fun cancel() {
        last?.apply { job?.cancel(); waiting = false }
    }
}
