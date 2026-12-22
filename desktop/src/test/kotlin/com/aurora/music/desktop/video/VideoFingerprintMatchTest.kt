package com.aurora.music.desktop.video

import com.aurora.music.data.Chromaprint
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class VideoFingerprintMatchTest {
    @Test fun aLongIntroKeepsThePictureInTimeWithTheSong() {
        val song = IntArray(360) { Random(it + 3).nextInt() }
        val video = IntArray(525) { Random(it + 9000).nextInt() }
        song.forEachIndexed { i, value -> video[i + 162] = value xor 0x100100 }
        val plan = VideoFingerprintMatch.plan(VideoFingerprintMatch.anchors(song, video, Chromaprint.ITEM_MS))
        // 162 items of 1365 samples at 11025 hz
        assertEquals(20_057.0, plan!!.offsetAt(20_000).toDouble(), 1.0)
    }
}
