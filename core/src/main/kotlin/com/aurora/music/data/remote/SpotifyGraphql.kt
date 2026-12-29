package com.aurora.music.data.remote

import com.google.gson.JsonObject

// spotify's private web player api; the platform runs each query inside open.spotify.com itself
interface SpotifyGraphql {
    // the response's data object, throws SpotifyGraphqlException on http or query errors
    suspend fun query(operation: String, variables: JsonObject): JsonObject

    // spotify's own service host for what the query api lacks (playlist edits, lyrics); posts when a body is given
    suspend fun spclient(path: String, body: JsonObject? = null): JsonObject

    // hands spotify a jpeg and answers with the token a playlist takes it by
    suspend fun picture(jpeg: ByteArray): JsonObject = throw SpotifyGraphqlException("no pictures here")

    // real playback in a muted web player, so spotify records the plays aurora streams from youtube; only android has one
    val canMirror: Boolean get() = false
    suspend fun mirror(command: com.aurora.music.data.SpotifyMirrorCommand) {}
}

open class SpotifyGraphqlException(message: String, val status: Int = 0) : Exception(message)

// the page was restarted for a new token before this request got its answer; the next page can still give one
class SpotifyPageRestartedException : SpotifyGraphqlException("web player restarted")
