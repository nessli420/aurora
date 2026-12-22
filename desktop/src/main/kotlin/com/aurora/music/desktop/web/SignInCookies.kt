package com.aurora.music.desktop.web

import com.aurora.music.data.ServerType
import kotlinx.coroutines.CompletableDeferred
import org.cef.callback.CefCookieVisitor
import org.cef.misc.BoolRef
import org.cef.network.CefCookie

// where a service's web sign-in leaves its cookies
internal fun cookieSites(type: ServerType): List<String> = when (type) {
    ServerType.YOUTUBE_MUSIC -> listOf("google.com", "youtube.com")
    ServerType.SPOTIFY -> listOf("spotify.com")
    ServerType.SOUNDCLOUD -> listOf("soundcloud.com")
    ServerType.APPLE_MUSIC -> listOf("apple.com")
    else -> emptyList()
}

// logins nobody needs once the sign-in window has read them, also when they only served to get into another service.
// spotify and soundcloud are missing because their hidden pages go on using theirs
internal val FINISHED_LOGINS = listOf("google.com", "youtube.com", "apple.com", "facebook.com", "discord.com")

// what soundcloud's bot check knows this browser by; it names no account
internal const val BOT_CHECK_COOKIE = "datadome"

internal fun belongsTo(domain: String, sites: Collection<String>): Boolean {
    val host = domain.removePrefix(".").lowercase()
    return sites.any { host == it || host.endsWith(".$it") }
}

// chromium only deletes host cookies when it is given an address, and logins mostly sit in domain cookies, so this looks at each one
internal class CookieSweep(private val sites: Collection<String>, private val keep: Set<String> = emptySet()) : CefCookieVisitor {
    val done = CompletableDeferred<Unit>()

    override fun visit(cookie: CefCookie, count: Int, total: Int, delete: BoolRef): Boolean {
        if (cookie.name !in keep && belongsTo(cookie.domain, sites)) delete.set(true)
        if (count >= total - 1) done.complete(Unit)
        return true
    }
}
