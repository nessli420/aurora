package com.aurora.music.playback.usb

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.audio.AudioSink
import com.aurora.music.data.CueClip
import com.decent.usbaudio.media3.UsbSinkRules
import com.decent.usbaudio.media3.UsbSinkRules.SongEnd
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class UsbSinkRulesTest {
    private val sentTo = UsbSinkRules.SENT_TO_OFFSET_US

    private fun player(calls: MutableList<String>, vararg state: Pair<String, Any>): Player {
        val answers = state.toMap()
        return Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, arguments ->
            answers[method.name] ?: run { calls += method.name + arguments.orEmpty().toList(); null }
        } as Player
    }

    private fun goOn(repeat: Int, hasNext: Boolean, again: Boolean = false): Pair<SongEnd, List<String>> {
        val calls = mutableListOf<String>()
        val player = player(calls, "getRepeatMode" to repeat, "hasNextMediaItem" to hasNext, "getCurrentMediaItemIndex" to 3)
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

    @Test fun aSongEnteredByASeekStillBeginsAtItsStart() {
        // the player goes to minute 40 of an episode, or comes back into a song while the next one is being read
        val place = 2_400_000_000L
        val entered = UsbSinkRules.beginsAtUs(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, place, 0)
        assertEquals(sentTo, UsbSinkRules.songStartUs(false, sentTo, sentTo + place, entered))
        val resumed = UsbSinkRules.beginsAtUs(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED, 5_000_000, place)
        assertEquals(sentTo, UsbSinkRules.songStartUs(false, sentTo, sentTo + place, resumed))
        // the player may still tell the end of the song before
        for (reason in listOf(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)) {
            assertEquals(0L, UsbSinkRules.beginsAtUs(reason, place, 240_000_000))
        }
    }

    @Test fun aSongGoesOnWhereTheDacWasLost() {
        val second = sentTo + 240_000_000
        assertEquals(120_000_000L, UsbSinkRules.brokeOffUs(true, null, second + 120_000_000, second))
        // the engine knows its own place, the clock may be behind
        assertEquals(120_000_000L, UsbSinkRules.brokeOffUs(true, 120_000_000, sentTo + 119_000_000, sentTo))
        assertEquals(0L, UsbSinkRules.brokeOffUs(true, null, second - 20_000, second))
    }

    @Test fun thePlayerIsSentBackEvenWhenItAlreadyShowsThatPlace() {
        fun goBack(seekable: Boolean) = mutableListOf<String>().also { UsbSinkRules.goBack(player(it, "isCurrentMediaItemSeekable" to seekable), 120_000_999) }
        // exoplayer does nothing for a seek to the millisecond it is at
        assertEquals(listOf("seekTo[120001]"), goBack(seekable = true))
        assertEquals(emptyList<String>(), goBack(seekable = false))
    }

    @Test fun aDacThatIsStillAwayInventsNoPlace() {
        // play was pressed once more, or the next song was set up: the clock still tells where the music broke off
        assertNull(UsbSinkRules.brokeOffUs(false, null, sentTo + 120_000_000, -1))
        assertNull(UsbSinkRules.brokeOffUs(false, 0, sentTo + 120_000_000, sentTo))
        // the player was just sent somewhere
        assertNull(UsbSinkRules.brokeOffUs(true, null, AudioSink.CURRENT_POSITION_NOT_SET, sentTo))
    }

    @Test fun theEngineNeverReachesTheStartOfTheSongThatWaits() {
        val next = sentTo + 30_000_000
        assertEquals(next - 1_000, UsbSinkRules.heardUs(next, next))
        assertEquals(sentTo + 5_000_000, UsbSinkRules.heardUs(sentTo + 5_000_000, next))
        assertEquals(next, UsbSinkRules.heardUs(next, C.TIME_UNSET))
    }

    @Test fun aWholeBufferGoesInWhileThereIsRoomAndGoesOnWhereItStopped() {
        for (frame in listOf(2, 3, 4, 6, 8)) {
            val input = ByteArray(3_000_000 / frame * frame) { (it * 73 + it / 251).toByte() }
            val buffer = java.nio.ByteBuffer.wrap(input)
            val taken = java.io.ByteArrayOutputStream()
            var visits = 0
            var room = 0
            while (!UsbSinkRules.feed(buffer, frame) { bite ->
                    if (room-- <= 0) return@feed false
                    assertEquals(0, bite.remaining() % frame)
                    taken.write(ByteArray(bite.remaining()).also(bite::get)); true
                }) { assertEquals(taken.size(), buffer.position()); room = 16; assertTrue(visits++ < 10) }
            assertArrayEquals(input, taken.toByteArray())
            assertFalse(buffer.hasRemaining())
            assertEquals("one visit fills the queue", 6, visits)
        }
    }

    @Test fun monoGoesToBothSides() {
        assertArrayEquals(floatArrayOf(0.5f, 0.5f, -1f, -1f), UsbSinkRules.stereo(floatArrayOf(0.5f, -1f)), 0f)
        assertArrayEquals(byteArrayOf(1, 2, 1, 2, 3, 4, 3, 4), UsbSinkRules.stereo(byteArrayOf(1, 2, 3, 4), 2))
        assertArrayEquals(byteArrayOf(1, 2, 3, 1, 2, 3, 4, 5, 6, 4, 5, 6), UsbSinkRules.stereo(byteArrayOf(1, 2, 3, 4, 5, 6), 3))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 1, 2, 3, 4), UsbSinkRules.stereo(byteArrayOf(1, 2, 3, 4), 4))
    }
}
