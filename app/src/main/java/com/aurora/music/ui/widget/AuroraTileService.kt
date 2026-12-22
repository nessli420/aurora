package com.aurora.music.ui.widget

import com.aurora.music.localization.appString
import com.aurora.music.R

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import com.aurora.music.playback.NowPlaying
import com.aurora.music.playback.NowPlayingBus
import com.aurora.music.playback.NowPlayingStore
import com.aurora.music.playback.PlaybackActions
import com.aurora.music.playback.PlaybackService
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class AuroraTileService : TileService() {
    private val scope = MainScope()
    private val state by lazy { NowPlayingBus.seeded { NowPlayingStore.read(this) } }
    private var following: Job? = null

    override fun onStartListening() = follow()

    override fun onStopListening() { following?.cancel() }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // with [expected], that is shown until it is so, or didn't come true after a while
    private fun follow(expected: NowPlaying? = null) {
        following?.cancel()
        following = scope.launch {
            if (expected != null) {
                render(expected)
                withTimeoutOrNull(SETTLE_MS) { state.first { it.isPlaying == expected.isPlaying } }
            }
            state.collect(::render)
        }
    }

    @OptIn(UnstableApi::class)
    override fun onClick() {
        val np = state.value
        runCatching {
            ContextCompat.startForegroundService(this, PlaybackActions.intent(this, PlaybackService.ACTION_PLAY_PAUSE))
        }
        follow(expected = np.copy(isPlaying = !np.isPlaying))
    }

    private fun render(np: NowPlaying) {
        val tile = qsTile ?: return
        val playing = np.isPlaying
        tile.state = if (playing) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (np.hasTrack && np.title.isNotBlank()) np.title else appString(R.string.text_aurora_eeee9b)
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (np.hasTrack) (if (playing) appString(R.string.text_playing_298c39) else appString(R.string.text_paused_c7dfb6)) else appString(R.string.text_aurora_eeee9b)
        runCatching {
            tile.icon = Icon.createWithResource(
                this, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
            )
        }
        tile.updateTile()
    }

    private companion object {
        // a saved queue can take that long to come back
        const val SETTLE_MS = 5_000L
    }
}
