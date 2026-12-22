package com.aurora.music.data.remote

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class FeedTextTest {
    private fun feed(encoding: String?, title: String = "Käsekuchen für später") =
        "<?xml version=\"1.0\"${encoding?.let { " encoding=\"$it\"" }.orEmpty()}?><rss><title>$title</title></rss>"
    private fun read(bytes: ByteArray, type: String = "text/xml") = bytes.toResponseBody(type.toMediaType()).feedText()
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test fun lettersComeOutRightWhateverNamesTheEncoding() {
        for (name in listOf("ISO-8859-1", "windows-1252", "iso-8859-15")) {
            assertEquals("only the feed says it", feed(name), read(feed(name).toByteArray(Charset.forName(name))))
            assertEquals("only the server says it", feed(null), read(feed(null).toByteArray(Charset.forName(name)), "text/xml; charset=$name"))
        }
        assertEquals("the server knows better", feed("ISO-8859-1"), read(feed("ISO-8859-1").toByteArray(), "application/rss+xml; charset=utf-8"))
        assertEquals("nobody says it", feed(null), read(feed(null).toByteArray()))
        assertEquals("nobody knows it", feed("klingon-1"), read(feed("klingon-1").toByteArray()))
        // written by software that thinks in utf-16 and sends utf-8
        assertEquals(feed("utf-16"), read(feed("utf-16").toByteArray()))
    }

    @Test fun aByteOrderMarkDecidesAndIsNotPartOfTheText() {
        assertEquals(feed("ISO-8859-1"), read(bytes(0xEF, 0xBB, 0xBF) + feed("ISO-8859-1").toByteArray(), "text/xml; charset=ISO-8859-1"))
        assertEquals(feed("utf-16"), read(bytes(0xFF, 0xFE) + feed("utf-16").toByteArray(Charsets.UTF_16LE)))
        assertEquals(feed("utf-16"), read(bytes(0xFE, 0xFF) + feed("utf-16").toByteArray(Charsets.UTF_16BE)))
    }

    @Test fun whatNoParserAcceptsIsTakenOut() {
        assertEquals("<rss/>", repairXml("\r\n  <rss/>"))
        assertEquals("<rss/>", repairXml("\uFEFF\uFEFF<rss/>"))
        assertEquals("<a>bell and tab\t\r\n</a>", repairXml("<a>be\u0008ll\u0000 and tab\t\r\n\uFFFF</a>"))
        assertEquals("<a>bell</a>", repairXml("<a>be&#8;ll&#x0;&#X1f;&#xFFFE;</a>"))
        assertEquals("<a>one\u00A0two</a>", repairXml("<a>one&nbsp;two</a>"))
    }

    @Test fun everythingElseStaysAsItIs() {
        val feed = "<a b=\"1&amp;2\">Q&amp;A &#228; &#xE4; &#9; &#128512; \uD83D\uDE00 \u0085 &unknown; &# &#; &#8 <![CDATA[<b>Q&A</b>]]></a>&#"
        assertSame(feed, repairXml(feed))
        assertEquals("", repairXml(""))
        assertEquals("not a feed", repairXml("not a feed"))
    }

    @Test fun anEmojiWrittenAsTwoHalvesIsPutTogether() {
        assertEquals("<a>\uD83D\uDE00\uD83D\uDE00</a>", repairXml("<a>&#55357;&#56832;&#xD83D;&#xDE00;</a>"))
        assertEquals("a lone half goes", "<a>ab</a>", repairXml("<a>a&#55357;b&#56832;</a>"))
    }

    @Test fun aFeedWithoutAnEndIsCutOff() {
        var sent = 0L
        val endless = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long { sink.writeUtf8("<item/>"); sent += 7; return 7 }
            override fun timeout() = Timeout.NONE
            override fun close() = Unit
        }.buffer().asResponseBody("text/xml".toMediaType(), -1)
        assertEquals("<item/>".repeat(1_000), endless.feedText(limit = 7_000))
        assertTrue("$sent", sent < 20_000)
        assertEquals("<item/>", "<item/>".toResponseBody().feedText(limit = 7_000))
    }
}
