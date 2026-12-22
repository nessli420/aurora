package com.aurora.music.data

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioDecoderDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val rate = 44_100
    private val album = File(context.cacheDir, "qa-cue-album.wav")

    @After fun clean() { album.delete() }

    // three seconds, each with a level of its own
    private fun write() {
        val data = ByteBuffer.allocate(44 + rate * 3 * 2).order(ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(36 + rate * 3 * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(rate * 3 * 2)
        repeat(rate * 3) { data.putShort(((it / rate + 1) * 1000).toShort()) }
        album.writeBytes(data.array())
    }

    private fun decode(url: String): List<Int> {
        val out = ArrayList<Int>()
        assertTrue(AudioDecoder.decode(url, { r, channels -> assertEquals(rate, r); assertEquals(1, channels) },
            { pcm, length -> for (i in 0 until length) out += pcm[i].toInt() }, context = context))
        return out
    }

    @Test fun aCueTrackIsOnlyItsOwnPartOfTheAlbumFile() {
        write()
        val source = Uri.fromFile(album).toString()
        fun levels(samples: List<Int>) = samples.drop(4).dropLast(4).distinct()
        val second = decode(CueClip(source, 1_000, 2_000).url)
        assertEquals(rate.toDouble(), second.size.toDouble(), 4.0)
        assertEquals(listOf(2000), levels(second))
        val last = decode(CueClip(source, 2_000, null).url)
        assertEquals(rate.toDouble(), last.size.toDouble(), 4.0)
        assertEquals(listOf(3000), levels(last))
        assertEquals(rate * 3, decode(source).size)
    }
}
