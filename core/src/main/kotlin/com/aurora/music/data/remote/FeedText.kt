package com.aurora.music.data.remote

import okhttp3.ResponseBody
import java.nio.charset.Charset

// far beyond any real feed. the episodes that fit are still shown, and feeds start with the newest
private const val MAX_FEED_BYTES = 32L * 1024 * 1024

private val DECLARATION = Regex("<\\?xml[^>]*\\sencoding\\s*=\\s*[\"']([A-Za-z0-9._:-]+)[\"']")

// a podcast feed as text for an xml parser, however carelessly it was written
fun ResponseBody.feedText(limit: Long = MAX_FEED_BYTES): String {
    val source = source()
    source.request(limit)
    val bytes = source.buffer.readByteArray(minOf(source.buffer.size, limit))
    return repairXml(String(bytes, feedCharset(bytes, contentType()?.charset())))
}

// by the byte order mark, else what the server said, else what the feed says in its first line
internal fun feedCharset(bytes: ByteArray, header: Charset?): Charset {
    fun marked(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it] == mark[it].toByte() }
    if (marked(0xEF, 0xBB, 0xBF)) return Charsets.UTF_8
    if (marked(0xFE, 0xFF)) return Charsets.UTF_16BE
    if (marked(0xFF, 0xFE)) return Charsets.UTF_16LE
    if (header != null) return header
    val named = DECLARATION.find(String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1))
        ?.let { runCatching { Charset.forName(it.groupValues[1]) }.getOrNull() }
    // some feeds claim utf-16, which this line could not have been read in
    return named?.takeUnless { it.name().startsWith("UTF-") } ?: Charsets.UTF_8
}

// takes out what makes a parser refuse the whole feed: anything before the first tag, and characters xml can't hold
internal fun repairXml(text: String): String =
    text.substring(text.indexOf('<').coerceAtLeast(0)).replace("&nbsp;", "\u00A0").withoutForbiddenReferences().withoutForbidden()

private fun allowed(code: Int) = code == 0x9 || code == 0xA || code == 0xD || code in 0x20..0xD7FF || code in 0xE000..0xFFFD || code in 0x10000..0x10FFFF

// no regex: on android each of kotlin's matches copies the whole feed again, and there can be thousands
private fun String.withoutForbiddenReferences(): String {
    val kept = StringBuilder()
    var done = 0
    var at = indexOf("&#")
    while (at >= 0) {
        val number = substring(at + 2, minOf(length, at + 11)).substringBefore(';', "")
        val code = if (number.startsWith("x", ignoreCase = true)) number.drop(1).toIntOrNull(16) else number.toIntOrNull()
        if (code != null && !allowed(code)) {
            kept.append(this, done, at)
            // half an emoji, which is fine next to its other half
            if (code in 0xD800..0xDFFF) kept.append(code.toChar())
            done = at + number.length + 3
        }
        at = indexOf("&#", at + 2)
    }
    return if (done == 0) this else kept.append(this, done, length).toString()
}

private fun String.withoutForbidden(): String {
    var kept: StringBuilder? = null
    var at = 0
    while (at < length) {
        val code = codePointAt(at)
        val end = at + Character.charCount(code)
        if (allowed(code)) kept?.append(this, at, end)
        else if (kept == null) kept = StringBuilder(length).append(this, 0, at)
        at = end
    }
    return kept?.toString() ?: this
}
