package com.aurora.music.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.aurora.music.data.*
import com.aurora.music.data.SettingsKeys as Keys
import com.aurora.music.data.remote.ServerLinks
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

interface CollectionSettings {
    val pins: Flow<List<Pin>>
    val smartPlaylists: Flow<List<SmartPlaylist>>
    suspend fun saveSmartPlaylist(sp: SmartPlaylist): Preferences
    suspend fun deleteSmartPlaylist(id: String): Preferences
    val radioFavorites: Flow<List<RadioStation>>
    suspend fun saveRadioStation(s: RadioStation): Preferences
    suspend fun deleteRadioStation(uuid: String): Preferences
    val podcastSubs: Flow<List<Podcast>>
    suspend fun savePodcast(p: Podcast): Preferences
    suspend fun deletePodcast(feedUrl: String): Preferences
    val likedPlaylists: Flow<Set<String>>
    val autoDownloadPlaylists: Flow<Set<AutoDownloadPlaylist>>
    suspend fun setPlaylistAutoDownload(account: String, id: String, enabled: Boolean)
    val recentSearches: Flow<List<String>>
    suspend fun addRecentSearch(query: String)
    suspend fun removeRecentSearch(query: String): Preferences
    suspend fun clearRecentSearches(): Preferences
    val saveRecentSearches: Flow<Boolean>
    suspend fun setSaveRecentSearches(v: Boolean): Preferences
    suspend fun togglePin(pin: Pin): Preferences
    suspend fun setPlaylistLiked(id: String, liked: Boolean): Preferences
    val mixSnapshots: Flow<Map<String, String>>
    suspend fun setMixLiked(id: String, playlistId: String?): Preferences
    suspend fun keepMixLikes(ids: Set<String>): Preferences
    val hiddenSongs: Flow<List<HiddenSong>>
    suspend fun setSongHidden(song: HiddenSong, hidden: Boolean): Preferences
    val blockedArtists: Flow<List<String>>
    suspend fun setArtistBlocked(name: String, blocked: Boolean): Preferences
    val followedArtists: Flow<List<FollowedArtist>>
    suspend fun setArtistFollowed(artist: FollowedArtist, followed: Boolean): Preferences
}

internal class CollectionSettingsStore(private val dataStore: DataStore<Preferences>) : CollectionSettings {
    private val gson = ServerLinks.gson
    private val plainGson = Gson()

    override val pins: Flow<List<Pin>> = dataStore.data.map { it[Keys.PINS] }.distinctUntilChanged().map { parsePins(it) }.flowOn(Dispatchers.Default)

    private fun parsePins(json: String?): List<Pin> = gson.parseList(json)

    override val smartPlaylists: Flow<List<SmartPlaylist>> = dataStore.data.map { it[Keys.SMART_PLAYLISTS] }.distinctUntilChanged().map { parseSmart(it) }.flowOn(Dispatchers.Default)

    private fun parseSmart(json: String?): List<SmartPlaylist> = gson.parseList(json)

    override suspend fun saveSmartPlaylist(sp: SmartPlaylist) = dataStore.edit { p ->
        val cur = parseSmart(p[Keys.SMART_PLAYLISTS])
        val before = cur.firstOrNull { it.id == sp.id }
        val saved = when {
            before == null -> sp
            sp.sameAs(before) -> before
            else -> sp.copy(changedAt = maxOf(System.currentTimeMillis(), (before.changedAt ?: 0L) + 1))
        }
        val next = if (before != null) cur.map { if (it.id == sp.id) saved else it } else cur + saved
        p[Keys.SMART_PLAYLISTS] = gson.toJson(next)
    }

    override suspend fun deleteSmartPlaylist(id: String) = dataStore.edit { p ->
        p[Keys.SMART_PLAYLISTS] = gson.toJson(parseSmart(p[Keys.SMART_PLAYLISTS]).filterNot { it.id == id })
    }

    override val radioFavorites: Flow<List<RadioStation>> = dataStore.data.map { it[Keys.RADIO_FAVORITES] }.distinctUntilChanged().map { json -> parseRadio(json).map { it.checked() } }.flowOn(Dispatchers.Default)

    // older versions saved a station's addresses as the directory gave them. a typed one is the listener's own
    private fun RadioStation.checked() = if (custom == true) this else copy(streamUrl = webAddress(streamUrl), faviconUrl = webAddress(faviconUrl))

    // a login in a station's address was typed there and may be the only one for that server
    private fun parseRadio(json: String?): List<RadioStation> =
        plainGson.parseList<RadioStation?>(json).mapNotNull { it?.copy(faviconUrl = it.faviconUrl?.let(ServerLinks::withoutLogin)) }

    override suspend fun saveRadioStation(s: RadioStation) = dataStore.edit { p ->
        val cur = parseRadio(p[Keys.RADIO_FAVORITES])
        val next = if (cur.any { it.uuid == s.uuid }) cur.map { if (it.uuid == s.uuid) s else it } else cur + s
        p[Keys.RADIO_FAVORITES] = gson.toJson(next)
    }

    override suspend fun deleteRadioStation(uuid: String) = dataStore.edit { p ->
        p[Keys.RADIO_FAVORITES] = gson.toJson(parseRadio(p[Keys.RADIO_FAVORITES]).filterNot { it.uuid == uuid })
    }

    override val podcastSubs: Flow<List<Podcast>> = dataStore.data.map { it[Keys.PODCAST_SUBS] }.distinctUntilChanged()
        .map { json -> parsePodcasts(json).map { it.copy(imageUrl = webAddress(it.imageUrl)) } }.flowOn(Dispatchers.Default)

    private fun parsePodcasts(json: String?): List<Podcast> = gson.parseList(json)

    override suspend fun savePodcast(p: Podcast) = dataStore.edit { prefs ->
        val cur = parsePodcasts(prefs[Keys.PODCAST_SUBS])
        val next = if (cur.any { it.feedUrl == p.feedUrl }) cur.map { if (it.feedUrl == p.feedUrl) p else it } else cur + p
        prefs[Keys.PODCAST_SUBS] = gson.toJson(next)
    }

    override suspend fun deletePodcast(feedUrl: String) = dataStore.edit { p ->
        p[Keys.PODCAST_SUBS] = gson.toJson(parsePodcasts(p[Keys.PODCAST_SUBS]).filterNot { it.feedUrl == feedUrl })
    }

    // persisted locally because subsonic has no playlist-star
    override val likedPlaylists: Flow<Set<String>> = dataStore.data.map { it[Keys.LIKED_PLAYLISTS] ?: emptySet() }.distinctUntilChanged().flowOn(Dispatchers.Default)

    private fun autoDownloads(json: String?): Set<AutoDownloadPlaylist> =
        gson.parseList<AutoDownloadPlaylist?>(json).filterNotNull().filter { !it.account.isNullOrBlank() && !it.id.isNullOrBlank() }.toSet()

    override val autoDownloadPlaylists = dataStore.data.map { it[Keys.AUTO_DOWNLOAD_PLAYLISTS] }
        .distinctUntilChanged().map(::autoDownloads).flowOn(Dispatchers.Default)

    override suspend fun setPlaylistAutoDownload(account: String, id: String, enabled: Boolean) {
        if (account.isBlank() || id.isBlank()) return
        val playlist = AutoDownloadPlaylist(account, id)
        dataStore.edit { p ->
            val previous = autoDownloads(p[Keys.AUTO_DOWNLOAD_PLAYLISTS])
            if ((playlist in previous) != enabled) {
                p[Keys.AUTO_DOWNLOAD_PLAYLISTS] = gson.toJson(if (enabled) previous + playlist else previous - playlist)
            }
        }
    }

    override val recentSearches: Flow<List<String>> = dataStore.data.map { it[Keys.RECENT_SEARCHES] }.distinctUntilChanged().map { gson.parseList<String>(it) }.flowOn(Dispatchers.Default)

    override suspend fun addRecentSearch(query: String) {
        val q = query.trim()
        if (q.length < 2) return
        dataStore.edit { p ->
            if (p[Keys.SAVE_SEARCHES] == false) return@edit
            val cur = gson.parseList<String>(p[Keys.RECENT_SEARCHES])
            val next = (listOf(q) + cur.filterNot { it.equals(q, ignoreCase = true) }).take(12)
            p[Keys.RECENT_SEARCHES] = gson.toJson(next)
        }
    }

    override suspend fun removeRecentSearch(query: String) = dataStore.edit { p ->
        p[Keys.RECENT_SEARCHES] = gson.toJson(gson.parseList<String>(p[Keys.RECENT_SEARCHES]).filterNot { it.equals(query, ignoreCase = true) })
    }

    override suspend fun clearRecentSearches() = dataStore.edit { it.remove(Keys.RECENT_SEARCHES) }

    override val saveRecentSearches: Flow<Boolean> = dataStore.data.map { it[Keys.SAVE_SEARCHES] ?: true }.distinctUntilChanged()
    override suspend fun setSaveRecentSearches(v: Boolean) = dataStore.edit {
        it[Keys.SAVE_SEARCHES] = v
        if (!v) it.remove(Keys.RECENT_SEARCHES)
    }

    override suspend fun togglePin(pin: Pin) = dataStore.edit { p ->
        val cur = parsePins(p[Keys.PINS])
        fun same(x: Pin) = x.id == pin.id && x.kind == pin.kind && x.serverId == pin.serverId
        val next = if (cur.any(::same)) cur.filterNot(::same) else cur + pin
        p[Keys.PINS] = gson.toJson(next)
    }

    override suspend fun setPlaylistLiked(id: String, liked: Boolean) = dataStore.edit { p ->
        val set = (p[Keys.LIKED_PLAYLISTS] ?: emptySet()).toMutableSet()
        if (liked) set.add(id) else set.remove(id)
        p[Keys.LIKED_PLAYLISTS] = set
    }

    private fun parseSnapshots(json: String?): Map<String, String> =
        runCatching { gson.fromJson<Map<String, String?>>(json, object : com.google.gson.reflect.TypeToken<Map<String, String?>>() {}.type) }.getOrNull()
            .orEmpty().mapNotNull { (k, v) -> v?.let { k to it } }.toMap()

    override val mixSnapshots: Flow<Map<String, String>> = dataStore.data.map { it[Keys.MIX_SNAPSHOTS] }.distinctUntilChanged().map { parseSnapshots(it) }.flowOn(Dispatchers.Default)

    // the heart reads liked playlists like any other, the map finds the copy to remove
    override suspend fun setMixLiked(id: String, playlistId: String?) = dataStore.edit { p ->
        val liked = (p[Keys.LIKED_PLAYLISTS] ?: emptySet()).toMutableSet()
        val saved = parseSnapshots(p[Keys.MIX_SNAPSHOTS]).toMutableMap()
        if (playlistId != null) { liked += id; saved[id] = playlistId } else { liked -= id; saved -= id }
        p[Keys.LIKED_PLAYLISTS] = liked
        p[Keys.MIX_SNAPSHOTS] = gson.toJson(saved)
    }

    override suspend fun keepMixLikes(ids: Set<String>) = dataStore.edit { p ->
        val saved = parseSnapshots(p[Keys.MIX_SNAPSHOTS])
        val gone = saved.keys - ids
        if (gone.isEmpty()) return@edit
        p[Keys.LIKED_PLAYLISTS] = (p[Keys.LIKED_PLAYLISTS] ?: emptySet()) - gone
        p[Keys.MIX_SNAPSHOTS] = gson.toJson(saved - gone)
    }

    override val hiddenSongs: Flow<List<HiddenSong>> = dataStore.data.map { it[Keys.HIDDEN_SONGS] }.distinctUntilChanged().map { gson.parseList<HiddenSong>(it) }.flowOn(Dispatchers.Default)

    override suspend fun setSongHidden(song: HiddenSong, hidden: Boolean) = dataStore.edit { p ->
        val rest = gson.parseList<HiddenSong>(p[Keys.HIDDEN_SONGS]).filterNot { it.id == song.id }
        p[Keys.HIDDEN_SONGS] = gson.toJson(if (hidden) rest + song else rest)
    }

    override val blockedArtists: Flow<List<String>> = dataStore.data.map { it[Keys.BLOCKED_ARTISTS] }.distinctUntilChanged().map { gson.parseList<String>(it) }.flowOn(Dispatchers.Default)

    override suspend fun setArtistBlocked(name: String, blocked: Boolean) = dataStore.edit { p ->
        val rest = gson.parseList<String>(p[Keys.BLOCKED_ARTISTS]).filterNot { artistKey(it) == artistKey(name) }
        p[Keys.BLOCKED_ARTISTS] = gson.toJson(if (blocked) rest + name.trim() else rest)
    }

    // follows the account's service can't keep, filed per account
    override val followedArtists: Flow<List<FollowedArtist>> = dataStore.data.map { it[Keys.FOLLOWED_ARTISTS] }.distinctUntilChanged()
        .map { gson.parseList<FollowedArtist?>(it).filterNotNull().filter { a -> !a.account.isNullOrBlank() && !a.id.isNullOrBlank() } }.flowOn(Dispatchers.Default)

    override suspend fun setArtistFollowed(artist: FollowedArtist, followed: Boolean) = dataStore.edit { p ->
        val rest = gson.parseList<FollowedArtist?>(p[Keys.FOLLOWED_ARTISTS]).filterNotNull().filterNot { it.account == artist.account && it.id == artist.id }
        p[Keys.FOLLOWED_ARTISTS] = gson.toJson(if (followed) rest + artist else rest)
    }
}
