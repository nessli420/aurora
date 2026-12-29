package com.aurora.music.data

import androidx.datastore.preferences.core.Preferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

private val MUSICBRAINZ_LOGIN = with(SettingsKeys) { listOf(MUSICBRAINZ_USER, MUSICBRAINZ_TOKEN, MUSICBRAINZ_REFRESH_TOKEN, MUSICBRAINZ_EXPIRES, MUSICBRAINZ_TRY) }
private val MUSICBRAINZ_KEYS = with(SettingsKeys) { listOf(MUSICBRAINZ_CLIENT_ID, MUSICBRAINZ_SECRET) } + MUSICBRAINZ_LOGIN

// two devices with one refresh token sign each other out, so it never leaves this one
fun Preferences.withoutMusicBrainzLogin(): Preferences = toMutablePreferences().apply { MUSICBRAINZ_LOGIN.forEach { remove(it) } }.toPreferences()

fun Preferences.withoutCredentials(): Preferences = toMutablePreferences().apply {
    if (this[SettingsKeys.SERVER_TYPE] != ServerType.LOCAL.name) {
        remove(SettingsKeys.SALT)
        remove(SettingsKeys.TOKEN)
        remove(SettingsKeys.CLIENT_TOKEN)
    }
    this[SettingsKeys.SAVED_SESSIONS]?.let { json ->
        val sessions = runCatching { Gson().fromJson<List<Session>>(json, object : TypeToken<List<Session>>() {}.type) }.getOrNull().orEmpty()
        this[SettingsKeys.SAVED_SESSIONS] = Gson().toJson(sessions.filter { it.type == ServerType.LOCAL })
    }
    with(SettingsKeys) {
        listOf(ACOUSTID_KEY, LASTFM_SK, LASTFM_API_KEY, LASTFM_SECRET, LASTFM_PENDING_TOKEN, LISTENBRAINZ_TOKEN, DISCORD_TOKEN).plus(MUSICBRAINZ_KEYS).forEach { remove(it) }
    }
}.toPreferences()

private val ACCOUNT_KEYS = with(SettingsKeys) {
    listOf(SERVER, USERNAME, SALT, TOKEN, SERVER_TYPE, USER_ID, USER_IMAGE, CLIENT_TOKEN, CLIENT_VERSION, SAVED_SESSIONS, ACOUSTID_KEY,
        LASTFM_SK, LASTFM_USER, LASTFM_IMAGE, LASTFM_API_KEY, LASTFM_SECRET, LASTFM_PENDING_TOKEN, LISTENBRAINZ_TOKEN, LISTENBRAINZ_USER, DISCORD_TOKEN, DISCORD_USER) + MUSICBRAINZ_KEYS
}

// a backup without sign-ins keeps the accounts already on this device
fun Preferences.withAccountsFrom(device: Preferences): Preferences =
    if (this != withoutCredentials()) this else taking(ACCOUNT_KEYS, device)

// no backup has this login, so restoring one keeps it and the key it was made with
fun Preferences.withMusicBrainzFrom(device: Preferences): Preferences =
    if (SettingsKeys.MUSICBRAINZ_USER !in device) this else taking(MUSICBRAINZ_KEYS, device)

private fun Preferences.taking(keys: List<Preferences.Key<String>>, device: Preferences) = toMutablePreferences().apply {
    keys.forEach { key -> device[key]?.let { this[key] = it } ?: remove(key) }
}.toPreferences()
