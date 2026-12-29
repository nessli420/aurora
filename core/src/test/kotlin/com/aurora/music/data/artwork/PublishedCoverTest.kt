package com.aurora.music.data.artwork

import com.aurora.music.data.ArtistSeparators
import com.aurora.music.foryou.MIX_COVER_PREFIX
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileNotFoundException
import java.util.Base64
import java.util.concurrent.TimeUnit

class PublishedCoverTest {
    @get:Rule val temp = TemporaryFolder()

    // every picture passes for navidrome's own placeholder, which only a looked-up album cover may be swapped for
    private object Placeholders : ArtworkImages {
        override fun size(bytes: ByteArray): Pair<Int, Int> = 1 to 1
        override fun isPlaceholder(bytes: ByteArray) = true
    }

    private fun repository(offline: () -> Boolean = { false }, open: (String) -> java.io.InputStream? = { error("not a local cover") }) = ArtworkRepository(temp.root, open, Placeholders,
        offline = offline, enabled = { true }, separators = { ArtistSeparators() },
        client = CoverArtClient(OkHttpClient.Builder().addInterceptor { error("no lookup without an artist") }.build(), beforeRequest = {}), http = OkHttpClient())

    @Test fun webCoversGetAnAddressOnlyAuroraOpensAndComeBackFromIt() {
        for (cover in listOf("https://i.example/a.jpg?w=1&h=2", "http://nas.local:4533/rest/getCoverArt.view?id=1&aurora_account=abc", "https://books.example/api/items/1/cover?aurora_abs=x")) {
            val published = ArtworkUrls.published(cover)
            assertTrue(published, published.startsWith("content://${ArtworkUrls.AUTHORITY}/v2/"))
            assertTrue(ArtworkUrls.isArtwork(published))
            assertEquals(published, ArtworkUrls.published(published))
            assertEquals(cover, ArtworkUrls.original(published))
            assertEquals(cover, ArtworkUrls.decode(published)!!.original)
            assertEquals(cover, com.aurora.music.data.remote.ServerLinks.withoutLogin(published))
        }
        val looked = ArtworkUrls.cover("", "Artist", "Album")
        for (cover in listOf("", looked, "content://media/external/audio/albumart/1", "file:///data/cover.jpg", "android.resource://com.aurora.music/1")) {
            assertEquals(cover, ArtworkUrls.published(cover))
            assertEquals(cover, ArtworkUrls.original(cover))
        }
        assertEquals("https://i.example/a.jpg", ArtworkUrls.original(ArtworkUrls.published("${MIX_COVER_PREFIX}daily|https://i.example/a.jpg")))
        assertEquals("", ArtworkUrls.published("${MIX_COVER_PREFIX}daily"))
    }

    @Test fun nothingPublishedHoldsALogin() {
        val signed = "https://music.example/rest/getCoverArt.view?id=1&u=alice&t=SECRET&s=SECRET&v=1&c=Aurora&f=json"
        for (cover in listOf(signed, ArtworkUrls.subsonicCover(signed, "Artist", "Album"), "$MIX_COVER_PREFIX|$signed",
            "https://jelly.example/Items/1/Images/Primary?ApiKey=SECRET", "https://plex.example/library/metadata/1/thumb/2?X-Plex-Token=SECRET", "https://alice:SECRET@music.example/a.jpg")) {
            val published = ArtworkUrls.published(cover)
            val inside = published + String(Base64.getUrlDecoder().decode(published.substringAfterLast('/')))
            assertFalse(inside, "SECRET" in inside || "alice" in inside)
        }
    }

    @Test fun onlyWebCoversOpenThroughThatAddress() {
        fun address(link: String) = "content://${ArtworkUrls.AUTHORITY}/v2/" + Base64.getUrlEncoder().withoutPadding().encodeToString(link.toByteArray())
        for (link in listOf("file:///data/data/com.aurora.music/files/queue_state.json", "content://media/external/audio/albumart/1", "https://alice:key@host/a.jpg", ""))
            assertNull(link, ArtworkUrls.decode(address(link)))
        assertNull(ArtworkUrls.decode("content://${ArtworkUrls.AUTHORITY}/v2/%%%"))
        val name = "a".repeat(64)
        for (link in listOf("file:///data/files/playlist_covers/../$name.jpg", "file:///data/files/playlist_covers/$name.json", "file:///data/files/$name.jpg", "file:///data/playlist_covers/a/$name.jpg"))
            assertNull(link, ArtworkUrls.decode(address(link)))
    }

    @Test fun anotherAppCanReadTheCoverOfAPlaylist() = runBlocking {
        val cover = "file:///data/user/0/com.aurora.music.debug/files/playlist_covers/${"0f".repeat(32)}.jpg"
        val published = ArtworkUrls.published(cover)
        assertTrue(published, published.startsWith("content://") && ArtworkUrls.isArtwork(published))
        assertEquals(cover, ArtworkUrls.original(published))
        assertEquals("read $cover", repository({ true }) { "read $it".byteInputStream() }.open(ArtworkUrls.decode(published)!!) { it.readText() })
    }

    @Test fun aWebCoverIsFetchedOnceAndNeverLookedUp() = runBlocking {
        MockWebServer().use { server ->
            var offline = false
            val repository = repository({ offline })
            suspend fun open(path: String) = repository.open(ArtworkUrls.decode(ArtworkUrls.published(server.url(path).toString()))!!) { it.readText() }
            server.enqueue(MockResponse().setBody("first"))
            server.enqueue(MockResponse().setBody("second"))
            server.enqueue(MockResponse().setResponseCode(404))
            assertEquals("first", open("/1.jpg"))
            assertEquals("second", open("/2.jpg"))
            assertEquals("first", open("/1.jpg"))
            assertThrows(FileNotFoundException::class.java) { runBlocking { open("/3.jpg") } }
            assertEquals(3, server.requestCount)
            offline = true
            assertEquals("second", open("/2.jpg"))
            assertThrows(FileNotFoundException::class.java) { runBlocking { open("/4.jpg") } }
            assertNull(server.apply { repeat(3) { takeRequest() } }.takeRequest(50, TimeUnit.MILLISECONDS))
        }
    }
}
