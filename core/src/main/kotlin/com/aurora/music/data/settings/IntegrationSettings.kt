package com.aurora.music.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.aurora.music.data.*
import com.aurora.music.data.SettingsKeys as Keys
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

interface IntegrationSettings {
    val discord: Flow<DiscordAccount>
    val lastfm: Flow<LastfmAccount>
    val lastfmKeys: Flow<Pair<String, String>>
    val lastfmPendingToken: Flow<String>
    val lastfmArtistRules: Flow<List<ScrobbleArtistRule>>
    val listenBrainz: Flow<ListenBrainzAccount>
    val musicBrainz: Flow<MusicBrainzAccount>
    val musicBrainzKeys: Flow<Pair<String, String>>
    // id and secret of a sign-in that has begun, null once it has ended
    val musicBrainzTry: Flow<Pair<String, String>?>
    suspend fun setMusicBrainzTry(keys: Pair<String, String>?): Preferences
    val musicBrainzSend: Flow<Boolean>
    val musicBrainzAverage: Flow<Boolean>
    val acoustIdKey: Flow<String>
    val squigBaseUrl: Flow<String>
    suspend fun setSquigBaseUrl(v: String): Preferences
    val squigTarget: Flow<String>
    suspend fun setSquigTarget(v: String): Preferences
    suspend fun setAcoustIdKey(v: String): Preferences
    suspend fun saveLastfm(sessionKey: String, username: String, imageUrl: String): Preferences
    suspend fun clearLastfm(): Preferences
    suspend fun setLastfmEnabled(v: Boolean): Preferences
    suspend fun setLastfmKeys(apiKey: String, secret: String): Preferences
    suspend fun setLastfmPendingToken(token: String?): Preferences
    suspend fun setLastfmArtistRules(rules: List<ScrobbleArtistRule>): Preferences
    suspend fun saveListenBrainz(token: String, username: String): Preferences
    suspend fun clearListenBrainz(): Preferences
    suspend fun setListenBrainzEnabled(v: Boolean): Preferences
    // these two answer false when it didn't reach the disk
    suspend fun saveMusicBrainz(account: MusicBrainzAccount, keys: Pair<String, String>? = null): Boolean
    suspend fun clearMusicBrainz(): Boolean
    suspend fun setMusicBrainzSend(v: Boolean): Preferences
    suspend fun setMusicBrainzAverage(v: Boolean): Preferences
    suspend fun saveDiscord(token: String, username: String): Preferences
    suspend fun clearDiscord(): Preferences
    suspend fun setDiscordEnabled(v: Boolean): Preferences
    suspend fun setDiscordImgur(v: String): Preferences
    suspend fun setDiscordShowAlbum(v: Boolean): Preferences
    suspend fun setDiscordGetButton(v: Boolean): Preferences
    suspend fun setDiscordActivityName(v: String): Preferences
    suspend fun setDiscordAppId(v: String): Preferences
}

internal class IntegrationSettingsStore(private val dataStore: DataStore<Preferences>, private val strict: DataStore<Preferences>) : IntegrationSettings {
    override val discord: Flow<DiscordAccount> = dataStore.data.map { p ->
        DiscordAccount(
            token = p[Keys.DISCORD_TOKEN].orEmpty(),
            username = p[Keys.DISCORD_USER].orEmpty(),
            enabled = p[Keys.DISCORD_ENABLED] ?: true,
            imgurClientId = p[Keys.DISCORD_IMGUR].orEmpty(),
            appId = p[Keys.DISCORD_APP_ID].orEmpty(),
            showAlbum = p[Keys.DISCORD_SHOW_ALBUM] ?: true,
            getButton = p[Keys.DISCORD_GET_BUTTON] ?: true,
            activityName = p[Keys.DISCORD_ACTIVITY_NAME] ?: "aurora",
        )
    }.distinctUntilChanged()

    override val lastfm: Flow<LastfmAccount> = dataStore.data.map { p ->
        LastfmAccount(
            sessionKey = p[Keys.LASTFM_SK].orEmpty(),
            username = p[Keys.LASTFM_USER].orEmpty(),
            imageUrl = p[Keys.LASTFM_IMAGE].orEmpty(),
            enabled = p[Keys.LASTFM_ENABLED] ?: true,
        )
    }.distinctUntilChanged()

    override val lastfmKeys: Flow<Pair<String, String>> = dataStore.data.map { p ->
        (p[Keys.LASTFM_API_KEY].orEmpty()) to (p[Keys.LASTFM_SECRET].orEmpty())
    }.distinctUntilChanged()

    override val lastfmPendingToken: Flow<String> = dataStore.data.map { it[Keys.LASTFM_PENDING_TOKEN].orEmpty() }.distinctUntilChanged()

    override val lastfmArtistRules: Flow<List<ScrobbleArtistRule>> = dataStore.data
        .map { it[Keys.LASTFM_ARTIST_RULES] }.distinctUntilChanged()
        .map { runCatching { ScrobbleArtistRulesCodec.decode(it) }.getOrDefault(emptyList()) }.distinctUntilChanged()

    override val listenBrainz: Flow<ListenBrainzAccount> = dataStore.data.map { p ->
        ListenBrainzAccount(
            token = p[Keys.LISTENBRAINZ_TOKEN].orEmpty(),
            username = p[Keys.LISTENBRAINZ_USER].orEmpty(),
            enabled = p[Keys.LISTENBRAINZ_ENABLED] ?: true,
        )
    }.distinctUntilChanged()

    override val musicBrainz: Flow<MusicBrainzAccount> = dataStore.data.map(::musicBrainzIn).distinctUntilChanged()

    private fun musicBrainzIn(p: Preferences) = MusicBrainzAccount(
        username = p[Keys.MUSICBRAINZ_USER],
        token = p[Keys.MUSICBRAINZ_TOKEN].orEmpty(),
        refreshToken = p[Keys.MUSICBRAINZ_REFRESH_TOKEN].orEmpty(),
        expiresAt = p[Keys.MUSICBRAINZ_EXPIRES]?.toLongOrNull() ?: 0,
    )

    override val musicBrainzKeys: Flow<Pair<String, String>> = dataStore.data.map { p ->
        (p[Keys.MUSICBRAINZ_CLIENT_ID].orEmpty()) to (p[Keys.MUSICBRAINZ_SECRET].orEmpty())
    }.distinctUntilChanged()

    override val musicBrainzTry: Flow<Pair<String, String>?> = dataStore.data.map { p -> p[Keys.MUSICBRAINZ_TRY]?.split('\n', limit = 2)?.let { it.first() to it.last() } }.distinctUntilChanged()
    override suspend fun setMusicBrainzTry(keys: Pair<String, String>?) = strict.edit { p ->
        if (keys == null) p.remove(Keys.MUSICBRAINZ_TRY) else p[Keys.MUSICBRAINZ_TRY] = keys.first + "\n" + keys.second
    }

    override val musicBrainzSend: Flow<Boolean> = dataStore.data.map { it[Keys.MUSICBRAINZ_SEND] ?: true }.distinctUntilChanged()

    override val musicBrainzAverage: Flow<Boolean> = dataStore.data.map { it[Keys.MUSICBRAINZ_AVERAGE] ?: true }.distinctUntilChanged()

    override val acoustIdKey: Flow<String> = dataStore.data.map { it[Keys.ACOUSTID_KEY] ?: "" }.distinctUntilChanged()

    override val squigBaseUrl: Flow<String> = dataStore.data.map { it[Keys.SQUIG_BASE]?.takeIf { u -> u.isNotBlank() } ?: DEFAULT_SQUIG_BASE }.distinctUntilChanged()
    override suspend fun setSquigBaseUrl(v: String) = dataStore.edit { it[Keys.SQUIG_BASE] = v.trim().trimEnd('/') }

    override val squigTarget: Flow<String> = dataStore.data.map { it[Keys.SQUIG_TARGET]?.takeIf { t -> t.isNotBlank() } ?: DEFAULT_SQUIG_TARGET }.distinctUntilChanged()
    override suspend fun setSquigTarget(v: String) = dataStore.edit { it[Keys.SQUIG_TARGET] = v.trim() }

    override suspend fun setAcoustIdKey(v: String) = dataStore.edit { it[Keys.ACOUSTID_KEY] = v.trim() }

    override suspend fun saveLastfm(sessionKey: String, username: String, imageUrl: String) = dataStore.edit { p ->
        p[Keys.LASTFM_SK] = sessionKey
        p[Keys.LASTFM_USER] = username
        p[Keys.LASTFM_IMAGE] = imageUrl
        p[Keys.LASTFM_ENABLED] = true
        p.remove(Keys.LASTFM_PENDING_TOKEN)
    }

    override suspend fun clearLastfm() = dataStore.edit { p ->
        p.remove(Keys.LASTFM_SK); p.remove(Keys.LASTFM_USER); p.remove(Keys.LASTFM_IMAGE); p.remove(Keys.LASTFM_PENDING_TOKEN)
    }

    override suspend fun setLastfmEnabled(v: Boolean) = dataStore.edit { it[Keys.LASTFM_ENABLED] = v }

    override suspend fun setLastfmKeys(apiKey: String, secret: String) = dataStore.edit { p ->
        p[Keys.LASTFM_API_KEY] = apiKey.trim()
        p[Keys.LASTFM_SECRET] = secret.trim()
    }

    override suspend fun setLastfmPendingToken(token: String?) = dataStore.edit { p ->
        if (token.isNullOrBlank()) p.remove(Keys.LASTFM_PENDING_TOKEN) else p[Keys.LASTFM_PENDING_TOKEN] = token
    }

    override suspend fun setLastfmArtistRules(rules: List<ScrobbleArtistRule>) = dataStore.edit { p ->
        p[Keys.LASTFM_ARTIST_RULES] = ScrobbleArtistRulesCodec.encode(rules)
    }

    override suspend fun saveListenBrainz(token: String, username: String) = dataStore.edit { p ->
        // connecting again leaves the switch as it was
        if (p[Keys.LISTENBRAINZ_TOKEN].isNullOrBlank()) p[Keys.LISTENBRAINZ_ENABLED] = true
        p[Keys.LISTENBRAINZ_TOKEN] = token
        p[Keys.LISTENBRAINZ_USER] = username
    }
    override suspend fun clearListenBrainz() = dataStore.edit { p ->
        p.remove(Keys.LISTENBRAINZ_TOKEN); p.remove(Keys.LISTENBRAINZ_USER)
    }
    override suspend fun setListenBrainzEnabled(v: Boolean) = dataStore.edit { it[Keys.LISTENBRAINZ_ENABLED] = v }

    override suspend fun saveMusicBrainz(account: MusicBrainzAccount, keys: Pair<String, String>?) = account == musicBrainzIn(dataStore.edit { p ->
        keys?.let { (id, secret) -> p[Keys.MUSICBRAINZ_CLIENT_ID] = id; p[Keys.MUSICBRAINZ_SECRET] = secret }
        p[Keys.MUSICBRAINZ_USER] = account.username.orEmpty()
        p[Keys.MUSICBRAINZ_TOKEN] = account.token
        p[Keys.MUSICBRAINZ_REFRESH_TOKEN] = account.refreshToken
        p[Keys.MUSICBRAINZ_EXPIRES] = account.expiresAt.toString()
    })

    override suspend fun clearMusicBrainz() = MusicBrainzAccount() == musicBrainzIn(dataStore.edit { p ->
        p.remove(Keys.MUSICBRAINZ_USER); p.remove(Keys.MUSICBRAINZ_TOKEN); p.remove(Keys.MUSICBRAINZ_REFRESH_TOKEN); p.remove(Keys.MUSICBRAINZ_EXPIRES)
    })

    override suspend fun setMusicBrainzSend(v: Boolean) = dataStore.edit { it[Keys.MUSICBRAINZ_SEND] = v }
    override suspend fun setMusicBrainzAverage(v: Boolean) = dataStore.edit { it[Keys.MUSICBRAINZ_AVERAGE] = v }

    override suspend fun saveDiscord(token: String, username: String) = dataStore.edit { p ->
        p[Keys.DISCORD_TOKEN] = token
        p[Keys.DISCORD_USER] = username
        p[Keys.DISCORD_ENABLED] = true
    }

    override suspend fun clearDiscord() = dataStore.edit { p ->
        p.remove(Keys.DISCORD_TOKEN); p.remove(Keys.DISCORD_USER)
    }

    override suspend fun setDiscordEnabled(v: Boolean) = dataStore.edit { it[Keys.DISCORD_ENABLED] = v }
    override suspend fun setDiscordImgur(v: String) = dataStore.edit { it[Keys.DISCORD_IMGUR] = v.trim() }
    override suspend fun setDiscordShowAlbum(v: Boolean) = dataStore.edit { it[Keys.DISCORD_SHOW_ALBUM] = v }
    override suspend fun setDiscordGetButton(v: Boolean) = dataStore.edit { it[Keys.DISCORD_GET_BUTTON] = v }
    override suspend fun setDiscordActivityName(v: String) = dataStore.edit { it[Keys.DISCORD_ACTIVITY_NAME] = v }
    override suspend fun setDiscordAppId(v: String) = dataStore.edit { it[Keys.DISCORD_APP_ID] = v.trim() }
}
