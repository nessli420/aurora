package com.aurora.music.data

import com.aurora.music.data.remote.SoundCloudClient
import com.aurora.music.data.remote.SoundCloudTransport
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestLikesTest {
    private val dir = java.nio.file.Files.createTempDirectory("aurora-guest-likes-").toFile()
    private val guest = Session.guest(ServerType.SOUNDCLOUD, "Guest")
    private val account = Session(SoundCloudClient.WEB, "listener", "", "opaque-reference", ServerType.SOUNDCLOUD, "42")
    private val tracks = SoundCloudTransport { path ->
        val id = path.removePrefix("/tracks/").toIntOrNull() ?: error(path)
        JsonParser.parseString("""{"id":$id,"kind":"track","title":"Track $id","duration":180000,"user":{"id":7,"username":"Artist"}}""")
    }

    @After fun cleanUp() { dir.deleteRecursively() }

    @Test fun likesFromBeforeTheMusicBrainzIdStillLoad() = runBlocking {
        SoundCloudBackend(guest, tracks, guestLikes = GuestLikes(dir)).setStarred("9", true, "song")
        val file = java.io.File(dir, "guest_likes.json")
        val old = file.readText().replace(Regex(",\"(mbid|trackMbid)\":\"\""), "")
        assertFalse(old.contains("mbid", ignoreCase = true))
        file.writeText(old)
        GuestLikes(dir).of(ServerType.SOUNDCLOUD).single().ratingSubject().let { assertEquals("" to "", it.mbid to it.partId) }
    }

    @Test fun aGuestLikesSongsOnThisDeviceAndKeepsThemAcrossRestarts() = runBlocking {
        val backend = SoundCloudBackend(guest, tracks, guestLikes = GuestLikes(dir))
        assertFalse(backend.signedIn)
        assertTrue(backend.likesLocally("9"))
        // a song left in the queue from another source is not this one's to keep
        assertFalse(backend.likesLocally("4uLU6hMCjMI75M1A2tKUQC"))
        assertTrue(backend.setStarred("9", true, "song"))
        assertTrue(backend.setStarred("5", true, "song"))
        // albums, artists and playlists still need the account
        assertFalse(backend.setStarred("3", true, "playlist"))

        val restarted = SoundCloudBackend(guest, tracks, guestLikes = GuestLikes(dir))
        assertEquals(listOf("5", "9"), restarted.starredSongs().map { it.id })
        assertTrue(restarted.starredSongs().all { it.liked && it.title.startsWith("Track") })
        assertEquals(setOf("5", "9"), restarted.starredIds())
        assertEquals(setOf("9"), restarted.likedSongIds(listOf("9", "1")))
        assertEquals(2, restarted.starredCount())

        assertTrue(restarted.setStarred("9", false, "song"))
        assertEquals(listOf("5"), GuestLikes(dir).of(ServerType.SOUNDCLOUD).map { it.id })
    }

    @Test fun aSignedInSourceNeverLikesLocally() {
        assertFalse(SoundCloudBackend(account, tracks, guestLikes = GuestLikes(dir)).likesLocally("9"))
        assertFalse(SoundCloudBackend(guest, tracks).likesLocally("9"))
    }

    @Test fun likesWaitForTheAccountThatTookTheGuestsPlace() = runBlocking {
        val likes = GuestLikes(dir)
        SoundCloudBackend(guest, tracks, guestLikes = likes).setStarred("9", true, "song")
        assertNull(likes.waitingFor(listOf(guest)))
        assertNull(likes.waitingFor(listOf(Session.guest(ServerType.YOUTUBE_MUSIC, "Guest"))))
        assertEquals(account to 1, likes.waitingFor(listOf(guest, account)))
        // an account that can't keep them is passed over for one that can
        val second = account.copy(token = "other-reference", userId = "43")
        assertEquals(second to 1, likes.waitingFor(listOf(account, second)) { it == second })
        assertNull(likes.waitingFor(listOf(account)) { false })
    }

    @Test fun devicePlaylistsAndOtherLikesSurviveARestart() {
        val apple = ServerType.APPLE_MUSIC
        val likes = GuestLikes(dir)
        val id = likes.createPlaylist(apple, " Mix ", listOf(com.aurora.music.model.Song("1", "One", "A", "", "", 100)))
        likes.setCollectionLiked(apple, "artist", "9", true)
        val again = GuestLikes(dir)
        assertEquals(listOf("Mix"), again.playlists(apple).map { it.name })
        assertEquals(listOf("1"), again.playlist(apple, id)!!.songs!!.map { it.id })
        assertEquals(listOf("artist:9"), again.likedCollections(apple))
        assertEquals(2, again.pending(apple))
        again.setCollectionLiked(apple, "artist", "9", false)
        assertTrue(again.changePlaylist(apple, id) { null })
        assertEquals(0, GuestLikes(dir).pending(apple))
    }

    @Test fun movingHandsEveryLikeToTheAccountAndClearsTheDevice() = runBlocking {
        val likes = GuestLikes(dir)
        val asGuest = SoundCloudBackend(guest, tracks, guestLikes = likes)
        asGuest.setStarred("9", true, "song")
        asGuest.setStarred("5", true, "song")
        val pending = SoundCloudPendingLikes(dir)
        val signedIn = SoundCloudBackend(account, tracks, pending = pending, guestLikes = likes)

        assertEquals(2, likes.moveTo(signedIn, pauseMs = 0))
        assertEquals(0, likes.count(ServerType.SOUNDCLOUD))
        // oldest first, so the account lists them in the order they were liked
        assertEquals(listOf("track:9", "track:5"), pending.of("42").keys.toList())
        assertTrue(pending.of("42").values.all { it.liked })
    }

    @Test fun aGuestCannotBeMovedInto() = runBlocking {
        val likes = GuestLikes(dir)
        val asGuest = SoundCloudBackend(guest, tracks, guestLikes = likes)
        asGuest.setStarred("9", true, "song")
        assertEquals(0, likes.moveTo(asGuest, pauseMs = 0))
        assertEquals(1, likes.count(ServerType.SOUNDCLOUD))
    }

    @Test fun aSaveThatFailsHalfwayKeepsTheLikesFromBefore() {
        val song = com.aurora.music.model.Song("1", "One", "A", "", "", 100)
        GuestLikes(dir).add(ServerType.SOUNDCLOUD, song)
        GuestLikes(dir).setCollectionLiked(ServerType.APPLE_MUSIC, "artist", "9", true)
        SoundCloudPendingLikes(dir).set("42", "track:1", PendingLike(true))
        val full = { file: java.io.File, bytes: ByteArray ->
            java.io.File(file.parentFile, ".half.tmp").writeBytes(bytes.copyOf(bytes.size / 2))
            throw java.io.IOException("disk full")
        }
        val likes = GuestLikes(dir, full)
        likes.add(ServerType.SOUNDCLOUD, song.copy(id = "2"))
        likes.setCollectionLiked(ServerType.APPLE_MUSIC, "artist", "8", true)
        SoundCloudPendingLikes(dir, write = full).set("42", "track:2", PendingLike(true))
        assertEquals(listOf("1"), GuestLikes(dir).of(ServerType.SOUNDCLOUD).map { it.id })
        assertEquals(listOf("artist:9"), GuestLikes(dir).likedCollections(ServerType.APPLE_MUSIC))
        assertEquals(setOf("track:1"), SoundCloudPendingLikes(dir).of("42").keys)
    }
}
