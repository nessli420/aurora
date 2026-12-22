package com.aurora.music.playback

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class NowPlaying(
    val title: String = "",
    val artist: String = "",
    val artUri: String = "",
    val isPlaying: Boolean = false,
    val hasTrack: Boolean = false,
) {
    /** For a new process: what played in the one before stopped with it. */
    fun restored(): NowPlaying = copy(isPlaying = false)
}

object NowPlayingBus {
    val state = MutableStateFlow(NowPlaying())

    /** A fresh process starts with an empty bus; the saved snapshot stands in until the service publishes. */
    fun seeded(saved: () -> NowPlaying): StateFlow<NowPlaying> {
        if (state.value == NowPlaying()) state.compareAndSet(NowPlaying(), saved().restored())
        return state
    }
}

// persists snapshot so widget/tile still render after the service process is killed
class NowPlayingStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("now_playing", Context.MODE_PRIVATE)

    fun save(np: NowPlaying) {
        prefs.edit()
            .putString("title", np.title)
            .putString("artist", np.artist)
            .putString("art", np.artUri)
            .putBoolean("playing", np.isPlaying)
            .putBoolean("has", np.hasTrack)
            .apply()
        NowPlayingBus.state.value = np
    }

    fun load(): NowPlaying = NowPlaying(
        title = prefs.getString("title", "").orEmpty(),
        artist = prefs.getString("artist", "").orEmpty(),
        artUri = prefs.getString("art", "").orEmpty(),
        isPlaying = prefs.getBoolean("playing", false),
        hasTrack = prefs.getBoolean("has", false),
    )

    companion object {
        fun read(context: Context): NowPlaying = NowPlayingStore(context).load()
    }
}
