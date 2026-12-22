package com.aurora.music.data

import com.aurora.music.data.remote.SoundCloudTransport
import com.aurora.music.data.remote.SoundCloudRateLimitException
import com.aurora.music.data.remote.SoundCloudRefusedException
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class SoundCloudLikeSyncTest {
    private val session = Session("https://soundcloud.com", "listener", "", "login", ServerType.SOUNDCLOUD, "42")
    private val pending = SoundCloudPendingLikes()
    private val sent = CopyOnWriteArrayList<String>()
    private fun transport(write: suspend (String) -> Unit) = answering { method, _ -> write(method) }
    private fun answering(write: suspend (method: String, path: String) -> Unit) = object : SoundCloudTransport {
        override suspend fun get(path: String): JsonElement = JsonParser.parseString("""{"collection":[]}""")
        override suspend fun send(method: String, path: String, body: JsonObject?, form: Map<String, String>?): JsonElement {
            sent += "$method $path"
            write(method, path)
            return JsonObject()
        }
        override suspend fun sendWithCheck(method: String, path: String): JsonElement = error("Unrequested account check")
    }
    private suspend fun awaitState(target: SoundCloudSyncStatus) = withTimeout(5000) {
        pending.syncStatuses.first { (it["42"] ?: SoundCloudSyncStatus.IDLE) == target }
    }

    @Test fun inFlightLikeCannotUndoTheLaterUnlikeAcrossBackendInstances() = runBlocking {
        val sending = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val api = transport { if (it == "PUT") { sending.complete(Unit); release.await() } }
        val first = SoundCloudBackend(session, api, pending = pending)
        val second = SoundCloudBackend(session, api, pending = pending)
        first.setStarred("9", true, "song")
        withTimeout(5000) { sending.await() }
        second.setStarred("9", false, "song")
        assertTrue(second.allSongs().isEmpty())
        assertEquals(false, pending.of("42")["track:9"]?.liked)
        release.complete(Unit)
        awaitState(SoundCloudSyncStatus.IDLE)
        assertEquals(listOf("PUT /users/42/track_likes/9", "DELETE /users/42/track_likes/9"), sent)
        assertEquals(false, pending.of("42")["track:9"]?.liked)
        assertTrue(pending.of("42").getValue("track:9").sentAt > 0)
        assertTrue(second.verify())
        assertEquals(2, sent.size)
    }

    @Test fun aFailedUnlikeStaysQueuedWithoutPromptingOrRepeatingTheRequest() = runBlocking {
        val called = CompletableDeferred<Unit>()
        val backend = SoundCloudBackend(session, transport {
            called.complete(Unit)
            throw IOException("connection lost")
        }, pending = pending)
        backend.setStarred("7", false, "artist")
        withTimeout(5000) { called.await() }
        pending.sendLock("42").withLock { }
        assertEquals(SoundCloudSyncStatus.QUEUED, pending.syncStatuses.value["42"])
        assertEquals(PendingLike(false), pending.of("42")["artist:7"])
        backend.allArtists()
        assertFalse(backend.verify())
        assertEquals(listOf("DELETE /me/followings/7"), sent)
    }

    @Test fun successfulFollowInvalidatesThePreviouslyCachedPageInOtherInstances() = runBlocking {
        val follower = SoundCloudBackend(session, transport {}, pending = pending)
        var loads = 0
        val reader = SoundCloudBackend(session, SoundCloudTransport {
            assertEquals("/users/42/followings?limit=200", it)
            loads++
            JsonParser.parseString(if (loads == 1) """{"collection":[]}""" else """{"collection":[{"id":7,"username":"artist"}]}""")
        }, pending = pending)
        assertTrue(reader.allArtists().isEmpty())
        follower.setStarred("7", true, "artist")
        awaitState(SoundCloudSyncStatus.IDLE)
        assertEquals(listOf("7"), reader.allArtists().map { it.id })
        assertEquals(2, loads)
        assertTrue(pending.of("42").isEmpty())
    }

    @Test fun oneAutomaticRetryRunsWithoutAnyMoreLibraryActivity() = runBlocking {
        val store = SoundCloudPendingLikes(retryDelayMs = 10)
        val second = CompletableDeferred<Unit>()
        val third = CompletableDeferred<Unit>()
        val backend = SoundCloudBackend(session, transport {
            when (sent.size) {
                2 -> second.complete(Unit)
                3 -> third.complete(Unit)
            }
            throw IOException("temporarily offline")
        }, pending = store)
        backend.setStarred("9", true, "song")
        withTimeout(5000) { second.await() }
        store.sendLock("42").withLock {}
        assertNull(withTimeoutOrNull(150) { third.await() })
        assertEquals(2, sent.size)
        assertEquals(PendingLike(true), store.of("42")["track:9"])
    }

    private fun waiting(vararg changes: Pair<String, Boolean>) = changes.forEach { (key, liked) -> pending.set("42", key, PendingLike(liked)) }

    @Test fun aLikeOfARemovedTrackDoesNotHoldUpTheOthers() = runBlocking {
        val told = CopyOnWriteArrayList<String>()
        val backend = SoundCloudBackend(session, answering { _, path ->
            if (path.endsWith("/1")) throw SoundCloudRefusedException("SoundCloud could not find this item.", gone = true)
        }, pending = pending) { told += it }
        waiting("track:1" to true, "track:2" to true, "artist:3" to true)
        assertTrue(backend.verify())
        assertEquals(setOf("PUT /users/42/track_likes/1", "PUT /users/42/track_likes/2", "POST /me/followings/3"), sent.toSet())
        assertEquals(3, sent.size)
        assertNull("the one that is gone isn't sent again", pending.of("42")["track:1"])
        assertTrue(pending.of("42").getValue("track:2").sentAt > 0 && pending.of("42").getValue("artist:3").sentAt > 0)
        assertNull(pending.syncStatuses.value["42"])
        assertEquals(listOf("SoundCloud could not find this item."), told)
    }

    @Test fun removedTracksAtBothEndsDoNotHoldUpWhatIsBetweenThem() = runBlocking {
        val backend = SoundCloudBackend(session, answering { _, path ->
            if (path.endsWith("/1") || path.endsWith("/4")) throw SoundCloudRefusedException("gone", gone = true)
        }, pending = pending)
        waiting("track:1" to true, "track:2" to true, "track:3" to true, "track:4" to true)
        assertTrue(backend.verify())
        assertEquals(setOf("track:2", "track:3"), pending.of("42").filterValues { it.sentAt > 0 }.keys)
        assertEquals("the removed ones are dropped", 2, pending.of("42").size)
        assertEquals(4, sent.size)
    }

    @Test fun changesStayQueuedWhileEverythingSeemsGone() = runBlocking {
        val store = SoundCloudPendingLikes(retryDelayMs = 60_000)
        val backend = SoundCloudBackend(session, answering { _, _ -> throw SoundCloudRefusedException("gone", gone = true) }, pending = store)
        (1..50).forEach { store.set("42", "track:$it", PendingLike(true)) }
        assertFalse(backend.verify())
        assertEquals(50, store.waiting("42"))
        assertEquals("not every one of them is tried", 5, sent.size)
    }

    @Test fun changesStayQueuedWhileSoundCloudTurnsDownAllOfThem() = runBlocking {
        val told = CopyOnWriteArrayList<String>()
        val store = SoundCloudPendingLikes(retryDelayMs = 60_000)
        val backend = SoundCloudBackend(session, answering { _, _ ->
            throw SoundCloudRefusedException("SoundCloud did not allow this request. Please try again.")
        }, pending = store) { told += it }
        (1..4).forEach { store.set("42", "track:$it", PendingLike(true)) }
        assertFalse(backend.verify())
        assertEquals("two refusals are enough to see that", 2, sent.size)
        assertEquals(4, store.waiting("42"))
        assertEquals(SoundCloudSyncStatus.QUEUED, store.syncStatuses.value["42"])
        assertTrue(told.isEmpty())
    }

    @Test fun takingBackALikeOfSomethingGoneIsDoneQuietly() = runBlocking {
        val told = CopyOnWriteArrayList<String>()
        val backend = SoundCloudBackend(session, answering { _, _ -> throw SoundCloudRefusedException("gone", gone = true) }, pending = pending) { told += it }
        waiting("track:1" to false)
        assertTrue(backend.verify())
        assertTrue(pending.of("42").isEmpty())
        assertTrue(told.isEmpty())
    }

    @Test fun rateLimitedAccountWaitsAndSignOutCancelsItsRetry() = runBlocking {
        val store = SoundCloudPendingLikes(retryDelayMs = 1)
        val called = CompletableDeferred<Unit>()
        val repeated = CompletableDeferred<Unit>()
        val backend = SoundCloudBackend(session, transport {
            if (called.isCompleted) repeated.complete(Unit) else called.complete(Unit)
            throw SoundCloudRateLimitException(retryAfterMs = 150)
        }, pending = store)
        backend.setStarred("9", true, "song")
        withTimeout(5000) { called.await() }
        store.sendLock("42").withLock {}
        assertFalse(backend.verify())
        store.forgetLogin(session.token)
        assertNull(withTimeoutOrNull(300) { repeated.await() })
        assertEquals(1, sent.size)
    }

    @Test fun expiredCredentialsPauseUntilANewLoginAndNeverRequestHumanVerification() = runBlocking {
        val backend = SoundCloudBackend(session, transport { throw MediaAccountExpiredException() }, pending = pending)
        backend.setStarred("5", true, "playlist")
        awaitState(SoundCloudSyncStatus.SIGN_IN_REQUIRED)
        assertFalse(backend.verify())
        assertEquals(1, sent.size)
        val signedIn = SoundCloudBackend(session.copy(token = "new login"), transport {}, pending = pending)
        signedIn.setStarred("6", true, "artist")
        awaitState(SoundCloudSyncStatus.IDLE)
        assertEquals(listOf("PUT /users/42/playlist_likes/5", "PUT /users/42/playlist_likes/5", "POST /me/followings/6"), sent)
    }
}
