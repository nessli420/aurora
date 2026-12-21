package com.aurora.music.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files

// tokens and pictures arrive late, so they belong to the account that asked rather than the one that is active by then
class AccountUpdatesTest {
    private val directory = Files.createTempDirectory("aurora-accounts-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(directory, "s.preferences_pb") }, directory, directory)

    private val home = Session("https://music.example", "alice", "salt", "home-token")
    private val spotify = Session("https://api.spotify.com", "Alice", "r1", "a1", ServerType.SPOTIFY, "alice")

    @After fun clean() { scope.cancel(); directory.deleteRecursively() }

    @Test fun aRenewedTokenOfAMergedAccountLeavesTheActiveLoginAlone() = runBlocking {
        store.addSavedSession(spotify)
        store.addSavedSession(home)
        store.saveSession(home)
        store.updateToken(spotify, "a2", "r2")
        assertEquals(home, store.session.first())
        assertEquals(listOf(spotify.copy(token = "a2", salt = "r2"), home), store.savedSessions.first())
    }

    @Test fun aRenewedTokenOfTheActiveAccountIsKeptInBothPlaces() = runBlocking {
        store.addSavedSession(home)
        store.addSavedSession(spotify)
        store.saveSession(spotify)
        store.updateToken(spotify, "a2", "r2")
        // the client still holds the login it was built with when the next hour is over
        store.updateToken(spotify, "a3", "r3")
        val renewed = spotify.copy(token = "a3", salt = "r3")
        assertEquals(renewed, store.session.first())
        assertEquals(listOf(home, renewed), store.savedSessions.first())
    }

    @Test fun nothingComesBackForAnAccountThatWasRemoved() = runBlocking {
        store.saveSession(home)
        store.updateToken(spotify, "a2", "r2")
        store.updateUserImage(spotify, "https://i.scdn.co/late")
        assertEquals(home, store.session.first())
        assertEquals(emptyList<Session>(), store.savedSessions.first())
    }

    @Test fun aPictureThatArrivesAfterASwitchStaysWithItsAccount() = runBlocking {
        store.addSavedSession(spotify)
        store.addSavedSession(home)
        store.saveSession(home)
        store.updateUserImage(spotify, "https://i.scdn.co/alice")
        assertEquals(home, store.session.first())
        assertEquals("https://i.scdn.co/alice", store.savedSessions.first().first { it.type == ServerType.SPOTIFY }.imageUrl)
    }

    @Test fun theLibraryOfAnotherAccountDoesNotAnswerWithItsPicture() = runBlocking {
        val backend = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
            when (method.name) {
                "getSession" -> spotify
                "getSupportsOfflineBrowsing" -> false
                "profileImageUrl" -> "https://i.scdn.co/alice"
                else -> error("Unexpected ${method.name}")
            }
        } as MediaBackend
        val repository = MusicRepository({ backend }, DownloadManager(directory, { "file://$it" }, { null }))
        assertEquals("https://i.scdn.co/alice", repository.profileImageUrl(spotify.copy(token = "a2")))
        assertEquals("", repository.profileImageUrl(home))
    }
}
