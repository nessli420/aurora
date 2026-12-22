package com.aurora.music.data.remote

import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.artwork.ArtworkUrls
import com.aurora.music.foryou.MIX_COVER_PREFIX
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class ServerLinksTest {
    private val subsonic = Session("https://music.example/navidrome", "alice & co", "SECRET-salt", "SECRET-token")
    private val jellyfin = Session("https://jelly.example", "Alice", "", "SECRET-key", ServerType.JELLYFIN, userId = "user-1", clientToken = "device")
    private val plex = Session("http://plex.example:32400", "Den", "", "SECRET-plex", ServerType.PLEX, userId = "machine", clientToken = "device")
    private val accounts = listOf(subsonic, jellyfin, plex)

    private fun links(session: Session): List<String> = when (session.type) {
        ServerType.SUBSONIC -> SubsonicClient(session).run { listOf(coverArtUrl("al-1"), streamUrl("tr 1"), streamUrl("tr-1", 192), streamUrl("tr-1", format = "raw")) }
        ServerType.JELLYFIN -> JellyfinClient(session, testClientInfo).run { listOf(coverArtUrl("album"), streamUrl("song", 0, true), streamUrl("song", 192, false)) }
        else -> PlexClient(session, testClientInfo).run { listOf(coverArtUrl("12"), mediaUrl("/library/parts/12/1699/file.flac"), streamUrl("12", 192, false)) }
    }

    @Test fun linksNameTheirAccountAndOnlyGetTheLoginWhenOpened() {
        for (session in accounts) for (link in links(session)) {
            assertFalse(link, "SECRET" in link || "alice" in link)
            assertTrue(link, ServerLinks.needsLogin(link))
            assertEquals(link, ServerLinks.withoutLogin(link))
            val opened = ServerLinks.withLogin(link, accounts)
            assertTrue(opened, "SECRET" in opened)
            assertFalse(opened, ServerLinks.ACCOUNT in opened)
            assertEquals(link, ServerLinks.withoutLogin(opened).replace(ServerLinks.withoutLogin(opened).name(), link.name()))
        }
    }

    // the audio cache finds what older versions stored by this very text
    @Test fun openedLinksReadLikeTheOnesOlderVersionsBuilt() {
        assertEquals("https://music.example/navidrome/rest/stream.view?id=tr-1&maxBitRate=192&u=alice+%26+co&t=SECRET-token&s=SECRET-salt&v=1.16.1&c=Aurora&f=json",
            ServerLinks.withLogin(SubsonicClient(subsonic).streamUrl("tr-1", 192), accounts))
        assertEquals("https://jelly.example/Items/album/Images/Primary?fillHeight=600&fillWidth=600&quality=90&ApiKey=SECRET-key",
            ServerLinks.withLogin(JellyfinClient(jellyfin, testClientInfo).coverArtUrl("album"), accounts))
    }

    @Test fun aLinkSavedLongAgoOpensWithTheLoginItsAccountHasNow() {
        val saved = listOf(
            "https://music.example/navidrome/rest/stream.view?id=1&u=alice+%26+co&t=OLD&s=OLD&v=1.16.1&c=Aurora&f=json" to "&u=alice+%26+co&t=SECRET-token&s=SECRET-salt&",
            "https://music.example/navidrome/rest/getCoverArt.view?id=1&u=alice+%26+co&p=OLD&v=1.16.1" to "&t=SECRET-token&s=SECRET-salt&",
            "https://jelly.example/Audio/1/stream?static=true&DeviceId=d&ApiKey=OLD" to "&ApiKey=SECRET-key",
            "https://jelly.example/Audio/1/universal?UserId=user-1&api_key=OLD&Container=mp3" to "&ApiKey=SECRET-key&",
            "http://plex.example:32400/library/parts/1/2/file.flac?X-Plex-Token=OLD&X-Plex-Product=Aurora" to "?X-Plex-Token=SECRET-plex&",
        )
        for ((link, login) in saved) {
            val clean = ServerLinks.withoutLogin(link)
            assertFalse(clean, "OLD" in clean || "alice" in clean)
            for (opened in listOf(ServerLinks.withLogin(link, accounts), ServerLinks.withLogin(clean, accounts))) {
                assertTrue(opened, login in opened)
                assertFalse(opened, "OLD" in opened || ServerLinks.ACCOUNT in opened)
            }
            // signed out of that server: nothing to put in, and nobody else's login either
            assertEquals(link, ServerLinks.withLogin(link, accounts.filter { it.server !in link }))
        }
    }

    // no request ever carried them, so such an address worked, and older versions saved it with both logins
    @Test fun aNameAndPasswordTypedIntoTheServersAddressStayOutOfItsLinks() {
        for (session in listOf(subsonic, jellyfin)) {
            fun typed(address: String) = address.replace("://", "://reader:TYPED@")
            val account = session.copy(server = typed(session.server))
            assertEquals(links(session), links(account))
            for (link in links(account)) {
                val opened = ServerLinks.withLogin(link, listOf(account))
                assertEquals(ServerLinks.withLogin(link, accounts), opened)
                assertTrue(opened, "SECRET" in opened)
                val saved = typed(opened)
                assertTrue(saved, ServerLinks.needsLogin(saved))
                assertFalse(saved, Regex("SECRET|TYPED").containsMatchIn(ServerLinks.withoutLogin(saved)))
                assertEquals(opened, ServerLinks.withLogin(saved, listOf(account)))
            }
        }
    }

    @Test fun otherAddressesKeepTheirOwnKeys() {
        for (link in listOf("", "https://radio.example/live?api_key=station&t=1", "https://reader:own@radio.example/live?api_key=station", "https://feeds.example/rest/show.xml?u=me&t=key",
            "https://music.example/navidrome/rest/deletePlaylist.view?id=1&u=alice&t=OLD&s=OLD", "https://cdn.example/a.jpg", "file:///C:/Music/a.mp3?t=1",
            "content://media/external/audio/albumart/1", "aurora-yt://abc?q=x&t=1", "http://plex.example:32400/library/sections/1/refresh?X-Plex-Token=OLD")) {
            assertEquals(link, ServerLinks.withoutLogin(link))
            assertFalse(link, ServerLinks.needsLogin(link))
            assertEquals(link, ServerLinks.withLogin(link, accounts))
        }
    }

    @Test fun theRightAccountOfAServerIsUsed() {
        val bob = subsonic.copy(username = "bob", token = "SECRET-bob")
        val both = listOf(subsonic, bob)
        assertTrue("SECRET-token" in ServerLinks.withLogin(SubsonicClient(subsonic).coverArtUrl("1"), both, inUse = listOf(bob)))
        assertTrue("SECRET-bob" in ServerLinks.withLogin(SubsonicClient(bob).coverArtUrl("1"), both.reversed()))
        // the account of the link is gone, the last one used there stands in
        assertTrue("SECRET-bob" in ServerLinks.withLogin(SubsonicClient(subsonic.copy(username = "gone")).coverArtUrl("1"), both))
        // another server, port or protocol never gets a login
        for (server in listOf("https://music.example", "http://music.example/navidrome", "https://music.example:8443/navidrome", "https://music.example.evil/navidrome",
            "https://music.example@evil.example/navidrome")) {
            val link = SubsonicClient(subsonic.copy(server = server)).coverArtUrl("1")
            assertEquals(link, ServerLinks.withLogin(link, both))
        }
    }

    @Test fun aPlexSignInThatWasReplacedIsNotUsedAgain() {
        val renewed = plex.copy(token = "SECRET-renewed")
        val link = PlexClient(plex, testClientInfo).coverArtUrl("12")
        assertTrue("SECRET-renewed" in ServerLinks.withLogin(link, listOf(plex, renewed), inUse = listOf(renewed)))
        // two people of one server in a merged library keep their own
        assertTrue("SECRET-plex" in ServerLinks.withLogin(link, listOf(plex, renewed), inUse = listOf(plex, renewed)))
        assertTrue("SECRET-plex" in ServerLinks.withLogin(link, listOf(plex, renewed)))
    }

    @Test fun coversInsideAnAddressOfAuroraAreCleanedToo() {
        val signed = "https://music.example/navidrome/rest/getCoverArt.view?id=1&size=600&u=alice&t=OLD&s=OLD&v=1.16.1&c=Aurora&f=json"
        val clean = ServerLinks.withoutLogin(signed)
        val saved = ArtworkUrls.subsonicCover(signed, "Artist", "Album")
        assertTrue("OLD" in String(Base64.getUrlDecoder().decode(saved.substringAfterLast('/'))))
        assertEquals(ArtworkUrls.subsonicCover(clean, "Artist", "Album"), ServerLinks.withoutLogin(saved))
        assertEquals(clean, ArtworkUrls.decode(ServerLinks.withoutLogin(saved))!!.original)
        // saved by a build with another application id
        val foreign = saved.replace("com.aurora.music.", "com.aurora.music.debug.")
        assertEquals(ServerLinks.withoutLogin(saved).substringAfterLast('/'), ServerLinks.withoutLogin(foreign).substringAfterLast('/'))
        assertTrue(ServerLinks.withoutLogin(foreign).startsWith("content://com.aurora.music.debug.artwork/v1/"))
        assertEquals("${MIX_COVER_PREFIX}daily-1|$clean", ServerLinks.withoutLogin("${MIX_COVER_PREFIX}daily-1|$signed"))
        assertEquals("${MIX_COVER_PREFIX}daily-1", ServerLinks.withoutLogin("${MIX_COVER_PREFIX}daily-1"))
        for (other in listOf(ArtworkUrls.cover("", "Artist", "Album"), "content://com.aurora.music.artwork/v1/garbage", "content://com.aurora.music.artwork/v"))
            assertEquals(other, ServerLinks.withoutLogin(other))
    }

    @Test fun settingsLoseTheLoginWhereverItSits() {
        val signed = "https://jelly.example/Items/1/Images/Primary?quality=90&ApiKey=OLD"
        val clean = ServerLinks.withoutLogin(signed)
        assertEquals("""[{"id":"1","art":"$clean","n":1.50,"none":null,"deep":{"list":["$clean"]}}]""",
            ServerLinks.withoutLogins("""[{"id":"1","art":"${signed.replace("&", "\\u0026").replace("=", "\\u003d")}","n":1.50,"none":null,"deep":{"list":["$signed"]}}]"""))
        assertEquals(clean, ServerLinks.withoutLogins(signed))
        for (text in listOf("", "true", "plain text", "{broken", """{ "id" : "1" }""")) assertEquals(text, ServerLinks.withoutLogins(text))
    }

    private fun MockWebServer.session(path: String = "/") = Session(url(path).toString().trimEnd('/'), "alice", "SECRET-salt", "SECRET-token")
    private fun client(vararg saved: Session) = OkHttpClient.Builder().addNetworkInterceptor(ServerMediaAccess({ saved.toList() }, { emptyList() })).build()
    private fun OkHttpClient.get(url: String, method: String = "GET") = newCall(Request.Builder().url(url).header("Range", "bytes=42-")
        .method(method, if (method == "POST") "".toRequestBody() else null).build()).execute()

    @Test fun requestsAreSignedOnTheWireAndNobodyElseSeesIt() {
        MockWebServer().use { server ->
            val account = server.session("/music")
            val link = SubsonicClient(account).streamUrl("1")
            server.enqueue(MockResponse().setBody("audio"))
            client(account).get(link).use { assertEquals(link, it.request.url.toString()) }
            val sent = server.takeRequest()
            assertEquals("SECRET-token", sent.requestUrl!!.queryParameter("t"))
            assertEquals("alice", sent.requestUrl!!.queryParameter("u"))
            assertNull(sent.requestUrl!!.queryParameter(ServerLinks.ACCOUNT))
            assertEquals("bytes=42-", sent.getHeader("Range"))
        }
    }

    @Test fun aRedirectToSomebodyElseCarriesNoLogin() {
        MockWebServer().use { server -> MockWebServer().use { stranger ->
            val account = server.session()
            val link = SubsonicClient(account).coverArtUrl("1")
            // the stranger even repeats a link that names the account
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", link.replace(":${server.port}/", ":${stranger.port}/")))
            stranger.enqueue(MockResponse().setBody("image"))
            client(account).get(link).use { assertEquals(200, it.code) }
            assertTrue("SECRET-token" in server.takeRequest().path!!)
            assertFalse("SECRET" in stranger.takeRequest().path!!)
        } }
    }

    @Test fun onlyReadingMediaIsSigned() {
        MockWebServer().use { server ->
            val account = server.session()
            val link = SubsonicClient(account).coverArtUrl("1")
            repeat(4) { server.enqueue(MockResponse()) }
            client(account).get(link, "HEAD").close()
            assertTrue("SECRET-token" in server.takeRequest().path!!)
            client(account).get(link, "POST").close()
            assertFalse("SECRET" in server.takeRequest().path!!)
            client(account).get(link.replace("getCoverArt", "deletePlaylist")).close()
            assertFalse("SECRET" in server.takeRequest().path!!)
            client().get(link).close()
            assertFalse("SECRET" in server.takeRequest().path!!)
        }
    }

    private fun String.name() = substringAfter(ServerLinks.ACCOUNT + "=").substringBefore('&')
}
