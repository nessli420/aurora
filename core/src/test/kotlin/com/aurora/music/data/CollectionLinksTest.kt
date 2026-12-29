package com.aurora.music.data

import com.aurora.music.data.remote.AppleMusicTransport
import com.aurora.music.data.remote.SoundCloudClient
import com.aurora.music.data.remote.SoundCloudTransport
import com.aurora.music.data.remote.SpotifyGraphql
import com.aurora.music.data.remote.YouTubeMusicTransport
import com.aurora.music.model.Album
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class CollectionLinksTest {
    private fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject

    @Test fun spotifyLinksAlbumsAndPlaylistsOthersCanOpen() = runBlocking {
        val id = "4uLU6hMCjMI75M1A2tKUQC"
        fun backend(permission: String) = SpotifyWebBackend(Session(SpotifyWebBackend.SERVER, "Listener", SpotifyWebBackend.WEB_PLAYER, "reference", ServerType.SPOTIFY, "listener"),
            object : SpotifyGraphql {
                override suspend fun query(operation: String, variables: JsonObject) = json("""{"playlistV2":{"name":"Halcyon"$permission}}""")
                override suspend fun spclient(path: String, body: JsonObject?) = error("unused")
            }) { it }
        val shared = backend(""","basePermission":"VIEWER"""")
        assertEquals("https://open.spotify.com/album/$id", shared.collectionLink("album", id))
        assertEquals("https://open.spotify.com/playlist/$id", shared.collectionLink("playlist", id))
        assertEquals("https://open.spotify.com/playlist/$id", backend("").collectionLink("playlist", id))
        assertNull(backend(""","basePermission":"BLOCKED"""").collectionLink("playlist", id))
        assertFalse(shared.linksCollection("artist", id))
        assertFalse(shared.linksCollection("playlist", "local-pl-1"))
    }

    @Test fun youtubeLinksTheAlbumsPlaylistAndLeavesOutWhatOnlyTheListenerSees() = runBlocking {
        val asked = mutableListOf<String>()
        fun backend(session: Session, answer: String) = YouTubeMusicBackend(session, YouTubeMusicTransport { _, body ->
            asked += body.get("browseId").asString
            json(answer)
        })
        val account = Session("https://music.youtube.com", "Listener", "", "reference", ServerType.YOUTUBE_MUSIC, "@listener")
        val album = backend(account, """{"microformat":{"microformatDataRenderer":{"urlCanonical":"https://music.youtube.com/playlist?list=OLAK5uy_halcyon1"}}}""")
        assertEquals("https://music.youtube.com/playlist?list=OLAK5uy_halcyon1", album.collectionLink("album", "MPREb_halcyon"))
        assertEquals("https://music.youtube.com/browse/MPREb_halcyon", backend(account, "{}").collectionLink("album", "MPREb_halcyon"))
        assertFalse(album.linksCollection("album", "FEmusic_library_privately_owned_release_detail"))

        fun shared(privacy: String) = backend(account, """{"header":{"musicPlaylistEditHeaderRenderer":{"privacy":"$privacy"}}}""")
        assertEquals("https://music.youtube.com/playlist?list=PLhalcyon01", shared("UNLISTED").collectionLink("playlist", "PLhalcyon01"))
        assertNull(shared("PRIVATE").collectionLink("playlist", "PLhalcyon01"))
        asked.clear()
        assertEquals("https://music.youtube.com/playlist?list=PLhalcyon01",
            backend(Session.guest(ServerType.YOUTUBE_MUSIC, "Guest"), "{}").collectionLink("playlist", "VLPLhalcyon01"))
        assertEquals("https://music.youtube.com/playlist?list=RDCLAK5uy_halcyondays", album.collectionLink("playlist", "RDCLAK5uy_halcyondays"))
        assertTrue(asked.isEmpty())
        for (own in listOf("LM", "SE", "RDTMAK5uy_halcyon", "RDAMVMdQw4w9WgXcQ")) assertFalse(own, album.linksCollection("playlist", own))
    }

    @Test fun soundcloudAsksForThePageAndSkipsPrivateSets() = runBlocking {
        val asked = mutableListOf<String>()
        fun backend(answer: String) = SoundCloudBackend(Session(SoundCloudClient.WEB, "listener", "", "reference", ServerType.SOUNDCLOUD, "42"), SoundCloudTransport { path ->
            asked += path
            json(answer)
        })
        val page = """"permalink_url":"https://soundcloud.com/seefeel/sets/quique""""
        assertEquals("https://soundcloud.com/seefeel/sets/quique", backend("""{"id":5,"sharing":"public",$page}""").collectionLink("album", "5"))
        assertNull(backend("""{"id":5,"sharing":"private",$page}""").collectionLink("playlist", "5"))
        assertEquals("https://soundcloud.com/seefeel/sets/quique", backend("""{"is_public":true,"made_for":null,$page}""").collectionLink("playlist", "soundcloud:system-playlists:charts:1"))
        assertNull(backend("""{"made_for":{"id":42},$page}""").collectionLink("playlist", "soundcloud:system-playlists:daily:42"))
        assertEquals(listOf("/playlists/5?representation=mini", "/playlists/5?representation=mini",
            "/system-playlists/soundcloud:system-playlists:charts:1", "/system-playlists/soundcloud:system-playlists:daily:42"), asked)
    }

    @Test fun appleLinksTheCataloguePageOfALibraryItem() = runBlocking {
        fun backend(answer: String = "") = AppleMusicBackend(Session.guest(ServerType.APPLE_MUSIC, "Guest"), object : AppleMusicTransport {
            override suspend fun get(path: String): JsonObject = if (answer.isEmpty()) error("unused") else json(answer)
            override suspend fun storefront() = "nl"
        })
        assertEquals("https://music.apple.com/nl/album/1623924746", backend().collectionLink("album", "1623924746"))
        assertEquals("https://music.apple.com/nl/playlist/pl.halcyon", backend().collectionLink("playlist", "pl.halcyon"))
        assertFalse(backend().linksCollection("playlist", "pl.pm-20e9f373919da080"))
        assertFalse(backend().linksCollection("playlist", GuestLikes.DEVICE_PLAYLIST + "1"))

        assertEquals("https://music.apple.com/nl/album/77", backend("""{"data":[{"id":"l.a","relationships":{"catalog":{"data":[{"id":"77"}]}}}]}""").collectionLink("album", "l.a"))
        assertNull(backend("""{"data":[{"id":"l.a"}]}""").collectionLink("album", "l.a"))
        fun playlist(attributes: String) = backend("""{"data":[{"id":"p.a","attributes":{$attributes"playParams":{"globalId":"pl.u-halcyon"}}}]}""")
        assertEquals("https://music.apple.com/nl/playlist/pl.u-halcyon", playlist(""""canEdit":true,"isPublic":true,""").collectionLink("playlist", "p.a"))
        assertEquals("https://music.apple.com/nl/playlist/pl.u-halcyon", playlist(""""canEdit":false,""").collectionLink("playlist", "p.a"))
        assertNull(playlist(""""canEdit":true,"isPublic":false,""").collectionLink("playlist", "p.a"))
    }

    private fun session(type: ServerType) = Session("https://$type.invalid", "Listener", "", "token", type, "listener")
    private fun track(id: String, artist: String, artistId: String = "") = Song(id, "Climactic Phase", artist, "Quique", "", 300, artistId = artistId)

    private fun source(type: ServerType, albums: List<Album>, playlists: List<Playlist> = emptyList(), searches: MutableList<String> = mutableListOf()): MediaBackend =
        Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, args ->
            when (method.name) {
                "getSession" -> session(type)
                "allAlbums" -> albums
                "allPlaylists" -> playlists
                "search" -> { searches += args!![0] as String; SearchResults(albums = albums) }
                "detail" -> albums.first { it.id == args!![1] }.let { a ->
                    DetailData(DetailInfo(a.title, a.artist, "", 0, false, a.songCount, a.typeLabel), List(a.songCount) { track("t$it", a.artist) })
                }
                "getLinksSongs" -> type.isCatalogue
                "linksCollection" -> type.isCatalogue
                "collectionLink" -> if (type.isCatalogue) "https://$type/${args!![0]}/${args[1]}" else null
                else -> error("Unexpected ${method.name}")
            }
        } as MediaBackend

    private fun album(id: String, title: String = "Quique", artist: String = "Seefeel", songs: Int = 9) = Album(id, title, artist, "", 1993, songs)

    @Test fun aMergedAlbumGetsALinkFromEveryCatalogueThatHasIt() = runBlocking {
        val searches = mutableListOf<String>()
        val merged = MergedBackend(listOf(source(ServerType.SUBSONIC, listOf(album("own"))),
            source(ServerType.SOUNDCLOUD, listOf(album("single", songs = 1), album("5"))),
            source(ServerType.YOUTUBE_MUSIC, listOf(album("MPRE"), album("other", title = "Succour")), searches = searches),
            source(ServerType.APPLE_MUSIC, listOf(album("77", artist = "Someone Else")))), session(ServerType.SUBSONIC))
        val own = merged.allAlbums().first { it.title == "Quique" && it.artist == "Seefeel" }
        assertTrue(merged.linksCollection("album", own.id))
        val links = merged.collectionLinks("album", own.id)
        assertEquals(listOf("https://SOUNDCLOUD/album/5", "https://YOUTUBE_MUSIC/album/MPRE"), links.map { it.url })
        assertEquals(listOf(ServerType.SOUNDCLOUD, ServerType.YOUTUBE_MUSIC), links.map { it.type })
        assertEquals(listOf("Quique Seefeel"), searches)
    }

    @Test fun aMergedPlaylistOnlyLinksToItsOwnSource() = runBlocking {
        val merged = MergedBackend(listOf(source(ServerType.SUBSONIC, emptyList(), listOf(Playlist("own", "Own", "", "", 3))),
            source(ServerType.SOUNDCLOUD, emptyList(), listOf(Playlist("5", "Shared", "", "", 3)))), session(ServerType.SUBSONIC))
        val (own, shared) = listOf("Own", "Shared").map { name -> merged.allPlaylists().first { it.title == name } }
        assertFalse(merged.linksCollection("playlist", own.id))
        assertTrue(merged.collectionLinks("playlist", own.id).isEmpty())
        assertEquals(listOf("https://SOUNDCLOUD/playlist/5"), merged.collectionLinks("playlist", shared.id).map { it.url })
    }

    @Test fun anAlbumIsByWhoItsPageNamesOrWhoItsSongsDo() {
        fun by(line: String, vararg artists: String) = DetailData(DetailInfo("Quique", line, "", 0, false, artists.size, "Album"), artists.mapIndexed { i, name -> track("$i", name) }).albumArtist()
        assertEquals("Seefeel", by("Seefeel • 1993", "Seefeel", "Autechre, Seefeel"))
        assertEquals("a source that names no artist", "Seefeel", by("Album • 1993", "Autechre", "Seefeel", "Seefeel", "Seefeel, Scanner"))
        assertEquals("in the language of the device", "Seefeel", by("Álbum • 1993", "Seefeel", "Seefeel", "Autechre"))
        assertEquals("Seefeel", by("Seefeel · 1993", "Seefeel", "Seefeel"))
        assertEquals("the whole credit, though its first name is what counts", "Earth, Wind & Fire", by("Album • 1975", "Earth, Wind & Fire", "Earth, Wind & Fire", "Earth, Wind & Fire, Ramsey Lewis"))
        assertEquals("Seefeel", by("1993", "Seefeel"))
        assertEquals("a year that is a name", "311", by("311 • 1995", "311"))
        assertEquals("Various Artists", by("Various Artists • 1994", "Seefeel", "Seefeel", "Autechre"))
        assertEquals("Warp", by("Warp • 1994", "Seefeel", "Autechre"))
        assertEquals("Seefeel", by("", "Seefeel", "Autechre"))
    }

    @Test fun anAlbumOpensTheArtistWhoMadeIt() {
        val guest = track("2", "Autechre, Seefeel", "autechre")
        assertEquals("seefeel", albumArtistId("Seefeel", listOf(guest, track("1", "Seefeel", "seefeel"))))
        assertEquals("seefeel", albumArtistId("Seefeel & Scanner", listOf(track("1", "Seefeel, Scanner", "seefeel"))))
        assertEquals("seefeel", albumArtistId("Album • 1993", listOf(track("1", "Seefeel", "seefeel"), track("2", "Seefeel", "seefeel"), guest)))
        assertNull(albumArtistId("Various Artists", listOf(track("1", "Seefeel", "seefeel"), guest)))
        assertNull(albumArtistId("Seefeel", listOf(track("1", "Seefeel"))))
        assertNull(albumArtistId("Seefeel", emptyList()))
    }
}
