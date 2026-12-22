package com.decent.usbaudio.media3

import androidx.annotation.OptIn
import androidx.media3.common.BasePlayer
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/** what the direct usb sink decides without needing a phone or a dac */
object UsbSinkRules {
    enum class SongEnd { REPEAT, NEXT, STOP }

    /** exoplayer never sees the end of a song the native engine plays, and its own "next" ignores repeat one */
    fun songEnd(repeatMode: Int, hasNext: Boolean): SongEnd = when {
        repeatMode == Player.REPEAT_MODE_ONE -> SongEnd.REPEAT
        hasNext -> SongEnd.NEXT
        else -> SongEnd.STOP
    }

    /** [again]: play was pressed after the last song had stopped at its end */
    @OptIn(UnstableApi::class)
    fun goOn(player: Player, again: Boolean): SongEnd = songEnd(player.repeatMode, player.hasNextMediaItem()).also { end ->
        when (end) {
            // the longer seek reports a repeat, so it counts as another listen
            SongEnd.REPEAT -> if (player is BasePlayer) player.seekTo(player.currentMediaItemIndex, 0, Player.COMMAND_SEEK_TO_MEDIA_ITEM, true)
                else player.seekTo(player.currentMediaItemIndex, 0)
            SongEnd.NEXT -> player.seekToNextMediaItem()
            SongEnd.STOP -> if (again) player.seekToDefaultPosition() else player.pause()
        }
    }

    private val cueRange = Regex("#t=\\d+(?:\\.\\d+)?(?:,\\d+(?:\\.\\d+)?)?$")

    /** false for a cue sheet's track, which is only a range of the file in front of the "#" */
    fun isWholeFile(address: String): Boolean = !cueRange.containsMatchIn(address)

    /** where exoplayer's clock puts a song it was sent to. one that follows by itself goes behind the song before it */
    const val SENT_TO_OFFSET_US = 1_000_000_000_000L

    /** the native engine opens the song's file itself, so it has to know for certain which one that is. the player says so
     *  when it is sent to a song. one that follows by itself is set up before the player tells: exoplayer decodes that */
    fun knowsFile(streamOffsetUs: Long): Boolean = streamOffsetUs == SENT_TO_OFFSET_US

    /** position 0 of a song on that clock. the engine counts from the start of its file, wherever playback begins;
     *  decoded audio only has its first buffer to go by */
    fun songStartUs(engine: Boolean, streamOffsetUs: Long, firstBufferUs: Long, sentToUs: Long): Long = when {
        engine -> streamOffsetUs
        knowsFile(streamOffsetUs) -> firstBufferUs - sentToUs
        else -> firstBufferUs
    }

    /** a player that hears the start of the song that waits goes on to it by itself, and that one could not have the engine */
    fun heardUs(engineUs: Long, waitingSongUs: Long): Long =
        if (waitingSongUs == C.TIME_UNSET) engineUs else minOf(engineUs, waitingSongUs - 1_000)

    fun stereo(mono: FloatArray): FloatArray = FloatArray(mono.size * 2) { mono[it / 2] }

    fun stereo(mono: ByteArray, sampleBytes: Int): ByteArray =
        ByteArray(mono.size * 2) { mono[it / (2 * sampleBytes) * sampleBytes + it % sampleBytes] }
}
