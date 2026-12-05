package com.aurora.music.data.remote

import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.mergeNamespace
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/** Media URLs stored in queues and downloads carry an account selector. Only the actual HTTP request carries its key. */
class AudiobookshelfMediaAccess(private val accounts: () -> List<Session>) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        val account = url.queryParameter(MARKER) ?: return chain.proceed(request)
        val session = accounts().find { it.type == ServerType.AUDIOBOOKSHELF && mergeNamespace(it) == account }
        if (session == null || !matches(url, session) || request.method !in setOf("GET", "HEAD"))
            throw IOException("Audiobookshelf media is unavailable for this account")
        return chain.proceed(request.newBuilder().url(url.newBuilder().removeAllQueryParameters(MARKER).build())
            .header("Authorization", "Bearer ${session.token}").build())
    }

    private fun matches(url: HttpUrl, session: Session): Boolean {
        val base = session.server.toHttpUrlOrNull() ?: return false
        if (url.scheme != base.scheme || url.host != base.host || url.port != base.port ||
            url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        val prefix = base.pathSegments.dropLastWhile(String::isEmpty) + listOf("api", "items")
        if (url.pathSegments.take(prefix.size) != prefix) return false
        val path = url.pathSegments.drop(prefix.size)
        return path.all { it.isNotBlank() && '/' !in it && '\\' !in it } &&
            ((path.size == 2 && path[1] == "cover") || (path.size == 3 && path[1] == "file"))
    }

    companion object {
        const val MARKER = "aurora_abs"
        fun marked(url: String): Boolean = MARKER in url && url.toHttpUrlOrNull()?.queryParameter(MARKER) != null
    }
}
