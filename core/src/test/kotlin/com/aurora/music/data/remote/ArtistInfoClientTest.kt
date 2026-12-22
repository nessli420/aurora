package com.aurora.music.data.remote

import com.aurora.music.data.ArtistInfoStore
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ArtistInfoClientTest {
    @get:Rule val temp = TemporaryFolder()

    private val asked = ArrayList<HttpUrl>()

    private val harbor = """{"id":"mb1","name":"Night Harbor","sort-name":"Harbor, Night","country":"NO","life-span":{"begin":"1998"},"tags":[{"name":"ambient","count":3}],"aliases":[{"name":"Nattehavn"},{"name":null}]}"""
    private val original = "https://upload.wikimedia.org/wikipedia/commons/a/ab/Night_Harbor_%28live%29.jpg"

    // the services as they answer when all is well; a code in place of a text is an error
    private fun answer(url: HttpUrl): Any = when {
        url.host == "musicbrainz.org" && url.encodedPath == "/ws/2/artist" -> """{"artists":[$harbor]}"""
        url.host == "musicbrainz.org" -> """{"id":"mb1","relations":[{"type":"wikidata","url":{"resource":"https://www.wikidata.org/wiki/Q1"}}]}"""
        url.host == "www.wikidata.org" -> """{"entities":{"Q1":{"sitelinks":{"enwiki":{"title":"Night Harbor"}}}}}"""
        url.host == "en.wikipedia.org" -> """{"extract":"A band from Bergen.","thumbnail":{"source":"https://upload.wikimedia.org/small.jpg"},"originalimage":{"source":"$original"},
            "content_urls":{"desktop":{"page":"https://en.wikipedia.org/wiki/Night_Harbor"}}}"""
        else -> 404
    }

    private fun lookup(name: String = "Night Harbor", respond: (HttpUrl) -> Any = ::answer): ArtistInfo {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            asked += url
            val said = respond(url)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(said as? Int ?: 200).message("Fixture")
                .body((said as? String).orEmpty().toResponseBody()).build()
        }.build()
        return runBlocking { ArtistInfoClient(http, beforeSearch = {}).lookup(name) }
    }

    @Test fun everythingTheServicesKnowComesTogether() {
        val info = lookup()
        assertTrue(info.found && info.complete)
        assertEquals("A band from Bergen.", info.bio)
        assertEquals(listOf("Ambient"), info.tags)
        assertEquals("https://en.wikipedia.org/wiki/Night_Harbor", info.wikipediaUrl)
    }

    @Test fun aBusyOrUnreachableMusicBrainzIsNotAnUnknownArtist() {
        assertThrows(IOException::class.java) { lookup { 503 } }
        assertThrows(IOException::class.java) { lookup { throw IOException("no route") } }
        assertThrows(IOException::class.java) { lookup { "<html>sign in to this wifi</html>" } }
        assertThrows(IOException::class.java) { lookup { if (it.encodedPath.endsWith("/mb1")) 503 else answer(it) } }
        assertFalse(lookup { """{"artists":[]}""" }.found)
    }

    @Test fun withoutWikipediaTheRestStillShowsButOnlyForAShortTime() {
        for (blocked in listOf("en.wikipedia.org", "www.wikidata.org")) {
            val info = lookup { if (it.host == blocked) 503 else answer(it) }
            assertTrue(info.found)
            assertFalse(info.complete)
            assertEquals(listOf("Ambient"), info.tags)
            assertEquals("", info.bio)
        }
        assertTrue("no page is an answer too", lookup { if (it.host == "en.wikipedia.org") 404 else answer(it) }.complete)

        var now = 0L
        val day = 24 * 60 * 60 * 1000L
        val store = ArtistInfoStore(temp.root) { now }
        store.put("whole", lookup())
        store.put("part", lookup { if (it.host == "en.wikipedia.org") 503 else answer(it) })
        now = 2 * day
        assertNotNull(store.get("part"))
        now = 4 * day
        assertNull(store.get("part"))
        assertNotNull(store.get("whole"))
    }

    @Test fun rowsFromBeforeTheyCouldBeIncompleteAreKept() {
        File(temp.root, "artist_info.json").writeText("""{"version":1,"entries":{"old":{"info":{"name":"Old","bio":"Text","tags":[],"found":true},"fetchedAtMs":0}}}""")
        val info = ArtistInfoStore(temp.root) { 20 * 24 * 60 * 60 * 1000L }.get("old")!!
        assertEquals("Text", info.bio)
        assertTrue(info.complete)
    }

    @Test fun onlyAnArtistWhoGoesByTheNameCounts() {
        assertFalse(lookup("Night Harbour Trio").found)
        assertEquals("nobody else is asked about", 1, asked.size)
        for (name in listOf("Nattehavn", "night harbor", "The Night Harbor", "Harbor Night")) assertEquals(name, "mb1", lookup(name).mbid)

        val second = """{"artists":[{"id":"other","name":"Night Harbors"},$harbor]}"""
        assertEquals("mb1", lookup { if (it.encodedPath == "/ws/2/artist") second else answer(it) }.mbid)
        val band = """{"artists":[{"id":"band","name":"Nick Cave & The Bad Seeds"}]}"""
        assertEquals("band", lookup("Nick Cave and the Bad Seeds") { if (it.encodedPath == "/ws/2/artist") band else answer(it) }.mbid)
    }

    @Test fun quotesInANameStayInsideTheSearch() {
        lookup("\"Weird Al\" Yankovic \\ Friends") { """{"artists":[]}""" }
        assertEquals("artist:\"\\\"Weird Al\\\" Yankovic \\\\ Friends\"", asked.single().queryParameter("query"))
    }

    @Test fun thePictureIsNotTheWholeUpload() {
        val image = lookup().imageUrl
        assertEquals("https://en.wikipedia.org/wiki/Special:FilePath/Night_Harbor_%28live%29.jpg?width=960", image)
        val small = lookup { if (it.host == "en.wikipedia.org") """{"extract":"Text","thumbnail":{"source":"https://upload.wikimedia.org/small.jpg"}}""" else answer(it) }
        assertEquals("https://upload.wikimedia.org/small.jpg", small.imageUrl)
    }

    @Test fun aDrawingIsAskedForByItsOwnName() {
        // wikipedia answers with a finished picture of it, and that name is no upload
        val drawn = "https://upload.wikimedia.org/wikipedia/en/thumb/a/ab/Night_Harbor_logo.svg/1200px-Night_Harbor_logo.svg.png"
        val image = lookup { if (it.host == "en.wikipedia.org") """{"extract":"Text","originalimage":{"source":"$drawn"}}""" else answer(it) }.imageUrl
        assertEquals("https://en.wikipedia.org/wiki/Special:FilePath/Night_Harbor_logo.svg?width=960", image)
    }
}
