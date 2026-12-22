package com.aurora.music.data

import com.aurora.music.data.remote.JellyfinClient
import com.aurora.music.data.remote.testClientInfo
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class JellyfinTagsTest {
    private val item = """{"Id":"s1","Name":"Yonkrs","Album":"Goblin","Artists":["Tyler, The Creator","Frank Ocean"],
        "ArtistItems":[{"Name":"Tyler, The Creator","Id":"a1"},{"Name":"Frank Ocean","Id":"a2"}],
        "AlbumArtist":"Tyler, The Creator","AlbumArtists":[{"Name":"Tyler, The Creator","Id":"a1"}],
        "Genres":["Folk, World, & Country"],"ProductionYear":2011,"IndexNumber":2,"ProviderIds":{"MusicBrainzTrack":"mb-1"}}"""
    private val posted = CopyOnWriteArrayList<JsonObject>()
    @Volatile private var readable = true

    private fun editing(served: String = item, block: suspend (JellyfinBackend) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.method == "POST" -> { posted += JsonParser.parseString(request.body.readUtf8()).asJsonObject; MockResponse().setResponseCode(204) }
                    readable -> MockResponse().setHeader("Content-Type", "application/json").setBody(served)
                    else -> MockResponse().setResponseCode(503)
                }
            }
            val session = Session(server.url("/").toString().trimEnd('/'), "listener", "salt", "token", ServerType.JELLYFIN, "user-id")
            block(JellyfinBackend(JellyfinClient(session, testClientInfo), { 0 }, { it }))
        }
    }

    private fun expected(change: JsonObject.() -> Unit) = JsonParser.parseString(item).asJsonObject.apply(change)
    private fun names(vararg names: String) = JsonParser.parseString(names.joinToString(",", "[", "]") { """{"Name":"$it"}""" })
    private fun texts(vararg values: String) = JsonParser.parseString(values.joinToString(",", "[", "]") { "\"$it\"" })

    @Test fun aCorrectedTitleLeavesEverythingElseAsItWas() = editing { backend ->
        val tags = backend.readMetadata("s1")!!
        assertEquals("Tyler, The Creator; Frank Ocean", tags.artist)
        assertEquals("Folk, World, & Country", tags.genre)
        assertTrue(backend.updateMetadata("s1", tags.copy(title = "Yonkers")))
        assertEquals(expected { addProperty("Name", "Yonkers") }, posted.single())
    }

    @Test fun changedArtistsGoInTheListsTheServerReads() = editing { backend ->
        val tags = backend.readMetadata("s1")!!
        assertTrue(backend.updateMetadata("s1", tags.copy(artist = "Tyler, The Creator; Hodgy", albumArtist = "Odd Future; Tyler, The Creator")))
        assertEquals(expected {
            add("Artists", texts("Tyler, The Creator", "Hodgy"))
            add("ArtistItems", names("Tyler, The Creator", "Hodgy"))
            addProperty("AlbumArtist", "Odd Future")
            add("AlbumArtists", names("Odd Future", "Tyler, The Creator"))
        }, posted.single())
    }

    @Test fun aClearedYearAndTrackNumberAreTakenOut() = editing { backend ->
        val tags = backend.readMetadata("s1")!!
        assertTrue(backend.updateMetadata("s1", tags.copy(year = "", trackNumber = "")))
        assertEquals(expected { remove("ProductionYear"); remove("IndexNumber") }, posted.single())
        assertTrue(backend.updateMetadata("s1", tags.copy(year = "2012", trackNumber = "")))
        assertEquals(2012, posted.last().get("ProductionYear").asInt)
    }

    @Test fun genresAreSplitAtCommasUnlessOneOfThemHasAComma() = editing { backend ->
        val tags = backend.readMetadata("s1")!!
        assertTrue(backend.updateMetadata("s1", tags.copy(genre = "Folk, World, & Country; Rap")))
        assertEquals(texts("Folk, World, & Country", "Rap"), posted.last().get("Genres"))
        assertTrue(backend.updateMetadata("s1", tags.copy(genre = "Folk, World")))
        assertEquals(texts("Folk, World"), posted.last().get("Genres"))
        editing("""{"Id":"s1","Name":"Yonkers","Genres":["Rap"]}""") { plain ->
            assertTrue(plain.updateMetadata("s1", plain.readMetadata("s1")!!.copy(genre = "Rap, Hip-Hop")))
            assertEquals(texts("Rap", "Hip-Hop"), posted.last().get("Genres"))
        }
    }

    // the editor then opens with what the song list knows: title, first artist and album
    @Test fun savingAfterAFailedReadingWipesNothing() = editing { backend ->
        assertEquals("2011", backend.readMetadata("s1")!!.year)
        readable = false
        assertNull(backend.readMetadata("s1"))
        val guessed = AudioTags(title = "Yonkers", artist = "Tyler, The Creator", album = "Goblin")
        assertFalse(backend.updateMetadata("s1", guessed))
        assertTrue(posted.isEmpty())
        readable = true
        assertTrue(backend.updateMetadata("s1", guessed))
        assertEquals(expected { addProperty("Name", "Yonkers") }, posted.single())
    }

    @Test fun aSecondSaveComparesWithTheFirst() = editing { backend ->
        val tags = backend.readMetadata("s1")!!
        assertTrue(backend.updateMetadata("s1", tags.copy(year = "")))
        assertTrue(backend.updateMetadata("s1", tags.copy(year = "2011")))
        assertEquals(2011, posted.last().get("ProductionYear").asInt)
    }
}
