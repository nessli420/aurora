package com.aurora.music.explore

import com.aurora.music.data.LyricLine
import com.aurora.music.data.Lyrics
import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class SoundSpaceTest {
    private val rate = 44_100

    // a tone with a hit on every beat
    private fun heard(bpm: Int, volume: Double, noise: Double, tone: Double = 220.0, seconds: Int = 26): SoundMeter.Measured? {
        val meter = SoundMeter(rate, 2)
        val random = Random(7)
        val beat = rate * 60 / bpm
        val pcm = ShortArray(rate * 2)
        for (second in 0 until seconds) {
            for (i in 0 until rate) {
                val at = second * rate + i
                val hit = (1.0 - at % beat / (beat * 0.2)).coerceAtLeast(0.0)
                val value = volume * (0.5 * sin(2 * PI * tone * at / rate) + hit * 0.4 * random.nextDouble(-1.0, 1.0) + noise * random.nextDouble(-1.0, 1.0))
                pcm[i * 2] = (value.coerceIn(-1.0, 1.0) * 32767).toInt().toShort()
                pcm[i * 2 + 1] = pcm[i * 2]
            }
            meter.feed(pcm, pcm.size)
        }
        return meter.measure()
    }

    private val song = Song("1", "Song", "Someone", "", "", 200)
    private fun lyrics(vararg at: Int, synced: Boolean = true) = Lyrics(at.map { LyricLine(it, "a line of words") }, synced, "test")

    @Test fun loudAndBusyIsMoreEnergyThanSoftAndPlain() {
        val calm = soundTraits(heard(70, 0.1, 0.0)!!, song, null, 0)
        val wild = soundTraits(heard(150, 0.9, 0.5)!!, song, null, 0)
        assertTrue("${calm.energy} ${wild.energy}", calm.energy < 25 && wild.energy > 65)
        assertEquals(150.0, wild.bpm!!.toDouble(), 3.0)
    }

    @Test fun theSameKindOfSoundIsAlike() {
        val one = heard(120, 0.5, 0.05)!!.print
        val near = heard(124, 0.55, 0.05, tone = 247.0)!!.print
        val far = heard(120, 0.9, 0.6, tone = 1_760.0)!!.print
        assertEquals(1.0, sonicLikeness(one, one), 1e-6)
        assertTrue(sonicLikeness(one, near) > sonicLikeness(one, far) + 0.3)
    }

    @Test fun theLyricsSayHowMuchIsSung() {
        val sound = heard(100, 0.5, 0.1)!!
        fun vocals(words: Lyrics?, title: String = "Song") = soundTraits(sound, song.copy(title = title), words, 60_000).vocals
        val through = vocals(lyrics(*(0..190 step 4).toList().toIntArray()))!!
        val once = vocals(lyrics(64))!!
        val elsewhere = vocals(lyrics(5, 10, 15))!!
        assertTrue("$through $once $elsewhere", through > 85 && once in 5..30 && elsewhere < once)
        assertNull("nobody wrote anything down", vocals(null))
        assertEquals(1, vocals(null, "Song (Instrumental)"))
        assertTrue(vocals(lyrics(0, 0, 0, 0, 0, 0, 0, synced = false))!! > 60)
    }

    @Test fun aSnippetOrSilenceSaysNothing() {
        assertNull(heard(120, 0.5, 0.1, seconds = 6))
        assertNull(heard(120, 0.0, 0.0))
        assertNotNull(heard(120, 0.5, 0.1, seconds = 12))
    }
}
