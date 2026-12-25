package com.aurora.music.data.copying

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import com.aurora.music.data.FollowedArtist
import com.aurora.music.data.HiddenSong
import com.aurora.music.data.Pin
import com.aurora.music.data.ProcessingPreset
import com.aurora.music.data.ProcessingPresetCodec
import com.aurora.music.data.SettingsKeys
import com.aurora.music.data.SmartPlaylist
import com.aurora.music.data.parseList
import com.aurora.music.data.remote.ServerLinks
import com.google.gson.JsonParser

/** The lists aurora keeps among its settings that mean the same on another device. */
internal data class CopyLists(
    val smart: List<SmartPlaylist> = emptyList(),
    val hidden: List<HiddenSong> = emptyList(),
    val blocked: List<String> = emptyList(),
    val follows: List<FollowedArtist> = emptyList(),
    val likedPlaylists: Set<String> = emptySet(),
    val pins: List<Pin> = emptyList(),
    // null when the saved ones can't be read, and then they are left alone
    val presets: List<ProcessingPreset>? = emptyList(),
    // likes of mixes, which stand for a playlist aurora made on this device
    val mixes: Set<String> = emptySet(),
) {
    // only what changed, so a list that nothing was added to keeps its text
    fun write(before: CopyLists, p: MutablePreferences) {
        val gson = ServerLinks.gson
        if (smart !== before.smart) p[SettingsKeys.SMART_PLAYLISTS] = gson.toJson(smart)
        if (hidden !== before.hidden) p[SettingsKeys.HIDDEN_SONGS] = gson.toJson(hidden)
        if (blocked !== before.blocked) p[SettingsKeys.BLOCKED_ARTISTS] = gson.toJson(blocked)
        if (follows !== before.follows) p[SettingsKeys.FOLLOWED_ARTISTS] = gson.toJson(follows)
        if (likedPlaylists !== before.likedPlaylists) p[SettingsKeys.LIKED_PLAYLISTS] = likedPlaylists
        if (pins !== before.pins) p[SettingsKeys.PINS] = gson.toJson(pins)
        if (presets != null && presets !== before.presets) p[SettingsKeys.PROCESSING_PRESETS] = ProcessingPresetCodec.encode(presets)
    }

    companion object {
        fun read(p: Preferences): CopyLists {
            val gson = ServerLinks.gson
            return CopyLists(gson.parseList<SmartPlaylist?>(p[SettingsKeys.SMART_PLAYLISTS]).filterNotNull(),
                gson.parseList<HiddenSong?>(p[SettingsKeys.HIDDEN_SONGS]).filterNotNull(),
                gson.parseList<String?>(p[SettingsKeys.BLOCKED_ARTISTS]).filterNotNull(),
                gson.parseList<FollowedArtist?>(p[SettingsKeys.FOLLOWED_ARTISTS]).filterNotNull(),
                p[SettingsKeys.LIKED_PLAYLISTS].orEmpty(),
                gson.parseList<Pin?>(p[SettingsKeys.PINS]).filterNotNull(),
                ProcessingPresetCodec.decode(p[SettingsKeys.PROCESSING_PRESETS]).takeIf { it.error == null }?.presets,
                runCatching { JsonParser.parseString(p[SettingsKeys.MIX_SNAPSHOTS]).asJsonObject.keySet().toSet() }.getOrDefault(emptySet()))
        }
    }
}
