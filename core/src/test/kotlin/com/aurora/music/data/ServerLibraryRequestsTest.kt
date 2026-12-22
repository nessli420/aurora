package com.aurora.music.data

import com.aurora.music.data.remote.JellyfinClient
import com.aurora.music.data.remote.PlexClient
import com.aurora.music.data.remote.SubsonicClient
import com.aurora.music.data.remote.testClientInfo
import com.aurora.music.model.Album
import com.aurora.music.model.Song
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** What [read] has by a deadline. A busy computer gets a later one if not even the first page was there. */
internal suspend fun <T> listedByDeadline(read: suspend () -> List<T>): List<T> = listOf(700L, 3_000, 15_000).firstNotNullOf { wait ->
    withTimeoutOrNull(wait + 1_000) { withContext(ListDeadline(wait)) { read() } }
}

class ServerLibraryRequestsTest {
    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun MockWebServer.answer(respond: (RecordedRequest) -> MockResponse): List<RecordedRequest> {
        val seen = CopyOnWriteArrayList<RecordedRequest>()
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                return respond(request)
            }
        }
        return seen
    }

    private fun session(server: MockWebServer, type: ServerType) =
        Session(server.url("/").toString().trimEnd('/'), "listener", "salt", "token", type, "user-id")

    private fun subsonic(server: MockWebServer) = SubsonicBackend(SubsonicClient(session(server, ServerType.SUBSONIC)), { 0 }, { it })
    private fun jellyfin(server: MockWebServer) = JellyfinBackend(JellyfinClient(session(server, ServerType.JELLYFIN), testClientInfo), { 0 }, { it })

    private fun subsonicAlbums(from: Int, count: Int) =
        (from until from + count).joinToString(",") { """{"id":"a$it","name":"Album $it"}""" }

    private fun ok(extra: String) = json("""{"subsonic-response":{"status":"ok",$extra}}""")

    @Test fun subsonicAlbumsPagePastFiveHundred() = runBlocking {
        MockWebServer().use { server ->
            val seen = server.answer { request ->
                val offset = request.requestUrl!!.queryParameter("offset")!!.toInt()
                ok(""""albumList2":{"album":[${subsonicAlbums(offset, if (offset == 0) 500 else 3)}]}""")
            }
            val albums = subsonic(server).allAlbums()
            assertEquals(503, albums.map { it.id }.toSet().size)
            assertEquals(listOf("0", "500"), seen.map { it.requestUrl!!.queryParameter("offset") })
        }
    }

    @Test fun jellyfinAlbumsPagePastFiveHundredAndSkipTheTotal() = runBlocking {
        MockWebServer().use { server ->
            val seen = server.answer { request ->
                val start = request.requestUrl!!.queryParameter("StartIndex")!!.toInt()
                val items = (start until start + if (start == 0) 500 else 2).joinToString(",") { """{"Id":"a$it","Name":"Album $it"}""" }
                json("""{"Items":[$items]}""")
            }
            assertEquals(502, jellyfin(server).allAlbums().size)
            assertEquals(2, seen.size)
            assertTrue(seen.all { it.requestUrl!!.queryParameter("EnableTotalRecordCount") == "false" })
        }
    }

    @Test fun jellyfinCountsLikesWithoutFetchingThem() = runBlocking {
        MockWebServer().use { server ->
            val seen = server.answer { json("""{"Items":[],"TotalRecordCount":7}""") }
            assertEquals(7, jellyfin(server).starredCount())
            assertEquals("0", seen.single().requestUrl!!.queryParameter("Limit"))
            assertNull(seen.single().requestUrl!!.queryParameter("EnableTotalRecordCount"))
        }
    }

    private fun album(id: String) = Album(id, "Album $id", "Artist", "", 2020, 1)

    @Test fun aServerThatIgnoresOffsetsEndsTheWalk() = runBlocking {
        var calls = 0
        val albums = pagedAlbums { _, size -> calls++; List(size) { album("a$it") } }
        assertEquals(500, albums.size)
        assertEquals(2, calls)
    }

    @Test fun aSlowLaterPageKeepsWhatAlreadyArrived() = runBlocking {
        val albums = withTimeout(5_000) {
            pagedAlbums(budgetMs = 50) { offset, size ->
                if (offset > 0) delay(60_000)
                List(size) { album("a$it") }
            }
        }
        assertEquals(500, albums.size)
    }

    @Test fun aSourceThatListsNothingInTimeIsLeftToTheTimeoutOfTheLibrary() = runBlocking {
        val started = System.nanoTime()
        assertNull("an empty list would pass for an empty library", withTimeoutOrNull(400) {
            withContext(ListDeadline(100)) { readPages<Album> { delay(60_000) } }
        })
        assertTrue(System.nanoTime() - started >= 350_000_000)
        assertTrue(readPages<Album> { }.isEmpty())
        assertEquals(1, withContext(ListDeadline(100)) { readPages<Album> { it += album("a"); delay(60_000) } }.size)
    }

    @Test fun subsonicHomeSurvivesOneFailureAndCapsLikes() = runBlocking {
        MockWebServer().use { server ->
            server.answer { request ->
                when (request.requestUrl!!.encodedPath) {
                    "/rest/getAlbumList2.view" -> ok(""""albumList2":{"album":[${subsonicAlbums(0, 2)}]}""")
                    "/rest/getStarred2.view" -> ok(""""starred2":{"song":[${(0 until 60).joinToString(",") { """{"id":"s$it","title":"Song $it"}""" }}]}""")
                    "/rest/getArtists.view" -> MockResponse().setResponseCode(500)
                    else -> ok(""""playlists":{"playlist":[]}""")
                }
            }
            val home = subsonic(server).home()
            assertEquals(2, home.newReleases.size)
            assertEquals(50, home.starred.size)
            assertTrue(home.artists.isEmpty())
        }
    }

    @Test fun subsonicLaunchReadsShareOneStarredCall() = runBlocking {
        MockWebServer().use { server ->
            val fail = AtomicBoolean(true)
            val seen = server.answer { request ->
                when (request.requestUrl!!.encodedPath) {
                    "/rest/getStarred2.view" ->
                        if (fail.getAndSet(false)) MockResponse().setResponseCode(500)
                        else ok(""""starred2":{"song":[${(0 until 60).joinToString(",") { """{"id":"s$it","title":"Song $it"}""" }}]}""")
                    "/rest/unstar.view" -> ok(""""x":1""")
                    else -> ok(""""playlists":{"playlist":[]}""")
                }
            }
            val backend = subsonic(server)
            fun starredCalls() = seen.count { it.requestUrl!!.encodedPath == "/rest/getStarred2.view" }
            assertTrue(backend.starredSongs().isEmpty())
            val home = async { backend.home() }
            val songs = async { backend.starredSongs() }
            val ids = async { backend.starredIds() }
            assertEquals(60, backend.starredCount())
            assertEquals(50, home.await().starred.size)
            assertEquals(60, songs.await().size)
            assertEquals(60, ids.await().size)
            assertEquals(2, starredCalls())
            assertTrue(backend.setStarred("s1", false, "song"))
            assertEquals(60, backend.starredSongs().size)
            assertEquals(3, starredCalls())
        }
    }

    @Test fun plexAsksForSectionsOnceAndKeepsNoFailure() = runBlocking {
        MockWebServer().use { server ->
            val failing = AtomicBoolean(true)
            server.answer {
                if (failing.get()) MockResponse().setResponseCode(503)
                else json("""{"MediaContainer":{"Directory":[{"key":"2","type":"artist","title":"Music"}]}}""")
            }
            val client = PlexClient(session(server, ServerType.PLEX), testClientInfo, OkHttpClient())
            assertNotNull(runCatching { client.musicSections() }.exceptionOrNull())
            failing.set(false)
            assertEquals(1, client.musicSections().size)
            assertEquals(1, client.musicSections().size)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun subsonicFollowsAreStarredArtists() = runBlocking {
        MockWebServer().use { server ->
            val seen = server.answer { request ->
                if ("getStarred2" in request.requestUrl!!.encodedPath) ok(""""starred2":{"artist":[{"id":"ar1","name":"Boards of Canada"}],"song":[]}""")
                else ok("\"x\":1")
            }
            val source = subsonic(server)
            assertTrue(source.followsOnServer("ar1"))
            assertEquals(listOf("ar1" to "Boards of Canada"), source.followedArtists().map { it.id to it.name })
            assertTrue(source.setFollowed("ar2", true))
            val star = seen.last().requestUrl!!
            assertTrue("/star" in star.encodedPath)
            assertEquals("ar2", star.queryParameter("artistId"))
        }
    }

    @Test fun jellyfinFollowsAreFavouriteArtists() = runBlocking {
        MockWebServer().use { server ->
            val seen = server.answer { request ->
                if (request.requestUrl!!.encodedPath == "/Artists") json("""{"Items":[{"Id":"j1","Name":"Burial","Type":"MusicArtist"}]}""")
                else json("{}")
            }
            val source = jellyfin(server)
            assertTrue(source.followsOnServer("j1"))
            assertEquals(listOf("j1" to "Burial"), source.followedArtists().map { it.id to it.name })
            assertEquals("true", seen.first().requestUrl!!.queryParameter("IsFavorite"))
            assertTrue(source.setFollowed("j2", true))
            assertEquals("POST /Users/user-id/FavoriteItems/j2", seen.last().let { "${it.method} ${it.requestUrl!!.encodedPath}" })
        }
    }

    @Test fun aServerThatFailsToListItsFavouritesDoesNotReportNone() = runBlocking {
        MockWebServer().use { server ->
            server.answer { MockResponse().setResponseCode(503) }
            for (source in listOf(subsonic(server), jellyfin(server))) {
                assertTrue(runCatching { source.starredIds() }.isFailure)
                assertTrue(runCatching { source.followedArtists() }.isFailure)
            }
        }
        MockWebServer().use { server ->
            server.answer { json("""{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}""") }
            assertTrue(runCatching { subsonic(server).starredIds() }.isFailure)
        }
        MockWebServer().use { server ->
            server.answer { ok("\"x\":1") }
            assertTrue("nothing starred at all", subsonic(server).starredIds().isEmpty())
        }
    }

    @Test fun jellyfinAsksForTheFormatWhereverItLooksForSongs() = runBlocking {
        MockWebServer().use { server ->
            val seen = server.answer { json("""{"Items":[{"Id":"1","Name":"Song","Type":"Audio","MediaSources":[{"Container":"flac","Bitrate":900000}]}]}""") }
            val source = jellyfin(server)
            val song = source.search("song").songs.single()
            assertEquals("flac" to 900, song.suffix to song.bitrateKbps)
            assertEquals("flac", source.matchingSongs(song).single().suffix)
            assertEquals("flac", source.radio("1").single().suffix)
            assertEquals(3, seen.size)
            seen.map { it.requestUrl!! }.forEach { url ->
                assertTrue("${url.encodedPath} leaves the format out", "MediaSources" in (url.queryParameter("Fields") ?: url.queryParameter("fields")).orEmpty())
            }
        }
    }

    @Test fun aFailedFirstPageIsNotFilledWithRandomSongs() = runBlocking {
        MockWebServer().use { server ->
            val failing = AtomicBoolean(true)
            val listed = AtomicBoolean(true)
            val seen = server.answer { request ->
                when (request.requestUrl!!.encodedPath) {
                    "/rest/search3.view" -> if (failing.get()) MockResponse().setResponseCode(503)
                        else ok(""""searchResult3":{"song":[${if (listed.get()) """{"id":"s1","title":"First"}""" else ""}]}""")
                    "/rest/getRandomSongs.view" -> ok(""""randomSongs":{"song":[{"id":"r1","title":"Random"}]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val source = subsonic(server)
            assertTrue(source.songsPage(0, 200).isEmpty())
            assertEquals(listOf("/rest/search3.view"), seen.map { it.requestUrl!!.encodedPath })
            failing.set(false)
            assertEquals(listOf("s1"), source.songsPage(0, 200).map { it.id })
            listed.set(false)
            assertEquals("a server that lists nothing for an empty query", listOf("r1"), source.songsPage(0, 200).map { it.id })
            assertTrue(source.songsPage(200, 200).isEmpty())
        }
    }

    @Test fun anAlbumLineOnlyNamesWhatIsKnown() = runBlocking {
        MockWebServer().use { server ->
            var album = ""
            server.answer { request ->
                if (request.requestUrl!!.encodedPath == "/rest/getAlbum.view") ok(""""album":{"id":"a1","name":"Album"$album,"song":[]}""")
                else json("""{"Id":"a1","Name":"Album"$album,"Items":[]}""")
            }
            suspend fun line(source: MediaBackend, fields: String): String { album = fields; return source.detail("album", "a1")!!.info.subtitle }
            assertEquals("Burial • 2007", line(subsonic(server), ""","artist":"Burial","year":2007"""))
            assertEquals("Burial", line(subsonic(server), ""","artist":"Burial""""))
            assertEquals("2007", line(subsonic(server), ""","year":2007"""))
            assertEquals("Burial • 2007", line(jellyfin(server), ""","AlbumArtist":"Burial","ProductionYear":2007"""))
            assertEquals("Burial", line(jellyfin(server), ""","AlbumArtist":"Burial""""))
        }
    }

    @Test fun aPlaylistThatCountsMissingFilesIsStillComplete() = runBlocking {
        MockWebServer().use { server ->
            server.answer { ok(""""playlist":{"id":"p1","name":"Mix","songCount":3,"entry":[{"id":"1","title":"One"},{"id":"2","title":"Two"}]}""") }
            val source = subsonic(server)
            assertEquals(listOf("1", "2"), source.collectionTracks("playlist", "p1").map { it.id })
            val info = source.detail("playlist", "p1")!!.info
            assertEquals(2 to "2 songs", info.songCount to info.subtitle)
        }
    }

    @Test fun serverLyricsFollowTheOffsetOfTheirFile() = runBlocking {
        MockWebServer().use { server ->
            var lyrics = ""
            server.answer { ok(""""lyricsList":{"structuredLyrics":[{"lang":"eng",$lyrics}]}""") }
            val song = Song("1", "Song", "Artist", "Album", "", 200)
            suspend fun starts(fields: String): List<Long> { lyrics = fields; return subsonic(server).serverLyrics(song)!!.lines.map { it.startMs } }
            val lines = """"line":[{"start":200,"value":"One"},{"start":2000,"value":"Two"}]"""
            assertEquals(listOf(200L, 2000L), starts(""""synced":true,$lines"""))
            assertEquals("sooner, but not before the song", listOf(0L, 1500L), starts(""""synced":true,"offset":500,$lines"""))
            assertEquals("later", listOf(700L, 2500L), starts(""""synced":true,"offset":-500,$lines"""))
            lyrics = """"synced":true,"offset":1000,"line":[{"start":2000,"value":"One <00:03.00>two"}]"""
            val line = subsonic(server).serverLyrics(song)!!.lines.single()
            assertEquals(1, line.timeSec)
            assertEquals(listOf(1000L, 2000L), line.words.map { it.startMs })
        }
    }
}
