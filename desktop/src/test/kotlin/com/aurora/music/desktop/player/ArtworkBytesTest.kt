package com.aurora.music.desktop.player

import com.aurora.music.data.ArtistSeparators
import com.aurora.music.data.artwork.ArtworkRepository
import com.aurora.music.desktop.platform.SkiaArtworkImages
import com.aurora.music.desktop.platform.openDesktopUri
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArtworkBytesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun aPictureTooLargeToBeACoverIsLeftOut() {
        val repository = ArtworkRepository(temp.newFolder(), ::openDesktopUri, SkiaArtworkImages, offline = { true },
            enabled = { false }, separators = { ArtistSeparators() })
        val http = OkHttpClient()
        val cover = ByteArray(200_000) { it.toByte() }
        MockWebServer().use { server ->
            // a station's answer needn't say how long it is
            server.enqueue(MockResponse().setChunkedBody(Buffer().write(cover), 16_384))
            server.enqueue(MockResponse().setChunkedBody(Buffer().write(ByteArray(9 * 1024 * 1024)), 65_536))
            server.enqueue(MockResponse().setResponseCode(404).setBody("no such picture"))
            server.start()
            fun load() = runBlocking { artworkBytes(server.url("/cover").toString(), http, repository) }
            assertArrayEquals(cover, load())
            assertNull(load())
            assertNull(load())
        }
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }
}
