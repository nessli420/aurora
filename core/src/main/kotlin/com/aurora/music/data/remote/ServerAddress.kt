package com.aurora.music.data.remote

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// an address as typed or pasted, apart from the scheme in front of it; with several in front the last one counts
data class ServerAddress(val scheme: String?, val host: String) {
    // the server's base address, empty while there is none
    val url: String get() {
        val plain = host.trimEnd('/')
        if (plain.isEmpty()) return ""
        val full = (scheme ?: "http://") + plain
        return full.toHttpUrlOrNull()?.toString()?.trimEnd('/') ?: full
    }

    companion object {
        private val SCHEMES = listOf("https://", "http://")

        fun of(typed: String): ServerAddress {
            var host = typed.trim()
            var scheme: String? = null
            while (true) {
                val found = SCHEMES.firstOrNull { host.startsWith(it, ignoreCase = true) } ?: return ServerAddress(scheme, host)
                scheme = found
                host = host.drop(found.length)
            }
        }
    }
}
