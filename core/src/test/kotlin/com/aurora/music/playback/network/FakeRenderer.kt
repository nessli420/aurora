package com.aurora.music.playback.network

import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.Closeable
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import javax.xml.parsers.DocumentBuilderFactory

/** what a renderer on the test's own network got: the http answer and the description that came with the address. */
class Fetched(val url: String, val headers: Map<String, String>, val bytes: ByteArray, val metadata: Element?) {
    private val res = metadata?.getElementsByTagName("res")?.item(0) as? Element
    val title: String = metadata?.getElementsByTagName("dc:title")?.item(0)?.textContent.orEmpty()
    fun res(name: String): String = res?.getAttribute(name).orEmpty()
    val contentType: String get() = headers.getValue("content-type")
    private fun number(at: Int, count: Int) = (0 until count).sumOf { (bytes[at + it].toInt() and 255) shl (8 * it) }
    val wave: Boolean get() = bytes.size > 44 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF"
    val rate: Int get() = if (wave) number(24, 4) else res("sampleFrequency").toIntOrNull() ?: 0
    val bits: Int get() = if (wave) number(34, 2) else res("bitsPerSample").toIntOrNull() ?: 0
    val durationMs: Long get() = if (wave) (bytes.size - 44L) * 1_000 / (rate * 2 * bits / 8) else
        res("duration").split(':').let { (it[0].toLong() * 3_600 + it[1].toLong() * 60) * 1_000 + (it[2].toDouble() * 1_000).toLong() }
}

/** how a renderer behaves. [plays] is about the file, [names] whether it says so at once or just stays silent. */
class Personality(
    val sink: String?,
    val next: Boolean = true,
    val acceptsNext: Boolean = next,
    // takes the next song, and then does nothing with it
    val usesNext: Boolean = acceptsNext,
    val plays: (Fetched) -> Boolean = { true },
    val names: Boolean = true,
    val delayMs: Long = 0,
    val saysTrack: Boolean = true,
    val clearsNext: Boolean = true,
    // never forgets a next song because it is told to
    val refusesEmpty: Boolean = false,
    // names the first song for ever, wherever it is asked
    val stuck: Boolean = false,
) {
    companion object {
        const val COMPLETE = "http-get:*:audio/L16;rate=44100;channels=2:DLNA.ORG_PN=LPCM,http-get:*:audio/L24;rate=44100;channels=2:*," +
            "http-get:*:audio/L24;rate=48000;channels=2:*,http-get:*:audio/L24;rate=96000;channels=2:*,http-get:*:audio/x-wav:*," +
            "http-get:*:audio/x-flac:*,http-get:*:audio/mpeg:DLNA.ORG_PN=MP3;DLNA.ORG_OP=01,http-get:*:audio/mp4:*"
        const val PLAIN = "http-get:*:audio/L16;rate=44100;channels=2:DLNA.ORG_PN=LPCM," +
            "http-get:*:audio/L16;rate=48000;channels=2:DLNA.ORG_PN=LPCM,http-get:*:audio/wav:*,http-get:*:audio/mpeg:*"
        fun complete() = Personality(COMPLETE)
        fun silent() = Personality("")
        fun plain() = Personality(PLAIN, plays = { it.bits <= 16 && it.rate <= 48_000 })
        fun withoutNext() = Personality(COMPLETE, next = false)
        fun refusingNext() = Personality(COMPLETE, next = true, acceptsNext = false)
        fun slow(delayMs: Long) = Personality(COMPLETE, delayMs = delayMs)
    }
}

/** a small DLNA renderer on this machine that fetches, checks and "plays" what it is given, by [clock]. */
class FakeRenderer(private val personality: Personality, private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) : Closeable {
    val commands = CopyOnWriteArrayList<String>()
    val heard = CopyOnWriteArrayList<Fetched>()
    // the silence between two songs, by the clock
    val gaps = CopyOnWriteArrayList<Long>()
    private var current: Fetched? = null
    private var next: Fetched? = null
    private var firstUrl = ""
    private var state = "NO_MEDIA_PRESENT"
    private var status = "OK"
    private var base = 0L
    private var since = 0L
    private var stoppedAt: Long? = null
    private val server = BoundedHttpServer(::answer).apply { start(InetAddress.getByName("127.0.0.1")) }
    val location = "http://127.0.0.1:${server.port}/description.xml"

    @get:Synchronized val playing: Fetched? get() { settle(); return current.takeIf { state == "PLAYING" } }
    @get:Synchronized val lined: Fetched? get() = next
    @get:Synchronized val positionMs: Long get() { settle(); return position() }
    /** the buttons on the renderer itself. */
    @Synchronized fun pressStop() { settle(); state = "STOPPED"; base = 0; stoppedAt = null; next = null }
    @Synchronized fun seekThere(positionMs: Long) { settle(); base = positionMs; since = clock() }
    fun count(action: String) = commands.count { it == action }

    private fun position() = base + if (state == "PLAYING") clock() - since else 0

    // goes on by itself when a song is over
    private fun settle() {
        while (state == "PLAYING") {
            val length = current?.durationMs ?: return
            val left = position() - length
            if (left < 0) return
            val following = next?.takeIf { personality.usesNext }
            if (following == null) { state = "STOPPED"; base = 0; stoppedAt = clock() - left; return }
            next = null
            current = following
            if (!personality.plays(following)) { state = "STOPPED"; status = "ERROR_OCCURRED"; base = 0; return }
            heard += following
            gaps += 0L
            base = left
            since = clock()
        }
    }

    private fun answer(request: HttpRequest): HttpResponse {
        if (personality.delayMs > 0) Thread.sleep(personality.delayMs)
        return when (request.path) {
            "/description.xml" -> xml(DESCRIPTION)
            "/transport.xml" -> xml(actions())
            else -> control(request)
        }
    }

    private fun actions() = "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><actionList>" +
        (listOf("SetAVTransportURI", "Play", "Stop") + if (personality.next) listOf("SetNextAVTransportURI") else emptyList())
            .joinToString("") { "<action><name>$it</name><argumentList><argument><name>InstanceID</name></argument></argumentList></action>" } +
        "</actionList></scpd>"

    @Synchronized private fun control(request: HttpRequest): HttpResponse {
        settle()
        val action = request.headers["soapaction"].orEmpty().substringAfter('#').trimEnd('"')
        val body = parse(request.body.toString(Charsets.UTF_8))
        fun text(tag: String) = body.getElementsByTagName(tag).item(0)?.textContent.orEmpty()
        commands += action
        val values = when (action) {
            "GetProtocolInfo" -> "<Source></Source><Sink>${personality.sink ?: return fault(501)}</Sink>"
            "SetAVTransportURI" -> {
                val song = fetch(text("CurrentURI"), text("CurrentURIMetaData")) ?: return fault(716)
                if (personality.names && !personality.plays(song)) return fault(714)
                current = song; firstUrl = song.url; state = "STOPPED"; status = "OK"; base = 0
                if (personality.clearsNext) next = null
                ""
            }
            "SetNextAVTransportURI" -> {
                if (!personality.acceptsNext) return fault(701)
                val uri = text("NextURI")
                if (uri.isEmpty() && personality.refusesEmpty) return fault(402)
                next = if (uri.isEmpty()) null else {
                    val song = fetch(uri, text("NextURIMetaData")) ?: return fault(716)
                    if (personality.names && !personality.plays(song)) return fault(714)
                    song
                }
                ""
            }
            "Play" -> {
                val song = current ?: return fault(702)
                if (!personality.plays(song)) { state = "STOPPED"; status = "ERROR_OCCURRED" }
                else if (state != "PLAYING") {
                    if (state == "STOPPED") { heard += song; stoppedAt?.let { gaps += clock() - it }; stoppedAt = null }
                    state = "PLAYING"; since = clock()
                }
                ""
            }
            "Pause" -> { base = position(); state = "PAUSED_PLAYBACK"; "" }
            "Stop" -> { state = "STOPPED"; base = 0; stoppedAt = null; if (personality.clearsNext) next = null; "" }
            "Seek" -> {
                val (hours, minutes, seconds) = text("Target").split(':').map(String::toLong)
                base = (hours * 3_600 + minutes * 60 + seconds) * 1_000; since = clock(); ""
            }
            "GetTransportInfo" -> "<CurrentTransportState>$state</CurrentTransportState><CurrentTransportStatus>$status</CurrentTransportStatus>"
            "GetPositionInfo" -> "<TrackDuration>${time(current?.durationMs ?: 0)}</TrackDuration>" +
                (if (personality.saysTrack && !personality.stuck) "<TrackURI>${current?.url.orEmpty()}</TrackURI>" else "<TrackURI>$firstUrl</TrackURI>") +
                "<RelTime>${time(position())}</RelTime>"
            "GetMediaInfo" -> "<CurrentURI>${if (personality.stuck) firstUrl else current?.url.orEmpty()}</CurrentURI><NextURI>${next?.url.orEmpty()}</NextURI>"
            "GetVolume" -> "<CurrentVolume>30</CurrentVolume>"
            else -> ""
        }
        return xml("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:${action}Response " +
            "xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">$values</u:${action}Response></s:Body></s:Envelope>")
    }

    /** as a careful renderer does: the headers first, then the end of the file, then all of it. */
    private fun fetch(url: String, didl: String): Fetched? = try {
        val head = get(url, "HEAD")
        val length = head.first.getValue("content-length").toInt()
        val tail = get(url, "GET", "bytes=${length / 2}-")
        val whole = get(url, "GET")
        check(whole.second.size == length && whole.second.copyOfRange(length / 2, length).contentEquals(tail.second)) { "The ranges don't fit together." }
        check(tail.first["content-range"] == "bytes ${length / 2}-${length - 1}/$length")
        Fetched(url, whole.first, whole.second, didl.takeIf(String::isNotBlank)?.let { parse(it).documentElement })
    } catch (_: java.io.IOException) { null }

    private fun get(url: String, method: String, range: String? = null): Pair<Map<String, String>, ByteArray> {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.setRequestProperty("getcontentFeatures.dlna.org", "1")
            connection.setRequestProperty("transferMode.dlna.org", if (range == null) "Streaming" else "Background")
            range?.let { connection.setRequestProperty("Range", it) }
            val bytes = if (method == "HEAD") { connection.responseCode; ByteArray(0) } else connection.inputStream.use { it.readBytes() }
            return connection.headerFields.filterKeys { it != null }.entries.associate { it.key.lowercase() to it.value.first() } to bytes
        } finally { connection.disconnect() }
    }

    private fun xml(text: String) = HttpResponse(200, mapOf("Content-Type" to "text/xml; charset=\"utf-8\""), text.toByteArray())
    private fun fault(code: Int) = HttpResponse(500, body = ("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><s:Fault>" +
        "<detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>$code</errorCode></UPnPError></detail></s:Fault></s:Body></s:Envelope>").toByteArray())
    private fun parse(xml: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(InputSource(StringReader(xml)))
    private fun time(ms: Long) = "%d:%02d:%02d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1_000 % 60)

    override fun close() = server.close()

    private companion object {
        val DESCRIPTION = "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device>" +
            "<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>Test renderer</friendlyName>" +
            "<UDN>uuid:fake</UDN><serviceList>" + listOf("AVTransport" to "transport", "RenderingControl" to "rendering", "ConnectionManager" to "connection")
            .joinToString("") { (type, path) -> "<service><serviceType>urn:schemas-upnp-org:service:$type:1</serviceType>" +
                "<SCPDURL>/$path.xml</SCPDURL><controlURL>/$path</controlURL></service>" } + "</serviceList></device></root>"
    }
}
