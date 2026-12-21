package com.aurora.music.search

import com.aurora.music.data.remote.GeniusClient
import com.aurora.music.data.remote.GeniusLyricHit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

class GeniusLyricSearchTest {
    @Test fun hitsCarryTheLineThatMatched() {
        val body = """{"response":{"sections":[{"type":"lyric","hits":[
            {"highlights":[{"value":"[Chorus]\nPaper lanterns over the harbour\nMore"}],"result":{"title":"Lanterns","artist_names":"Mara Quinn","primary_artist":{"id":1,"name":"Mara Quinn"}}},
            {"highlights":[],"result":{"title":"No Line","artist_names":"Someone"}},
            {"result":null}]}]}}"""
        val asked = ArrayList<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            asked += chain.request().url.encodedPath + "?" + chain.request().url.queryParameter("q")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        assertEquals(listOf(GeniusLyricHit("Lanterns", "Mara Quinn", "Paper lanterns over the harbour"), GeniusLyricHit("No Line", "Someone", "")), GeniusClient(http).byLyrics("lanterns over"))
        assertEquals(listOf("/api/search/lyric?lanterns over"), asked)
    }
}
