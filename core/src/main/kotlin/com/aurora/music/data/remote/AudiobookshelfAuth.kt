package com.aurora.music.data.remote

import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.MalformedURLException

object AudiobookshelfAuth {
    suspend fun connect(server: String, apiKey: String): Session {
        val base = server.trim().trimEnd('/').toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null }
            ?: throw MalformedURLException("Enter only the address of the server.")
        val key = apiKey.trim()
        require(key.isNotEmpty()) { "Enter an API key." }
        val normalized = base.toString().trimEnd('/')
        val user = AudiobookshelfClient.api("$normalized/".toHttpUrl(), key).authorize().obj("user")
        val id = user.string("id")
        val name = user.string("username")
        require(id.isNotBlank() && name.isNotBlank()) { "Invalid Audiobookshelf account response" }
        return Session(normalized, name, "", key, ServerType.AUDIOBOOKSHELF, userId = id)
    }
}
