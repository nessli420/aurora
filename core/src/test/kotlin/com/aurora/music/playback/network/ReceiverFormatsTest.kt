package com.aurora.music.playback.network

import org.junit.Assert.*
import org.junit.Test

class ReceiverFormatsTest {
    private fun formats(list: String, memory: ReceiverMemory = ReceiverMemory()) = ReceiverFormats(DlnaClient.parseProtocols(list), memory)
    private fun flac(rate: Int, bits: Int) = SharedAudio("audio/flac", rate, bits, 2, original = true)
    private fun PcmForm.short() = "$mimeType $sampleRate/$bits"
    private val song = 4 * 60_000L

    @Test fun theSongsOwnFileGoesOutUnderTheNameTheReceiverKnows() {
        val formats = formats("http-get:*:audio/x-m4a:*,http-get:*:audio/x-flac:*,http-get:*:audio/x-wav:*")
        assertEquals("audio/x-m4a", formats.original(SharedAudio("audio/mp4", 44_100, 0, 2, original = true)))
        assertEquals("audio/x-flac", formats.original(flac(96_000, 24)))
        assertEquals("audio/x-wav", formats.original(SharedAudio("audio/wav", 44_100, 16, 2, original = true)))
        assertNull("another format is never passed off as one of them", formats.original(SharedAudio("audio/ogg", 48_000, 0, 2, original = true)))
        assertNull("float has the name of a wav, and hardly a speaker plays it", formats.original(SharedAudio("audio/wav", 44_100, 32, 2, original = true)))
        assertNull(ReceiverFormats(DlnaClient.parseProtocols("http-get:*:audio/wav:*"), originals = false)
            .original(SharedAudio("audio/wav", 44_100, 16, 2, original = true)))
    }

    @Test fun aListAsRealSpeakersSendItIsStillRead() {
        val messy = "\n http-get:*:AUDIO/X-FLAC:DLNA.ORG_OP=01\\,DLNA.ORG_CI=0,, HTTP-GET:*:audio/L24; rate=96000; channels=2:*\r\n," +
            "http-get:*:audio/mp4;codecs=\"mp4a.40.2\":DLNA.ORG_PN=AAC_ISO,DLNA.ORG_OP=11,http-get:*:audio/wav,garbage,:::," +
            "rtsp-rtp-udp:*:audio/ogg:*,xbmc-get:*:audio/ogg:*,http-get:*:audio/L16;rate=44100;channels=1:*,"
        val formats = formats(messy)
        assertEquals("audio/x-flac", formats.original(flac(192_000, 24)))
        assertEquals("a codec in the list says nothing about the fit", "audio/mp4", formats.original(SharedAudio("audio/mp4", 44_100, 0, 2, original = true)))
        assertNull("only over protocols that aren't ours", formats.original(SharedAudio("audio/ogg", 48_000, 0, 2, original = true)))
        assertEquals("audio/wav 96000/24", formats.pcm(96_000, 24, song).short())
        val several = List(300) { "http-get:*:image/x-$it:*" }.joinToString(",") + ",http-get:*:audio/flac:*"
        assertEquals("audio/flac", formats(several).original(flac(44_100, 16)))
    }

    @Test fun aReceiverThatSaysNothingGetsWhatEveryReceiverGot() {
        for (list in listOf("", " ", "garbage", "http-get:*:audio/mpeg:*", "http-get:*:video/mp4:*")) {
            val formats = formats(list)
            assertEquals(list, "audio/wav 48000/16", formats.pcm(96_000, 24, song).short())
            assertEquals(list, "audio/wav 48000/16", formats.pcm(44_100, 16, song).short())
            assertNull(list, formats.original(flac(44_100, 16)))
            assertFalse("nothing simpler is left", formats.refuse(PcmForm.SAFE.audio, certain = true))
        }
    }

    @Test fun aWavKeepsTheRateAndDepthTheReceiverGivesASignFor() {
        val plain = formats("http-get:*:audio/wav:*")
        assertEquals("nothing tells that 24 bits work", "audio/wav 44100/16", plain.pcm(44_100, 24, song).short())
        assertEquals("audio/wav 48000/16", plain.pcm(96_000, 24, song).short())
        assertEquals("audio/wav 44100/16", plain.pcm(88_200, 24, song).short())
        val rated = formats("http-get:*:audio/wav:*,http-get:*:audio/flac:*,http-get:*:audio/L24;rate=44100;channels=2:*,http-get:*:audio/L24;rate=96000;channels=2:*")
        assertEquals("audio/wav 44100/24", rated.pcm(44_100, 24, song).short())
        assertEquals("audio/wav 96000/24", rated.pcm(192_000, 24, song).short())
        assertEquals("88.2 isn't in its list, half of that is", "audio/wav 44100/24", rated.pcm(88_200, 24, song).short())
        assertEquals("audio/wav 44100/16", rated.pcm(44_100, 16, song).short())
        val flac = formats("http-get:*:audio/x-wav:*,http-get:*:audio/flac:*,http-get:*:audio/L16;rate=44100;channels=2:*")
        assertEquals("audio/x-wav 192000/24", flac.pcm(192_000, 24, song).short())
        assertEquals("audio/x-wav 176400/16", flac.pcm(176_400, 16, song).short())
        val sixteen = formats("http-get:*:audio/wav:*,http-get:*:audio/L16;rate=96000;channels=2:*")
        assertEquals("audio/wav 96000/16", sixteen.pcm(96_000, 24, song).short())
        for (rate in listOf(8_000, 16_000, 24_000, 32_000, 50_000)) assertEquals(48_000, rated.pcm(rate, 24, song).sampleRate)
        assertEquals(44_100, rated.pcm(22_050, 24, song).sampleRate)
        val anything = formats("http-get:*:*:*")
        assertEquals("audio/wav 192000/24", anything.pcm(192_000, 24, song).short())
        assertEquals("audio/flac", anything.original(flac(192_000, 24)))
    }

    @Test fun aReceiverWithoutWavGetsBareSamples() {
        val formats = formats("http-get:*:audio/L16;rate=44100;channels=2:*,http-get:*:audio/L16;rate=48000;channels=2:*,http-get:*:audio/mpeg:*")
        val form = formats.pcm(44_100, 24, song)
        assertEquals("audio/L16;rate=44100;channels=2 44100/16", form.short())
        assertTrue(form.raw)
        assertEquals("audio/L16", form.audio.mimeType)
        assertEquals("audio/L16;rate=48000;channels=2 48000/16", formats.pcm(96_000, 24, song).short())
        assertFalse(formats.refuse(formats.simplest.audio, certain = true))
    }

    @Test fun aLongSongGetsASmallerFormInsteadOfTooLargeAFile() {
        val formats = formats("http-get:*:audio/wav:*,http-get:*:audio/L24:*")
        // 512 MB hold 466 s of 192 kHz and 24 bits, 932 s of half of that and 1864 s of a quarter
        assertEquals("audio/wav 192000/24", formats.pcm(192_000, 24, 460_000).short())
        assertEquals("audio/wav 96000/24", formats.pcm(192_000, 24, 470_000).short())
        assertEquals("audio/wav 48000/24", formats.pcm(192_000, 24, 940_000).short())
        assertEquals("audio/wav 48000/16", formats.pcm(192_000, 24, 1_900_000).short())
        assertEquals("audio/wav 44100/16", formats.pcm(44_100, 24, 2_100_000).short())
    }

    @Test fun aRefusalHoldsForAsMuchAndMoreButNotForLess() {
        val memory = ReceiverMemory()
        val formats = formats("http-get:*:audio/wav:*,http-get:*:audio/flac:*", memory)
        assertTrue(formats.refuse(flac(192_000, 24), certain = true))
        assertNull(formats.original(flac(192_000, 24)))
        assertEquals("audio/flac", formats.original(flac(96_000, 24)))
        assertTrue(formats.refuse(SharedAudio("audio/wav", 96_000, 24, 2), certain = true))
        assertEquals("audio/wav 48000/24", formats.pcm(96_000, 24, song).short())
        assertEquals("audio/wav 48000/24", formats.pcm(192_000, 24, song).short())
        assertTrue(formats.refuse(SharedAudio("audio/wav", 44_100, 24, 2), certain = true))
        assertEquals("audio/wav 48000/16", formats.pcm(192_000, 24, song).short())
        assertEquals("audio/wav 44100/16", formats.pcm(44_100, 24, song).short())
        assertEquals("the next connection to it knows as well", "audio/wav 44100/16", formats("http-get:*:audio/wav:*,http-get:*:audio/flac:*", memory).pcm(44_100, 24, song).short())
    }

    @Test fun aSilentFailureOnlyCountsOnceSomethingSimplerPlays() {
        val memory = ReceiverMemory()
        val formats = formats("http-get:*:audio/flac:*,http-get:*:audio/wav:*", memory)
        formats.refuse(flac(44_100, 16), certain = false)
        assertNull("not again for this song", formats.original(flac(44_100, 16)))
        memory.forgive()
        assertEquals("it was the song", "audio/flac", formats.original(flac(44_100, 16)))
        formats.refuse(flac(44_100, 16), certain = false)
        memory.confirm(PcmForm(44_100, 16, "audio/wav").audio)
        memory.forgive()
        assertNull("it was the format", formats.original(flac(44_100, 16)))
        val known = ReceiverMemory().apply { confirm(flac(44_100, 16)) }
        known.refuse(flac(44_100, 16), certain = false)
        assertTrue("a broken song goes out in another form", flac(44_100, 16) in known)
        known.confirm(PcmForm.SAFE.audio)
        assertFalse("but the next flac is a flac again", flac(44_100, 16) in known)
        assertSame(ReceiverMemory.of("uuid:test-one"), ReceiverMemory.of("uuid:test-one"))
        assertNotSame(ReceiverMemory.of("uuid:test-one"), ReceiverMemory.of("uuid:test-two"))
    }
}
