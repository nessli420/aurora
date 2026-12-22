package com.aurora.music.data

import com.aurora.music.data.remote.LastfmClient
import com.aurora.music.data.remote.LastfmException
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

class LastfmScrobbler(
    private val store: SettingsStore,
    private val scope: CoroutineScope,
    private val clientFactory: (String, String) -> LastfmClient = { key, secret -> LastfmClient(key, secret) },
    queueFile: File? = null,
) {
    // rebuilt whenever the user's key+secret change
    @Volatile private var client: LastfmClient? = null

    val configured: Boolean get() = client?.configured == true

    @Volatile private var sessionKey: String? = null
    @Volatile private var enabled: Boolean = true

    // listens that could not be sent, retried when the connection is back
    private val pending = ScrobbleQueue(
        scope, queueFile,
        ready = { client != null && sessionKey != null && enabled },
    ) { item ->
        val c = client
        val sk = sessionKey
        if (c == null || sk == null) SubmitResult.RETRY
        else c.scrobble(sk, item.artist, item.title, item.album, item.startedAtSec)
    }
    val loginRefused: StateFlow<Boolean> get() = pending.loginRefused

    init {
        scope.launch {
            store.lastfm.collect { acct ->
                val before = sessionKey
                sessionKey = acct.sessionKey.ifBlank { null }
                enabled = acct.enabled
                if (sessionKey != before) pending.loginChanged() else pending.flush()
            }
        }
        scope.launch {
            store.lastfmKeys.collect { client = clientFor(it); pending.flush() }
        }
    }

    val isConnected: Boolean get() = !sessionKey.isNullOrBlank()

    private fun clientFor(keys: Pair<String, String>): LastfmClient? =
        if (keys.first.isNotBlank() && keys.second.isNotBlank()) clientFactory(keys.first, keys.second) else null

    // returns the url to approve in the browser, the token waits in settings until finishLink
    suspend fun beginLink(): Result<String> {
        val c = clientFor(store.lastfmKeys.first()) ?: return Result.failure(IllegalStateException("Last.fm keys are missing"))
        return c.getToken().onSuccess { store.setLastfmPendingToken(it) }.map(c::authorizeUrl)
    }

    suspend fun pendingAuthorizeUrl(): String? {
        val token = store.lastfmPendingToken.first().ifBlank { return null }
        return clientFor(store.lastfmKeys.first())?.authorizeUrl(token)
    }

    suspend fun finishLink(): Result<Unit> {
        val token = store.lastfmPendingToken.first().ifBlank { return Result.failure(IllegalStateException("No pending Last.fm link")) }
        val c = clientFor(store.lastfmKeys.first()) ?: return Result.failure(IllegalStateException("Last.fm keys are missing"))
        val session = c.getSession(token).getOrElse { e ->
            if ((e as? LastfmException)?.code in EXPIRED_TOKEN) store.setLastfmPendingToken(null)
            return Result.failure(e)
        }
        // connecting again sends what waited, but never to somebody else's profile
        val before = store.lastfm.first().username
        if (before.isNotBlank() && !before.equals(session.name, ignoreCase = true)) pending.clear()
        store.saveLastfm(session.key, session.name, c.userInfo(session.name)?.imageUrl ?: "")
        if (session.key == sessionKey) pending.loginChanged()
        return Result.success(Unit)
    }

    suspend fun disconnect() {
        pending.clear()
        store.clearLastfm()
    }

    fun nowPlaying(song: Song) {
        val c = client ?: return
        val sk = sessionKey ?: return
        if (!enabled || song.title.isBlank() || song.artist.isBlank()) return
        scope.launch {
            val artist = replaceScrobbleArtist(
                store.artistSeparators.first().split(song.artist).first(),
                store.lastfmArtistRules.first(),
            )
            c.updateNowPlaying(sk, artist, song.title, song.album.ifBlank { null })
        }
    }

    fun scrobble(song: Song, startedAtMs: Long) {
        if (client == null || sessionKey == null) return
        if (!enabled || song.title.isBlank() || song.artist.isBlank()) return
        scope.launch {
            val artist = replaceScrobbleArtist(
                store.artistSeparators.first().split(song.artist).first(),
                store.lastfmArtistRules.first(),
            )
            pending.add(PendingScrobble(artist, song.title, song.album.ifBlank { null }, startedAtMs / 1000))
        }
    }

    private companion object {
        // invalid or expired token, a fresh connect is needed
        val EXPIRED_TOKEN = setOf(4, 15)
    }
}
