package com.aurora.music.data

import com.aurora.music.data.remote.ListenBrainzClient
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

class ListenBrainzScrobbler(
    private val store: SettingsStore,
    private val scope: CoroutineScope,
    private val client: ListenBrainzClient = ListenBrainzClient(),
    queueFile: File? = null,
    // for others who use this login: the same token again changes nothing in the settings
    private val connectedAgain: () -> Unit = {},
) {
    @Volatile private var token: String? = null
    @Volatile private var enabled: Boolean = true

    // listens that could not be sent, retried when the connection is back
    private val pending = ScrobbleQueue(scope, queueFile, ready = { token != null && enabled }) { item ->
        val t = token
        if (t == null) SubmitResult.RETRY
        else client.listen(t, item.artist, item.title, item.album, item.startedAtSec)
    }
    val loginRefused: StateFlow<Boolean> get() = pending.loginRefused

    init {
        scope.launch {
            store.listenBrainz.collect { acct ->
                val before = token
                token = acct.token.ifBlank { null }
                enabled = acct.enabled
                if (token != before) pending.loginChanged() else pending.flush()
            }
        }
    }

    val isConnected: Boolean get() = !token.isNullOrBlank()

    suspend fun connect(rawToken: String): Boolean {
        val t = rawToken.trim()
        if (t.isBlank()) return false
        val username = client.validate(t) ?: return false
        // connecting again sends what waited, but never to somebody else's profile
        val before = store.listenBrainz.first().username
        if (before.isNotBlank() && !before.equals(username, ignoreCase = true)) pending.clear()
        store.saveListenBrainz(t, username)
        if (t == token) { pending.loginChanged(); connectedAgain() }
        return true
    }

    suspend fun disconnect() {
        pending.clear()
        store.clearListenBrainz()
    }

    fun nowPlaying(song: Song) {
        val t = token ?: return
        if (!enabled || song.title.isBlank() || song.artist.isBlank()) return
        scope.launch {
            val artist = store.artistSeparators.first().split(song.artist).first()
            client.playingNow(t, artist, song.title, song.album.ifBlank { null })
        }
    }

    fun scrobble(song: Song, startedAtMs: Long) {
        val t = token ?: return
        if (!enabled || song.title.isBlank() || song.artist.isBlank()) return
        scope.launch {
            val artist = store.artistSeparators.first().split(song.artist).first()
            pending.add(PendingScrobble(artist, song.title, song.album.ifBlank { null }, startedAtMs / 1000))
        }
    }
}
