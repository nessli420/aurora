package com.aurora.music.data.remote

import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * A YouTube stream link points at one media server and names a second one holding the same file. Some of those servers
 * never answer on some networks, and all of a song's streams share theirs, so the song only plays from the second.
 */
class YouTubeServers(private val now: () -> Long = System::nanoTime) : Interceptor {
    // servers that didn't answer lately go last, so only the first song on one waits for it
    private val silent = ConcurrentHashMap<String, Long>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val backups = if (request.method == "GET" || request.method == "HEAD") backups(request.url) else emptyList()
        if (backups.isEmpty()) return chain.proceed(request)
        val order = (listOf(request.url) + backups).sortedBy { isSilent(it.host) }
        var failure: IOException? = null
        for ((i, url) in order.withIndex()) {
            val attempt = if (i == order.lastIndex) chain
                else chain.withConnectTimeout(if (chain.connectTimeoutMillis() in 1..CONNECT_MS) chain.connectTimeoutMillis() else CONNECT_MS, TimeUnit.MILLISECONDS)
            try {
                return attempt.proceed(if (url == request.url) request else request.newBuilder().url(url).build()).also { silent.remove(url.host) }
            } catch (e: IOException) {
                if (chain.call().isCanceled() || e is InterruptedIOException && e !is SocketTimeoutException) throw e
                failure?.let(e::addSuppressed)
                failure = e
                if (e !is UnknownHostException) silent[url.host] = now()
            }
        }
        // none of them answering says more about this network than about the servers
        order.forEach { silent.remove(it.host) }
        throw failure!!
    }

    private fun isSilent(host: String) = silent[host]?.let { now() - it < SILENT_NS } == true

    companion object {
        private const val CONNECT_MS = 2_500
        private const val SILENT_NS = 10 * 60_000_000_000L
        private val SERVER = Regex("rr?\\d+---(sn-[a-z0-9-]+)\\.googlevideo\\.com")

        fun isMedia(host: String?) = host != null && (host == "googlevideo.com" || host.endsWith(".googlevideo.com"))

        /** The same file on the other servers its link names. */
        fun backups(url: HttpUrl): List<HttpUrl> {
            val current = SERVER.matchEntire(url.host)?.groupValues?.get(1) ?: return emptyList()
            return url.queryParameter("mn").orEmpty().split(',').mapIndexedNotNull { i, name ->
                val number = url.queryParameter(if (i == 0) "mvi" else "fvip")?.toIntOrNull()
                if (name == current || number == null) return@mapIndexedNotNull null
                val host = "rr$number---$name.googlevideo.com"
                if (SERVER.matches(host)) url.newBuilder().host(host).build() else null
            }
        }

        /**
         * The first of a video's streams that opens, on the server that answered. Streams on a server that didn't are not
         * tried one by one; when that leaves none, this throws, as a fresh link often names other servers.
         * [whole] asks for all of it, as a player does: some links give their first bytes and refuse that.
         */
        fun firstOpen(http: Call.Factory, urls: List<String>, userAgent: String, whole: Boolean = false): String? {
            val dead = HashSet<String>()
            var failure: IOException? = null
            for (url in urls) {
                val target = url.toHttpUrlOrNull() ?: continue
                if (target.host in dead) continue
                try {
                    http.newCall(Request.Builder().url(target).header("Range", if (whole) "bytes=0-" else "bytes=0-0").header("User-Agent", userAgent).build()).execute().use {
                        if (it.isSuccessful) return if (it.request.url.host == target.host) url else it.request.url.toString()
                    }
                } catch (e: IOException) {
                    if (e is InterruptedIOException && e !is SocketTimeoutException) throw e
                    dead += target.host
                    failure = e
                }
            }
            failure?.let { throw it }
            return null
        }
    }
}
