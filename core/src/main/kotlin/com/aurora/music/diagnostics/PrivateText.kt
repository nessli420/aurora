package com.aurora.music.diagnostics

/**
 * Takes out of a line what is nobody else's business: logins, addresses, file names and, unless asked for, titles.
 * [hidden] are values known to be private, such as the names and servers of the accounts.
 */
class PrivateText(hidden: Collection<String> = emptyList(), private val names: Boolean = false) {
    private val known: Regex? = hidden.map(String::trim).filter { it.length >= 3 }.distinct().sortedByDescending { it.length }
        .takeIf { it.isNotEmpty() }?.joinToString("|", "(?<![A-Za-z0-9])(?:", ")(?![A-Za-z0-9])") { Regex.escape(it) }?.toRegex(RegexOption.IGNORE_CASE)

    fun clean(text: String): String {
        var out = if (names) text else NAME.replace(text, "[name]")
        // before anything is cut to pieces that no longer look like what they were
        known?.let { out = it.replace(out, "[hidden]") }
        out = JWT.replace(out, "[token]")
        out = URL.replace(out) { address(it.value) }
        out = EMAIL.replace(out, "[email]")
        out = METABRAINZ.replace(out, "[token]")
        out = ANSWER.replace(out, "$1[secret]")
        out = BEARER.replace(out, "$1 [secret]")
        out = SECRET.replace(out, "$1$2[secret]")
        out = PATH.replace(out) { file(it.value) }
        out = HOST.replace(out) { if (knownHost(it.groupValues[2]) != null) it.value else it.groupValues[1] + "[server]" }
        out = IPV4.replace(out, "[address]")
        out = IPV6.replace(out, "[address]")
        out = OPAQUE.replace(out, "[id]")
        return if (names) out.replace('‹', '“').replace('›', '”') else out
    }

    companion object {
        private val NAME = Regex("‹[^›]*›")
        private val JWT = Regex("""\beyJ[\w-]+\.[\w-]+(?:\.[\w-]*)?""")
        private val URL = Regex("""\b[A-Za-z][A-Za-z0-9+.-]{1,24}://(?!\[server])(?:\[[0-9A-Fa-f:.]+])?[^\s"'<>)\]}]*""")
        private val EMAIL = Regex("""[\w.+-]+@[\w-]+(?:\.[\w-]+)+""")
        private val BEARER = Regex("""(?i)\b(bearer|basic|oauth)\s+(?!\[)[A-Za-z0-9._~+/=-]{8,}""")
        private val METABRAINZ = Regex("""\bmeb[a-z]_[A-Za-z0-9]+""")
        // what a sign-in page hands back, and what goes with it
        private val ANSWER = Regex("""(?i)([?&](?:code|state)=|\b(?:client_?id|code_verifier)"?\s*[=:]\s*"?)(?!\[)[^\s,;&"'}\])]+""")
        private val SECRET = Regex(
            """(?i)\b([\w-]*(?:token|api_?key|passw(?:or)?d|secret|authorization|cookie|signature|username|user_?id|user))("?\s*[=:]\s*"?)(?!\[)[^\s,;&"'}\])]+""")
        private val PATH = Regex("""(?:\b[A-Za-z]:[\\/]|\\\\[\w.-]+\\|(?<![\w.\]])/(?:storage|sdcard|data|home|Users|mnt|media|Volumes|run|tmp|var|private|root)/)[^\n:*?"<>|]*""")
        private val HOST = Regex("""(?i)(\bhost\s+"|\bhostname\s+"?|\bconnect to\s+/?)([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*)(?!\S*\()""")
        private val IPV4 = Regex("""(?<![\w.])\d{1,3}(?:\.\d{1,3}){3}(?![\w.]*\w)""")
        private val IPV6 = Regex("""(?i)(?<![\w:])(?:[0-9a-f]{0,4}:){3,7}[0-9a-f]{1,4}(?![\w:])""")
        private val OPAQUE = Regex("""(?<![\w-])(?=[\w-]*\d)[A-Za-z0-9_-]{24,}(?![\w-])""")
        private val ENDING = Regex("""\.[A-Za-z0-9]{2,5}$""")

        // services everybody uses say nothing about anybody, an own server does
        private val SERVICES = listOf("googlevideo.com", "youtube.com", "youtu.be", "ytimg.com", "googleapis.com", "google.com", "googleusercontent.com", "ggpht.com",
            "spotify.com", "spotifycdn.com", "scdn.co", "soundcloud.com", "sndcdn.com", "apple.com", "mzstatic.com", "plex.tv", "deezer.com", "dzcdn.net",
            "last.fm", "audioscrobbler.com", "listenbrainz.org", "musicbrainz.org", "metabrainz.org", "coverartarchive.org", "archive.org", "acoustid.org", "lrclib.net", "genius.com",
            "github.com", "githubusercontent.com", "discord.com", "discord.gg", "discordapp.net", "discordapp.com", "radio-browser.info", "imgur.com", "squig.link", "huggingface.co")

        // the words of the services' own addresses; anything else in one can be a title, a name or an id
        private val WORDS = ("rest api v1 v2 v3 v4 v5 ws youtubei player next browse search guide music videoplayback watch embed get_search_suggestions " +
            "Items Users Audio Videos Sessions Playing Progress Stopped Ping System Info Public Search Hints Artists Albums Playlists Genres Views Resume Images Primary " +
            "Lyrics InstantMix universal stream Capabilities Full AuthenticateByName QuickConnect FavoriteItems PlayedItems " +
            "library sections metadata parts file all hubs photo transcode music start identity playlists resources pins children allLeaves playQueues status " +
            "login logout authorize libraries items me play session sync local progress collections authors series cover hls ping healthcheck " +
            "tracks track albums album artists artist users user likes streams resolve recommendations audio-features token oauth2 oauth revoke userinfo connect tracks related " +
            "2.0 1 ws recording release release-group front lookup get releases repos latest download gateway image json stations").split(' ').toHashSet()

        /** The service behind [host] without what only stands for one machine of it, null for a server of somebody's own. */
        internal fun knownHost(host: String): String? {
            val name = host.lowercase()
            val service = SERVICES.firstOrNull { name == it || name.endsWith(".$it") } ?: return null
            val part = name.removeSuffix(service).removeSuffix(".")
            return if (part.isEmpty() || part.length <= 20 && part.all { it in 'a'..'z' || it == '.' }) name else "*.$service"
        }

        /** An address by its service and the known words of its path; never a query. */
        fun address(url: String): String {
            val scheme = url.substringBefore("://")
            val rest = url.substringAfter("://").substringBefore('?').substringBefore('#')
            if (scheme.lowercase() !in setOf("http", "https", "ws", "wss")) return "$scheme://…"
            val host = rest.substringBefore('/').substringAfterLast('@').let { if (it.startsWith('[')) it else it.substringBefore(':') }
            return "$scheme://${knownHost(host) ?: "[server]"}${path(rest.substringAfter('/', ""))}"
        }

        internal fun path(path: String): String = path.split('/').filter { it.isNotEmpty() }.map { if (it in WORDS || it.endsWith(".view") && it.length < 32) it else "…" }
            .fold(emptyList<String>()) { shown, part -> if (part == "…" && shown.lastOrNull() == "…") shown else shown + part }
            .joinToString("") { "/$it" }

        private fun file(path: String): String = "[file]" + ENDING.find(path.trimEnd().trimEnd(')', '.', ','))?.value.orEmpty()
    }
}
