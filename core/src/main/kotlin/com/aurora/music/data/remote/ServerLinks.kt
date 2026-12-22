package com.aurora.music.data.remote

import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MergedBackend
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.artwork.ArtworkUrls
import com.aurora.music.data.sha256Hex
import com.aurora.music.foryou.MIX_COVER_PREFIX
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * A Subsonic, Jellyfin or Plex server wants the login inside the address of a cover or a song. Those addresses are saved,
 * published to other apps and exported, so they only name their account; the login is put in when Aurora opens them, and
 * is always the one that account has now.
 */
object ServerLinks {
    const val ACCOUNT = "aurora_account"

    // [media] limits both ways: a station's own api key stays in its address, and a login never goes to a page that changes something
    private enum class Kind(val type: ServerType, val login: Set<String>, media: String) {
        SUBSONIC(ServerType.SUBSONIC, setOf("u", "t", "s", "p"), "rest/(?:stream|download|getCoverArt|getAvatar)(?:\\.view)?"),
        JELLYFIN(ServerType.JELLYFIN, setOf("ApiKey", "api_key"), "(?:Audio/[^/]+/(?:stream|universal).*|Items/[^/]+/(?:Images/.+|Download|File)|Users/[^/]+/Images/.+)"),
        PLEX(ServerType.PLEX, setOf("X-Plex-Token"), "(?:library/(?!sections/[^/]+/refresh).+|playlists/.+|hubs/.+|music/:/transcode/.+|photo/:/transcode.*|:/resources/.+)");

        val path = Regex("(https?://[^/@]+(?:/.*)?)/$media")
    }

    private class Link(val kind: Kind, val server: String, val address: String, val parameters: List<String>, val rest: String) {
        fun value(name: String): String? = parameters.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }

        // in the same place, so a link gets its old text back with the login
        fun replace(names: Set<String>, by: String): String {
            val at = parameters.indexOfFirst { it.substringBefore('=') in names }
            return address + "?" + parameters.filterIndexed { i, it -> i == at || it.substringBefore('=') !in names }
                .mapIndexed { i, parameter -> if (i == at) by else parameter }.joinToString("&") + rest
        }
    }

    // no request ever carried a name and password typed into a server's address
    private val typedLogin = Regex("^(https?://)[^/]*@")

    /** What the links to [server] start with. */
    fun base(server: String): String = server.trimEnd('/').replace(typedLogin, "$1")

    private fun parse(text: String): Link? {
        val query = text.indexOf('?')
        if (query < 0 || !text.startsWith("http")) return null
        val address = text.substring(0, query).replace(typedLogin, "$1")
        for (kind in Kind.entries) {
            val server = kind.path.matchEntire(address)?.groupValues?.get(1) ?: continue
            val end = text.indexOf('#', query).let { if (it < 0) text.length else it }
            return Link(kind, server, address, text.substring(query + 1, end).split('&'), text.substring(end))
        }
        return null
    }

    // plex says nothing about its user, so its links go by the token they were made with
    private fun names(session: Session): List<String> = when (session.type) {
        ServerType.SUBSONIC -> listOf(session.username)
        ServerType.JELLYFIN -> listOf(session.userId, session.token)
        else -> listOf(session.token)
    }.map(::short)

    private fun short(name: String) = sha256Hex(name).take(12)

    private fun signedName(link: Link): String? = when (link.kind) {
        Kind.SUBSONIC -> if (link.value("t") == null && link.value("p") == null) null else link.value("u").orEmpty()
        Kind.JELLYFIN -> (link.value("ApiKey") ?: link.value("api_key"))?.let { token -> link.value("UserId") ?: token }
        Kind.PLEX -> link.value("X-Plex-Token")
    }

    /** What a link to [session]'s server carries where the login used to be. */
    fun account(session: Session): String = "$ACCOUNT=${names(session).first()}"

    /** Whether [link] belongs to one of these servers and can only be opened with a login. */
    fun needsLogin(link: String): Boolean = parse(link)?.let { it.value(ACCOUNT) != null || signedName(it) != null } == true

    // asked of every text in a saved queue or playlist, and those can hold tens of thousands of songs
    private val anyLogin = Regex("[?&](?:${Kind.entries.flatMap { it.login }.joinToString("|")})=")

    /** [link] as it may be saved, published or exported. Covers wrapped in an address of Aurora's own are cleaned inside. */
    fun withoutLogin(link: String): String = when {
        link.startsWith("content://") -> ArtworkUrls.withoutLogin(link)
        link.startsWith(MIX_COVER_PREFIX) -> link.indexOf('|').let { if (it < 0) link else link.substring(0, it + 1) + withoutLogin(link.substring(it + 1)) }
        !link.startsWith("http") || !anyLogin.containsMatchIn(link) -> link
        else -> parse(link)?.let { parsed -> signedName(parsed)?.let { parsed.replace(parsed.kind.login + ACCOUNT, "$ACCOUNT=${short(it)}") } } ?: link
    }

    /** For stores that hold covers and songs: links written by older versions lose their login as they are read. */
    val gson: Gson = Gson().getAdapter(String::class.java).let { text ->
        GsonBuilder().registerTypeAdapter(String::class.java, object : TypeAdapter<String>() {
            override fun read(reader: JsonReader): String? = text.read(reader)?.let(::withoutLogin)
            override fun write(writer: JsonWriter, value: String?) = text.write(writer, value)
        }).create()
    }

    /**
     * A setting on its way into a backup: a link, or a json text with links in it. Anything else comes back untouched. The
     * login in the address of a radio station is the one somebody typed there, so it only goes when [stations] says so.
     */
    fun withoutLogins(setting: String, stations: Boolean = true): String {
        val root = runCatching { JsonParser.parseString(setting) }.getOrNull() ?: return withoutLogin(setting)
        var changed = false
        fun clean(element: JsonElement): JsonElement = when {
            element is JsonObject -> element.apply { entrySet().forEach { if (stations || it.key != "streamUrl") it.setValue(clean(it.value)) } }
            element is JsonArray -> element.apply { for (i in 0 until size()) set(i, clean(get(i))) }
            element is JsonPrimitive && element.isString -> withoutLogin(element.asString).let { if (it == element.asString) element else JsonPrimitive(it).also { changed = true } }
            else -> element
        }
        val cleaned = clean(root)
        return if (changed) cleaned.toString() else setting
    }

    /**
     * [link] with the login its account has now, for opening it and nothing else. An account that is gone or was signed in
     * anew is stood in for by the last one used on the same server. Two people can share a plex server, and a plex sign-in
     * that no longer works stays in [saved], so there the accounts [inUse] come first.
     */
    fun withLogin(link: String, saved: List<Session>, inUse: List<Session> = emptyList()): String {
        val parsed = parse(withoutLogin(link)) ?: return link
        val name = parsed.value(ACCOUNT) ?: return link
        val using = accountsFor(parsed, inUse)
        val known = accountsFor(parsed, saved)
        val session = using.lastOrNull { name in names(it) }
            ?: known.lastOrNull { name in names(it) && (using.isEmpty() || it.type != ServerType.PLEX) }
            ?: using.lastOrNull() ?: known.lastOrNull() ?: return link
        return parsed.replace(setOf(ACCOUNT), when (parsed.kind) {
            Kind.SUBSONIC -> "u=${enc(session.username)}&t=${enc(session.token)}&s=${enc(session.salt)}"
            Kind.JELLYFIN -> "ApiKey=${enc(session.token)}"
            Kind.PLEX -> "X-Plex-Token=${enc(session.token)}"
        })
    }

    /** Which of [accounts] are on the server [link] leads to. */
    fun accountsFor(link: String, accounts: List<Session>): List<Session> = parse(link)?.let { accountsFor(it, accounts) }.orEmpty()

    private fun accountsFor(link: Link, accounts: List<Session>): List<Session> {
        val server = link.server.toHttpUrlOrNull() ?: return emptyList()
        return accounts.filter { it.type == link.kind.type && serves(it, server) }
    }

    private fun serves(session: Session, server: HttpUrl): Boolean {
        val own = SubsonicClient.normalizeServer(session.server).toHttpUrlOrNull() ?: return false
        return own.scheme == server.scheme && own.host == server.host && own.port == server.port &&
            own.encodedPath.trimEnd('/') == server.encodedPath.trimEnd('/')
    }

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")
}

/** The accounts [backend] plays from, every one of a merged library. */
fun sessionsOf(backend: MediaBackend?): List<Session> =
    (backend as? MergedBackend)?.sources?.map { it.session } ?: listOfNotNull(backend?.session)

/** Signs requests for [ServerLinks] on their way out, so no caller sees the login. */
class ServerMediaAccess(private val saved: suspend () -> List<Session>, private val inUse: () -> List<Session>) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val link = request.url.toString()
        val signed = if (request.method == "GET" || request.method == "HEAD") signed(link) else link
        return chain.proceed(if (signed == link) request else request.newBuilder().url(signed.toHttpUrlOrNull() ?: request.url).build())
    }

    /** For players and decoders that open an address themselves. Never keep, show or log the result. */
    fun signed(link: String): String = if (ServerLinks.needsLogin(link)) runBlocking { sign(link) } else link

    /** The same for many links at once. Reading the accounts takes a thread, and none is left for it when every one is held up in [signed]. */
    suspend fun sign(link: String): String = if (ServerLinks.needsLogin(link)) ServerLinks.withLogin(link, saved(), inUse()) else link
}
