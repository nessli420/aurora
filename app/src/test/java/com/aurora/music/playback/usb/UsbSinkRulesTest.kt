package com.aurora.music.playback.usb

import androidx.media3.common.C
import androidx.media3.common.Player
import com.aurora.music.data.CueClip
import com.decent.usbaudio.media3.UsbSinkRules
import com.decent.usbaudio.media3.UsbSinkRules.SongEnd
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class UsbSinkRulesTest {
    private val sentTo = UsbSinkRules.SENT_TO_OFFSET_US

    private fun goOn(repeat: Int, hasNext: Boolean, again: Boolean = false): Pair<SongEnd, List<String>> {
        val calls = mutableListOf<String>()
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, arguments ->
            when (method.name) {
                "getRepeatMode" -> repeat
                "hasNextMediaItem" -> hasNext
                "getCurrentMediaItemIndex" -> 3
                else -> { calls += method.name + arguments.orEmpty().toList(); null }
            }
        } as Player
        return UsbSinkRules.goOn(player, again) to calls
    }

    @Test fun repeatOneStartsTheSameSongAgainWhateverFollows() {
        for (hasNext in listOf(true, false)) {
            assertEquals(SongEnd.REPEAT to listOf("seekTo[3, 0]"), goOn(Player.REPEAT_MODE_ONE, hasNext))
        }
        assertEquals(SongEnd.NEXT to listOf("seekToNextMediaItem[]"), goOn(Player.REPEAT_MODE_ALL, true))
        assertEquals(SongEnd.NEXT to listOf("seekToNextMediaItem[]"), goOn(Player.REPEAT_MODE_OFF, true))
    }

    @Test fun playAfterTheLastSongGoesOnInsteadOfStayingAtItsEnd() {
        assertEquals(SongEnd.STOP to listOf("pause[]"), goOn(Player.REPEAT_MODE_OFF, false))
        assertEquals(SongEnd.STOP to listOf("seekToDefaultPosition[]"), goOn(Player.REPEAT_MODE_OFF, false, again = true))
        // songs that were added in the meantime come first
        assertEquals(SongEnd.NEXT to listOf("seekToNextMediaItem[]"), goOn(Player.REPEAT_MODE_OFF, true, again = true))
    }

    @Test fun onlyASongThePlayerWasSentToMayBeOpenedByTheEngine() {
        assertTrue(UsbSinkRules.knowsFile(sentTo))
        // behind a song of three minutes, and before anything was said
        assertFalse(UsbSinkRules.knowsFile(sentTo + 180_000_000))
        assertFalse(UsbSinkRules.knowsFile(C.TIME_UNSET))
        // media3 doesn't publish its number
        val field = Class.forName("androidx.media3.exoplayer.MediaPeriodQueue").getDeclaredField("INITIAL_RENDERER_POSITION_OFFSET_US")
        assertEquals(sentTo, field.apply { isAccessible = true }.getLong(null))
    }

    @Test fun aCueTrackIsNotAWholeFile() {
        assertFalse(UsbSinkRules.isWholeFile(CueClip("file:///music/album.flac", 65_000, 190_500).url))
        assertFalse(UsbSinkRules.isWholeFile(CueClip("content://media/external/audio/media/12", 190_500, null).url))
        assertTrue(UsbSinkRules.isWholeFile("file:///music/album.flac"))
        assertTrue(UsbSinkRules.isWholeFile("/music/a #1.flac"))
        assertTrue(UsbSinkRules.isWholeFile("/music/song #t=5.flac"))
    }

    @Test fun theEngineCountsFromTheStartOfItsFileWhereverPlaybackBegins() {
        // a book that is entered at a saved place, 40 minutes in
        val place = 2_400_000_000L
        assertEquals(sentTo, UsbSinkRules.songStartUs(true, sentTo, sentTo + place, 0))
        assertEquals(sentTo, UsbSinkRules.songStartUs(true, sentTo, sentTo + place, place))
    }

    @Test fun decodedSongsAreAnchoredAtTheirFirstBuffer() {
        assertEquals(sentTo, UsbSinkRules.songStartUs(false, sentTo, sentTo + 158_000_000, 158_000_000))
        // the next song begins at its start, not where the one before it was resumed
        val next = sentTo + 240_000_000
        assertEquals(next, UsbSinkRules.songStartUs(false, next, next, 158_000_000))
    }

    @Test fun theEngineNeverReachesTheStartOfTheSongThatWaits() {
        val next = sentTo + 30_000_000
        assertEquals(next - 1_000, UsbSinkRules.heardUs(next, next))
        assertEquals(sentTo + 5_000_000, UsbSinkRules.heardUs(sentTo + 5_000_000, next))
        assertEquals(next, UsbSinkRules.heardUs(next, C.TIME_UNSET))
    }

    @Test fun monoGoesToBothSides() {
        assertArrayEquals(floatArrayOf(0.5f, 0.5f, -1f, -1f), UsbSinkRules.stereo(floatArrayOf(0.5f, -1f)), 0f)
        assertArrayEquals(byteArrayOf(1, 2, 1, 2, 3, 4, 3, 4), UsbSinkRules.stereo(byteArrayOf(1, 2, 3, 4), 2))
        assertArrayEquals(byteArrayOf(1, 2, 3, 1, 2, 3, 4, 5, 6, 4, 5, 6), UsbSinkRules.stereo(byteArrayOf(1, 2, 3, 4, 5, 6), 3))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 1, 2, 3, 4), UsbSinkRules.stereo(byteArrayOf(1, 2, 3, 4), 4))
    }
}
