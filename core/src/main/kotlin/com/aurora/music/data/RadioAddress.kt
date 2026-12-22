package com.aurora.music.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.IDN
import java.util.concurrent.TimeUnit

// in any case, with slashes missing, or twice after pasting behind one that was typed
private val WEB = Regex("^(https?):[/\\\\]*(?:(https?):(?![0-9])[/\\\\]*)*", RegexOption.IGNORE_CASE)
// a colon before a digit leads to a port, here and above
private val OTHER_SCHEME = Regex("^[a-z][a-z0-9+.-]*:(?![0-9])", RegexOption.IGNORE_CASE)
private val PLS_ENTRY = Regex("^File[0-9]+\\s*=\\s*", RegexOption.IGNORE_CASE)
private const val LIST_BYTES = 16L * 1024

// a station's address as people type or paste it, made one that plays. null for what can't be one
fun radioStreamUrl(typed: String): String? {
    val text = typed.trim()
    val web = WEB.find(text)
    val url = when {
        web != null -> web.groupValues.drop(1).last { it.isNotEmpty() }.lowercase() + "://" + text.substring(web.value.length)
        text.startsWith('/') || text.startsWith('\\') || OTHER_SCHEME.containsMatchIn(text) -> return null
        // http, as many stations have nothing else
        else -> "http://$text"
    }
    val parsed = url.toHttpUrlOrNull() ?: return null
    // the desktop decoder only finds радио.рф as xn--80aimyg.xn--p1ai
    return if (url.all { it in '!'..'~' }) url else parsed.toString()
}

fun customStation(name: String, address: String, tags: String): RadioStation? {
    val url = radioStreamUrl(address) ?: return null
    return RadioStation(
        // from the text as typed, like older versions did, so adding a station again replaces it
        uuid = "custom:${address.trim().hashCode()}",
        name = name.trim().ifBlank { IDN.toUnicode(url.toHttpUrl().host) },
        streamUrl = url,
        tags = tags,
        custom = true,
    )
}

// many stations link to a small .pls or .m3u file that names the stream, which a player takes for broken audio
fun isRadioList(url: String): Boolean =
    url.toHttpUrlOrNull()?.encodedPath?.let { it.endsWith(".pls", ignoreCase = true) || it.endsWith(".m3u", ignoreCase = true) } == true

// the stream behind a station's address: the first one its list names, or the address itself. blocks for the download
fun OkHttpClient.radioStream(url: String): String {
    if (!isRadioList(url)) return url
    val list = newBuilder().callTimeout(15, TimeUnit.SECONDS).build().newCall(Request.Builder().url(url).build()).execute().use { response ->
        // the player gets the same answer and says what is wrong
        if (!response.isSuccessful) return url
        val source = response.body!!.source()
        source.request(LIST_BYTES)
        source.buffer.readUtf8(minOf(source.buffer.size, LIST_BYTES))
    }
    return firstStream(list) ?: url
}

internal fun firstStream(list: String): String? {
    // hls under the older name, which is played as it is
    if ("#EXT-X-" in list) return null
    return list.removePrefix("\uFEFF").lineSequence().map { it.trim().replace(PLS_ENTRY, "") }
        .firstNotNullOfOrNull { line -> line.takeIf(WEB::containsMatchIn)?.let(::radioStreamUrl) }
}
