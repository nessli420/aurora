package com.aurora.music.data

import android.webkit.CookieManager

/** Where a service's web sign-in leaves its login in the app's browser. */
internal enum class WebLogin(val type: ServerType, private val hosts: List<String>, private val domain: String) {
    SOUNDCLOUD(ServerType.SOUNDCLOUD, listOf("soundcloud.com", "m.soundcloud.com", "secure.soundcloud.com", "api-auth.soundcloud.com"), ".soundcloud.com"),
    APPLE_MUSIC(ServerType.APPLE_MUSIC, listOf("music.apple.com", "authorize.music.apple.com", "idmsa.apple.com", "apple.com"), ".apple.com");

    /** Leaves other embedded sign-ins (such as Google for YouTube Music) alone. Main thread. */
    fun clear(keep: Set<String> = emptySet(), onCleared: () -> Unit = {}) {
        val cookies = CookieManager.getInstance()
        val operations = hosts.flatMap { host ->
            cookies.getCookie("https://$host").orEmpty().split(';').mapNotNull { part ->
                part.substringBefore('=').trim().takeIf { it.isNotEmpty() && it !in keep }
            }.flatMap { name ->
                val expired = "$name=; Path=/; Max-Age=0; Secure"
                listOf("https://$host" to expired, "https://$host" to "$expired; Domain=$domain")
            }
        }
        if (operations.isEmpty()) { onCleared(); return }
        var pending = operations.size
        operations.forEach { (url, value) -> cookies.setCookie(url, value) { if (--pending == 0) { cookies.flush(); onCleared() } } }
    }

    companion object {
        // what soundcloud's bot check knows this browser by; it names no account
        const val BOT_CHECK_COOKIE = "datadome"

        fun of(type: ServerType): WebLogin? = entries.firstOrNull { it.type == type }
    }
}
