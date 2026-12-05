package com.aurora.music.data.remote

import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import okhttp3.HttpUrl.Companion.toHttpUrl

object AudiobookshelfAuth {
    suspend fun connect(server: String, apiKey: String): Session {
        val base = server.trim().trimEnd('/').toHttpUrl()
        require(base.username.isEmpty() && base.password.isEmpty() && base.query == null && base.fragment == null)
        val key = apiKey.trim()
        require(key.isNotEmpty())
        val normalized = base.toString().trimEnd('/')
        val user = AudiobookshelfClient.api("$normalized/".toHttpUrl(), key).authorize().obj("user")
        val id = user.string("id")
        val name = user.string("username")
        require(id.isNotBlank() && name.isNotBlank()) { "Invalid Audiobookshelf account response" }
        return Session(normalized, name, "", key, ServerType.AUDIOBOOKSHELF, userId = id)
    }
}
