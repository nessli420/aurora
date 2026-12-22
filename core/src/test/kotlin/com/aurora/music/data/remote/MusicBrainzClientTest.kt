package com.aurora.music.data.remote

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class MusicBrainzClientTest {
    private fun client(code: Int, body: () -> String) = MusicBrainzClient(OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("").body(body().toResponseBody()).build()
    }.build())
    private fun search(client: MusicBrainzClient) = runBlocking { client.search("Teardrop", "Massive Attack") }

    @Test fun anAnswerThatNeverCameIsNotAnUnknownSong() {
        assertThrows(Exception::class.java) { search(client(503) { """{"error":"Your requests are exceeding the allowable rate limit."}""" }) }
        assertThrows(IOException::class.java) { search(client(200) { throw IOException("no network") }) }
    }

    @Test fun findsASongAndSaysWhenThereIsNone() {
        val found = search(client(200) { """{"recordings":[{"title":"Teardrop","score":100,"artist-credit":[{"name":"Massive Attack"}],
            "releases":[{"id":"r1","title":"Mezzanine","date":"1998-04-20"}]}]}""" }).single()
        assertEquals(listOf("Teardrop", "Massive Attack", "Mezzanine", "1998"), listOf(found.title, found.artist, found.album, found.year))
        assertTrue(search(client(200) { """{"recordings":[]}""" }).isEmpty())
    }
}
